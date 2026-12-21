package ru.svobodny.catalog.app;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import ru.svobodny.catalog.R;
import ru.svobodny.catalog.InstallStatusReceiver;
import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.download.ApkDownloader;
import ru.svobodny.catalog.download.DownloadCancelledException;
import ru.svobodny.catalog.download.StagedPackage;
import ru.svobodny.catalog.install.ApkInstaller;
import ru.svobodny.catalog.install.ApkVerifier;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.ui.DetailPanel;
import ru.svobodny.catalog.util.Urls;
import ru.svobodny.catalog.util.Xxh64;

/**
 * Owns the full "download → verify → stage → install" pipeline and all of its
 * state (download job/generation, the staged APK, the pending install and the
 * install-permission round-trip). The activity supplies threads, context and
 * the few user-facing dialogs; it never touches HTTP, the downloader or
 * PackageInstaller directly.
 */
public final class InstallFlow {
    /** Thread + context + dialog callbacks supplied by the activity. */
    public interface Host {
        Activity context();
        void runOnWorker(Runnable r);
        Future<?> submitWorker(Runnable r);
        void runOnMain(Runnable r);
        File cacheDir();
        PackageManager packageManager();
        int screenDensity();
        String string(int resId, Object... args);
        void toastShort(String msg);
        void toastLong(String msg);
        void showDownloadError(String detail);
        boolean modernInstallAllowed();
        boolean legacyInstallAllowed();
        void showModernInstallPermissionDialog();
        void showLegacyInstallPermissionDialog();
        void setCurrentPage(String page);
        /** Called on the main thread after a successful install/update of the given card. */
        void onInstallCompleted(AppInfo app);
        /** Called on the main thread after a declined or failed system install; the card is rebuilt. */
        void onInstallFailed(AppInfo app);
        /** Called on the main thread when a download job ends (finished, failed or paused). */
        void onDownloadSettled();
    }

    /**
     * Installed-app context of an update download. Only the installed versionCode
     * goes into the request; the signer digests are kept to detect a signature
     * conflict on the device (reverse-api v2.2 §13.3).
     */
    public static final class UpdateState {
        public final long installedVersionCode;
        public final List<String> installedSignatures;

        public UpdateState(long installedVersionCode, List<String> installedSignatures) {
            this.installedVersionCode = installedVersionCode;
            this.installedSignatures = installedSignatures == null ? new ArrayList<>() : installedSignatures;
        }
    }

    private final Host host;
    private final RuStoreClient client;
    private final StagedPackage stagedPackage = new StagedPackage();

    private final AtomicBoolean downloadCancelled = new AtomicBoolean(false);
    private volatile int downloadGeneration = 0;
    private volatile boolean downloadRunning;
    private volatile ApkDownloader activeDownloader;
    private Future<?> activeDownloadTask;

    private AppInfo pendingInstall;
    private boolean installSettingsOpen;

    /** Serialises worker jobs: a resumed download waits until the paused one has exited. */
    private final Object downloadLock = new Object();
    /** A partial APK kept on disk after a pause or a network break, ready to be resumed. */
    private static final class Resumable {
        final String packageName;
        final long appId;
        final File partial;
        final long size;
        /** Catalog versionCode the download was started for (0 if unknown). */
        final long catalogVersionCode;

        Resumable(String packageName, long appId, File partial, long size, long catalogVersionCode) {
            this.packageName = packageName;
            this.appId = appId;
            this.partial = partial;
            this.size = size;
            this.catalogVersionCode = catalogVersionCode;
        }
    }
    /** Paused or interrupted downloads, one per app (keyed by appId); each is resumed from its own card. */
    private final Map<Long, Resumable> resumables = new ConcurrentHashMap<>();
    /** appId of the download that is running or was started last. */
    private volatile long activeAppId;
    /** Set when the transfer is stopped by leaving the card (keep the bytes) rather than by Cancel (drop them). */
    private volatile boolean keepPartialOnStop;
    /** True once the APK is fully on disk and only verification/staging is left. */
    private volatile boolean stagingPhase;

