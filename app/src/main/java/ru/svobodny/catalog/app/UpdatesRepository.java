package ru.svobodny.catalog.app;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.util.PackageUtils;
import ru.svobodny.catalog.util.Urls;

/**
 * Finds launcher apps installed on the device and keeps those with a newer RuStore version.
 * Only the batch card endpoint is used: one request per 20 packages, no per-app lookups.
 */
public final class UpdatesRepository {
    private static final int BATCH_SIZE = 20;
    private static final String SELF_PACKAGE = "ru.svobodny.catalog";
    private final RuStoreClient client;
    private final PackageManager packageManager;

    public UpdatesRepository(RuStoreClient client, PackageManager packageManager) {
        this.client = client;
        this.packageManager = packageManager;
    }

    public List<AppInfo> load() throws Exception {
        Map<String, Long> installedVersions = installedLauncherApps();
        List<String> packages = new ArrayList<>(installedVersions.keySet());
        List<AppInfo> updates = new ArrayList<>();
        for (int start = 0; start < packages.size(); start += BATCH_SIZE) {
            JSONArray names = new JSONArray();
            for (int i = start; i < Math.min(start + BATCH_SIZE, packages.size()); i++) names.put(packages.get(i));
            JSONArray response = (JSONArray) client.request("POST", Urls.BACK + "/v2/showcase/store-app",
                    new JSONObject().put("packageNames", names));
            for (int i = 0; i < response.length(); i++) {
                JSONObject item = response.optJSONObject(i);
                if (item == null) continue;
                AppInfo app = AppInfo.fromDetails(item);
                Long installedVersion = installedVersions.get(app.packageName);
                if (installedVersion != null && app.appId > 0 && app.versionCode > installedVersion) {
                    updates.add(app);
                }
            }
        }
        return updates;
    }

    /** Launcher apps (other than this one) with their installed versionCode, sorted by label. */
    private Map<String, Long> installedLauncherApps() {
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> launchable = packageManager.queryIntentActivities(launcherIntent, 0);

        // Labels are read once per entry; loading them inside the comparator costs O(n log n) lookups.
        Map<ResolveInfo, String> labels = new HashMap<>();
        for (ResolveInfo info : launchable) labels.put(info, String.valueOf(info.loadLabel(packageManager)));
        launchable.sort(Comparator.comparing(labels::get, String.CASE_INSENSITIVE_ORDER));

        Map<String, Long> installedVersions = new LinkedHashMap<>();
        for (ResolveInfo resolveInfo : launchable) {
            if (resolveInfo.activityInfo == null) continue;
            String packageName = resolveInfo.activityInfo.packageName;
            if (packageName == null || packageName.isEmpty() || SELF_PACKAGE.equals(packageName)) continue;
            if (installedVersions.containsKey(packageName)) continue;
            PackageInfo installed = PackageUtils.installedPackage(packageManager, packageName);
            if (installed != null) installedVersions.put(packageName, PackageUtils.versionCodeOf(installed));
        }
        return installedVersions;
    }
}
