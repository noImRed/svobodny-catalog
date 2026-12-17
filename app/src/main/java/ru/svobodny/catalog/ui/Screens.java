package ru.svobodny.catalog.ui;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.content.Intent;
import android.net.Uri;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import ru.svobodny.catalog.R;
import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.data.AppVersion;
import ru.svobodny.catalog.data.Shelf;
import ru.svobodny.catalog.util.FormatUtils;

/**
 * View building for every screen using stock system widgets only:
 * plain TextViews, Buttons, EditText and ListViews on a white background.
 * Carries no business logic: clicks call back into {@link Host}, and the
 * detail-screen widgets are handed back through {@link DetailPanel}.
 */
public final class Screens {
    /** Callbacks the activity implements to drive navigation and the install flow. */
    public interface Host {
        void openDetails(AppInfo app);
        void submitSearch();
        void backToCatalog();
        void installButtonPressed(AppInfo app);
        void deleteButtonPressed(AppInfo app);
        void cancelDownload();
        void openUpdates();
        void refreshUpdates();
        void updateFromList(AppInfo app);
    }

    private final Activity activity;
    private final UiFactory ui;
    private final Host host;

    private LinearLayout root;
    private FrameLayout body;
    private EditText searchBox;
    private String currentPage = "catalog";

    public Screens(Activity activity, UiFactory ui, Host host) {
        this.activity = activity;
        this.ui = ui;
        this.host = host;
    }

    public void setCurrentPage(String page) {
        this.currentPage = page;
    }

    public String currentPage() {
        return currentPage;
    }

    public String searchQuery() {
        return searchBox.getText().toString().trim();
    }