    public InstallFlow(Host host, RuStoreClient client) {
        this.host = host;
        this.client = client;
    }

    // ---- flow state bridged by the activity --------------------------------

    public void setPendingInstall(AppInfo app) { this.pendingInstall = app; }
    public AppInfo getPendingInstall() { return pendingInstall; }
    public void setInstallSettingsOpen(boolean open) { this.installSettingsOpen = open; }
    public boolean isInstallSettingsOpen() { return installSettingsOpen; }

    public boolean hasStagedPackage(AppInfo app) { return stagedPackage.matches(app); }

    /**
     * Drops only what no longer fits this card: its own APK or download of an older catalog
     * version. Entries of other apps are never touched. Returns a notice or null.
     */
    public String discardStaleFor(AppInfo app) {
        String expired = purgeExpired();
        StagedPackage.State staged = stagedPackage.get(app.appId);
        if (staged.apk != null && app.packageName.equals(staged.packageName)
                && app.versionCode > 0 && staged.versionCode > 0 && app.versionCode != staged.versionCode) {
            clearStaged(app.appId);
            return "Вышла новая версия. Готовый APK прежней версии удалён — скачайте новую.";
        }
        Resumable r = resumables.get(app.appId);
        boolean ownRunning = downloadRunning && activeAppId == app.appId;
        if (r != null && !ownRunning && app.packageName.equals(r.packageName)
                && app.versionCode > 0 && r.catalogVersionCode > 0 && app.versionCode != r.catalogVersionCode) {
            discardResumable(app.appId);
            return "Вышла новая версия. Незавершённая загрузка прежней версии удалена.";
        }
        return expired;
    }

    /** Drops every entry older than the retention period, with its file. Returns a notice or null. */
    private String purgeExpired() {
        long now = System.currentTimeMillis();
        boolean any = false;
        for (DownloadStore.Entry entry : DownloadStore.loadAll(host.context())) {
            if (!DownloadStore.isExpired(entry, now)) continue;
            if (DownloadStore.KIND_PARTIAL.equals(entry.kind) && downloadRunning && entry.appId == activeAppId) continue;
            if (DownloadStore.KIND_READY.equals(entry.kind)) clearStaged(entry.appId);
            else discardResumable(entry.appId);
            any = true;
        }
        return any ? "Готовый или незавершённый файл хранился больше суток и удалён." : null;
    }

    /**
     * Restores every download kept from an earlier session: unfinished partial files and verified
     * APKs. Must run before {@link #purgeOrphanedApks()}.
     */
    public void restorePersistedDownload() {
        long now = System.currentTimeMillis();
        for (DownloadStore.Entry entry : DownloadStore.loadAll(host.context())) {
            File file = new File(entry.filePath);
            if (DownloadStore.isExpired(entry, now) || !file.isFile()) {
                DownloadStore.remove(host.context(), entry.kind, entry.appId);
                file.delete();
                continue;
            }
            if (DownloadStore.KIND_READY.equals(entry.kind)) {
                stagedPackage.set(file, entry.packageName, entry.appId, entry.stagedVersionCode, entry.signatures);
            } else {
                resumables.put(entry.appId, new Resumable(entry.packageName, entry.appId, file,
                        entry.expectedSize, entry.catalogVersionCode));
            }
        }
    }

    /**
     * Leaving the card or the app pauses an unfinished download: the bytes already received
     * stay on disk and the card offers to continue them.
     */
    public void cancelForNavigation() {
        // A complete APK is never thrown away by leaving the card: verification finishes in the background.
        if (downloadRunning && stagingPhase) return;
        keepPartialOnStop = true;
        stopTransfer(null);
    }

