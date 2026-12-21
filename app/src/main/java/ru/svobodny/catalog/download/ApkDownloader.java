package ru.svobodny.catalog.download;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.function.BooleanSupplier;

import ru.svobodny.catalog.util.Urls;

/**
 * Downloads a single APK file from the CDN static hosts, with size limits, progress and
 * resume. A transfer that breaks halfway is continued with an HTTP Range request from
 * the bytes already on disk; a server that ignores Range restarts the file from zero.
 */
public class ApkDownloader {
    public interface Progress {
        void onProgress(long received, long total);
    }

    /** Decides whether a URI may be fetched. The default allows only the CDN static hosts. */
    public interface UriPolicy {
        void check(URI uri) throws IOException;
    }

    static final long MAX_APK_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long APK_DISK_RESERVE = 32L * 1024 * 1024;
    private static final int MAX_REDIRECTS = 4;
    static final int MAX_ATTEMPTS = 3;
    private static final long PROGRESS_INTERVAL_NANOS = 250_000_000L;
    /** Prefix of the APK and partial-download files kept in the cache directory. */
    public static final String TEMP_PREFIX = "catalog-install-";

    private final File cacheDir;
    private final BooleanSupplier isCancelled;
    private final Progress progress;
    private final UriPolicy policy;
    /** The live file connection of the running download, if any. */
    public volatile HttpURLConnection connection;

    public ApkDownloader(File cacheDir, BooleanSupplier isCancelled, Progress progress) {
        this(cacheDir, isCancelled, progress, ApkDownloader::requireStaticHost);
    }

    /** Full constructor; tests pass a policy that accepts a local test server. */
    public ApkDownloader(File cacheDir, BooleanSupplier isCancelled, Progress progress, UriPolicy policy) {
        this.cacheDir = cacheDir;
        this.isCancelled = isCancelled;
        this.progress = progress;
        this.policy = policy;
    }

    public static long maxApkBytes() { return MAX_APK_BYTES; }

    /** Checks that the cache dir has room for the download, the unpacked APK and a full install session copy. */
    public void checkDiskSpace(long expectedSize) throws IOException {
        android.os.StatFs stat = new android.os.StatFs(cacheDir.getAbsolutePath());
        if (stat.getAvailableBytes() < expectedSize * 3L + APK_DISK_RESERVE) {
            throw new IOException("Недостаточно свободного места для APK и установочной сессии");
        }
    }

