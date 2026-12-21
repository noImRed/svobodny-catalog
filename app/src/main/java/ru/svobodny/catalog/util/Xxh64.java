package ru.svobodny.catalog.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Streaming XXH64 with seed 0. RuStore reports {@code fileInfo.hash} as the XXH64 of the
 * whole file, written as 16 lower-case hex digits (reverse-api v2.2 §6.2).
 */
public final class Xxh64 {
    private static final long P1 = 0x9E3779B185EBCA87L;
    private static final long P2 = 0xC2B2AE3D27D4EB4FL;
    private static final long P3 = 0x165667B19E3779F9L;
    private static final long P4 = 0x85EBCA77C2B2AE63L;
    private static final long P5 = 0x27D4EB2F165667C5L;

    private final long[] acc = new long[4];
    private final byte[] buffer = new byte[32];
    private int bufferLength;
    private long totalLength;
    private boolean longInput;

    public Xxh64() {
        acc[0] = P1 + P2;
        acc[1] = P2;
        acc[2] = 0;
        acc[3] = -P1;
    }

    public void update(byte[] data, int offset, int length) {
        totalLength += length;
        int end = offset + length;
        if (bufferLength > 0) {
            int fill = Math.min(32 - bufferLength, length);
            System.arraycopy(data, offset, buffer, bufferLength, fill);
            bufferLength += fill;
            offset += fill;
            if (bufferLength < 32) return;
            consumeStripe(buffer, 0);
            bufferLength = 0;
        }
        while (end - offset >= 32) {
            consumeStripe(data, offset);
            offset += 32;
        }
        if (offset < end) {
            System.arraycopy(data, offset, buffer, 0, end - offset);
            bufferLength = end - offset;
        }
    }

    private void consumeStripe(byte[] data, int offset) {
        longInput = true;
        for (int i = 0; i < 4; i++) acc[i] = round(acc[i], readLong(data, offset + 8 * i));
    }

    /** Final 64-bit hash of everything fed so far. The instance is consumed by this call. */
    public long digest() {
        long h;
        if (longInput) {
            h = Long.rotateLeft(acc[0], 1) + Long.rotateLeft(acc[1], 7)
                    + Long.rotateLeft(acc[2], 12) + Long.rotateLeft(acc[3], 18);
            for (int i = 0; i < 4; i++) h = mergeRound(h, acc[i]);
        } else {
            h = P5;
        }
        h += totalLength;
        int p = 0;
        while (bufferLength - p >= 8) {
            long k1 = round(0, readLong(buffer, p));
            h ^= k1;
            h = Long.rotateLeft(h, 27) * P1 + P4;
            p += 8;
        }
        if (bufferLength - p >= 4) {
            h ^= (readInt(buffer, p) & 0xffffffffL) * P1;
            h = Long.rotateLeft(h, 23) * P2 + P3;
            p += 4;
        }
        while (p < bufferLength) {
            h ^= (buffer[p] & 0xffL) * P5;
            h = Long.rotateLeft(h, 11) * P1;
            p++;
        }
        h ^= h >>> 33;
        h *= P2;
        h ^= h >>> 29;
        h *= P3;
        h ^= h >>> 32;
        return h;
    }

    /** Hex string of the hash of a whole file: 16 lower-case digits. */
    public static String hexOf(byte[] data) {
        Xxh64 hash = new Xxh64();
        hash.update(data, 0, data.length);
        return toHex(hash.digest());
    }

    /** Hex string of the hash of a file, read in chunks. */
    public static String hexOf(File file) throws IOException {
        Xxh64 hash = new Xxh64();
        byte[] chunk = new byte[64 * 1024];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(chunk)) != -1) hash.update(chunk, 0, n);
        }
        return toHex(hash.digest());
    }

    public static String toHex(long value) {
        return String.format(Locale.ROOT, "%016x", value);
    }

    private static long round(long accumulator, long input) {
        accumulator += input * P2;
        accumulator = Long.rotateLeft(accumulator, 31);
        return accumulator * P1;
    }

    private static long mergeRound(long accumulator, long value) {
        long v = round(0, value);
        accumulator ^= v;
        return accumulator * P1 + P4;
    }

    private static long readLong(byte[] b, int o) {
        return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16 | (b[o + 3] & 0xffL) << 24
                | (b[o + 4] & 0xffL) << 32 | (b[o + 5] & 0xffL) << 40 | (b[o + 6] & 0xffL) << 48
                | (b[o + 7] & 0xffL) << 56;
    }

    private static long readInt(byte[] b, int o) {
        return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16 | (b[o + 3] & 0xffL) << 24;
    }
}