    /** The user pressed Cancel: stops a running download or discards a paused one. */
    public void cancelDownload(DetailPanel panel) {
        keepPartialOnStop = false;
        stopTransfer(panel);
    }

    private void stopTransfer(DetailPanel panel) {
        if (!downloadRunning) {
            // Paused: nothing is running, so the partial file is dropped here (Cancel on the card).
            AppInfo shown = pendingInstall;
            if (!keepPartialOnStop && shown != null) discardResumable(shown.appId);
            if (panel != null) {
                panel.restoreInstallLabel(host.string(R.string.download_install));
                panel.hideProgressPanel();
                panel.hideCancelButton();
            }
            return;
        }
        downloadGeneration++;
        downloadCancelled.set(true);
        downloadRunning = false;
        if (client.activeRequestConnection != null) client.activeRequestConnection.disconnect();
        ApkDownloader downloader = activeDownloader;
        if (downloader != null && downloader.connection != null) downloader.connection.disconnect();
        if (activeDownloadTask != null) activeDownloadTask.cancel(true);
        if (panel != null) {
            panel.restoreInstallLabel(host.string(R.string.download_install));
            panel.hideProgressPanel();
            panel.hideCancelButton();
        }
    }

    /** True when a paused or interrupted download of this card can be continued from disk. */
    public boolean hasResumable(AppInfo app) {
        Resumable r = resumables.get(app.appId);
        return r != null && !downloadRunning && r.packageName.equals(app.packageName)
                && (app.versionCode <= 0 || r.catalogVersionCode <= 0 || r.catalogVersionCode == app.versionCode);
    }

    /** Shows the paused state of this card's download (continue / cancel), if there is one. */
    public void applyDownloadState(DetailPanel panel, AppInfo app) {
        if (panel == null || app == null || !hasResumable(app)) return;
        Resumable r = resumables.get(app.appId);
        long received = Math.min(r.partial.length(), r.size);
        if (panel.installButton != null) panel.installButton.setText("Продолжить загрузку");
        panel.showProgressPanel();
        panel.showCancelButton();
        if (panel.progressText != null) {
            panel.progressText.setText("Загрузка на паузе: "
                    + ru.svobodny.catalog.util.FormatUtils.fileSize(received) + " из "
                    + ru.svobodny.catalog.util.FormatUtils.fileSize(r.size)
                    + ". «Продолжить» докачает с этого места.");
        }
        if (panel.progressBar != null) {
            panel.progressBar.setIndeterminate(false);
            panel.progressBar.setProgress(r.size > 0 ? (int) (received * 1000L / r.size) : 0);
        }
    }

    private String partialName(long appId, long size) {
        return ApkDownloader.TEMP_PREFIX + appId + "-" + size + ".part";
    }

    /** Deletes one app's paused partial file and its stored entry. Other apps are not affected. */
    private void discardResumable(long appId) {
        Resumable r = resumables.remove(appId);
        if (r != null) r.partial.delete();
        DownloadStore.remove(host.context(), DownloadStore.KIND_PARTIAL, appId);
    }

    /** Deletes one app's staged APK and its stored entry. Other apps are not affected. */
    private void clearStaged(long appId) {
        stagedPackage.clear(appId);
        DownloadStore.remove(host.context(), DownloadStore.KIND_READY, appId);
    }

    // ---- download ----------------------------------------------------------

    public boolean isDownloadRunning() { return downloadRunning; }

    public void beginDownload(AppInfo app, DetailPanel panel) {
        beginDownload(app, panel, null);
    }

