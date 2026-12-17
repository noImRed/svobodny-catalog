package ru.svobodny.catalog.install;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.util.List;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.util.SignatureUtils;

/** Verifies a downloaded APK against the app card data before it can be installed. */
public final class ApkVerifier {
    public static void verify(File file, AppInfo expected, long responseVersion, PackageManager pm) throws Exception {
        // For archive files Android 9, 10 and the initial 13 release collect certificates only
        // under the legacy GET_SIGNATURES flag: GET_SIGNING_CERTIFICATES alone returns a
        // PackageInfo with null signingInfo and signatures. Both flags are accepted on every
        // version, and SigningInfo keeps the current signers when it is present.
        int signingFlags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_SIGNATURES
                : PackageManager.GET_SIGNATURES;
        PackageInfo archive = pm.getPackageArchiveInfo(file.getAbsolutePath(), signingFlags);
        if (archive == null || archive.applicationInfo == null) throw new IOException("Загруженный файл не является APK");
        if (!expected.packageName.equals(archive.packageName)) throw new IOException("Package name APK не совпадает с карточкой");
        long version = Build.VERSION.SDK_INT >= 28 ? archive.getLongVersionCode() : archive.versionCode;
        if (expected.versionCode > 0 && version != expected.versionCode) {
            throw new IOException("Версия APK не совпадает с карточкой");
        }
        if (responseVersion > 0 && version != responseVersion) throw new IOException("Версия APK не совпадает с ответом API");
        List<String> actualSignatures = SignatureUtils.packageInfoSignatures(archive);
        List<String> expectedSignatures = SignatureUtils.normalizeSignatures(expected.signatures);
        if (expectedSignatures.isEmpty() || actualSignatures.isEmpty() || !actualSignatures.equals(expectedSignatures)) {
            throw new IOException("Набор подписей APK отличается от данных карточки");
        }
    }
}
