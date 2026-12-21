package ru.svobodny.catalog.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.util.Urls;

/** Parses byte-for-byte responses captured from the live RuStore API (analysis/live). */
public class FixtureParsingTest {
    private static String fixture(String name) throws IOException {
        try (InputStream in = FixtureParsingTest.class.getResourceAsStream("/fixtures/" + name)) {
            assertNotNull("missing fixture " + name, in);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void overallInfoCardParses() throws Exception {
        JSONObject body = new JSONObject(fixture("details-vk.body")).getJSONObject("body");
        AppInfo app = AppInfo.fromOverallInfo(body);
        assertEquals("com.vkontakte.android", app.packageName);
        assertEquals(317631L, app.appId);
        assertTrue(app.name.startsWith("ВКонтакте"));
        assertFalse(app.signatures.isEmpty());
    }

    @Test
    public void searchResultsParse() throws Exception {
        JSONArray content = new JSONObject(fixture("search-minRating-4.body"))
                .getJSONObject("body").getJSONArray("content");
        assertEquals(10, content.length());
        for (int i = 0; i < content.length(); i++) {
            AppInfo app = AppInfo.fromSearch(content.getJSONObject(i));
            assertFalse("empty package at " + i, app.packageName.isEmpty());
            assertTrue("bad appId at " + i, app.appId > 0);
        }
    }

    @Test
    public void popularShowcaseIdsParse() throws Exception {
        JSONArray apps = new JSONObject(fixture("popular.body")).getJSONArray("apps");
        assertEquals(1, apps.length());
        JSONObject first = apps.getJSONObject(0);
        assertEquals("ru.oneme.app", first.getString("packageName"));
        assertTrue(first.getLong("appId") > 0);
    }

    @Test
    public void downloadLinksHaveHttpsStaticUrlsAndHashes() throws Exception {
        JSONObject body = new JSONObject(fixture("download-v5-vk-baseline.body"));
        JSONArray downloads = body.getJSONArray("downloads");
        assertTrue(downloads.length() > 0);
        for (int i = 0; i < downloads.length(); i++) {
            JSONObject fileInfo = downloads.getJSONObject(i).getJSONObject("fileInfo");
            String url = fileInfo.getString("url");
            assertTrue("url not on allowlist: " + url, Urls.isAllowedStaticUrl(url));
            assertTrue(fileInfo.getLong("size") > 0);
            assertTrue(fileInfo.getString("hash").matches("[0-9a-f]{16}"));
        }
    }

    @Test
    public void reviewSummariesAreJson() throws Exception {
        JSONObject summary = new JSONObject(fixture("review-summaries.body"));
        assertNotNull(summary);
        List<String> keys = new java.util.ArrayList<>();
        summary.keys().forEachRemaining(keys::add);
        assertFalse(keys.isEmpty());
    }
}
