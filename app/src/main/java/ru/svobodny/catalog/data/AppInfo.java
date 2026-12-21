package ru.svobodny.catalog.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import ru.svobodny.catalog.util.FormatUtils;
import ru.svobodny.catalog.util.JsonUtils;

/** App metadata mapped from the search, details and showcase API shapes. */
public final class AppInfo {
    public String name = "Приложение";
    public String packageName = "";
    public String description = "";
    public String icon = "";
    public String type = "";
    public String developer = "";
    public String version = "";
    public boolean versionNameAvailable;
    public String publicCompanyId = "";
    public String banner = "";
    public String videoUrl = "";
    public String backgroundVideoUrl = "";
    public String age = "";
    public long appId;
    public long versionCode;
    public double price;
    public double rating;
    public long votes;
    public long fileSize;
    public List<String> signatures = new ArrayList<>();

    // Rich card fields (GET /applicationData/overallInfo, reverse-api v2.2 §4.1).
    public String fullDescription = "";
    public String whatsNew = "";
    public String downloadsText = "";
    public String ageDescription = "";
    public String updatedAt = "";
    public String publishedAt = "";
    public String minAndroidVersion = "";
    public String versionType = "";
    public long versionId;
    public int minSdkVersion;
    public int targetSdkVersion;
    public int maxSdkVersion;
    public boolean adaptedToTablets;
    public String developerEmail = "";
    public String developerWebsite = "";
    public List<String> seoTags = new ArrayList<>();
    public List<String> privacyCategories = new ArrayList<>();
    public List<String> screenshots = new ArrayList<>();
    public List<AppVersion> versionHistory = new ArrayList<>();
    public List<String> positiveReviewTopics = new ArrayList<>();
    public List<String> negativeReviewTopics = new ArrayList<>();
    public List<AppInfo> developerApps = new ArrayList<>();
    /** Counts indexed by star rating minus one (1–5 stars). */
    public final long[] ratingCounts = new long[5];
    /** Set once the optional card blocks have been requested (see DetailsRepository.loadExtras). */
    public volatile boolean extrasStarted;
    public long allRatingsCount;

    /** Parses the search endpoint item ({@code /applicationData/apps}). */
    public static AppInfo fromSearch(JSONObject j) {
        AppInfo app = new AppInfo();
        app.name = j.optString("appName", "Приложение");
        app.packageName = j.optString("packageName", "");
        app.appId = j.optLong("appId", 0);
        app.versionCode = j.optLong("versionCode", 0);
        app.description = j.optString("shortDescription", "");
        app.icon = j.optString("iconUrl", "");
        app.type = j.optString("appType", "");
        app.price = j.optDouble("price", 0);
        app.rating = j.optDouble("averageUserRating", 0);
        app.votes = j.optLong("totalRatings", 0);
        app.fileSize = j.optLong("fileSize", 0);
        app.downloadsText = j.optString("roundedDownloadsText", "");
        app.signatures = JsonUtils.stringList(j.optJSONArray("signatures"), true);
        return app;
    }

    /** Parses the batch card item ({@code /v2/showcase/store-app}). */
    public static AppInfo fromDetails(JSONObject j) {
        AppInfo app = new AppInfo();
        if (j == null) return app;
        app.name = j.optString("name", "Приложение");
        app.packageName = j.optString("packageName", "");
        app.appId = j.optLong("id", j.optLong("appId", 0));
        app.versionCode = j.optLong("versionCode", 0);
        app.versionId = j.optLong("versionId", 0);
        app.description = j.optString("description", "");
        app.icon = j.optString("iconUrl", "");
        app.type = j.optString("appType", "");
        app.price = j.optDouble("price", 0);
        JSONObject rating = j.optJSONObject("rating");
        app.rating = rating == null ? 0 : rating.optDouble("average", 0);
        app.votes = rating == null ? 0 : rating.optLong("votes", 0);
        app.developer = j.optString("companyName", j.optString("developerName", ""));
        app.version = j.optString("versionName", "");
        app.versionNameAvailable = !app.version.trim().isEmpty();
        if (app.version.isEmpty() && j.has("versionCode")) app.version = String.valueOf(j.optLong("versionCode"));
        app.fileSize = j.optLong("fileSize", 0);
        app.signatures = JsonUtils.stringList(j.optJSONArray("signatures"), true);
        app.age = j.optString("ageLegal", "");
        app.screenshots = screenshotUrls(j.optJSONArray("screenshots"), "url", "ordinal");
        return app;
    }