    /**
     * Downloads the card's APK. When {@code update} is non-null the request is
     * shaped as an update of an installed app (reverse-api v2.2 §13.3) instead
     * of a first install; the rest of the pipeline is identical.
     */
    public void beginDownload(AppInfo app, DetailPanel panel, UpdateState update) {
        if (downloadRunning) {
            host.toastShort("Загрузка уже выполняется");
            return;
        }
        downloadCancelled.set(false);
        keepPartialOnStop = false;
        stagingPhase = false;
        final int job = ++downloadGeneration;
        downloadRunning = true;
        host.setCurrentPage("details");
        if (panel != null) {
            if (panel.installButton != null) {
                panel.installButton.setText(update == null ? "Подготовка загрузки…" : "Подготовка обновления…");
            }
            panel.showProgressPanel();
            panel.showCancelButton();
        }
        updateDownloadProgress(job, 0, 0, "Запрашиваем ссылку у RuStore…", panel);
        activeDownloadTask = host.submitWorker(() -> { synchronized (downloadLock) {
            File downloaded = null;
            StagedPackage.State backup = null;
            try {
                JSONObject link = requestDownloadLink(app, job, update);
                if (isDownloadCancelled(job)) throw new DownloadCancelledException();
                JSONArray downloads = link.optJSONArray("downloads");
                if (downloads == null || downloads.length() == 0) throw new java.io.IOException("Сервер не вернул вариант APK");
                JSONObject fileInfo = downloads.optJSONObject(0) == null ? null : downloads.optJSONObject(0).optJSONObject("fileInfo");
                if (fileInfo == null) throw new java.io.IOException("В ответе отсутствует файл приложения");
                String downloadUrl = fileInfo.optString("url", "");
                long expectedSize = fileInfo.optLong("size", 0);
                if (expectedSize <= 0 || expectedSize > ApkDownloader.maxApkBytes()) throw new java.io.IOException("Некорректный размер установочного файла");
                ApkDownloader downloader = new ApkDownloader(host.cacheDir(),
                        () -> isDownloadCancelled(job),
                        (received, total) -> updateDownloadProgress(job, received, total,
                                host.string(R.string.download_progress,
                                        ru.svobodny.catalog.util.FormatUtils.fileSize(received),
                                        ru.svobodny.catalog.util.FormatUtils.fileSize(total)), panel));
                activeDownloader = downloader;
                downloader.checkDiskSpace(expectedSize);
                updateDownloadProgress(job, 0, expectedSize,
                        "Скачиваем " + ru.svobodny.catalog.util.FormatUtils.fileSize(expectedSize), panel);
                File partial = new File(host.cacheDir(), partialName(app.appId, expectedSize));
                Resumable previous = resumables.get(app.appId);
                if (previous != null && !previous.partial.equals(partial)) discardResumable(app.appId); // other size: unusable
                activeAppId = app.appId;
                resumables.put(app.appId, new Resumable(app.packageName, app.appId, partial, expectedSize, app.versionCode));
                DownloadStore.save(host.context(), new DownloadStore.Entry(DownloadStore.KIND_PARTIAL,
                        app.packageName, app.appId, app.versionCode, 0, expectedSize, partial.getAbsolutePath(),
                        System.currentTimeMillis(), new ArrayList<>()));
                downloaded = downloader.download(downloadUrl, expectedSize, partial);
                resumables.remove(app.appId);
                DownloadStore.remove(host.context(), DownloadStore.KIND_PARTIAL, app.appId);
                stagingPhase = true;
                verifyHashIfPlainApk(downloaded, fileInfo.optString("hash", ""));
                downloaded = unwrapArchive(downloaded, job);
                ApkVerifier.verify(downloaded, app, link.optLong("versionCode", -1), host.packageManager());
                if (isDownloadCancelled(job)) throw new DownloadCancelledException();
                backup = stagedPackage.take(app.appId);
                if (backup.apk != null) backup.apk.delete();
                List<String> signatures = ru.svobodny.catalog.util.SignatureUtils.normalizeSignatures(app.signatures);
                stagedPackage.set(downloaded, app.packageName, app.appId,
                        link.optLong("versionCode", -1), signatures);
                DownloadStore.save(host.context(), new DownloadStore.Entry(DownloadStore.KIND_READY,
                        app.packageName, app.appId, app.versionCode, link.optLong("versionCode", -1),
                        downloaded.length(), downloaded.getAbsolutePath(), System.currentTimeMillis(), signatures));
                downloaded = null;
                final String verifiedMessage = host.string(R.string.package_verified);
                host.runOnMain(() -> {
                    if (job != downloadGeneration || panel == null) return;
                    if (panel.installButton != null) panel.installButton.setText(host.string(R.string.install_action));
                    if (panel.progressBar != null) panel.progressBar.setProgress(1000);
                    if (panel.progressText != null) panel.progressText.setText(verifiedMessage);
                    panel.hideCancelButton();
                    host.toastShort("Загрузка и проверка завершены");
                });
            } catch (DownloadCancelledException e) {
                if (downloaded != null) downloaded.delete();
                restoreBackup(backup);
                if (!keepPartialOnStop) discardResumable(app.appId);
                if (job == downloadGeneration) downloadRunning = false; // before the UI thread reads the state
                if (job == downloadGeneration) downloadRunning = false;
                host.runOnMain(() -> {
                    if (job != downloadGeneration || panel == null) return;
                    panel.restoreInstallLabel(host.string(R.string.download_install));
                    panel.hideProgressPanel();
                    panel.hideCancelButton();
                    host.toastShort("Загрузка отменена");
                });
            } catch (Exception e) {
                if (downloaded != null) downloaded.delete();
                restoreBackup(backup);
                // A network break (including the link request failing offline) keeps the bytes
                // for a resume; a failed verification or any other error drops them.
                boolean network = ApkDownloader.keepsPartial(e, stagingPhase);
                if (!network) discardResumable(app.appId);
                if (job == downloadGeneration) downloadRunning = false; // before the UI thread reads the state
                host.runOnMain(() -> {
                    if (job != downloadGeneration || panel == null) return;
                    // Mirror the original: a cancelled transfer never raises the error dialog.
                    panel.restoreInstallLabel(host.string(R.string.download_install));
                    panel.hideProgressPanel();
                    panel.hideCancelButton();
                    applyDownloadState(panel, app);
                    if (downloadCancelled.get() || e instanceof DownloadCancelledException) return;
                    String detail = host.string(R.string.error_download,
                        ru.svobodny.catalog.util.FormatUtils.safeError(e));
                    if (network && hasResumable(app)) {
                        detail = "Нет соединения с интернетом или связь оборвалась. Загрузка сохранена: "
                                + "нажмите «Продолжить», когда связь появится, — докачка пойдёт с того же места.";
                    } else if (hasResumable(app)) {
                        detail += "\n\nЗагрузка сохранена: нажмите «Продолжить», чтобы докачать с места обрыва.";
                    }
                    host.showDownloadError(detail);
                });
            } finally {
                boolean current = job == downloadGeneration;
                if (current) downloadRunning = false;
                stagingPhase = false;
                activeDownloader = null;
                if (current) host.runOnMain(host::onDownloadSettled);
            }
        } });
    }

