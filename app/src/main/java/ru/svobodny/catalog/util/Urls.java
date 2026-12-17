package ru.svobodny.catalog.util;

import java.net.URI;
import java.util.Locale;

/** Fixed endpoints and host allow-lists for the RuStore APIs. */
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
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme()) && host != null && uri.getUserInfo() == null
                    && (ALLOWED_HOST_MAIN.equalsIgnoreCase(host) || ALLOWED_HOST_BACK.equalsIgnoreCase(host));
        } catch (Exception ignored) {
            return false;
        }
    }

    /** True for an https URL on the CDN static hosts (icons and APK files). */
    public static boolean isAllowedStaticUrl(String url) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme()) && host != null && uri.getUserInfo() == null
                    && (ALLOWED_STATIC_HOST_MAIN.equalsIgnoreCase(host) || ALLOWED_STATIC_HOST_BACK.equalsIgnoreCase(host));
        } catch (Exception ignored) {
            return false;
        }
    }
}
