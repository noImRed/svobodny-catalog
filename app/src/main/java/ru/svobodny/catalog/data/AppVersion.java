package ru.svobodny.catalog.data;

import org.json.JSONObject;

/** One entry of the per-version release notes ({@code /applicationData/allAppVersionWhatsNew}). */
public final class AppVersion {
    public final String versionName;
    public final long versionCode;
    public final String whatsNew;
    public final String updatedAt;

    public AppVersion(String versionName, long versionCode, String whatsNew, String updatedAt) {
        this.versionName = versionName == null ? "" : versionName;
        this.versionCode = versionCode;
        this.whatsNew = whatsNew == null ? "" : whatsNew;
        this.updatedAt = updatedAt == null ? "" : updatedAt;
    }

    public static AppVersion fromJson(JSONObject j) {
        return new AppVersion(
                j.optString("versionName", ""),
                j.optLong("versionCode", 0),
                j.optString("whatsNew", ""),
                j.optString("appVerUpdatedAt", ""));
    }
}
