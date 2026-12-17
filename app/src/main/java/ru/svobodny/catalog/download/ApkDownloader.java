package ru.svobodny.catalog.download;

import android.os.SystemClock;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;

import ru.svobodny.catalog.util.Urls;

/** Downloads a single APK file from the CDN static hosts, with size limits and progress. */
public final class ApkDownloader {
    public interface Progress {
        void onProgress(long received, long total);
    }

    private static final long MAX_APK_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long APK_DISK_RESERVE = 32L * 1024 * 1024;
    /** Prefix of the temporary APK files kept in the cache directory. */
    public static final String TEMP_PREFIX = "catalog-install-";

    private final File cacheDir;
    private final java.util.function.BooleanSupplier isCancelled;
    private final Progress progress;
    /** The live file connection of the running download, if any. */
    public volatile HttpURLConnection connection;

    public ApkDownloader(File cacheDir, java.util.function.BooleanSupplier isCancelled, Progress progress) {
        this.cacheDir = cacheDir;
        this.isCancelled = isCancelled;
        this.progress = progress;
    }

    public static long maxApkBytes() { return MAX_APK_BYTES; }

    /** Checks that the cache dir has room for the download, the unpacked APK and a full install session copy. */
    public void checkDiskSpace(long expectedSize) throws IOException {
        android.os.StatFs stat = new android.os.StatFs(cacheDir.getAbsolutePath());
        if (stat.getAvailableBytes() < expectedSize * 3L + APK_DISK_RESERVE) {
            throw new IOException("Недостаточно свободного места для APK и установочной сессии");
        }
    }

    public File download(String url, long expectedSize) throws Exception {
        File file = File.createTempFile(TEMP_PREFIX, ".apk", cacheDir);
        HttpURLConnection connection = null;
        try {
            URI current = new URI(url);
            for (int redirects = 0; redirects <= 4; redirects++) {
                if (isCancelled.getAsBoolean()) throw new DownloadCancelledException();
                validateDownloadUri(current);
                connection = (HttpURLConnection) current.toURL().openConnection();
                this.connection = connection;
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(60000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", Urls.USER_AGENT);
                connection.setRequestProperty("Accept", "application/vnd.android.package-archive, application/octet-stream;q=0.9");
                int status = connection.getResponseCode();
                if (isCancelled.getAsBoolean()) throw new DownloadCancelledException();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    connection.disconnect();
                    if (this.connection == connection) this.connection = null;
                    connection = null;
                    if (location == null || redirects == 4) throw new IOException("Слишком много или некорректные перенаправления");
                    current = current.resolve(location);
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) throw new IOException("Сервер файла ответил HTTP " + status);
                long contentLength = connection.getContentLengthLong();
                if (contentLength > 0 && contentLength != expectedSize) throw new IOException("Размер файла не совпадает с ответом API");
                try (InputStream in = new BufferedInputStream(connection.getInputStream());
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
                    byte[] buffer = new byte[64 * 1024];
                    long received = 0;
                    int count;
                    long lastUpdate = 0;
                    while ((count = in.read(buffer)) != -1) {
                        if (isCancelled.getAsBoolean()) throw new DownloadCancelledException();
                        received += count;
                        if (received > expectedSize || received > MAX_APK_BYTES) throw new IOException("Полученный файл больше допустимого размера");
                        out.write(buffer, 0, count);
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastUpdate > 250 || received == expectedSize) {
                            progress.onProgress(received, expectedSize);
                            lastUpdate = now;
                        }
                    }
                    out.flush();
                    if (received != expectedSize) throw new IOException("Загрузка оборвалась: получено " + received + " из " + expectedSize + " байт");
                }
                return file;
            }
            throw new IOException("Не удалось получить файл");
        } catch (Exception e) {
            file.delete();
            throw e;
        } finally {
            if (connection != null) connection.disconnect();
            if (this.connection == connection) this.connection = null;
        }
    }

    private void validateDownloadUri(URI uri) throws IOException {
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                || !(host.equalsIgnoreCase(Urls.ALLOWED_STATIC_HOST_MAIN) || host.equalsIgnoreCase(Urls.ALLOWED_STATIC_HOST_BACK))) {
            throw new IOException("Ссылка загрузки ведёт на неожиданный сервер");
        }
    }
}
