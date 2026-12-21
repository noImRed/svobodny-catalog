package ru.svobodny.catalog;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import ru.svobodny.catalog.app.CatalogRepository;
import ru.svobodny.catalog.app.DetailsRepository;
import ru.svobodny.catalog.app.InstallFlow;
import ru.svobodny.catalog.app.SearchRepository;
import ru.svobodny.catalog.app.UpdatesRepository;
import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.data.Shelf;
import ru.svobodny.catalog.install.PackageUninstaller;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.ui.DetailPanel;
import ru.svobodny.catalog.ui.Screens;
import ru.svobodny.catalog.ui.UiFactory;
import ru.svobodny.catalog.util.FormatUtils;
import ru.svobodny.catalog.util.PackageUtils;
import ru.svobodny.catalog.util.SignatureUtils;
import ru.svobodny.catalog.util.TtlCache;

/**
 * A small, user-driven, ad-free RuStore catalogue client.
 * The activity is a thin coordinator: it owns the thread pools, the lifecycle,
 * the install-result receiver, the permission dialogs and the short-lived caches.
 * View building lives in {@link Screens}, the network in {@link RuStoreClient} and the
 * repositories, and the download/verify/install pipeline in {@link InstallFlow}.
 */
public class MainActivity extends Activity implements Screens.Host, InstallFlow.Host {
    private static final long CATALOG_TTL_MS = 10 * 60_000L;
    private static final long SEARCH_TTL_MS = 5 * 60_000L;
    private static final long DETAILS_TTL_MS = 10 * 60_000L;
    private static final String CATALOG_KEY = "catalog";

    /** Catalogue data kept for {@link #CATALOG_TTL_MS}. */
    private static final class CatalogSnapshot {
        final Map<String, AppInfo> apps;
        final List<Shelf> shelves;

        CatalogSnapshot(Map<String, AppInfo> apps, List<Shelf> shelves) {
            this.apps = apps;
            this.shelves = shelves;
        }
    }

    /** API requests: catalog, search, details. Images have their own pool. */
    private final ExecutorService network = Executors.newFixedThreadPool(3);
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final RuStoreClient client = new RuStoreClient();
    private final UiFactory ui = new UiFactory(this, images);
    private final Screens screens = new Screens(this, ui, this);
    private final InstallFlow installFlow;
    private final CatalogRepository catalogRepository;
    private final SearchRepository searchRepository;
    private final DetailsRepository detailsRepository;
    private UpdatesRepository updatesRepository;

    private final TtlCache<String, CatalogSnapshot> catalogCache = new TtlCache<>(1, CATALOG_TTL_MS);
    private final TtlCache<String, List<AppInfo>> searchCache = new TtlCache<>(10, SEARCH_TTL_MS);
    private final TtlCache<String, AppInfo> detailsCache = new TtlCache<>(20, DETAILS_TTL_MS);

    private volatile int requestToken = 0;
    private boolean installResultReceiverRegistered;
    private DetailPanel detailPanel;
    /** The card currently shown on the details screen; cleared when leaving it. */
    private volatile AppInfo currentDetails;
    /** Update context carried through the install-permission round-trip. */
    private InstallFlow.UpdateState pendingUpdateState;
    /** Set between launching the system uninstaller and returning to the activity. */
    private boolean uninstallInProgress;
    /** Where the open card was reached from: "catalog", "search" or "updates". */
    private String detailsOrigin = "catalog";
    /** Last query that was actually sent; its results are kept for returning to them. */
    private String lastSearchQuery = "";
    /** Set when the app left the foreground while a download was running. */
    private boolean cardNeedsRefresh;