    /**
     * Downloads {@code url} into {@code partial} (a {@code .part} file that may already hold
     * the first bytes of an earlier, interrupted attempt) and returns the finished file,
     * renamed from {@code .part} to {@code .apk}. The file must end up with exactly
     * {@code expectedSize} bytes.
     *
     * <p>Failures never delete {@code partial}: the caller decides. A network interruption
     * ({@link #isResumableFailure}) leaves the bytes on disk so that the next call resumes
     * from them with a Range request.
     */
    public File download(String url, long expectedSize, File partial) throws Exception {
        if (partial.length() > expectedSize) partial.delete(); // bytes from a different file
        URI start = new URI(url);
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            if (isCancelled.getAsBoolean()) throw new DownloadCancelledException();
            long offset = partial.length();
            if (offset == expectedSize && offset > 0) break;
            try {
                transfer(start, partial, expectedSize, offset);
                break;
            } catch (DownloadCancelledException e) {
                throw e;
            } catch (IOException e) {
                if (isCancelled.getAsBoolean()) throw new DownloadCancelledException();
                // Retry only when the connection broke mid-transfer; hard refusals are final.
                if (!(e instanceof TransferInterruptedException) || attempt == MAX_ATTEMPTS) throw e;
            }
        }
        if (partial.length() != expectedSize) {
            throw new TransferInterruptedException("Загрузка оборвалась: получено " + partial.length()
                    + " из " + expectedSize + " байт", null);
        }
        File done = new File(partial.getParentFile(), partial.getName().replaceFirst("\\.part$", ".apk"));
        if (done.exists() && !done.delete()) throw new IOException("Не удалось заменить старый файл APK");
        if (!partial.renameTo(done)) throw new IOException("Не удалось сохранить файл APK");
        return done;
    }

    /** True when the failure came from the network and the bytes already on disk can be resumed. */
    public static boolean isResumableFailure(Exception e) {
        return e instanceof TransferInterruptedException;
    }

    /**
     * Whether a failed download should keep its partial file. Any I/O failure before the
     * verification stage counts as a network problem: the link request or the transfer may
     * have failed because the device is offline. Verification failures and other errors drop the
     * bytes, since they cannot be fixed by resuming.
     */
    public static boolean keepsPartial(Exception e, boolean stagingPhase) {
        if (isResumableFailure(e)) return true;
        return e instanceof java.io.IOException && !stagingPhase;
    }

    /** One HTTP exchange that appends to {@code file} starting at {@code offset}. */
    private void transfer(URI start, File file, long expectedSize, long offset) throws IOException {
        URI current = start;
        HttpURLConnection conn = null;
        try {
            for (int redirects = 0; ; redirects++) {
                policy.check(current);
                conn = (HttpURLConnection) current.toURL().openConnection();
                this.connection = conn;
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", Urls.USER_AGENT);
                conn.setRequestProperty("Accept", "application/vnd.android.package-archive, application/octet-stream;q=0.9");
                if (offset > 0) conn.setRequestProperty("Range", "bytes=" + offset + "-");
                int status;
                try {
                    status = conn.getResponseCode();
                } catch (IOException e) {
                    throw new TransferInterruptedException("Соединение прервано: " + e.getMessage(), e);
                }
                if (isCancelled.getAsBoolean()) throw new DownloadCancelledException();
                if (status >= 300 && status < 400) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || redirects == MAX_REDIRECTS) {
                        throw new IOException("Слишком много или некорректные перенаправления");
                    }
                    current = current.resolve(location);
                    continue;
                }
                long writeFrom;
                if (status == HttpURLConnection.HTTP_OK) {
                    // Full body: any partial bytes are stale, start over.
                    writeFrom = 0;
                    long contentLength = conn.getContentLengthLong();
                    if (contentLength > 0 && contentLength != expectedSize) {
                        throw new IOException("Размер файла не совпадает с ответом API");
                    }
                } else if (status == HttpURLConnection.HTTP_PARTIAL && offset > 0) {
                    checkContentRange(conn.getHeaderField("Content-Range"), offset, expectedSize);
                    writeFrom = offset;
                } else {
                    throw new IOException("Сервер файла ответил HTTP " + status);
                }
                readBody(conn, file, expectedSize, writeFrom);
                return;
            }
        } finally {
            if (conn != null) conn.disconnect();
            if (this.connection == conn) this.connection = null;
        }
    }

    private void readBody(HttpURLConnection conn, File file, long expectedSize, long writeFrom) throws IOException {
        boolean append = writeFrom > 0;
        long received = writeFrom;
        long lastUpdate = 0;
        InputStream rawIn;
        try {
            rawIn = conn.getInputStream();
        } catch (IOException e) {
            throw new TransferInterruptedException("Соединение прервано: " + e.getMessage(), e);
        }
        try (InputStream in = new BufferedInputStream(rawIn);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(file, append))) {
            byte[] buffer = new byte[64 * 1024];
            while (true) {
                int count;
                // Only network failures on read are resumable; disk and size errors are final.
                try {
                    count = in.read(buffer);
                } catch (IOException e) {
                    throw new TransferInterruptedException("Соединение прервано: " + e.getMessage(), e);
                }
                if (count == -1) break;
                if (isCancelled.getAsBoolean()) throw new DownloadCancelledException();
                received += count;
                if (received > expectedSize || received > MAX_APK_BYTES) {
                    throw new IOException("Полученный файл больше допустимого размера");
                }
                out.write(buffer, 0, count);
                long now = System.nanoTime();
                if (now - lastUpdate > PROGRESS_INTERVAL_NANOS || received == expectedSize) {
                    progress.onProgress(received, expectedSize);
                    lastUpdate = now;
                }
            }
            out.flush();
        }
        if (received != expectedSize) {
            throw new TransferInterruptedException("Загрузка оборвалась: получено " + received
                    + " из " + expectedSize + " байт", null);
        }
    }

    /** Validates "bytes start-end/total" against the requested offset and the expected size. */
    static void checkContentRange(String header, long offset, long expectedSize) throws IOException {
        if (header == null || !header.startsWith("bytes ")) throw new IOException("Некорректный ответ при докачке");
        try {
            String range = header.substring("bytes ".length());
            int dash = range.indexOf('-');
            int slash = range.indexOf('/');
            long start = Long.parseLong(range.substring(0, dash));
            long total = Long.parseLong(range.substring(slash + 1));
            if (start != offset || total != expectedSize) throw new IOException("Докачка не совпадает с файлом");
        } catch (RuntimeException e) {
            throw new IOException("Некорректный Content-Range при докачке", e);
        }
    }

    /** Default policy: https and one of the CDN static hosts. */
    static void requireStaticHost(URI uri) throws IOException {
        if (!Urls.isAllowedStaticUrl(uri.toString())) {
            throw new IOException("Ссылка загрузки ведёт на неожиданный сервер");
        }
    }

    /** Network failure in the middle of a body; a resume from the bytes on disk is possible. */
    public static final class TransferInterruptedException extends IOException {
        TransferInterruptedException(String message, Throwable cause) {
            super(message);
            if (cause != null) initCause(cause);
        }
    }
}
