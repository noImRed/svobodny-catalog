package ru.svobodny.catalog.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import ru.svobodny.catalog.R;
import ru.svobodny.catalog.app.SearchFilter;
import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.data.AppVersion;
import ru.svobodny.catalog.data.Shelf;
import ru.svobodny.catalog.util.FormatUtils;
import ru.svobodny.catalog.util.PackageUtils;

/**
 * View building for every screen. The layout is deliberately plain: one header, one
 * content column, three tabs at the bottom. Colours are the same as before (light grey
 * background, dark text, blue links); there are no dividers or decorative boxes.
 * Carries no business logic: clicks call back into {@link Host}, and the detail-screen
 * widgets are handed back through {@link DetailPanel}.
 */
public final class Screens {
    /** Callbacks the activity implements to drive navigation and the install flow. */
    public interface Host {
        void refreshCatalog();
        void openDetails(AppInfo app);
        void openSearch();
        void submitSearch();
        void backToCatalog();
        /** Back arrow: returns to the screen the card was opened from. */
        void goBack();
        void installButtonPressed(AppInfo app);
        void deleteButtonPressed(AppInfo app);
        void cancelDownload();
        void openUpdates();
        void refreshUpdates();
        void updateFromList(AppInfo app);
    }

    private static final int BACKGROUND = 0xFFF5F7F6;
    private static final int INK = 0xFF1F2321;
    private static final int MUTED = 0xFF6B7571;
    private static final int LINK = 0xFF1565C0;
    private static final int DANGER = 0xFFB3261E;

    private final Activity activity;
    private final UiFactory ui;
    private final Host host;

    private LinearLayout root;
    private TextView headerTitle;
    private TextView headerBack;
    private TextView headerAction;
    private FrameLayout body;
    private LinearLayout tabBar;
    private final TextView[] tabs = new TextView[3];
    private EditText searchBox;
    private String currentPage = "catalog";
    private List<AppInfo> searchResults = new ArrayList<>();
    private LinearLayout searchResultsBox;
    private TextView freeFilter;
    private TextView ratingFilter;
    private boolean searchFreeOnly;
    private boolean searchMinRating4;

