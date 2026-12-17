package ru.svobodny.catalog.app;

import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.util.Urls;

/** Finds launcher apps installed on the device and keeps those with a newer RuStore version. */
public final class UpdatesRepository {
    private static final int BATCH_SIZE = 20;
    private static final long MIN_GET_IDLE_MS = 1000;
    private final RuStoreClient client;
    private final PackageManager packageManager;

    public UpdatesRepository(RuStoreClient client, PackageManager packageManager) {
        this.client = client;
        this.packageManager = packageManager;
    }

    public List<AppInfo> load() throws Exception {
        Map<String, Long> installedVersions = new LinkedHashMap<>();
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> launchable = packageManager.queryIntentActivities(launcherIntent, 0);
        Collections.sort(launchable, (a, b) -> String.CASE_INSENSITIVE_ORDER.compare(
                String.valueOf(a.loadLabel(packageManager)), String.valueOf(b.loadLabel(packageManager))));
        for (ResolveInfo resolveInfo : launchable) {
            if (resolveInfo.activityInfo == null) continue;
            String packageName = resolveInfo.activityInfo.packageName;
            if (packageName == null || packageName.isEmpty() || packageName.equals("ru.svobodny.catalog")) continue;
            try {
                if (installedVersions.containsKey(packageName)) continue;
                PackageInfo installed = packageManager.getPackageInfo(packageName, 0);
                long version = android.os.Build.VERSION.SDK_INT >= 28
                        ? installed.getLongVersionCode() : installed.versionCode;
                installedVersions.put(packageName, version);
            } catch (PackageManager.NameNotFoundException ignored) { }
        }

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
        enrichMissingVersionNames(updates);
        return updates;
    }

    /** The batch endpoint may omit versionName; overallInfo provides the display version. */
    private void enrichMissingVersionNames(List<AppInfo> updates) {
        long lastGetCompletedAt = 0;
        for (AppInfo app : updates) {
            if (app.versionNameAvailable || app.packageName.isEmpty()) continue;
            long idleMs = System.currentTimeMillis() - lastGetCompletedAt;
            if (lastGetCompletedAt > 0 && idleMs < MIN_GET_IDLE_MS) {
                try {
                    Thread.sleep(MIN_GET_IDLE_MS - idleMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            try {
                String packageName = URLEncoder.encode(app.packageName, StandardCharsets.UTF_8.name());
                JSONObject response = (JSONObject) client.request("GET",
                        Urls.BACK + "/applicationData/overallInfo/" + packageName, null);
                JSONObject details = response.optJSONObject("body");
                if (details != null) {
                    String versionName = details.optString("versionName", "").trim();
                    if (!versionName.isEmpty() && !"null".equals(versionName)) {
                        app.version = versionName;
                        app.versionNameAvailable = true;
                    }
                }
            } catch (Exception ignored) {
                // Keep the versionCode fallback when the optional enrichment is unavailable.
            } finally {
                lastGetCompletedAt = System.currentTimeMillis();
            }
        }
    }
}
