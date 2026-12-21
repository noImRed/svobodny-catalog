package ru.svobodny.catalog.util;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Fixed endpoints, host allow-lists and URL encoding for the RuStore APIs. */
public final class Urls {
    private Urls() { }

    public static final String BACK = "https://backapi-m.rustore.ru";
    public static final String SHOWCASE = "https://api-m.rustore.ru";
    public static final String USER_AGENT = "SvobodnyKatalog/1.0 Android";

    /**
     * Numeric store-client version header required by several backapi-m routes
     * (overallInfo, download-link); without it they answer 400 with an empty body
     * (reverse-api v2.2 §4.1, §5.3). Only the value verified live is used.
     */
    public static final String STORE_VERSION_CODE = "1114003";

    public static final String ALLOWED_HOST_MAIN = "api-m.rustore.ru";
    public static final String ALLOWED_HOST_BACK = "backapi-m.rustore.ru";
    public static final String ALLOWED_STATIC_HOST_MAIN = "static.rustore.ru";
    public static final String ALLOWED_STATIC_HOST_BACK = "static-m.rustore.ru";

    /** True for an https URL on the API hosts only (JSON traffic). */
    public static boolean isAllowedApiUrl(String url) {
        return isHttpsOnHosts(url, ALLOWED_HOST_MAIN, ALLOWED_HOST_BACK);
    }

    /** True for an https URL on the CDN static hosts (icons and APK files). */
    public static boolean isAllowedStaticUrl(String url) {
        return isHttpsOnHosts(url, ALLOWED_STATIC_HOST_MAIN, ALLOWED_STATIC_HOST_BACK);
    }

    private static boolean isHttpsOnHosts(String url, String... hosts) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null) return false;
            for (String allowed : hosts) {
                if (allowed.equalsIgnoreCase(host)) return true;
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Encodes a value for a URL path segment: spaces become %20, never '+'. */
    public static String encodePathSegment(String value) {
        return encode(value).replace("+", "%20");
    }

    /** Encodes a value for a query-string parameter; a literal + is sent as %2B. */
    public static String encodeQueryValue(String value) {
        return encode(value).replace("+", "%20");
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
