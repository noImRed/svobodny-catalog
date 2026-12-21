package ru.svobodny.catalog.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;

import org.junit.Test;

public class StagedPackageTest {
    @Test
    public void stagedApksOfDifferentAppsAreIndependent() throws IOException {
        File a = File.createTempFile("catalog-a", ".apk");
        File b = File.createTempFile("catalog-b", ".apk");
        StagedPackage staged = new StagedPackage();
        staged.set(a, "ru.a", 1, 10, new ArrayList<>());
        staged.set(b, "ru.b", 2, 20, new ArrayList<>());

        // Clearing one app must not touch the other app's APK.
        staged.clear(1);
        assertFalse(a.exists());
        assertTrue(b.isFile());
        assertEquals("ru.b", staged.get(2).packageName);
        assertNull(staged.get(1).apk);
        assertEquals(1, staged.all().size());
        b.delete();
    }

    @Test
    public void takeDetachesWithoutDeleting() throws IOException {
        File a = File.createTempFile("catalog-a", ".apk");
        StagedPackage staged = new StagedPackage();
        staged.set(a, "ru.a", 1, 10, new ArrayList<>());
        StagedPackage.State taken = staged.take(1);
        assertTrue(a.isFile());
        assertNull(staged.get(1).apk);
        staged.set(taken.apk, taken.packageName, taken.appId, taken.versionCode, taken.signatures);
        assertEquals(a, staged.get(1).apk);
        a.delete();
    }
}