    public void dismissSearchKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager manager =
                    (android.view.inputmethod.InputMethodManager) activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
            manager.hideSoftInputFromWindow(searchBox.getWindowToken(), 0);
        } catch (Exception ignored) { }
    }

    public void buildShell() {
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFF5F7F6);

        searchBox = new EditText(activity);
        searchBox.setSingleLine(true);
        searchBox.setHint("Найти приложение");
        searchBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBox.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                host.submitSearch();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, -2);
        searchLp.topMargin = dp(12);
        searchLp.bottomMargin = dp(12);
        searchLp.leftMargin = dp(16);
        searchLp.rightMargin = dp(16);
        root.addView(searchBox, searchLp);

        LinearLayout navigation = new LinearLayout(activity);
        navigation.setOrientation(LinearLayout.HORIZONTAL);
        Button catalogTab = new Button(activity);
        catalogTab.setText("Каталог");
        catalogTab.setOnClickListener(v -> host.backToCatalog());
        Button updatesTab = new Button(activity);
        updatesTab.setText("Обновления");
        updatesTab.setOnClickListener(v -> host.openUpdates());
        navigation.addView(catalogTab, new LinearLayout.LayoutParams(0, -2, 1));
        navigation.addView(updatesTab, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(navigation);

        body = new FrameLayout(activity);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        activity.setContentView(root);

        // Keep content clear of the status bar and the navigation bar/gesture
        // area; on API 30+ (and any app targeting SDK 35) the window is drawn
        // under the system bars, so the padding has to be applied ourselves.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int left;
            int top;
            int right;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                left = insets.getInsets(WindowInsets.Type.systemBars()).left;
                top = insets.getInsets(WindowInsets.Type.systemBars()).top;
                right = insets.getInsets(WindowInsets.Type.systemBars()).right;
                bottom = insets.getInsets(WindowInsets.Type.systemBars()).bottom;
                if (insets.getInsets(WindowInsets.Type.systemGestures()).bottom > bottom) {
                    bottom = insets.getInsets(WindowInsets.Type.systemGestures()).bottom;
                }
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(left, top, right, bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    // ---- Catalog -----------------------------------------------------------

    public void renderCatalog(List<Shelf> shelves, Map<String, AppInfo> apps) {
        LinearLayout page = pageColumn();
        TextView title = new TextView(activity);
        title.setText("Подборки");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        page.addView(title);
        if (shelves.isEmpty()) {
            page.addView(text("Пока нет подборок. Попробуйте обновить каталог чуть позже.", 14));
        }
        for (Shelf shelf : shelves) {
            page.addView(text(shelf.title, 18));
            if (!shelf.subtitle.isEmpty()) page.addView(text(shelf.subtitle, 13));
            List<AppInfo> list = new ArrayList<>();
            for (JSONObject raw : shelf.apps) {
                AppInfo app = apps.get(raw.optString("packageName"));
                if (app == null || app.name.trim().isEmpty()) continue;
                list.add(app);
                if (list.size() >= 6) break;
            }
            if (!list.isEmpty()) page.addView(appRows(list));
        }
        scrollIntoBody(page);
    }

    // ---- Search ------------------------------------------------------------

    public void renderSearch(String query, List<AppInfo> apps) {
        LinearLayout page = pageColumn();
        page.addView(text("Результаты: " + query + " (" + apps.size() + ")", 22));
        page.addView(backToShelvesButton());
        if (apps.isEmpty()) page.addView(text("Ничего не найдено. Проверьте написание или попробуйте другое название.", 14));
        if (!apps.isEmpty()) page.addView(appRows(apps));
        scrollIntoBody(page);
    }

    public void renderUpdates(List<AppInfo> apps) {
        LinearLayout page = pageColumn();
        page.addView(text("Обновления", 22));
        Button refresh = new Button(activity);
        refresh.setText("Проверить обновления");
        refresh.setOnClickListener(v -> host.refreshUpdates());
        page.addView(refresh);
        if (apps.isEmpty()) {
            page.addView(text("Обновлений не найдено.", 14));
        } else {
            page.addView(text("Доступно обновлений: " + apps.size(), 14));
            for (AppInfo app : apps) {
                page.addView(updateRow(app));
                View line = new View(activity);
                line.setBackgroundColor(android.graphics.Color.LTGRAY);
                page.addView(line, new LinearLayout.LayoutParams(-1, 1));
            }
        }
        scrollIntoBody(page);
    }

    private View updateRow(AppInfo app) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(10), dp(4), dp(10));
        row.addView(ui.iconView(app, 48));
        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, dp(6), 0);
        info.addView(text(app.name, 15));
        info.addView(text("Установлена " + installedVersionName(app.packageName)
                + " · Новая " + (app.version.isEmpty() ? app.versionCode : app.version), 13));
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        Button update = new Button(activity);
        update.setText("Обновить");
        update.setOnClickListener(v -> host.updateFromList(app));
        row.addView(update);
        return row;
    }

    private String installedVersionName(String packageName) {
        PackageInfo installed = installedPackage(packageName);
        return installed == null ? "—" : installed.versionName == null || installed.versionName.isEmpty()
                ? String.valueOf(versionCodeOf(installed)) : installed.versionName;
    }

    private Button backToShelvesButton() {
        Button back = new Button(activity);
        back.setText("К подборкам");
        back.setOnClickListener(v -> host.backToCatalog());
        return back;
    }

    // ---- Details -----------------------------------------------------------

    /**
     * Builds the app-details screen and returns its interactive widgets.
     * Installed state is read from the device package manager: an installed app
     * with a newer catalog version gets an update action plus a release-note
     * block, an installed app without one gets the delete action instead.
     */
    public DetailPanel renderDetails(AppInfo app, boolean packageStaged) {
        LinearLayout page = pageColumn();

        LinearLayout hero = new LinearLayout(activity);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.addView(ui.iconView(app, 96));
        TextView name = text(app.name, 20);
        name.setGravity(Gravity.CENTER);
        hero.addView(name);
        TextView rating = text(app.rating > 0
                ? activity.getString(R.string.rating_and_votes, app.rating, FormatUtils.votes(app.votes))
                : "Без оценки  ·  " + FormatUtils.votes(app.votes) + " отзывов", 13);
        rating.setGravity(Gravity.CENTER);
        hero.addView(rating);
        String categories = joinNonEmpty(", ", app.seoTags.toArray(new String[0]));
        if (!categories.isEmpty()) {
            TextView categoryLine = text(categories, 13);
            categoryLine.setGravity(Gravity.CENTER);
            hero.addView(categoryLine);
        }
        String stats = joinNonEmpty("  ·  ",
                app.downloadsText.isEmpty() ? "" : app.downloadsText + " скачиваний",
                app.price > 0 ? FormatUtils.shortPrice(app.price) : "Бесплатно");
        if (!stats.isEmpty()) {
            TextView statsLine = text(stats, 13);
            statsLine.setGravity(Gravity.CENTER);
            hero.addView(statsLine);
        }
        page.addView(hero);

        PackageInfo installed = installedPackage(app.packageName);
        boolean isInstalled = installed != null;
        long installedCode = isInstalled ? versionCodeOf(installed) : 0;
        boolean updateAvailable = isInstalled && app.versionCode > installedCode && app.appId > 0 && !packageStaged;

        Button installButton = null;
        if (packageStaged) {
            installButton = new Button(activity);
            installButton.setText("Установить проверенный APK");
        } else if (updateAvailable) {
            installButton = new Button(activity);
            installButton.setText("Обновить до версии " + app.version
                    + (app.fileSize > 0 ? "\n" + FormatUtils.fileSize(app.fileSize) : ""));
        } else if (!isInstalled) {
            installButton = new Button(activity);
            installButton.setText("Скачать и установить"
                    + (app.fileSize > 0 ? "\n" + FormatUtils.fileSize(app.fileSize) : ""));
        }
        if (installButton != null) {
            installButton.setOnClickListener(v -> host.installButtonPressed(app));
            page.addView(installButton);
        } else if (isInstalled) {
            TextView installedNote = text("Установлена последняя версия ("
                    + (installed.versionName == null || installed.versionName.isEmpty()
                    ? String.valueOf(installedCode) : installed.versionName) + ")", 14);
            installedNote.setGravity(Gravity.CENTER);
            page.addView(installedNote);
        }

        // Detailed update view: installed and target versions plus the new release notes.
        if (updateAvailable) {
            page.addView(sectionHeader("Обновление"));
            appendMeta(page, "Установлена версия",
                    installed.versionName == null || installed.versionName.isEmpty()
                            ? String.valueOf(installedCode) : installed.versionName);
            appendMeta(page, "Новая версия", app.version);
            appendMeta(page, "Размер загрузки", FormatUtils.fileSize(app.fileSize));
            if (!app.whatsNew.isEmpty()) page.addView(text(app.whatsNew, 13));
        }

        Button deleteButton = null;
        if (isInstalled) {
            deleteButton = new Button(activity);
            deleteButton.setText("Удалить приложение");
            deleteButton.setOnClickListener(v -> host.deleteButtonPressed(app));
            page.addView(deleteButton);
        }

        if (installButton != null) {
            page.addView(text("Скачивание начинается только после подтверждения. Установку или обновление подтвердит Android.", 13));
        }

        LinearLayout progressPanel = new LinearLayout(activity);
        progressPanel.setOrientation(LinearLayout.VERTICAL);
        progressPanel.setVisibility(View.GONE);
        TextView progressText = text("Подготовка загрузки…", 13);
        progressPanel.addView(progressText);
        ProgressBar progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(-1, -2);
        progressLp.topMargin = dp(8);
        progressPanel.addView(progressBar, progressLp);
        Button cancelDownload = new Button(activity);
        cancelDownload.setText("Отменить");
        cancelDownload.setOnClickListener(v -> host.cancelDownload());
        progressPanel.addView(cancelDownload);
        page.addView(progressPanel);

        if (!app.screenshots.isEmpty()) {
            HorizontalScrollView strip = new HorizontalScrollView(activity);
            strip.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (String url : app.screenshots) row.addView(ui.screenshotView(url, 108, 192));
            strip.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
            page.addView(strip);
        }

        if (!app.banner.isEmpty() && ru.svobodny.catalog.util.Urls.isAllowedStaticUrl(app.banner)) {
            page.addView(ui.screenshotView(app.banner, 320, 120));
        }
        addMediaLink(page, "Видео приложения", app.videoUrl);
        addMediaLink(page, "Фоновое видео", app.backgroundVideoUrl);

        page.addView(sectionHeader("О приложении"));
        String about = !app.fullDescription.isEmpty() ? app.fullDescription : app.description;
        page.addView(text(about.isEmpty() ? "Описание не предоставлено." : about, 14));

        if (!updateAvailable && !app.whatsNew.isEmpty()) {
            page.addView(sectionHeader("Что нового в версии "
                    + (app.version.isEmpty() ? String.valueOf(app.versionCode) : app.version)));
            page.addView(text(app.whatsNew, 13));
        }

        if (!app.versionHistory.isEmpty()) {
            page.addView(sectionHeader("История версий"));
            int shown = Math.min(5, app.versionHistory.size());
            for (int i = 0; i < shown; i++) {
                AppVersion version = app.versionHistory.get(i);
                String heading = "Версия " + (version.versionName.isEmpty()
                        ? String.valueOf(version.versionCode) : version.versionName);
                if (!version.updatedAt.isEmpty()) heading += " · " + FormatUtils.formatIsoDate(version.updatedAt);
                page.addView(text(heading, 14));
                if (!version.whatsNew.isEmpty()) page.addView(text(version.whatsNew, 13));
            }
        }

        if (!app.privacyCategories.isEmpty()) {
            page.addView(sectionHeader("Данные устройства"));
            page.addView(text("Разработчик заявил доступ к данным: "
                    + joinNonEmpty(", ", app.privacyCategories.toArray(new String[0])), 14));
        }

        if (app.allRatingsCount > 0) {
            page.addView(sectionHeader("Оценки пользователей"));
            page.addView(text("Всего оценок: " + FormatUtils.votes(app.allRatingsCount), 14));
            for (int stars = 5; stars >= 1; stars--) {
                long count = app.ratingCounts[stars - 1];
                if (count > 0) page.addView(text(stars + " ★  ·  " + FormatUtils.votes(count), 14));
            }
        }

        if (!app.positiveReviewTopics.isEmpty() || !app.negativeReviewTopics.isEmpty()) {
            page.addView(sectionHeader("Что отмечают в отзывах"));
            addTopics(page, "Положительное", app.positiveReviewTopics);
            addTopics(page, "Замечания", app.negativeReviewTopics);
        }

        if (!app.developerApps.isEmpty()) {
            page.addView(sectionHeader("Другие приложения разработчика"));
            page.addView(appRows(app.developerApps));
        }

        page.addView(sectionHeader("Сведения"));
        appendMeta(page, "Версия", app.version.isEmpty() ? ""
                : app.version + (app.versionCode > 0 ? " (versionCode " + app.versionCode + ")" : ""));
        appendMeta(page, "Обновлено", FormatUtils.formatIsoDate(app.updatedAt));
        appendMeta(page, "Опубликовано", FormatUtils.formatIsoDate(app.publishedAt));
        appendMeta(page, "Размер", FormatUtils.fileSize(app.fileSize));
        appendMeta(page, "Возраст", app.age);
        if (!app.ageDescription.isEmpty()) page.addView(text(app.ageDescription, 13));
        appendMeta(page, "Минимальная версия Android", app.minAndroidVersion);
        appendMeta(page, "Целевой SDK", app.targetSdkVersion > 0 ? String.valueOf(app.targetSdkVersion) : "");
        appendMeta(page, "Максимальный SDK", app.maxSdkVersion > 0 ? String.valueOf(app.maxSdkVersion) : "");
        if (app.adaptedToTablets) page.addView(text("Адаптировано для планшетов", 14));

        page.addView(sectionHeader("Разработчик"));
        appendMeta(page, "Разработчик", app.developer);
        appendMeta(page, "Email", app.developerEmail);
        appendMeta(page, "Сайт", app.developerWebsite);

        page.addView(sectionHeader("Техническое"));
        appendMeta(page, "Package name", app.packageName);
        appendMeta(page, "ID в каталоге", app.appId > 0 ? String.valueOf(app.appId) : "");

        Button back = new Button(activity);
        back.setText("Назад");
        back.setOnClickListener(v -> host.backToCatalog());
        page.addView(back);

        scrollIntoBody(page);
        return new DetailPanel(installButton, installButton == null ? null : installButton.getText().toString(),
                progressPanel, progressBar, progressText, cancelDownload, deleteButton);
    }

    // ---- Shared screen plumbing ----------------------------------------------

    public void showProgress(String textMessage) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        box.addView(new ProgressBar(activity), new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER_HORIZONTAL));
        TextView message = text(textMessage, 14);
        message.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        box.addView(message, lp);
        body.removeAllViews();
        body.addView(box);
    }

    public void showErrorPage(String message, String detail, Runnable onRetry) {
        LinearLayout page = pageColumn();
        page.addView(text("Не получилось", 22));
        page.addView(text(message, 14));
        page.addView(text(detail, 13));
        Button retry = new Button(activity);
        retry.setText("Повторить");
        retry.setOnClickListener(v -> onRetry.run());
        page.addView(retry);
        scrollIntoBody(page);
    }

    // ---- helpers -------------------------------------------------------------

    /** A vertical list of stock app rows (icon + name + meta line) with a divider. */
    private LinearLayout appRows(List<AppInfo> apps) {
        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (AppInfo app : apps) {
            rows.addView(appRow(app));
            View line = new View(activity);
            line.setBackgroundColor(android.graphics.Color.LTGRAY);
            rows.addView(line, new LinearLayout.LayoutParams(-1, 1));
        }
        return rows;
    }

    private View appRow(AppInfo app) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(16), dp(10));
        row.addView(ui.iconView(app, 48));
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView name = new TextView(activity);
        name.setText(app.name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        TextView info = new TextView(activity);
        info.setText(stars(app.rating) + "  ·  " + FormatUtils.shortPrice(app.price)
                + (app.description.isEmpty() ? "" : "  ·  " + app.description));
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        info.setMaxLines(2);
        texts.addView(name);
        texts.addView(info);
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        row.setOnClickListener(v -> host.openDetails(app));
        return row;
    }

    private void appendMeta(LinearLayout page, String key, String value) {
        if (value == null || value.trim().isEmpty()) return;
        page.addView(text(key + ": " + value, 14));
    }

    private void addTopics(LinearLayout page, String heading, List<String> topics) {
        if (topics.isEmpty()) return;
        page.addView(text(heading, 14));
        for (String topic : topics) page.addView(text("• " + topic, 13));
    }

    private void addMediaLink(LinearLayout page, String label, String url) {
        if (url == null || !url.startsWith("https://") || url.length() > 2048) return;
        TextView link = text(label + " — открыть", 14);
        link.setTextColor(0xFF1565C0);
        link.setOnClickListener(v -> {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                activity.startActivity(intent);
            } catch (Exception ignored) { }
        });
        page.addView(link);
    }

    private LinearLayout sectionHeader(String value) {
        LinearLayout block = new LinearLayout(activity);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, dp(18), 0, 0);

        TextView title = text(value, 20);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(6));
        block.addView(title);

        View divider = new View(activity);
        divider.setBackgroundColor(android.graphics.Color.LTGRAY);
        block.addView(divider, new LinearLayout.LayoutParams(-1, dp(2)));
        return block;
    }

    /** Installed-package info for the card package, or null when it is not installed. */
    private PackageInfo installedPackage(String packageName) {
        try {
            return activity.getPackageManager().getPackageInfo(packageName, 0);
        } catch (Exception e) {
            return null;
        }
    }

    private static long versionCodeOf(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private String joinNonEmpty(String separator, String... parts) {
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.trim().isEmpty()) continue;
            if (builder.length() > 0) builder.append(separator);
            builder.append(part.trim());
        }
        return builder.toString();
    }

    private LinearLayout pageColumn() {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(16));
        return col;
    }

    private TextView text(String value, int sp) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setPadding(0, dp(3), 0, dp(3));
        return view;
    }

    private void scrollIntoBody(LinearLayout page) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        body.removeAllViews();
        body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    }

    private int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }

    private String stars(double rating) {
        if (rating <= 0) return "Без оценки";
        return activity.getString(R.string.rating_only, rating);
    }
}
