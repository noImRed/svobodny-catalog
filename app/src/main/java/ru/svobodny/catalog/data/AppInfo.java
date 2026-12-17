package ru.svobodny.catalog.data;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import ru.svobodny.catalog.util.FormatUtils;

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
        app.signatures = stringList(j.optJSONArray("signatures"));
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
        app.signatures = stringList(j.optJSONArray("signatures"));
        app.age = j.optString("ageLegal", "");
        app.screenshots = screenshotUrls(j.optJSONArray("screenshots"), "url", "ordinal");
        return app;
    }

    /** Parses the full card ({@code /applicationData/overallInfo/{packageName}}). */
    public static AppInfo fromOverallInfo(JSONObject j) {
        AppInfo app = new AppInfo();
        if (j == null) return app;
        app.appId = j.optLong("appId", 0);
        app.packageName = text(j, "packageName", "");
        app.name = text(j, "appName", "Приложение");
        app.version = text(j, "versionName", "");
        app.versionNameAvailable = !app.version.isEmpty();
        app.versionCode = j.optLong("versionCode", 0);
        app.versionId = j.optLong("versionId", 0);
        app.description = text(j, "shortDescription", "");
        app.fullDescription = text(j, "fullDescription", "");
        app.whatsNew = text(j, "whatsNew", "");
        app.icon = text(j, "iconUrl", "");
        app.type = text(j, "appType", "");
        app.price = j.optDouble("price", 0);
        JSONObject rating = j.optJSONObject("rating");
        app.rating = rating == null ? 0 : rating.optDouble("average", 0);
        app.votes = rating == null ? 0 : rating.optLong("votes", 0);
        app.developer = text(j, "companyName", "");
        app.fileSize = j.optLong("fileSize", 0);
        app.signatures = stringList(j.optJSONArray("signatures"));
        JSONObject age = j.optJSONObject("ageRestriction");
        app.age = age == null ? text(j, "ageLegal", "") : text(age, "category", text(j, "ageLegal", ""));
        app.ageDescription = age == null ? "" : text(age, "description", "");
        app.downloadsText = text(j, "roundedDownloadsText", "");
        if (app.downloadsText.isEmpty() && j.optLong("downloads", 0) > 0) {
            app.downloadsText = FormatUtils.votes(j.optLong("downloads", 0));
        }
        app.updatedAt = text(j, "appVerUpdatedAt", "");
        app.publishedAt = text(j, "firstPublishedAt", "");
        app.minSdkVersion = j.optInt("minSdkVersion", 0);
        app.targetSdkVersion = j.optInt("targetSdkVersion", 0);
        app.maxSdkVersion = j.optInt("maxSdkVersion", 0);
        app.minAndroidVersion = text(j, "minAndroidVersion", "");
        app.versionType = text(j, "versionType", "");
        app.publicCompanyId = text(j, "publicCompanyId", "");
        app.banner = text(j, "banner", "");
        app.videoUrl = mediaUrl(j.opt("video"));
        app.backgroundVideoUrl = mediaUrl(j.opt("backgroundVideo"));
        app.adaptedToTablets = j.optBoolean("adaptedToTablets", false);
        JSONObject contacts = j.optJSONObject("developerContacts");
        if (contacts != null) {
            app.developerEmail = text(contacts, "email", "");
        app.developerWebsite = text(contacts, "website", "");
        }
        app.seoTags = labelList(j.optJSONArray("seoTags"));
        app.privacyCategories = labelList(j.optJSONArray("privacyDataCategories"));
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
        app.signatures = stringList(j.optJSONArray("signatures"));
        return app;
    }

    /** Like {@link JSONObject#optString}, but a JSON null (or missing key) yields the fallback, not "null". */
    private static String text(JSONObject j, String key, String fallback) {
        if (j.isNull(key)) return fallback;
        String value = j.optString(key, fallback).trim();
        return value.equals("null") ? fallback : value;
    }

    private static List<String> stringList(JSONArray array) {
        List<String> values = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i, "").trim().toLowerCase(java.util.Locale.ROOT);
                if (!value.isEmpty()) values.add(value);
            }
        }
        return values;
    }

    /** Human-readable {@code label} of every object in the array (seoTags, privacyDataCategories). */
    private static List<String> labelList(JSONArray array) {
        List<String> values = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                String label = item == null ? "" : item.optString("label", "").trim();
                if (!label.isEmpty()) values.add(label);
            }
        }
        return values;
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
