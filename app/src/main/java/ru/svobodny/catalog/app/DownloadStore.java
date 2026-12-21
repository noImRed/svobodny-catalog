package ru.svobodny.catalog.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Remembers unfinished downloads and verified APKs across app restarts. There is one entry per
 * (kind, app): an app can have a paused partial file and a ready APK, and several apps can keep
 * their own entries at the same time. An entry older than {@link #MAX_AGE_MS} is dropped together
 * with its file.
 */
public final class DownloadStore {
    public static final long MAX_AGE_MS = 24L * 60 * 60 * 1000;
    public static final String KIND_PARTIAL = "partial";
    public static final String KIND_READY = "ready";

    private static final String PREFS = "download_store";
    private static final String KEY = "entries";

    public static final class Entry {
        public final String kind;
        public final String packageName;
        public final long appId;
        /** versionCode of the catalog card when the download started (0 if unknown). */
        public final long catalogVersionCode;
        /** versionCode of the APK itself, from the download link. */
        public final long stagedVersionCode;
        public final long expectedSize;
        public final String filePath;
        public final long savedAt;
        public final List<String> signatures;

        public Entry(String kind, String packageName, long appId, long catalogVersionCode, long stagedVersionCode,
                     long expectedSize, String filePath, long savedAt, List<String> signatures) {
            this.kind = kind;
            this.packageName = packageName;
            this.appId = appId;
            this.catalogVersionCode = catalogVersionCode;
            this.stagedVersionCode = stagedVersionCode;
            this.expectedSize = expectedSize;
            this.filePath = filePath;
            this.savedAt = savedAt;
            this.signatures = signatures == null ? new ArrayList<>() : signatures;
        }

        boolean sameSlot(String otherKind, long otherAppId) {
            return kind.equals(otherKind) && appId == otherAppId;
        }
    }

    private DownloadStore() { }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** All stored entries; unreadable records are skipped. */
    public static synchronized List<Entry> loadAll(Context context) {
        List<Entry> entries = new ArrayList<>();
        String raw = prefs(context).getString(KEY, null);
        if (raw == null) return entries;
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject json = array.optJSONObject(i);
                if (json == null) continue;
                try {
                    entries.add(fromJson(json));
                } catch (JSONException ignored) {
                    // a damaged record is dropped on the next write
                }
            }
        } catch (JSONException e) {
            prefs(context).edit().remove(KEY).apply();
        }
        return entries;
    }

    /** Stores the entry, replacing the earlier one of the same kind and app. */
    public static synchronized void save(Context context, Entry entry) {
        List<Entry> entries = loadAll(context);
        entries.removeIf(e -> e.sameSlot(entry.kind, entry.appId));
        entries.add(entry);
        writeAll(context, entries);
    }

    /** Forgets the entry of one kind for one app (the file is handled by the caller). */
    public static synchronized void remove(Context context, String kind, long appId) {
        List<Entry> entries = loadAll(context);
        if (entries.removeIf(e -> e.sameSlot(kind, appId))) writeAll(context, entries);
    }

    public static boolean isExpired(Entry entry, long nowMillis) {
        return nowMillis - entry.savedAt > MAX_AGE_MS;
    }

    private static void writeAll(Context context, List<Entry> entries) {
        JSONArray array = new JSONArray();
        try {
            for (Entry entry : entries) {
                JSONArray signatures = new JSONArray();
                for (String signature : entry.signatures) signatures.put(signature);
                array.put(new JSONObject()
                        .put("kind", entry.kind)
                        .put("packageName", entry.packageName)
                        .put("appId", entry.appId)
                        .put("catalogVersionCode", entry.catalogVersionCode)
                        .put("stagedVersionCode", entry.stagedVersionCode)
                        .put("expectedSize", entry.expectedSize)
                        .put("filePath", entry.filePath)
                        .put("savedAt", entry.savedAt)
                        .put("signatures", signatures));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        prefs(context).edit().putString(KEY, array.toString()).apply();
    }

    private static Entry fromJson(JSONObject json) throws JSONException {
        List<String> signatures = new ArrayList<>();
        JSONArray array = json.optJSONArray("signatures");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) signatures.add(array.optString(i));
        }
        return new Entry(json.getString("kind"), json.getString("packageName"), json.getLong("appId"),
                json.optLong("catalogVersionCode", 0), json.optLong("stagedVersionCode", 0),
                json.optLong("expectedSize", 0), json.getString("filePath"), json.getLong("savedAt"),
                signatures);
    }
}
