package ru.svobodny.catalog.util;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Signature normalization and SHA-256 helpers. */
public final class SignatureUtils {
    private SignatureUtils() { }

    public static List<String> normalizeSignatures(List<String> signatures) {
        List<String> values = new ArrayList<>();
        for (String signature : signatures) values.add(signature.toLowerCase(Locale.ROOT));
        Collections.sort(values);
        return values;
    }

    /** SHA-256 of the raw certificate bytes, lower-case hex. */
    public static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
            return hex.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Normalized signature list of an APK described by a PackageInfo. */
    public static List<String> packageInfoSignatures(PackageInfo packageInfo) {
        List<String> result = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 28 && packageInfo.signingInfo != null) {
            Signature[] certs = packageInfo.signingInfo.getApkContentsSigners();
            if (certs != null) for (Signature signature : certs) result.add(sha256(signature.toByteArray()));
        } else if (packageInfo.signatures != null) {
            for (Signature signature : packageInfo.signatures) result.add(sha256(signature.toByteArray()));
        }
        return normalizeSignatures(result);
    }

    /** Reads a raw JSON string array (null-safe). */
    public static List<String> stringList(JSONArray array) {
        List<String> values = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i, "").trim().toLowerCase(Locale.ROOT);
                if (!value.isEmpty()) values.add(value);
            }
        }
        return values;
    }

    /** SHA-256 certificate digests of an installed package, normalized; empty when not installed. */
    public static List<String> installedPackageSignatures(Context context, String packageName) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo info = Build.VERSION.SDK_INT >= 28
                    ? pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    : pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES);
            return packageInfoSignatures(info);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }
}
