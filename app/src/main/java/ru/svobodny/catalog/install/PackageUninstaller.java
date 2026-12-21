package ru.svobodny.catalog.install;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;

import ru.svobodny.catalog.InstallStatusReceiver;

/** Asks the system PackageInstaller to remove a package; the result comes back via {@link InstallStatusReceiver}. */
public final class PackageUninstaller {
    private static final String UNINSTALL_STATUS_ACTION = "ru.svobodny.catalog.UNINSTALL_STATUS";

    public static void uninstall(Activity activity, String packageName) {
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        // The data URI makes each package's Intent distinct (Intent.filterEquals compares data),
        // so a fixed request code cannot make two uninstall callbacks share one PendingIntent.
        Intent callback = new Intent(activity, InstallStatusReceiver.class)
                .setAction(UNINSTALL_STATUS_ACTION)
                .setData(Uri.parse("svobodny-uninstall:" + Uri.encode(packageName)));
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent pending = PendingIntent.getBroadcast(activity, 0, callback, flags);
        installer.uninstall(packageName, pending.getIntentSender());
    }
}
