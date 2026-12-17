package ru.svobodny.catalog.app;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

    /** Called when navigating to a different app card: drop a staged APK for another package. */
    public void maybeDiscardStagedForOtherPackage(String packageName) {
        StagedPackage.State state = stagedPackage.get();
        if (state.apk != null && !packageName.equals(state.packageName)) stagedPackage.clear();
    }

    /** Cancels an in-flight download if navigation happens. */
    public void cancelForNavigation() {
        if (downloadRunning) cancelDownload(null);
    }

    public void cancelDownload(DetailPanel panel) {
        if (!downloadRunning) return;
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
        if (downloadRunning || (activeDownloadTask != null && !activeDownloadTask.isDone())) {
            host.toastShort("Загрузка уже выполняется");
            return;
        }
        downloadCancelled.set(false);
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
        activeDownloadTask = host.submitWorker(() -> {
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
                downloaded = downloader.download(downloadUrl, expectedSize);
                downloaded = unwrapArchive(downloaded, job);
                ApkVerifier.verify(downloaded, app, link.optLong("versionCode", -1), host.packageManager());
                if (isDownloadCancelled(job)) throw new DownloadCancelledException();
                backup = stagedPackage.take();
                if (backup.apk != null) backup.apk.delete();
                stagedPackage.set(downloaded, app.packageName, app.appId,
                        link.optLong("versionCode", -1),
                        ru.svobodny.catalog.util.SignatureUtils.normalizeSignatures(app.signatures));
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
                host.runOnMain(() -> {
                    if (job != downloadGeneration || panel == null) return;
                    // Mirror the original: a cancelled transfer never raises the error dialog.
                    if (downloadCancelled.get() || e instanceof DownloadCancelledException) {
                        panel.restoreInstallLabel(host.string(R.string.download_install));
                        panel.hideProgressPanel();
                    panel.hideCancelButton();
                    return;
                }
                    panel.restoreInstallLabel(host.string(R.string.download_install));
                    panel.hideProgressPanel();
                    panel.hideCancelButton();
                host.showDownloadError(host.string(R.string.error_download,
                        ru.svobodny.catalog.util.FormatUtils.safeError(e)));
                });
            } finally {
                if (job == downloadGeneration) downloadRunning = false;
                activeDownloader = null;
            }
        });
    }

    /**
     * The CDN may hand out either a bare APK or a ZIP wrapper holding one APK plus
     * dexopt profiles (observed live for withoutSplits=true). A plain APK is returned
     * as is; a wrapper is unpacked and the APK entry becomes the staged file.
     */
    private File unwrapArchive(File downloadedZip, int job) throws Exception {
        boolean isZip;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(downloadedZip, "r")) {
            byte[] magic = new byte[4];
            isZip = raf.read(magic) == 4 && magic[0] == 'P' && magic[1] == 'K'
                    && magic[2] == 3 && magic[3] == 4;
        }
        if (!isZip) return downloadedZip;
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
        StagedPackage.State staged = stagedPackage.get();
        if (staged.apk == null || !staged.apk.isFile()) {
            host.toastLong("Проверенный APK не найден — скачайте его заново");
            return;
        }
        if (!host.modernInstallAllowed() && !host.legacyInstallAllowed()) {
            if (Build.VERSION.SDK_INT >= 26) host.showModernInstallPermissionDialog();
            else host.showLegacyInstallPermissionDialog();
            return;
        }
        AppInfo app = pendingInstall;
        if (app == null) {
            host.toastLong("Не удалось определить пакет для установки");
            return;
        }
        if (!app.packageName.equals(staged.packageName) || app.appId != staged.appId
                || (app.versionCode > 0 && app.versionCode != staged.versionCode)
                || (!app.signatures.isEmpty()
                        && !ru.svobodny.catalog.util.SignatureUtils.normalizeSignatures(app.signatures).equals(staged.signatures))) {
            stagedPackage.clear();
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
                ApkInstaller.install(host.context(), apk, app.packageName, progress ->
                        host.runOnMain(() -> {
                            if (panel != null && panel.progressBar != null) panel.progressBar.setProgress(progress);
                        }));
                stagedPackage.clear();
                host.runOnMain(() -> {
                    // markInstallStarted() recorded WAITING; re-read it here so a very
                    // fast successful install cannot be overwritten by stale UI text.
                    applyInstallResult(panel);
                });
            } catch (Exception e) {
                host.runOnMain(() -> {
                    applyInstallResult(panel);
                    host.toastLong(host.string(R.string.error_install,
                            ru.svobodny.catalog.util.FormatUtils.safeError(e)));
                });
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
            String message = preferences.getString(InstallStatusReceiver.KEY_MESSAGE, "");
            if (panel != null) {
                if (panel.installButton != null) panel.restoreInstallLabel(host.string(R.string.download_install));
                if (panel.progressText != null) panel.progressText.setText(
                        message.isEmpty() ? host.string(R.string.install_failed) : host.string(R.string.error_install, message));
                panel.hideProgressPanel();
            }
            InstallStatusReceiver.clearInstallResult(host.context());
        }
    }

    public void cleanupStagedApk() {
        stagedPackage.clear();
    }

    /**
     * Deletes leftover APK temp files from a previous process that died without
     * running its lifecycle cleanup. At a fresh start nothing is staged, so all
     * matching files in the cache directory are orphans.
     */
    public void purgeOrphanedApks() {
        File[] files = host.cacheDir().listFiles();
        if (files == null) return;
        StagedPackage.State staged = stagedPackage.get();
        for (File file : files) {
            String name = file.getName();
            if (!name.startsWith(ApkDownloader.TEMP_PREFIX) || !name.endsWith(".apk")) continue;
            if (staged.apk != null && staged.apk.equals(file)) continue;
            file.delete();
        }
    }

    /** Tearing down with the activity: stop an in-flight transfer and drop the staged APK. */
    public void destroy() {
        cancelForNavigation();
        stagedPackage.clear();
    }
}
