package ru.svobodny.catalog.util;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;

import org.junit.Test;

/** Reference values from the xxHash specification (seed 0). */
public class Xxh64Test {
    @Test
    public void emptyInput() {
        assertEquals("ef46db3751d8e999", Xxh64.hexOf(new byte[0]));
    }

    @Test
    public void shortInput() {
        assertEquals("44bc2cf5ad770999", Xxh64.hexOf("abc".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    public void incrementalMatchesOneShot() {
        byte[] data = new byte[1000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 31);
        Xxh64 whole = new Xxh64();
        whole.update(data, 0, data.length);
        Xxh64 parts = new Xxh64();
        parts.update(data, 0, 7);
        parts.update(data, 7, 993);
        assertEquals(whole.digest(), parts.digest());
    }
}
