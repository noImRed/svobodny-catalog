package ru.svobodny.catalog.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.network.RuStoreClient;
import ru.svobodny.catalog.util.Urls;

/** Runs an explicit user search against the RuStore search endpoint. */
public final class SearchRepository {
    public interface Listener {
        void onSuccess(List<AppInfo> apps);
        void onError(Exception error);
    }

    private final RuStoreClient client;

    public SearchRepository(RuStoreClient client) {
        this.client = client;
    }

    public void search(String query, Listener listener) {
        try {
            String url = Urls.BACK + "/applicationData/apps?pageNumber=0&pageSize=30&query="
                    + URLEncoder.encode(query, StandardCharsets.UTF_8.name()) + "&ignoreSpellchecker=false";
            JSONObject response = (JSONObject) client.request("GET", url, null);
            JSONObject result = response.optJSONObject("body");
            if (result == null) throw new IOException("RuStore не вернул результаты поиска");
            JSONArray content = result.optJSONArray("content");
            if (content == null) throw new IOException("Ответ RuStore не содержит список приложений");
            List<AppInfo> apps = new ArrayList<>();
            for (int i = 0; i < content.length(); i++) {
                JSONObject item = content.optJSONObject(i);
                if (item != null) apps.add(AppInfo.fromSearch(item));
            }
            listener.onSuccess(apps);
        } catch (Exception e) {
            listener.onError(e);
        }
    }
}
