package ru.svobodny.catalog.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UrlsTest {
    @Test
    public void allowsOnlyHttpsRuStoreHosts() {
        assertTrue(Urls.isAllowedApiUrl("https://backapi-m.rustore.ru/applicationData/apps?query=x"));
        assertTrue(Urls.isAllowedApiUrl("https://api-m.rustore.ru/v2/showcase/popular/apps?limit=1"));
        assertTrue(Urls.isAllowedStaticUrl("https://static.rustore.ru/2026/12/2/e5/x.apk"));
        assertFalse(Urls.isAllowedApiUrl("http://api-m.rustore.ru/x"));
        assertFalse(Urls.isAllowedApiUrl("https://api-m.rustore.ru.evil.example/x"));
        assertFalse(Urls.isAllowedApiUrl("https://evil.example/?h=api-m.rustore.ru"));
        assertFalse(Urls.isAllowedStaticUrl("https://static.rustore.ru.evil.example/x.apk"));
        assertFalse(Urls.isAllowedStaticUrl("ftp://static.rustore.ru/x.apk"));
    }

    @Test
    public void encodesPathAndQueryWithPercentEscapes() {
        assertTrue(Urls.encodePathSegment("com.example app").contains("%20"));
        assertFalse(Urls.encodeQueryValue("a b").contains("+"));
        assertTrue(Urls.encodeQueryValue("a b").contains("%20"));
    }
}