    /**
     * The CDN may hand out either a bare APK or a ZIP wrapper holding one APK plus
     * dexopt profiles (observed live for withoutSplits=true). A plain APK is returned
     * as is; a wrapper is unpacked and the APK entry becomes the staged file.
     */
    private File unwrapArchive(File downloadedZip, int job) throws Exception {
        if (!isZipFile(downloadedZip)) return downloadedZip;
        File apk = null;
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(downloadedZip)) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                String name = entry.getName().toLowerCase(Locale.ROOT);
                if (entry.isDirectory() || !name.endsWith(".apk")) continue;
                if (apk != null || entry.getSize() > ApkDownloader.maxApkBytes()) {
                    throw new java.io.IOException("В архиве неожиданное содержимое");
                }
                apk = File.createTempFile(ApkDownloader.TEMP_PREFIX, ".apk", host.cacheDir());
                extractEntry(zip, entry, apk, job);
            }
        } catch (Exception e) {
            if (apk != null) apk.delete();
            throw e;
        }
        if (apk == null) throw new java.io.IOException("В скачанном архиве нет APK");
        downloadedZip.delete();
        return apk;
    }

    static boolean isZipFile(File file) throws java.io.IOException {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file, "r")) {
            byte[] magic = new byte[4];
            return raf.read(magic) == 4 && magic[0] == 'P' && magic[1] == 'K'
                    && magic[2] == 3 && magic[3] == 4;
        }
    }

    /**
     * Checks the APK against {@code fileInfo.hash} (XXH64 of the whole file, §6.2). A ZIP
     * wrapper is skipped: the hash semantics for wrapped downloads are not established, and
     * the package signature check still applies to the unpacked APK.
     */
    private static void verifyHashIfPlainApk(File file, String expectedHash) throws Exception {
        if (!expectedHash.matches("[0-9a-fA-F]{16}")) return;
        if (isZipFile(file)) return;
        String actual = Xxh64.hexOf(file);
        if (!actual.equalsIgnoreCase(expectedHash)) {
            throw new java.io.IOException("Контрольная сумма файла не совпадает с ответом API");
        }
    }

    private void extractEntry(java.util.zip.ZipFile zip, java.util.zip.ZipEntry entry, File target, int job)
            throws Exception {
        try (InputStream in = zip.getInputStream(entry);
             OutputStream out = new java.io.BufferedOutputStream(new java.io.FileOutputStream(target))) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            long written = 0;
            while ((count = in.read(buffer)) != -1) {
                if (isDownloadCancelled(job)) throw new DownloadCancelledException();
                written += count;
                if (written > ApkDownloader.maxApkBytes()) {
                    throw new java.io.IOException("APK в архиве больше допустимого размера");
                }
                out.write(buffer, 0, count);
            }
        }
    }

    private JSONObject requestDownloadLink(AppInfo app, int job, UpdateState update) throws Exception {
        boolean updating = update != null;
        JSONObject body = new JSONObject();
        body.put("appId", app.appId);
        body.put("firstInstall", !updating);
        body.put("mobileServices", new JSONArray());
        JSONArray abis = new JSONArray();
        for (String abi : Build.SUPPORTED_ABIS) abis.put(abi);
        body.put("supportedAbis", abis);
        body.put("screenDensity", host.screenDensity());
        JSONArray locales = new JSONArray();
        Locale locale = Locale.getDefault();
        String localeTag = locale.getLanguage() + (locale.getCountry().isEmpty() ? "" : "_" + locale.getCountry());
        if (!localeTag.isEmpty()) locales.put(localeTag);
        if (locales.length() == 0) locales.put("ru_RU");
        body.put("supportedLocales", locales);
        body.put("sdkVersion", Build.VERSION.SDK_INT);
        body.put("withoutSplits", true);
        // The v5 contract keeps these keys present even when null (§5.2). Only the
        // installed version code leaves the device; signer digests stay local, because
        // live probes (§13.2) show the answer is the same full bundle either way and a
        // signature conflict is detected on the device before the request.
        body.put("signatureFingerprints", JSONObject.NULL);
        body.put("existingVersionCode", updating && update.installedVersionCode > 0
                ? update.installedVersionCode : JSONObject.NULL);
        body.put("baseApkHash", JSONObject.NULL);
        body.put("splitApkHashes", new JSONArray());
        Object response = client.request("POST", Urls.BACK + "/v5/showcase/apps/download-link", body, job, this::isDownloadCancelled);
        if (isDownloadCancelled(job)) throw new DownloadCancelledException();
        if (!(response instanceof JSONObject)) throw new java.io.IOException("Некорректный ответ ссылки загрузки");
        JSONObject result = (JSONObject) response;
        // detailsCode marks a server-side incompatibility (§5.3): 1/2 version not found,
        // 3 signature mismatch, 4 no candidate ABI, 5 SDK incompatible. HTTP stays 200.
        if (result.has("detailsCode") && !result.isNull("detailsCode")) {
            throw new java.io.IOException(detailsCodeMessage(result.optLong("detailsCode", 0)));
        }
        if (result.optLong("appId", -1) != app.appId) throw new java.io.IOException("Сервер вернул ссылку для другого appId");
        long responseVersion = result.optLong("versionCode", 0);
        if (app.versionCode > 0 && responseVersion > 0 && responseVersion != app.versionCode) {
            throw new java.io.IOException("Сервер вернул APK другой версии карточки");
        }
        return result;
    }

    /** Human-readable explanation of the ApkLackReason mapping (reverse-api v2.2 §5.3). */
    private static String detailsCodeMessage(long code) {
        switch ((int) code) {
            case 1: return "Активная версия приложения не найдена в каталоге (detailsCode=1)";
            case 2: return "Версия приложения не найдена в каталоге (detailsCode=2)";
            case 3: return "Приложение на устройстве подписано другим сертификатом — обновление из каталога несовместимо (detailsCode=3)";
            case 4: return "Для архитектуры этого устройства нет подходящей сборки (detailsCode=4)";
            case 5: return "Сборка несовместима с версией Android на устройстве (detailsCode=5)";
            default: return "Сервер не подобрал файл для этого устройства (detailsCode=" + code + ")";
        }
    }

    private void updateDownloadProgress(int job, long received, long total, String text, DetailPanel panel) {
        host.runOnMain(() -> {
            if (job != downloadGeneration || panel == null) return;
            if (panel.progressText == null || panel.progressBar == null) return;
            panel.progressText.setText(text);
            if (total > 0) {
                panel.progressBar.setIndeterminate(false);
                panel.progressBar.setProgress((int) Math.min(999, received * 1000L / total));
            }
            else panel.progressBar.setIndeterminate(true);
        });
    }

    private synchronized void restoreBackup(StagedPackage.State backup) {
        if (backup == null) return;
        stagedPackage.set(backup.apk, backup.packageName, backup.appId, backup.versionCode, backup.signatures);
    }

    private boolean isDownloadCancelled(int job) {
        return downloadCancelled.get() || job != downloadGeneration || Thread.currentThread().isInterrupted();
    }

    // ---- install ------------------------------------------------------------

    public void installStagedApk(DetailPanel panel) {
        AppInfo app = pendingInstall;
        if (app == null) {
            host.toastLong("Не удалось определить пакет для установки");
            return;
        }
        StagedPackage.State staged = stagedPackage.get(app.appId);
        if (staged.apk == null || !staged.apk.isFile()) {
            host.toastLong("Проверенный APK не найден — скачайте его заново");
            return;
        }
        if (!host.modernInstallAllowed() && !host.legacyInstallAllowed()) {
            if (Build.VERSION.SDK_INT >= 26) host.showModernInstallPermissionDialog();
            else host.showLegacyInstallPermissionDialog();
            return;
        }
        if (!app.packageName.equals(staged.packageName) || app.appId != staged.appId
                || (app.versionCode > 0 && app.versionCode != staged.versionCode)
                || (!app.signatures.isEmpty()
                        && !ru.svobodny.catalog.util.SignatureUtils.normalizeSignatures(app.signatures).equals(staged.signatures))) {
            clearStaged(app.appId);
            host.toastLong("Данные карточки изменились — скачайте пакет заново");
            return;
        }
        if (panel != null) {
            if (panel.installButton != null) panel.installButton.setText(host.string(R.string.preparing_install));
            panel.showProgressPanel();
            panel.hideCancelButton();
            if (panel.progressText != null) panel.progressText.setText("Передаём проверенный APK системному установщику…");
        }
        final File apk = staged.apk;
        host.runOnWorker(() -> {
            try {
                ApkInstaller.install(host.context(), apk, app.packageName, staged.versionCode, progress ->
                        host.runOnMain(() -> {
                            if (panel != null && panel.progressBar != null) panel.progressBar.setProgress(progress);
                        }));
                clearStaged(app.appId);
                host.runOnMain(() -> {
                    // markInstallStarted() recorded WAITING; re-read it here so a very
                    // fast successful install cannot be overwritten by stale UI text.
                    applyInstallResult(panel);
                });
            } catch (Exception e) {
                // ApkInstaller has already recorded the failure; the card shows it once.
                host.runOnMain(() -> applyInstallResult(panel));
            }
        });
    }

    public void applyInstallResult(DetailPanel panel) {
        AppInfo app = pendingInstall;
        if (app == null) return;
        android.content.SharedPreferences preferences = host.context().getSharedPreferences(
                InstallStatusReceiver.PREFS, android.content.Context.MODE_PRIVATE);
        String packageName = preferences.getString(InstallStatusReceiver.KEY_PACKAGE, "");
        if (!app.packageName.equals(packageName)) return;
        int status = preferences.getInt(InstallStatusReceiver.KEY_STATUS, 0);
        if (status == InstallStatusReceiver.STATUS_WAITING) {
            if (panel != null) {
                panel.showProgressPanel();
                panel.hideCancelButton();
                if (panel.progressText != null) panel.progressText.setText(host.string(R.string.waiting_android_confirmation));
                if (panel.installButton != null) panel.installButton.setText(host.string(R.string.install_handed_to_android));
            }
            return;
        }
        if (status == InstallStatusReceiver.STATUS_SUCCESS) {
            if (panel != null) {
                if (panel.installButton != null) panel.installButton.setText(host.string(R.string.install_completed));
                if (panel.progressText != null) panel.progressText.setText(host.string(R.string.install_completed));
                if (panel.progressBar != null) panel.progressBar.setProgress(1000);
                panel.hideProgressPanel();
            }
            InstallStatusReceiver.clearInstallResult(host.context());
            // Let the activity rebuild the card so installed-state actions (delete /
            // "latest version") reflect the fresh install or update.
            host.onInstallCompleted(app);
        } else if (status == InstallStatusReceiver.STATUS_FAILURE) {
            // The system installer was declined or failed. The APK that was offered is no longer
            // offered either: drop it and rebuild the card from the real state. The receiver has
            // already shown the reason in a toast.
            InstallStatusReceiver.clearInstallResult(host.context());
            clearStaged(app.appId);
            host.runOnMain(() -> host.onInstallFailed(app));
        }
    }

    /**
     * Clears a stale "handed to Android" state left by a process that died before the
     * PackageInstaller result arrived (see {@link ApkInstaller#reconcileStaleInstall}).
     */
    public void reconcileStaleInstall() {
        ApkInstaller.reconcileStaleInstall(host.context());
    }



    /**
     * Deletes leftover APK temp files from a previous process that died without
     * running its lifecycle cleanup. At a fresh start nothing is staged, so all
     * matching files in the cache directory are orphans.
     */
    public void purgeOrphanedApks() {
        File[] files = host.cacheDir().listFiles();
        if (files == null) return;
        Set<File> referenced = new HashSet<>();
        for (StagedPackage.State state : stagedPackage.all()) {
            if (state.apk != null) referenced.add(state.apk);
        }
        for (Resumable r : resumables.values()) referenced.add(r.partial);
        for (File file : files) {
            if (!file.getName().startsWith(ApkDownloader.TEMP_PREFIX)) continue;
            if (referenced.contains(file)) continue;
            file.delete();
        }
    }

    /**
     * Closing the app stops an in-flight transfer but keeps the partial file and the verified
     * APK on disk, so they can be used after a restart (see {@link #restorePersistedDownload}).
     */
    public void destroy() {
        keepPartialOnStop = true;
        stopTransfer(null);
    }
}
