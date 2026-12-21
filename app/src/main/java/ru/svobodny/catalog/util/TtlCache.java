package ru.svobodny.catalog.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Small thread-safe LRU cache whose entries expire after a fixed time. */
public final class TtlCache<K, V> {
    private static final class Stamped<V> {
        final V value;
        final long storedAtMillis;

        Stamped(V value, long storedAtMillis) {
            this.value = value;
            this.storedAtMillis = storedAtMillis;
        }
    }

    private final int maxEntries;
    private final long ttlMillis;
    private final LongSupplier clockMillis;
    private final LinkedHashMap<K, Stamped<V>> entries;

    public TtlCache(int maxEntries, long ttlMillis) {
        this(maxEntries, ttlMillis, System::currentTimeMillis);
    }

    /** @param clockMillis time source in milliseconds (injectable for tests) */
    public TtlCache(int maxEntries, long ttlMillis, LongSupplier clockMillis) {
        this.maxEntries = maxEntries;
        this.ttlMillis = ttlMillis;
        this.clockMillis = clockMillis;
        this.entries = new LinkedHashMap<K, Stamped<V>>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, Stamped<V>> eldest) {
                return size() > TtlCache.this.maxEntries;
            }
        };
    }

    /** The cached value, or null when absent or expired. */
    public synchronized V get(K key) {
        Stamped<V> entry = entries.get(key);
        if (entry == null) return null;
        if (clockMillis.getAsLong() - entry.storedAtMillis > ttlMillis) {
            entries.remove(key);
            return null;
        }
        return entry.value;
    }

    public synchronized void put(K key, V value) {
        entries.put(key, new Stamped<>(value, clockMillis.getAsLong()));
    }

    public synchronized void clear() {
        entries.clear();
    }

    public synchronized int size() {
        return entries.size();
    }
}
