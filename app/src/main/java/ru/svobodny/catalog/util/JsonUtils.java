package ru.svobodny.catalog.util;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Null-safe helpers for reading JSON arrays and text fields. */
public final class JsonUtils {
    private JsonUtils() { }

    /**
     * Trimmed, non-empty strings of a JSON array. With {@code lowerCase} the values are
     * normalized for comparison (certificate digests, package names).
     */
    public static List<String> stringList(JSONArray array, boolean lowerCase) {
        List<String> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "").trim();
            if (lowerCase) value = value.toLowerCase(Locale.ROOT);
            if (value.isEmpty() || "null".equals(value)) continue;
            values.add(value);
        }
        return values;
    }

    /** Like {@link JSONObject#optString}, but a JSON null (or missing key) yields the fallback, not "null". */
    public static String text(JSONObject j, String key, String fallback) {
        if (j == null || j.isNull(key)) return fallback;
        String value = j.optString(key, fallback).trim();
        return value.equals("null") ? fallback : value;
    }

    /** Human-readable "label" of every object in the array. */
    public static List<String> labelList(JSONArray array) {
        List<String> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            String label = item == null ? "" : item.optString("label", "").trim();
            if (!label.isEmpty()) values.add(label);
        }
        return values;
    }
}
