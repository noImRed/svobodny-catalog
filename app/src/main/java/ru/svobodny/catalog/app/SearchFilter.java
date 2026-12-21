package ru.svobodny.catalog.app;

import java.util.ArrayList;
import java.util.List;

import ru.svobodny.catalog.data.AppInfo;

/**
 * Client-side filters for search results. The RuStore search filters (minRating,
 * paymentType) have no observable effect on the server (reverse-api v2.2 §16.2), so they
 * are applied here, to the results already on screen.
 */
public final class SearchFilter {
    private SearchFilter() { }

    /** @param minRating 0 disables the rating filter; otherwise apps below it are dropped */
    public static List<AppInfo> apply(List<AppInfo> apps, boolean freeOnly, double minRating) {
        List<AppInfo> result = new ArrayList<>();
        for (AppInfo app : apps) {
            if (freeOnly && app.price > 0) continue;
            if (minRating > 0 && app.rating < minRating) continue;
            result.add(app);
        }
        return result;
    }
}
