package ru.svobodny.catalog.util;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

/** Lookups of installed packages on the device. */
public final class PackageUtils {
    private PackageUtils() { }

    /** Installed package info, or null when the package is not installed. */
    public static PackageInfo installedPackage(PackageManager pm, String packageName) {
        try {
            return pm.getPackageInfo(packageName, 0);
        } catch (Exception e) {
            return null;
        }
    }

    public static long versionCodeOf(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    /** The installed versionName, or the versionCode when the name is missing. */
    public static String versionLabelOf(PackageInfo info) {
        if (info.versionName == null || info.versionName.isEmpty()) return String.valueOf(versionCodeOf(info));
        return info.versionName;
    }
}
