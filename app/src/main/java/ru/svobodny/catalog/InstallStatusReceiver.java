package ru.svobodny.catalog;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

import java.io.File;

/** Receives the explicit PackageInstaller session result and keeps the last install state. */
public final class InstallStatusReceiver extends BroadcastReceiver {
    public static final String INSTALL_STATUS_ACTION = "ru.svobodny.catalog.INSTALL_STATUS";
    public static final String UNINSTALL_STATUS_ACTION = "ru.svobodny.catalog.UNINSTALL_STATUS";
    public static final String INSTALL_RESULT_ACTION = "ru.svobodny.catalog.INSTALL_RESULT";
    public static final String PREFS = "install_result";
    public static final String KEY_STATUS = "status";
    public static final String KEY_PACKAGE = "package";
    public static final String KEY_MESSAGE = "message";
    public static final String KEY_VERSION = "version";
    public static final int STATUS_WAITING = 1;
    public static final int STATUS_SUCCESS = 2;
    public static final int STATUS_FAILURE = 3;

    private static final String TAG = "SvobodnyCatalog";

    /** An install that was handed to Android and has no result yet. */
    public static final class Pending {
        public final String packageName;
        public final long versionCode;

        Pending(String packageName, long versionCode) {
            this.packageName = packageName;
            this.versionCode = versionCode;
        }
    }

    public static void markInstallStarted(Context context, String packageName, long versionCode) {
        prefs(context).edit()
                .putInt(KEY_STATUS, STATUS_WAITING)
                .putString(KEY_PACKAGE, packageName)
                .putLong(KEY_VERSION, versionCode)
                .remove(KEY_MESSAGE)
                .apply();
    }

    /** The waiting install recorded in preferences, or null when none is waiting. */
    public static Pending pendingInstall(Context context) {
        SharedPreferences preferences = prefs(context);
        if (preferences.getInt(KEY_STATUS, 0) != STATUS_WAITING) return null;
        String packageName = preferences.getString(KEY_PACKAGE, "");
        if (packageName.isEmpty()) return null;
        return new Pending(packageName, preferences.getLong(KEY_VERSION, 0));
    }

    public static void clearInstallResult(Context context) {
        prefs(context).edit().clear().apply();
    }

    public static void recordResult(Context context, int status, String message) {
        prefs(context).edit()
                .putInt(KEY_STATUS, status)
                .putString(KEY_MESSAGE, message == null ? "" : message)
                .apply();
        broadcastResult(context);
    }

    public static void recordResult(Context context, String packageName, int status, String message) {
        prefs(context).edit()
                .putInt(KEY_STATUS, status)
                .putString(KEY_PACKAGE, packageName == null ? "" : packageName)
                .putString(KEY_MESSAGE, message == null ? "" : message)
                .apply();
        broadcastResult(context);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void broadcastResult(Context context) {
        Intent update = new Intent(INSTALL_RESULT_ACTION).setPackage(context.getPackageName());
        context.sendBroadcast(update);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        if (UNINSTALL_STATUS_ACTION.equals(intent.getAction())) {
            handleUninstallStatus(context, intent);
            return;
        }
        if (!INSTALL_STATUS_ACTION.equals(intent.getAction())) return;

        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            recordResult(context, STATUS_WAITING, "");
            startConfirmation(context, intent);
            return;
        }

        cleanupCache(context);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            recordResult(context, STATUS_SUCCESS, "");
            Toast.makeText(context, "Установка завершена", Toast.LENGTH_LONG).show();
        } else {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            recordResult(context, STATUS_FAILURE, message);
            Toast.makeText(context, "Установка не выполнена: " + (message == null ? "ошибка Android" : message),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void handleUninstallStatus(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            startConfirmation(context, intent);
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context, "Приложение удалено", Toast.LENGTH_LONG).show();
        } else {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Toast.makeText(context, "Удаление не выполнено: " + (message == null ? "ошибка Android" : message),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void startConfirmation(Context context, Intent intent) {
        Intent confirmation;
        if (Build.VERSION.SDK_INT >= 33) {
            confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        } else {
            //noinspection deprecation
            confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
        }
        if (confirmation == null) return;
        confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(confirmation);
        } catch (Exception e) {
            Log.w(TAG, "Cannot open system installer confirmation", e);
            Toast.makeText(context, "Не удалось открыть подтверждение Android", Toast.LENGTH_LONG).show();
        }
    }

    private void cleanupCache(Context context) {
        File[] files = context.getCacheDir().listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.getName().startsWith("catalog-install-") && file.getName().endsWith(".apk")) file.delete();
        }
    }
}
