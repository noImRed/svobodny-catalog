package ru.svobodny.catalog.app;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import ru.svobodny.catalog.data.AppInfo;

public class SearchFilterTest {
    private static AppInfo app(String name, double price, double rating) {
        AppInfo app = new AppInfo();
        app.name = name;
        app.price = price;
        app.rating = rating;
        return app;
    }

    @Test
    public void freeAndRatingFiltersAreApplied() {
        List<AppInfo> apps = Arrays.asList(
                app("free-high", 0, 4.6),
                app("paid-high", 99, 4.9),
                app("free-low", 0, 3.1),
                app("free-unrated", 0, 0));
        assertEquals(3, SearchFilter.apply(apps, true, 0).size());
        assertEquals(1, SearchFilter.apply(apps, true, 4.0).size());
        assertEquals(4, SearchFilter.apply(apps, false, 0).size());
    }
}
