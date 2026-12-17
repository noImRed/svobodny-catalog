package ru.svobodny.catalog.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.data.AppVersion;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.util.Urls;

/**
 * Loads the full app card from {@code GET /applicationData/overallInfo/{packageName}}
 * (the richest card endpoint, reverse-api v2.2 §4.1) plus the release-note history
 * from {@code GET /applicationData/allAppVersionWhatsNew/{appId}} (§8). Falls back to
 * the batch {@code POST /v2/showcase/store-app} card when overallInfo is unavailable.
 */
public final class DetailsRepository {
    /** Upper bound of rendered history entries; the endpoint returns the full list. */
    private static final int MAX_HISTORY = 10;

    private final RuStoreClient client;

    public DetailsRepository(RuStoreClient client) {
        this.client = client;
    }

    /** Returns the full card for the package, or the given summary when the API has no details. */
    public AppInfo load(String packageName, AppInfo fallback) throws Exception {
        try {
            Object response = client.request("GET", Urls.BACK + "/applicationData/overallInfo/" + packageName, null);
            JSONObject payload = ((JSONObject) response).optJSONObject("body");
            if (payload != null && !payload.optString("packageName", "").isEmpty()) {
                AppInfo app = AppInfo.fromOverallInfo(payload);
                app.versionHistory = loadVersionHistory(app.appId);
                loadReviewSummary(app);
                loadRatingBreakdown(app);
                loadDeveloperApps(app);
                return app;
            }
        } catch (Exception overallError) {
            // Any overallInfo failure (HTTP 404/400, network) falls through to the batch card.
        }
        JSONArray results = (JSONArray) client.request("POST", Urls.BACK + "/v2/showcase/store-app",
                new JSONObject().put("packageNames", new JSONArray().put(packageName)));
        return results != null && results.length() > 0
                ? AppInfo.fromDetails(results.optJSONObject(0)) : fallback;
    }

    /** Best-effort release-note history; an empty list is a valid outcome. */
    private List<AppVersion> loadVersionHistory(long appId) {
        List<AppVersion> history = new ArrayList<>();
        if (appId <= 0) return history;
        try {
            Object response = client.request("GET", Urls.BACK + "/applicationData/allAppVersionWhatsNew/" + appId, null);
            JSONObject payload = ((JSONObject) response).optJSONObject("body");
            JSONArray content = payload == null ? null : payload.optJSONArray("content");
            if (content != null) {
                for (int i = 0; i < content.length() && history.size() < MAX_HISTORY; i++) {
                    JSONObject item = content.optJSONObject(i);
                    if (item != null) history.add(AppVersion.fromJson(item));
                }
            }
        } catch (Exception ignored) {
            // History is optional enrichment; the card stays usable without it.
        }
        return history;
    }

    /** Loads the privacy-preserving positive/negative topic summary for an app. */
    private void loadReviewSummary(AppInfo app) {
        try {
            String packageName = encodePathSegment(app.packageName);
            JSONObject response = (JSONObject) client.request("GET", Urls.SHOWCASE
                    + "/feedbacks/v1/showcase/mobile/comment/summaries/" + packageName, null);
            app.positiveReviewTopics = stringList(response.optJSONArray("positive"));
            app.negativeReviewTopics = stringList(response.optJSONArray("negative"));
        } catch (Exception ignored) {
            // The summary is optional; keep the regular app card available.
        }
    }

    /** Loads the tested 1–5 star counts. The overall rating is already in overallInfo. */
    private void loadRatingBreakdown(AppInfo app) {
        try {
            String packageName = encodeQueryValue(app.packageName);
            JSONObject response = (JSONObject) client.request("GET", Urls.SHOWCASE
                    + "/feedbacks/comment/ratingDetails?packageName=" + packageName, null);
            JSONObject body = response.optJSONObject("body");
            if (body == null) return;
            app.ratingCounts[0] = body.optLong("oneRatingsCount", 0);
            app.ratingCounts[1] = body.optLong("twoRatingsCount", 0);
            app.ratingCounts[2] = body.optLong("threeRatingsCount", 0);
            app.ratingCounts[3] = body.optLong("fourRatingsCount", 0);
            app.ratingCounts[4] = body.optLong("fiveRatingsCount", 0);
            app.allRatingsCount = body.optLong("allRatingsCount", 0);
        } catch (Exception ignored) {
            // A missing aggregate should not block details.
        }
    }

    /** Loads a small set of other public app summaries from the same developer. */
    private void loadDeveloperApps(AppInfo app) {
        if (app.publicCompanyId.isEmpty()) return;
        try {
            String companyId = encodePathSegment(app.publicCompanyId);
            JSONObject response = (JSONObject) client.request("GET", Urls.BACK
                    + "/applicationData/devs/" + companyId + "/apps?limit=6", null);
            JSONObject body = response.optJSONObject("body");
            JSONArray elements = body == null ? null : body.optJSONArray("elements");
            if (elements == null) return;
            for (int i = 0; i < elements.length(); i++) {
                JSONObject item = elements.optJSONObject(i);
                if (item == null || app.packageName.equals(item.optString("packageName", ""))) continue;
                AppInfo developerApp = AppInfo.fromDeveloperApp(item);
                if (!developerApp.packageName.isEmpty()) app.developerApps.add(developerApp);
            }
        } catch (Exception ignored) {
            // Developer listings are optional and may be absent for some publishers.
        }
    }

    private static List<String> stringList(JSONArray array) {
        List<String> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "").trim();
            if (!value.isEmpty() && !"null".equals(value)) values.add(value);
        }
        return values;
    }

    private static String encodePathSegment(String value) throws Exception {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
    }

    private static String encodeQueryValue(String value) throws Exception {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    }
}