    private final BroadcastReceiver installResultReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && InstallStatusReceiver.INSTALL_RESULT_ACTION.equals(intent.getAction())) {
                installFlow.applyInstallResult(detailPanel);
            }
        }
    };

    public MainActivity() {
        installFlow = new InstallFlow(this, client);
        catalogRepository = new CatalogRepository(client);
        searchRepository = new SearchRepository(client);
        detailsRepository = new DetailsRepository(client);
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        updatesRepository = new UpdatesRepository(client, getPackageManager());
        installFlow.restorePersistedDownload();
        installFlow.purgeOrphanedApks();
        installFlow.reconcileStaleInstall();
        screens.buildShell();
        showCatalog();
    }

    // ---- navigation (Screens.Host) -------------------------------------------

    @Override
    public void openDetails(AppInfo app) {
        showDetails(app);
    }

    @Override
    public void backToCatalog() {
        showCatalog();
    }

    @Override
    public void goBack() {
        if ("details".equals(screens.currentPage())) returnFromDetails();
        else showCatalog();
    }

    private void returnFromDetails() {
        if ("search".equals(detailsOrigin)) {
            List<AppInfo> cached = searchCache.get(searchKey(lastSearchQuery));
            if (cached != null && !lastSearchQuery.isEmpty()) {
                showSearchResults(cached);
            } else {
                openSearch();
            }
            return;
        }
        if ("updates".equals(detailsOrigin)) {
            showUpdates();
            return;
        }
        showCatalog();
    }

    private void showSearchResults(List<AppInfo> apps) {
        installFlow.cancelForNavigation();
        currentDetails = null;
        ++requestToken;
        screens.setCurrentPage("search");
        screens.renderSearch(lastSearchQuery, apps);
    }

    private static String searchKey(String query) {
        return query.toLowerCase(Locale.ROOT);
    }

    @Override
    public void refreshCatalog() {
        catalogCache.clear();
        showCatalog();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        String page = screens.currentPage();
        if ("details".equals(page)) {
            returnFromDetails();
            return;
        }
        if (!"catalog".equals(page)) {
            showCatalog();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void openSearch() {
        installFlow.cancelForNavigation();
        currentDetails = null;
        ++requestToken;
        List<AppInfo> cached = lastSearchQuery.isEmpty() ? null : searchCache.get(searchKey(lastSearchQuery));
        screens.setCurrentPage("search");
        // Same text as the last search that was sent: show its results again without a request.
        if (cached != null && lastSearchQuery.equals(screens.searchQuery())) {
            screens.renderSearch(lastSearchQuery, cached);
        } else {
            screens.renderSearchForm();
        }
    }

    @Override
    public void openUpdates() { showUpdates(); }

    @Override
    public void refreshUpdates() { showUpdates(); }

    @Override
    public void updateFromList(AppInfo app) { showDetails(app); }

    @Override
    public void submitSearch() {
        runSearch();
    }

    @Override
    public void installButtonPressed(AppInfo app) {
        if (installFlow.hasStagedPackage(app)) {
            installFlow.installStagedApk(detailPanel);
        } else if (installFlow.hasResumable(app)) {
            // Continue the kept partial file: the user already confirmed this download.
            installFlow.beginDownload(app, detailPanel, updateStateFor(app));
        } else {
            confirmDownload(app);
        }
    }

    @Override
    public void deleteButtonPressed(AppInfo app) {
        if (installFlow.isDownloadRunning()) {
            Toast.makeText(this, "Сначала отмените загрузку", Toast.LENGTH_SHORT).show();
            return;
        }
        // Never offer to remove the catalogue itself (the card also hides the button).
        if (app.packageName.equals(getPackageName())) return;
        new AlertDialog.Builder(this)
                .setTitle("Удалить " + app.name + "?")
                .setMessage("Удаление выполнит Android. Данные приложения будут удалены вместе с ним.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (dialog, which) -> {
                    try {
                        uninstallInProgress = true;
                        PackageUninstaller.uninstall(this, app.packageName);
                    } catch (Exception e) {
                        uninstallInProgress = false;
                        Toast.makeText(this, "Не удалось запустить удаление", Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    @Override
    public void cancelDownload() {
        installFlow.cancelDownload(detailPanel);
    }

    private void showCatalog() {
        installFlow.cancelForNavigation();
        currentDetails = null;
        screens.setCurrentPage("catalog");
        int token = ++requestToken;
        CatalogSnapshot cached = catalogCache.get(CATALOG_KEY);
        if (cached != null) {
            screens.renderCatalog(cached.shelves, cached.apps);
            return;
        }
        screens.showProgress("Загружаем каталог по запросу…");
        network.execute(() -> catalogRepository.load(new CatalogRepository.Listener() {
            @Override
            public void onSuccess(Map<String, AppInfo> apps, List<Shelf> shelves) {
                catalogCache.put(CATALOG_KEY, new CatalogSnapshot(apps, shelves));
                main.post(() -> {
                    if (token == requestToken && "catalog".equals(screens.currentPage())) screens.renderCatalog(shelves, apps);
                });
            }

            @Override
            public void onError(Exception error) {
                postError(token, "Не удалось загрузить каталог", error, () -> showCatalog());
            }
        }));
    }

    private void runSearch() {
        String query = screens.searchQuery();
        if (query.isEmpty()) {
            Toast.makeText(this, "Введите название приложения", Toast.LENGTH_SHORT).show();
            return;
        }
        installFlow.cancelForNavigation();
        currentDetails = null;
        lastSearchQuery = query;
        screens.setCurrentPage("search");
        screens.dismissSearchKeyboard();
        int token = ++requestToken;
        String cacheKey = query.toLowerCase(Locale.ROOT);
        List<AppInfo> cached = searchCache.get(cacheKey);
        if (cached != null) {
            screens.renderSearch(query, cached);
            return;
        }
        screens.showProgress("Ищем «" + query + "»…");
        network.execute(() -> searchRepository.search(query, new SearchRepository.Listener() {
            @Override
            public void onSuccess(List<AppInfo> apps) {
                searchCache.put(cacheKey, apps);
                main.post(() -> {
                    if (token == requestToken && "search".equals(screens.currentPage())) screens.renderSearch(query, apps);
                });
            }

            @Override
            public void onError(Exception error) {
                postError(token, "Поиск не удался", error, () -> runSearch());
            }
        }));
    }

    private void showUpdates() {
        installFlow.cancelForNavigation();
        currentDetails = null;
        screens.setCurrentPage("updates");
        int token = ++requestToken;
        screens.showProgress("Проверяем установленные приложения…");
        network.execute(() -> {
            try {
                List<AppInfo> apps = updatesRepository.load();
                main.post(() -> {
                    if (token == requestToken && "updates".equals(screens.currentPage())) screens.renderUpdates(apps);
                });
            } catch (Exception e) {
                postError(token, "Не удалось проверить обновления", e, this::showUpdates);
            }
        });
    }

    /**
     * Opens a card. The main card comes from one request; the optional blocks (history,
     * reviews, ratings, developer apps) are filled in afterwards and the screen is refreshed
     * as they arrive. A card opened earlier is shown from the cache without any request.
     */
    private void showDetails(AppInfo summary) {
        installFlow.cancelForNavigation();
        int token = ++requestToken;
        currentDetails = null; // the card being left must not be redrawn over the progress screen
        if (!"details".equals(screens.currentPage())) detailsOrigin = screens.currentPage();
        screens.setCurrentPage("details");
        AppInfo cached = detailsCache.get(summary.packageName);
        if (cached != null) {
            showCard(cached);
            startExtras(cached);
            return;
        }
        screens.showProgress("Открываем карточку…");
        network.execute(() -> {
            try {
                AppInfo card = detailsRepository.loadCard(summary.packageName, summary);
                detailsCache.put(summary.packageName, card);
                main.post(() -> {
                    if (token == requestToken && "details".equals(screens.currentPage())) {
                        showCard(card);
                        startExtras(card);
                    }
                });
            } catch (Exception e) {
                postError(token, "Не удалось открыть карточку", e, () -> showDetails(summary));
            }
        });
    }

    /** Renders the card on the main thread. */
    private void showCard(AppInfo app) {
        String notice = installFlow.discardStaleFor(app);
        if (notice != null) Toast.makeText(this, notice, Toast.LENGTH_LONG).show();
        currentDetails = app;
        detailPanel = screens.renderDetails(app, installFlow.hasStagedPackage(app));
        installFlow.setPendingInstall(app);
        installFlow.applyInstallResult(detailPanel);
        installFlow.applyDownloadState(detailPanel, app);
    }

    /** Loads the optional blocks of a card once; stops when the card is no longer shown. */
    private void startExtras(AppInfo app) {
        if (app.extrasStarted) return;
        app.extrasStarted = true;
        network.execute(() -> {
            boolean complete = detailsRepository.loadExtras(app,
                    () -> app == currentDetails,
                    () -> main.post(() -> refreshCardIfShown(app)));
            if (!complete) app.extrasStarted = false; // resume the next time the card is opened
        });
    }

    /**
     * Shows a newly loaded optional block on the card that is already on screen.
     */
    private void refreshCardIfShown(AppInfo app) {
        if (app != currentDetails || !"details".equals(screens.currentPage())) return;
        // Only the arrived block is filled in; the card, its images and the download panel stay as they are.
        screens.refreshExtras(app);
    }

    private void postError(int token, String message, Exception error, Runnable retry) {
        main.post(() -> {
            if (token != requestToken) return;
            screens.showErrorPage(message, getString(R.string.error_network, FormatUtils.safeError(error)), retry);
        });
    }

    // ---- install pipeline wiring (InstallFlow.Host) ---------------------------

    private void confirmDownload(AppInfo app) {
        if (app.appId <= 0 || app.packageName.isEmpty() || app.signatures.isEmpty()) {
            Toast.makeText(this, "Для этой карточки нет полного набора данных установки", Toast.LENGTH_LONG).show();
            return;
        }
        String size = app.fileSize > 0 ? FormatUtils.fileSize(app.fileSize) : "размер будет указан перед загрузкой";
        final InstallFlow.UpdateState update = updateStateFor(app);
        if (update != null && !update.installedSignatures.isEmpty()
                && !update.installedSignatures.equals(SignatureUtils.normalizeSignatures(app.signatures))) {
            // Checked on the device: the installed app is signed by another certificate,
            // so Android would reject the update anyway (server equivalent: detailsCode=3).
            new AlertDialog.Builder(this)
                    .setTitle("Обновление недоступно")
                    .setMessage("Установленное приложение подписано другим сертификатом, поэтому Android не позволит обновить его пакетом из RuStore. Сначала удалите приложение.")
                    .setPositiveButton("Понятно", null)
                    .show();
            return;
        }
        boolean updating = update != null;
        new AlertDialog.Builder(this)
                .setTitle(updating ? "Обновить " + app.name + " до версии " + app.version + "?"
                        : "Скачать " + app.name + "?")
                .setMessage("Каталог запросит установочный пакет из RuStore (" + size + "). Загрузка начнётся только после подтверждения. Android отдельно запросит подтверждение "
                        + (updating ? "обновления." : "установки."))
                .setNegativeButton("Отмена", null)
                .setPositiveButton(updating ? "Обновить" : "Скачать", (dialog, which) -> {
                    installFlow.setPendingInstall(app);
                    pendingUpdateState = update;
                    if (modernInstallAllowed() || legacyInstallAllowed()) {
                        installFlow.beginDownload(app, detailPanel, pendingUpdateState);
                    } else {
                        requestInstallPermissionForThisDevice();
                    }
                })
                .show();
    }

    /**
     * Update context for the card, or null for a first install. The installed
     * version code and signer digests stay on the device: they are used to
     * detect a signature conflict locally and are not sent to the API.
     */
    private InstallFlow.UpdateState updateStateFor(AppInfo app) {
        PackageInfo installed = PackageUtils.installedPackage(getPackageManager(), app.packageName);
        if (installed == null) return null;
        return new InstallFlow.UpdateState(PackageUtils.versionCodeOf(installed),
                SignatureUtils.installedPackageSignatures(this, app.packageName));
    }

    /** Android 8+ asks per app; older versions use the global "unknown sources" switch. */
    private void requestInstallPermissionForThisDevice() {
        if (Build.VERSION.SDK_INT >= 26) requestInstallPermission();
        else requestLegacyInstallPermission();
    }

    @SuppressLint("InlinedApi")
    private void requestInstallPermission() {
        showInstallPermissionDialog(
                "Android требует разрешение «Установка неизвестных приложений» для передачи APK системному установщику. Оно используется только для установки по вашему запросу.",
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:" + getPackageName())));
    }

    private void requestLegacyInstallPermission() {
        showInstallPermissionDialog(
                "На этой версии Android установка из приложений управляется общей настройкой «Неизвестные источники». Загрузка не начнётся, пока вы не включите разрешение.",
                new Intent(Settings.ACTION_SECURITY_SETTINGS));
    }

    private void showInstallPermissionDialog(String message, Intent settingsIntent) {
        new AlertDialog.Builder(this)
                .setTitle("Разрешить установку")
                .setMessage(message)
                .setNegativeButton("Отмена", (dialog, which) -> installFlow.setPendingInstall(null))
                .setPositiveButton("Открыть настройки", (dialog, which) -> {
                    try {
                        installFlow.setInstallSettingsOpen(true);
                        startActivity(settingsIntent);
                    } catch (Exception e) {
                        installFlow.setInstallSettingsOpen(false);
                        installFlow.setPendingInstall(null);
                        Toast.makeText(this, "Не удалось открыть настройки установки", Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    private boolean isLegacyInstallAllowed() {
        return Settings.Secure.getInt(getContentResolver(), Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1;
    }

    // ---- InstallFlow.Host thread + context bridge -----------------------------

    @Override
    public Activity context() { return this; }

    @Override
    public void runOnWorker(Runnable r) { network.execute(r); }

    @Override
    public Future<?> submitWorker(Runnable r) { return network.submit(r); }

    @Override
    public void runOnMain(Runnable r) { main.post(r); }

    @Override
    public File cacheDir() { return getCacheDir(); }

    @Override
    public PackageManager packageManager() { return getPackageManager(); }

    @Override
    public int screenDensity() { return getResources().getDisplayMetrics().densityDpi; }

    @Override
    public String string(int resId, Object... args) {
        return args.length == 0 ? getString(resId) : getString(resId, args);
    }

    @Override
    public void toastShort(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }

    @Override
    public void toastLong(String msg) { Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); }

    @Override
    public void showDownloadError(String detail) {
        new AlertDialog.Builder(this)
                .setTitle("Не удалось скачать")
                .setMessage(detail)
                .setPositiveButton("Понятно", null)
                .show();
    }

    @SuppressLint("InlinedApi")
    @Override
    public boolean modernInstallAllowed() {
        return Build.VERSION.SDK_INT >= 26 && getPackageManager().canRequestPackageInstalls();
    }

    @Override
    public boolean legacyInstallAllowed() {
        return Build.VERSION.SDK_INT < 26 && isLegacyInstallAllowed();
    }

    @Override
    public void showModernInstallPermissionDialog() { requestInstallPermission(); }

    @Override
    public void showLegacyInstallPermissionDialog() { requestLegacyInstallPermission(); }

    @Override
    public void setCurrentPage(String page) { screens.setCurrentPage(page); }

    @Override
    public void onDownloadSettled() {
        if (currentDetails == null || !"details".equals(screens.currentPage())) return;
        detailPanel = screens.refreshDetails(currentDetails, installFlow.hasStagedPackage(currentDetails));
        installFlow.applyInstallResult(detailPanel);
        installFlow.applyDownloadState(detailPanel, currentDetails);
    }

    @Override
    public void onInstallFailed(AppInfo app) {
        // Rebuild from the package manager and the staged state: the buttons match what is real.
        if (currentDetails != null && currentDetails.packageName.equals(app.packageName)
                && "details".equals(screens.currentPage())) {
            detailPanel = screens.refreshDetails(currentDetails, false);
            installFlow.applyDownloadState(detailPanel, currentDetails);
        }
    }

    @Override
    public void onInstallCompleted(AppInfo app) {
        pendingUpdateState = null;
        // The package manager already knows the new version: redraw from it, no network needed.
        if (currentDetails != null && currentDetails.packageName.equals(app.packageName) && detailPanel != null) {
            detailPanel = screens.renderDetails(currentDetails, false);
        }
    }

    // ---- lifecycle -------------------------------------------------------------

    @Override
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    protected void onStart() {
        super.onStart();
        if (!installResultReceiverRegistered) {
            IntentFilter filter = new IntentFilter(InstallStatusReceiver.INSTALL_RESULT_ACTION);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(installResultReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(installResultReceiver, filter);
            }
            installResultReceiverRegistered = true;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.setActivityVisible(true);
        if (uninstallInProgress) {
            uninstallInProgress = false;
            // Back from the system uninstaller: the card is still open, only its state changed.
            if (currentDetails != null && "details".equals(screens.currentPage())) {
                detailPanel = screens.refreshDetails(currentDetails, installFlow.hasStagedPackage(currentDetails));
            }
        }
        if (cardNeedsRefresh) {
            cardNeedsRefresh = false;
            // The card was drawn before the app left the screen: redraw it from the real state.
            if (!installFlow.isDownloadRunning()) onDownloadSettled();
        }
        installFlow.applyInstallResult(detailPanel);
        installFlow.applyDownloadState(detailPanel, currentDetails);
        if (installFlow.isInstallSettingsOpen()) {
            installFlow.setInstallSettingsOpen(false);
            if (modernInstallAllowed() || legacyInstallAllowed()) {
                AppInfo app = installFlow.getPendingInstall();
                if (app != null) installFlow.beginDownload(app, detailPanel, pendingUpdateState);
            } else {
                installFlow.setPendingInstall(null);
                Toast.makeText(this, "Разрешение не выдано — загрузка не начата", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onDestroy() {
        requestToken++;
        installFlow.destroy();
        client.cancelActiveRequests();
        ui.cancelActiveRequests();
        network.shutdownNow();
        images.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onStop() {
        // Leaving the app stops an unfinished explicit APK transfer; there are no background downloads.
        ui.setActivityVisible(false);
        if (installFlow.isDownloadRunning()) cardNeedsRefresh = true;
        installFlow.cancelForNavigation();
        client.cancelActiveRequests();
        if (installResultReceiverRegistered) {
            unregisterReceiver(installResultReceiver);
            installResultReceiverRegistered = false;
        }
        super.onStop();
    }
}