    /** Parses the full card ({@code /applicationData/overallInfo/{packageName}}). */
    public static AppInfo fromOverallInfo(JSONObject j) {
        AppInfo app = new AppInfo();
        if (j == null) return app;
        app.appId = j.optLong("appId", 0);
        app.packageName = JsonUtils.text(j, "packageName", "");
        app.name = JsonUtils.text(j, "appName", "Приложение");
        app.version = JsonUtils.text(j, "versionName", "");
        app.versionNameAvailable = !app.version.isEmpty();
        app.versionCode = j.optLong("versionCode", 0);
        app.versionId = j.optLong("versionId", 0);
        app.description = JsonUtils.text(j, "shortDescription", "");
        app.fullDescription = JsonUtils.text(j, "fullDescription", "");
        app.whatsNew = JsonUtils.text(j, "whatsNew", "");
        app.icon = JsonUtils.text(j, "iconUrl", "");
        app.type = JsonUtils.text(j, "appType", "");
        app.price = j.optDouble("price", 0);
        JSONObject rating = j.optJSONObject("rating");
        app.rating = rating == null ? 0 : rating.optDouble("average", 0);
        app.votes = rating == null ? 0 : rating.optLong("votes", 0);
        app.developer = JsonUtils.text(j, "companyName", "");
        app.fileSize = j.optLong("fileSize", 0);
        app.signatures = JsonUtils.stringList(j.optJSONArray("signatures"), true);
        JSONObject age = j.optJSONObject("ageRestriction");
        app.age = age == null ? JsonUtils.text(j, "ageLegal", "") : JsonUtils.text(age, "category", JsonUtils.text(j, "ageLegal", ""));
        app.ageDescription = age == null ? "" : JsonUtils.text(age, "description", "");
        app.downloadsText = JsonUtils.text(j, "roundedDownloadsText", "");
        if (app.downloadsText.isEmpty() && j.optLong("downloads", 0) > 0) {
            app.downloadsText = FormatUtils.votes(j.optLong("downloads", 0));
        }
        app.updatedAt = JsonUtils.text(j, "appVerUpdatedAt", "");
        app.publishedAt = JsonUtils.text(j, "firstPublishedAt", "");
        app.minSdkVersion = j.optInt("minSdkVersion", 0);
        app.targetSdkVersion = j.optInt("targetSdkVersion", 0);
        app.maxSdkVersion = j.optInt("maxSdkVersion", 0);
        app.minAndroidVersion = JsonUtils.text(j, "minAndroidVersion", "");
        app.versionType = JsonUtils.text(j, "versionType", "");
        app.publicCompanyId = JsonUtils.text(j, "publicCompanyId", "");
        app.banner = JsonUtils.text(j, "banner", "");
        app.videoUrl = mediaUrl(j.opt("video"));
        app.backgroundVideoUrl = mediaUrl(j.opt("backgroundVideo"));
        app.adaptedToTablets = j.optBoolean("adaptedToTablets", false);
        JSONObject contacts = j.optJSONObject("developerContacts");
        if (contacts != null) {
            app.developerEmail = JsonUtils.text(contacts, "email", "");
            app.developerWebsite = JsonUtils.text(contacts, "website", "");
        }
        app.seoTags = JsonUtils.labelList(j.optJSONArray("seoTags"));
        app.privacyCategories = JsonUtils.labelList(j.optJSONArray("privacyDataCategories"));
        app.screenshots = screenshotUrls(j.optJSONArray("fileUrls"), "fileUrl", "ordinal");
        return app;
    }

    /** Parses the package summary returned by {@code /applicationData/devs/{id}/apps}. */
    public static AppInfo fromDeveloperApp(JSONObject j) {
        AppInfo app = new AppInfo();
        if (j == null) return app;
        app.name = j.optString("appName", "Приложение");
        app.packageName = j.optString("packageName", "");
        app.appId = j.optLong("appId", 0);
        app.versionCode = j.optLong("versionCode", 0);
        app.description = j.optString("shortDescription", "");
        app.icon = j.optString("iconUrl", "");
        app.type = j.optString("appType", "");
        app.price = j.optDouble("price", 0);
        app.rating = j.optDouble("averageUserRating", 0);
        app.votes = j.optLong("totalRatings", 0);
        return app;
    }

    private static String mediaUrl(Object media) {
        if (media instanceof String) return ((String) media).trim();
        JSONObject object = media instanceof JSONObject ? (JSONObject) media : null;
        if (object == null) return "";
        for (String key : new String[]{"url", "videoUrl", "fileUrl", "src"}) {
            String value = object.optString(key, "").trim();
            if (!value.isEmpty() && !"null".equals(value)) return value;
        }
        return "";
    }

    /** Parses a showcase item ({@code /v5/showcase/sections/APPS}). */
    public static AppInfo fromShowcase(JSONObject j) {
        AppInfo app = new AppInfo();
        app.packageName = j.optString("packageName", "");
        app.appId = j.optLong("appId", 0);
        app.versionCode = j.optLong("versionCode", 0);
        app.name = j.optString("appName", "Приложение");
        app.description = j.optString("shortDescription", "");
        app.icon = j.optString("iconUrl", "");
        app.rating = j.optDouble("averageUserRating", 0);
        app.votes = j.optLong("totalRatings", 0);
        app.price = j.optDouble("price", 0);
        app.type = j.optString("appType", "");
        app.downloadsText = j.optString("roundedDownloadsText", "");
        app.signatures = JsonUtils.stringList(j.optJSONArray("signatures"), true);
        return app;
    }

    /** Screenshot URLs sorted by ordinal from a fileUrls/screenshots-style array. */
    private static List<String> screenshotUrls(JSONArray array, String urlKey, String ordinalKey) {
        TreeMap<Integer, String> ordered = new TreeMap<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                if (item.has("type") && !"SCREENSHOT".equals(item.optString("type", ""))) continue;
                String url = item.optString(urlKey, "").trim();
                if (!url.isEmpty()) ordered.put(item.optInt(ordinalKey, i), url);
            }
        }
        return new ArrayList<>(ordered.values());
    }
}