    /** Boxes for the late blocks: 0 history, 1 ratings, 2 reviews, 3 developer apps. */
    private final LinearLayout[] extrasBoxes = new LinearLayout[4];
    private final boolean[] extrasFilled = new boolean[4];
    private boolean preserveScrollOnRender;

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
        root.setBackgroundColor(BACKGROUND);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(12), dp(16), dp(8));
        headerBack = new TextView(activity);
        headerBack.setText("←");
        headerBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        headerBack.setTextColor(INK);
        headerBack.setPadding(0, 0, dp(14), 0);
        headerBack.setVisibility(View.GONE);
        headerBack.setOnClickListener(v -> host.goBack());
        headerTitle = new TextView(activity);
        headerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        headerTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        headerTitle.setTextColor(INK);
        headerTitle.setSingleLine(true);
        headerTitle.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(headerBack);
        header.addView(headerTitle, new LinearLayout.LayoutParams(0, -2, 1));
        headerAction = new TextView(activity);
        headerAction.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        headerAction.setTextColor(LINK);
        headerAction.setPadding(dp(8), dp(6), 0, dp(6));
        headerAction.setVisibility(View.GONE);
        header.addView(headerAction, new LinearLayout.LayoutParams(-2, -2));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        searchBox = new EditText(activity);
        searchBox.setSingleLine(true);
        searchBox.setHint("Название приложения");
        searchBox.setTextColor(INK);
        searchBox.setBackgroundColor(0xFFFFFFFF);
        searchBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        searchBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchBox.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                host.submitSearch();
                return true;
            }
            return false;
        });

        body = new FrameLayout(activity);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        tabBar = new LinearLayout(activity);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(0xFFFFFFFF);
        String[] names = {"Каталог", "Поиск", "Обновления"};
        for (int i = 0; i < names.length; i++) {
            TextView tab = new TextView(activity);
            tab.setText(names[i]);
            tab.setGravity(Gravity.CENTER);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            tab.setPadding(0, dp(14), 0, dp(14));
            final int index = i;
            tab.setOnClickListener(v -> openTab(index));
            tabs[i] = tab;
            tabBar.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(tabBar, new LinearLayout.LayoutParams(-1, -2));
        activity.setContentView(root);

        // Keep content clear of the status bar and the navigation bar/gesture area; the
        // window is drawn under the system bars on API 30+, so the padding is applied here.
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

    private void openTab(int index) {
        switch (index) {
            case 0: host.backToCatalog(); break;
            case 1: host.openSearch(); break;
            default: host.openUpdates(); break;
        }
    }

    /** Marks the tab of the current top-level screen; card screens leave no tab selected. */
    private void highlightTab(String page) {
        int selected = "catalog".equals(page) ? 0 : "search".equals(page) ? 1 : "updates".equals(page) ? 2 : -1;
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setTextColor(i == selected ? INK : MUTED);
            tabs[i].setTypeface(i == selected ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        }
    }

    private void header(String title, boolean back) {
        header(title, back, null, null);
    }

    /** A labelled action on the right of the header; hidden when no action is given. */
    private void header(String title, boolean back, String actionLabel, Runnable action) {
        headerTitle.setText(title);
        headerBack.setVisibility(back ? View.VISIBLE : View.GONE);
        if (actionLabel == null || action == null) {
            headerAction.setVisibility(View.GONE);
        } else {
            headerAction.setText(actionLabel);
            headerAction.setOnClickListener(v -> action.run());
            headerAction.setVisibility(View.VISIBLE);
        }
    }

    // ---- Catalog -----------------------------------------------------------

    public void renderCatalog(List<Shelf> shelves, Map<String, AppInfo> apps) {
        header("Каталог", false, "Обновить каталог", () -> host.refreshCatalog());
        highlightTab("catalog");
        LinearLayout page = pageColumn();
        if (shelves.isEmpty()) {
            page.addView(secondary("Пока нет подборок. Попробуйте обновить каталог позже.", 15));
        }
        for (Shelf shelf : shelves) {
            page.addView(sectionHeader(shelf.title));
            if (!shelf.subtitle.isEmpty()) page.addView(secondary(shelf.subtitle, 13));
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

    /** The search form on its own, before any query has been sent. */
    public void renderSearchForm() {
        header("Поиск", false);
        highlightTab("search");
        LinearLayout page = pageColumn();
        page.addView(searchField());
        page.addView(secondary("Введите название и нажмите «Поиск» на клавиатуре.", 14));
        scrollIntoBody(page);
    }

    public void renderSearch(String query, List<AppInfo> apps) {
        searchResults = apps;
        header("Поиск", false);
        highlightTab("search");
        LinearLayout page = pageColumn();
        page.addView(searchField());
        LinearLayout filters = new LinearLayout(activity);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        freeFilter = filterChip("Бесплатные", () -> {
            searchFreeOnly = !searchFreeOnly;
            updateFilterChips();
            fillSearchResults();
        });
        ratingFilter = filterChip("Рейтинг 4+", () -> {
            searchMinRating4 = !searchMinRating4;
            updateFilterChips();
            fillSearchResults();
        });
        filters.addView(freeFilter);
        filters.addView(ratingFilter);
        page.addView(filters);
        updateFilterChips();
        searchResultsBox = new LinearLayout(activity);
        searchResultsBox.setOrientation(LinearLayout.VERTICAL);
        page.addView(searchResultsBox);
        fillSearchResults();
        scrollIntoBody(page);
    }

    private TextView filterChip(String label, Runnable onClick) {
        TextView chip = new TextView(activity);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        chip.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        chip.setLayoutParams(lp);
        chip.setTag(label);
        chip.setOnClickListener(v -> onClick.run());
        return chip;
    }

    private void updateFilterChips() {
        setChip(freeFilter, "Бесплатные", searchFreeOnly);
        setChip(ratingFilter, "Рейтинг 4+", searchMinRating4);
    }

    private void setChip(TextView chip, String label, boolean on) {
        if (chip == null) return;
        chip.setText((on ? "✓ " : "") + label);
        chip.setTextColor(on ? LINK : MUTED);
    }

    /** Filters are applied on the device to the results already loaded (see SearchFilter). */
    private void fillSearchResults() {
        if (searchResultsBox == null) return;
        searchResultsBox.removeAllViews();
        if (searchResults.isEmpty()) {
            searchResultsBox.addView(secondary("Ничего не найдено. Проверьте написание.", 15));
            return;
        }
        List<AppInfo> shown = SearchFilter.apply(searchResults, searchFreeOnly, searchMinRating4 ? 4.0 : 0);
        searchResultsBox.addView(secondary("Найдено " + searchResults.size()
                + (shown.size() != searchResults.size() ? ", показано " + shown.size() : ""), 13));
        if (shown.isEmpty()) {
            searchResultsBox.addView(secondary("С выбранными фильтрами ничего нет.", 15));
        } else {
            searchResultsBox.addView(appRows(shown));
        }
    }

    /** The search field is one view that moves between the search screens. */
    private EditText searchField() {
        if (searchBox.getParent() instanceof ViewGroup) {
            ((ViewGroup) searchBox.getParent()).removeView(searchBox);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        searchBox.setLayoutParams(lp);
        return searchBox;
    }

    // ---- Updates -----------------------------------------------------------

    public void renderUpdates(List<AppInfo> apps) {
        header("Обновления", false);
        highlightTab("updates");
        LinearLayout page = pageColumn();
        page.addView(link("Проверить обновления", () -> host.refreshUpdates()));
        if (apps.isEmpty()) {
            page.addView(secondary("Обновлений не найдено.", 15));
        } else {
            page.addView(secondary("Доступно обновлений: " + apps.size(), 14));
            for (AppInfo app : apps) page.addView(updateRow(app));
        }
        scrollIntoBody(page);
    }

    private View updateRow(AppInfo app) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));
        row.addView(ui.iconView(app, 48));
        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(12), 0, dp(8), 0);
        info.addView(text(app.name, 15));
        info.addView(secondary("Установлена " + installedVersionLabel(app.packageName)
                + " · новая " + (app.version.isEmpty() ? String.valueOf(app.versionCode) : app.version), 13));
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(link("Обновить", () -> host.updateFromList(app)));
        return row;
    }

    private String installedVersionLabel(String packageName) {
        PackageInfo installed = PackageUtils.installedPackage(activity.getPackageManager(), packageName);
        return installed == null ? "—" : PackageUtils.versionLabelOf(installed);
    }

    // ---- Details -----------------------------------------------------------

    /**
     * Builds the app card and returns its interactive widgets. Installed state is read from
     * the device package manager: an installed app with a newer catalog version gets an
     * update action and a release-note block, an installed app without one gets the delete
     * action instead. Optional blocks are placed here and filled by
     * {@link #fillAvailableExtras}.
     */
    public DetailPanel renderDetails(AppInfo app, boolean packageStaged) {
        header(app.name, true);
        highlightTab(null);
        LinearLayout page = pageColumn();
        java.util.Arrays.fill(extrasBoxes, null);
        java.util.Arrays.fill(extrasFilled, false);

        LinearLayout hero = new LinearLayout(activity);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.addView(ui.iconView(app, 88));
        TextView name = text(app.name, 20);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        name.setGravity(Gravity.CENTER);
        hero.addView(name);
        if (!app.developer.isEmpty()) hero.addView(centered(secondary(app.developer, 14)));
        String stats = joinNonEmpty("  ·  ",
                app.rating > 0 ? stars(app.rating) : "",
                app.votes > 0 ? FormatUtils.votes(app.votes) + " отзывов" : "",
                app.downloadsText.isEmpty() ? "" : app.downloadsText + " скачиваний",
                FormatUtils.shortPrice(app.price));
        if (!stats.isEmpty()) hero.addView(centered(secondary(stats, 13)));
        page.addView(hero);

        PackageInfo installed = PackageUtils.installedPackage(activity.getPackageManager(), app.packageName);
        boolean isInstalled = installed != null;
        long installedCode = isInstalled ? PackageUtils.versionCodeOf(installed) : 0;
        boolean updateAvailable = isInstalled && app.versionCode > installedCode && app.appId > 0 && !packageStaged;

        Button installButton = null;
        if (packageStaged) {
            installButton = new Button(activity);
            installButton.setText("Установить проверенный APK");
        } else if (updateAvailable) {
            installButton = new Button(activity);
            installButton.setText("Обновить до версии " + app.version
                    + (app.fileSize > 0 ? " · " + FormatUtils.fileSize(app.fileSize) : ""));
        } else if (!isInstalled) {
            installButton = new Button(activity);
            installButton.setText("Скачать и установить"
                    + (app.fileSize > 0 ? " · " + FormatUtils.fileSize(app.fileSize) : ""));
        }
        if (installButton != null) {
            installButton.setOnClickListener(v -> host.installButtonPressed(app));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(16);
            page.addView(installButton, lp);
            page.addView(secondary("Скачивание начинается после вашего подтверждения. Установку подтвердит Android.", 12));
        } else if (isInstalled) {
            page.addView(centered(secondary("Установлена последняя версия (" + PackageUtils.versionLabelOf(installed) + ")", 14)));
        }

        if (updateAvailable) {
            page.addView(sectionHeader("Обновление"));
            appendMeta(page, "Установлена версия", PackageUtils.versionLabelOf(installed));
            appendMeta(page, "Новая версия", app.version);
            appendMeta(page, "Размер загрузки", FormatUtils.fileSize(app.fileSize));
            if (!app.whatsNew.isEmpty()) page.addView(text(app.whatsNew, 14));
        }

        Button deleteButton = null;
        // The catalog cannot remove itself: no delete action for its own package.
        if (isInstalled && !app.packageName.equals(activity.getPackageName())) {
            deleteButton = new Button(activity);
            deleteButton.setText("Удалить приложение");
            deleteButton.setTextColor(DANGER);
            deleteButton.setOnClickListener(v -> host.deleteButtonPressed(app));
            page.addView(deleteButton);
        }

        LinearLayout progressPanel = new LinearLayout(activity);
        progressPanel.setOrientation(LinearLayout.VERTICAL);
        progressPanel.setVisibility(View.GONE);
        TextView progressText = secondary("Подготовка загрузки…", 13);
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
            for (String url : app.screenshots) {
                // Keep the tile's own fixed size (108x192 dp); replacing its params with
                // WRAP_CONTENT collapses an empty tile to 0 px, so it never loads or shows.
                ImageView shot = ui.screenshotView(url, 108, 192);
                ((LinearLayout.LayoutParams) shot.getLayoutParams()).rightMargin = dp(8);
                row.addView(shot);
            }
            strip.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(16);
            page.addView(strip, lp);
        }

        if (!app.banner.isEmpty() && ru.svobodny.catalog.util.Urls.isAllowedStaticUrl(app.banner)) {
            page.addView(ui.screenshotView(app.banner, 320, 120));
        }
        addMediaLink(page, "Видео", app.videoUrl);
        addMediaLink(page, "Фоновое видео", app.backgroundVideoUrl);

        page.addView(sectionHeader("О приложении"));
        String about = !app.fullDescription.isEmpty() ? app.fullDescription : app.description;
        addClampedText(page, about.isEmpty() ? "Описание не предоставлено." : about);

        if (!updateAvailable && !app.whatsNew.isEmpty()) {
            page.addView(sectionHeader("Что нового в версии "
                    + (app.version.isEmpty() ? String.valueOf(app.versionCode) : app.version)));
            page.addView(text(app.whatsNew, 14));
        }

        extrasBoxes[0] = addExtrasBox(page);

        if (!app.privacyCategories.isEmpty()) {
            page.addView(sectionHeader("Данные устройства"));
            page.addView(secondary("Разработчик заявил доступ к данным: "
                    + joinNonEmpty(", ", app.privacyCategories.toArray(new String[0])), 14));
        }

        extrasBoxes[1] = addExtrasBox(page);
        extrasBoxes[2] = addExtrasBox(page);
        extrasBoxes[3] = addExtrasBox(page);

        // Less-used technical data sits behind one toggle instead of a long tail of sections.
        LinearLayout more = new LinearLayout(activity);
        more.setOrientation(LinearLayout.VERTICAL);
        more.setVisibility(View.GONE);
        TextView toggle = link("Сведения и разработчик ▾", null);
        toggle.setOnClickListener(v -> {
            boolean open = more.getVisibility() != View.VISIBLE;
            more.setVisibility(open ? View.VISIBLE : View.GONE);
            toggle.setText(open ? "Скрыть сведения ▴" : "Сведения и разработчик ▾");
        });
        page.addView(toggle);
        page.addView(more);
        appendMeta(more, "Версия", app.version.isEmpty() ? "" : app.version
                + (app.versionCode > 0 ? " (versionCode " + app.versionCode + ")" : ""));
        appendMeta(more, "Обновлено", FormatUtils.formatIsoDate(app.updatedAt));
        appendMeta(more, "Опубликовано", FormatUtils.formatIsoDate(app.publishedAt));
        appendMeta(more, "Размер", FormatUtils.fileSize(app.fileSize));
        appendMeta(more, "Возраст", app.age);
        if (!app.ageDescription.isEmpty()) more.addView(secondary(app.ageDescription, 13));
        appendMeta(more, "Минимальная версия Android", app.minAndroidVersion);
        appendMeta(more, "Целевой SDK", app.targetSdkVersion > 0 ? String.valueOf(app.targetSdkVersion) : "");
        appendMeta(more, "Максимальный SDK", app.maxSdkVersion > 0 ? String.valueOf(app.maxSdkVersion) : "");
        if (app.adaptedToTablets) more.addView(secondary("Адаптировано для планшетов", 14));
        appendMeta(more, "Разработчик", app.developer);
        appendMeta(more, "Email", app.developerEmail);
        appendMeta(more, "Сайт", app.developerWebsite);
        appendMeta(more, "Package name", app.packageName);
        appendMeta(more, "ID в каталоге", app.appId > 0 ? String.valueOf(app.appId) : "");

        fillAvailableExtras(app, false);
        scrollIntoBody(page);
        return new DetailPanel(installButton, installButton == null ? null : installButton.getText().toString(),
                progressPanel, progressBar, progressText, cancelDownload, deleteButton);
    }

    /** Shows a long text clamped to a few lines, with a toggle to read it in full. */
    private void addClampedText(LinearLayout page, String value) {
        TextView body = text(value, 15);
        final int collapsedLines = 6;
        if (value.length() < 280) {
            page.addView(body);
            return;
        }
        body.setMaxLines(collapsedLines);
        body.setEllipsize(TextUtils.TruncateAt.END);
        page.addView(body);
        TextView toggle = link("Показать полностью", null);
        toggle.setOnClickListener(v -> {
            boolean expanded = body.getMaxLines() == collapsedLines;
            body.setMaxLines(expanded ? Integer.MAX_VALUE : collapsedLines);
            body.setEllipsize(expanded ? null : TextUtils.TruncateAt.END);
            toggle.setText(expanded ? "Свернуть" : "Показать полностью");
        });
        page.addView(toggle);
    }

    // ---- Shared screen plumbing ----------------------------------------------

    public void showProgress(String textMessage) {
        header("", false);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        box.addView(new ProgressBar(activity), new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER_HORIZONTAL));
        TextView message = secondary(textMessage, 14);
        message.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        box.addView(message, lp);
        body.removeAllViews();
        body.addView(box);
    }

    public void showErrorPage(String message, String detail, Runnable onRetry) {
        header("Не получилось", true);
        LinearLayout page = pageColumn();
        page.addView(text(message, 15));
        page.addView(secondary(detail, 13));
        page.addView(link("Повторить", () -> onRetry.run()));
        scrollIntoBody(page);
    }

    /** A vertical list of app rows: icon, name and one meta line. No dividers. */
    private LinearLayout appRows(List<AppInfo> apps) {
        LinearLayout rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (AppInfo app : apps) rows.addView(appRow(app));
        return rows;
    }

    private View appRow(AppInfo app) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        row.addView(ui.iconView(app, 48));
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        texts.addView(text(app.name, 15));
        texts.addView(secondary(joinNonEmpty("  ·  ",
                app.rating > 0 ? stars(app.rating) : "", FormatUtils.shortPrice(app.price)), 13));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        row.setOnClickListener(v -> host.openDetails(app));
        return row;
    }

    private void appendMeta(LinearLayout page, String key, String value) {
        if (value == null || value.trim().isEmpty()) return;
        page.addView(secondary(key + ": " + value, 14));
    }

    private void addTopics(LinearLayout page, String heading, List<String> topics) {
        if (topics.isEmpty()) return;
        page.addView(text(heading, 14));
        for (String topic : topics) page.addView(secondary("• " + topic, 13));
    }

    private void addMediaLink(LinearLayout page, String label, String url) {
        if (url == null || !url.startsWith("https://") || url.length() > 2048) return;
        TextView link = link(label + " — открыть", () -> {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) { }
        });
        page.addView(link);
    }

    /** Section label: one bold line with space above, no rule underneath. */
    private TextView sectionHeader(String value) {
        TextView title = text(value, 16);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(20), 0, dp(6));
        return title;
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
        col.setPadding(dp(16), dp(8), dp(16), dp(24));
        return col;
    }

    private TextView text(String value, int sp) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextColor(INK);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setPadding(0, dp(3), 0, dp(3));
        return view;
    }

    private TextView secondary(String value, int sp) {
        TextView view = text(value, sp);
        view.setTextColor(MUTED);
        return view;
    }

    private TextView centered(TextView view) {
        view.setGravity(Gravity.CENTER);
        return view;
    }

    /** A text action in the link colour. A null listener makes a toggle that the caller wires up. */
    private TextView link(String value, Runnable onClick) {
        TextView view = text(value, 14);
        view.setTextColor(LINK);
        view.setPadding(0, dp(10), 0, dp(10));
        if (onClick != null) view.setOnClickListener(v -> onClick.run());
        return view;
    }

    private void scrollIntoBody(LinearLayout page) {
        // Redrawing the same card must not jump back to the top.
        int restoreY = -1;
        View old = body.getChildCount() > 0 ? body.getChildAt(0) : null;
        if (preserveScrollOnRender && old instanceof ScrollView) restoreY = ((ScrollView) old).getScrollY();
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        body.removeAllViews();
        body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        if (restoreY > 0) {
            final int y = restoreY;
            scroll.post(() -> scroll.scrollTo(0, y));
        }
    }

    /** Redraws the card that is already on screen, keeping the reader's position. */
    public DetailPanel refreshDetails(AppInfo app, boolean packageStaged) {
        preserveScrollOnRender = true;
        try {
            return renderDetails(app, packageStaged);
        } finally {
            preserveScrollOnRender = false;
        }
    }

    // ---- optional card blocks: filled in place, never by redrawing the card ----

    private LinearLayout addExtrasBox(LinearLayout page) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        page.addView(box);
        return box;
    }

    private static boolean hasExtra(int index, AppInfo app) {
        switch (index) {
            case 0: return !app.versionHistory.isEmpty();
            case 1: return app.allRatingsCount > 0;
            case 2: return !app.positiveReviewTopics.isEmpty() || !app.negativeReviewTopics.isEmpty();
            default: return !app.developerApps.isEmpty();
        }
    }

    private void fillExtra(int index, LinearLayout box, AppInfo app) {
        switch (index) {
            case 0:
                box.addView(sectionHeader("История версий"));
                int shown = Math.min(5, app.versionHistory.size());
                for (int i = 0; i < shown; i++) {
                    AppVersion version = app.versionHistory.get(i);
                    String heading = "Версия " + (version.versionName.isEmpty()
                            ? String.valueOf(version.versionCode) : version.versionName);
                    if (!version.updatedAt.isEmpty()) heading += " · " + FormatUtils.formatIsoDate(version.updatedAt);
                    box.addView(text(heading, 14));
                    if (!version.whatsNew.isEmpty()) box.addView(secondary(version.whatsNew, 13));
                }
                break;
            case 1:
                box.addView(sectionHeader("Оценки пользователей"));
                box.addView(secondary("Всего оценок: " + FormatUtils.votes(app.allRatingsCount), 14));
                for (int stars = 5; stars >= 1; stars--) {
                    long count = app.ratingCounts[stars - 1];
                    if (count > 0) box.addView(secondary(stars + " ★  ·  " + FormatUtils.votes(count), 14));
                }
                break;
            case 2:
                box.addView(sectionHeader("Что отмечают в отзывах"));
                addTopics(box, "Положительное", app.positiveReviewTopics);
                addTopics(box, "Замечания", app.negativeReviewTopics);
                break;
            default:
                box.addView(sectionHeader("Другие приложения разработчика"));
                box.addView(appRows(app.developerApps));
                break;
        }
    }

    /** Fills every box whose block has arrived and is not yet shown. */
    private void fillAvailableExtras(AppInfo app, boolean anchored) {
        ScrollView scroll = currentScroll();
        for (int i = 0; i < extrasBoxes.length; i++) {
            LinearLayout box = extrasBoxes[i];
            if (box == null || extrasFilled[i] || !hasExtra(i, app)) continue;
            extrasFilled[i] = true;
            if (!anchored || scroll == null) {
                fillExtra(i, box, app);
                continue;
            }
            // Growing a box above the reader pushes the text they are reading down; compensate.
            int oldHeight = box.getHeight();
            int scrollY = scroll.getScrollY();
            int top = offsetWithin(box, scroll);
            fillExtra(i, box, app);
            keepViewportAnchored(box, scroll, top, oldHeight, scrollY);
        }
    }

    /** Called when a late block has arrived for the card on screen. Only the block changes. */
    public void refreshExtras(AppInfo app) {
        if (app != null) fillAvailableExtras(app, true);
    }

    private ScrollView currentScroll() {
        View first = body.getChildCount() > 0 ? body.getChildAt(0) : null;
        return first instanceof ScrollView ? (ScrollView) first : null;
    }

    /** Y position of the view inside the scroll content. */
    private static int offsetWithin(View view, ScrollView scroll) {
        int y = 0;
        View v = view;
        while (v != null && v.getParent() != scroll) {
            y += v.getTop();
            v = (View) v.getParent();
        }
        return v == null ? y : y + v.getTop();
    }

    private static void keepViewportAnchored(LinearLayout box, ScrollView scroll, int top, int oldHeight, int scrollY) {
        android.view.ViewTreeObserver observer = box.getViewTreeObserver();
        observer.addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                android.view.ViewTreeObserver current = box.getViewTreeObserver();
                if (current.isAlive()) current.removeOnGlobalLayoutListener(this);
                int delta = box.getHeight() - oldHeight;
                // Only a box that lies entirely above the viewport moves the visible text.
                if (delta != 0 && top + oldHeight <= scrollY) {
                    scroll.scrollTo(0, scroll.getScrollY() + delta);
                }
            }
        });
    }

    private int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }

    private String stars(double rating) {
        if (rating <= 0) return "Без оценки";
        return activity.getString(R.string.rating_only, rating);
    }
}
