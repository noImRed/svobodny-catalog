package ru.svobodny.catalog.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.io.IOException;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.data.Shelf;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.util.Urls;

/** Loads the catalog: showcase sections plus full app details in one worker call. */
public final class CatalogRepository {
    public interface Listener {
        void onSuccess(Map<String, AppInfo> apps, List<Shelf> shelves);
        void onError(Exception error);
    }

    private final RuStoreClient client;

    public CatalogRepository(RuStoreClient client) {
        this.client = client;
    }

    public void load(Listener listener) {
        try {
            JSONObject response = (JSONObject) client.request("GET",
                    Urls.SHOWCASE + "/v5/showcase/sections/APPS?limit=20", null);
            JSONObject payload = response.optJSONObject("body");
            if (payload == null) throw new IOException("RuStore не вернул подборки каталога");
            JSONArray elements = payload.optJSONArray("elements");
            if (elements == null) throw new IOException("Ответ RuStore не содержит подборки");
            List<Shelf> shelves = parseShelves(elements);

            LinkedHashMap<String, JSONObject> uniqueApps = new LinkedHashMap<>();
            for (Shelf shelf : shelves) {
                for (JSONObject app : shelf.apps) {
                    String pkg = app.optString("packageName", "");
                    if (!pkg.isEmpty() && uniqueApps.size() < 48) uniqueApps.put(pkg, app);
                }
            }
            JSONArray details = (JSONArray) client.request("POST", Urls.BACK + "/v2/showcase/store-app",
                    new JSONObject().put("packageNames", new JSONArray(uniqueApps.keySet())));
            Map<String, AppInfo> appMap = new LinkedHashMap<>();
            for (int i = 0; i < details.length(); i++) {
                JSONObject item = details.optJSONObject(i);
                if (item != null) appMap.put(item.optString("packageName"), AppInfo.fromDetails(item));
            }
            for (Map.Entry<String, JSONObject> entry : uniqueApps.entrySet()) {
                if (!appMap.containsKey(entry.getKey())) appMap.put(entry.getKey(), AppInfo.fromShowcase(entry.getValue()));
            }
            listener.onSuccess(appMap, shelves);
        } catch (Exception e) {
            listener.onError(e);
        }
    }

    private List<Shelf> parseShelves(JSONArray elements) {
        List<Shelf> shelves = new java.util.ArrayList<>();
        for (int i = 0; i < elements.length(); i++) {
            JSONObject selection = elements.optJSONObject(i) == null ? null : elements.optJSONObject(i).optJSONObject("selection");
            if (selection == null) continue; // Ad placements are intentionally not rendered.
            JSONObject content = selection.optJSONObject("content");
            if (content == null || !"APPS".equals(content.optString("type"))) continue;
            String displayType = selection.optString("displayType", "GRID");
            if (!displayType.equals("GRID") && !displayType.equals("RAIL") && !displayType.equals("MASSIF")) continue;
            JSONArray appInfo = content.optJSONArray("appInfo");
            if (appInfo == null) continue;
            Shelf shelf = new Shelf();
            shelf.title = textField(selection.opt("title"));
            shelf.subtitle = textField(selection.opt("subtitle"));
            shelf.rail = displayType.equals("RAIL") || displayType.equals("MASSIF");
            for (int j = 0; j < appInfo.length() && shelf.apps.size() < 10; j++) {
                JSONObject app = appInfo.optJSONObject(j);
                if (app != null && !app.optString("packageName", "").isEmpty()) shelf.apps.add(app);
            }
            if (!shelf.apps.isEmpty()) shelves.add(shelf);
        }
        return shelves;
    }

    private String textField(Object value) {
        if (value == null || value == JSONObject.NULL) return "";
        if (value instanceof JSONObject) return ((JSONObject) value).optString("value", "").trim();
        return value.toString().trim();
    }
}
