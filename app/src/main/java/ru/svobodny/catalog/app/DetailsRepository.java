package ru.svobodny.catalog.app;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.data.AppVersion;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.util.JsonUtils;
import ru.svobodny.catalog.util.Urls;

/**
 * Loads the app card in two steps so the screen can show up quickly:
 * <ol>
 *   <li>{@link #loadCard} — one request, {@code GET /applicationData/overallInfo/{packageName}}
 *       (reverse-api v2.2 §4.1), with the batch card as a fallback;</li>
 *   <li>{@link #loadExtras} — release notes, review summary, rating breakdown and other
 *       apps of the developer, each optional and reported as soon as it arrives.</li>
 * </ol>
 */
public final class DetailsRepository {
    private static final String TAG = "SvobodnyCatalog";
    /** Upper bound of rendered history entries; the endpoint returns the full list. */
    private static final int MAX_HISTORY = 10;

    private final RuStoreClient client;

    public DetailsRepository(RuStoreClient client) {
        this.client = client;
    }

    /** The main card for the package, or the given summary when the API has no details. */
    public AppInfo loadCard(String packageName, AppInfo fallback) throws Exception {
        try {
            Object response = client.request("GET",
                    Urls.BACK + "/applicationData/overallInfo/" + Urls.encodePathSegment(packageName), null);
            JSONObject payload = ((JSONObject) response).optJSONObject("body");
            if (payload != null && !payload.optString("packageName", "").isEmpty()) {
                return AppInfo.fromOverallInfo(payload);
            }
        } catch (Exception e) {
            // Falls through to the batch card; a rate-limit error is reported by that request too.
            Log.w(TAG, "overallInfo unavailable, using batch card: " + e.getClass().getSimpleName());
        }
        JSONArray results = (JSONArray) client.request("POST", Urls.BACK + "/v2/showcase/store-app",
                new JSONObject().put("packageNames", new JSONArray().put(packageName)));
        return results != null && results.length() > 0
                ? AppInfo.fromDetails(results.optJSONObject(0)) : fallback;
    }

    /**
     * Fills the optional blocks of {@code app} one by one. Each block is best-effort: a
     * failure leaves that block empty and the loop continues with the next one.
     * Before each block {@code stillWanted} is checked, so a card that was closed stops
     * consuming the request budget. {@code onUpdated} runs after every block that changed
     * the card.
     *
     * @return false when the loop stopped early because {@code stillWanted} turned false
     */
    public boolean loadExtras(AppInfo app, BooleanSupplier stillWanted, Runnable onUpdated) {
        if (app.appId > 0) {
            if (!stillWanted.getAsBoolean()) return false;
            List<AppVersion> history = loadVersionHistory(app.appId);
            if (!history.isEmpty()) {
                app.versionHistory = history;
                onUpdated.run();
            }
        }
        if (!stillWanted.getAsBoolean()) return false;
        if (loadReviewSummary(app)) onUpdated.run();
        if (!stillWanted.getAsBoolean()) return false;
        if (loadRatingBreakdown(app)) onUpdated.run();
        if (!stillWanted.getAsBoolean()) return false;
        if (loadDeveloperApps(app)) onUpdated.run();
        return true;
    }

    private List<AppVersion> loadVersionHistory(long appId) {
        List<AppVersion> history = new ArrayList<>();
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
        } catch (Exception e) {
            Log.w(TAG, "Version history unavailable: " + e.getClass().getSimpleName());
        }
        return history;
    }

    /** Privacy-preserving positive/negative topic summary. Returns true when filled. */
    private boolean loadReviewSummary(AppInfo app) {
        try {
            JSONObject response = (JSONObject) client.request("GET", Urls.SHOWCASE
                    + "/feedbacks/v1/showcase/mobile/comment/summaries/" + Urls.encodePathSegment(app.packageName), null);
            app.positiveReviewTopics = JsonUtils.stringList(response.optJSONArray("positive"), false);
            app.negativeReviewTopics = JsonUtils.stringList(response.optJSONArray("negative"), false);
            return !app.positiveReviewTopics.isEmpty() || !app.negativeReviewTopics.isEmpty();
        } catch (Exception e) {
            Log.w(TAG, "Review summary unavailable: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /** Tested 1–5 star counts. The overall rating is already in the card. */
    private boolean loadRatingBreakdown(AppInfo app) {
        try {
            JSONObject response = (JSONObject) client.request("GET", Urls.SHOWCASE
                    + "/feedbacks/comment/ratingDetails?packageName=" + Urls.encodeQueryValue(app.packageName), null);
            JSONObject body = response.optJSONObject("body");
            if (body == null) return false;
            app.ratingCounts[0] = body.optLong("oneRatingsCount", 0);
            app.ratingCounts[1] = body.optLong("twoRatingsCount", 0);
            app.ratingCounts[2] = body.optLong("threeRatingsCount", 0);
            app.ratingCounts[3] = body.optLong("fourRatingsCount", 0);
            app.ratingCounts[4] = body.optLong("fiveRatingsCount", 0);
            app.allRatingsCount = body.optLong("allRatingsCount", 0);
            return app.allRatingsCount > 0;
        } catch (Exception e) {
            Log.w(TAG, "Rating breakdown unavailable: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /** A small set of other public app summaries from the same developer. */
    private boolean loadDeveloperApps(AppInfo app) {
        if (app.publicCompanyId.isEmpty()) return false;
        try {
            JSONObject response = (JSONObject) client.request("GET", Urls.BACK
                    + "/applicationData/devs/" + Urls.encodePathSegment(app.publicCompanyId) + "/apps?limit=6", null);
            JSONObject body = response.optJSONObject("body");
            JSONArray elements = body == null ? null : body.optJSONArray("elements");
            if (elements == null) return false;
            for (int i = 0; i < elements.length(); i++) {
                JSONObject item = elements.optJSONObject(i);
                if (item == null || app.packageName.equals(item.optString("packageName", ""))) continue;
                AppInfo developerApp = AppInfo.fromDeveloperApp(item);
                if (!developerApp.packageName.isEmpty()) app.developerApps.add(developerApp);
            }
            return !app.developerApps.isEmpty();
        } catch (Exception e) {
            Log.w(TAG, "Developer apps unavailable: " + e.getClass().getSimpleName());
            return false;
        }
    }
}
