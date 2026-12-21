package ru.svobodny.catalog.download;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.UnknownHostException;

import org.junit.Test;

public class ApkDownloaderKeepsPartialTest {
    @Test
    public void offlineLinkRequestKeepsPartial() {
        // Resuming while offline fails in the link request, before any transfer starts.
        assertTrue(ApkDownloader.keepsPartial(new UnknownHostException("backapi-m.rustore.ru"), false));
        assertTrue(ApkDownloader.keepsPartial(new IOException("timeout"), false));
    }

    @Test
    public void interruptedTransferKeepsPartial() {
        assertTrue(ApkDownloader.keepsPartial(
                new ApkDownloader.TransferInterruptedException("Соединение прервано", null), true));
    }

    @Test
    public void verificationFailureDropsPartial() {
        assertFalse(ApkDownloader.keepsPartial(new IOException("hash mismatch"), true));
    }

    @Test
    public void nonIoErrorDropsPartial() {
        assertFalse(ApkDownloader.keepsPartial(new IllegalStateException("bad state"), false));
    }
}
