package ru.svobodny.catalog.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class TtlCacheTest {
    @Test
    public void expiresAfterTtlAndEvictsLeastRecent() {
        long[] now = {0};
        TtlCache<String, String> cache = new TtlCache<>(2, 1000, () -> now[0]);
        cache.put("a", "1");
        cache.put("b", "2");
        cache.get("a");          // a becomes most recent
        cache.put("c", "3");     // evicts b
        assertNull(cache.get("b"));
        assertEquals("1", cache.get("a"));
        now[0] = 1001;
        assertNull(cache.get("a"));
        assertNull(cache.get("c"));
    }
}
