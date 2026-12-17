package ru.svobodny.catalog.install;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageInstaller.Session;
import android.content.pm.PackageInstaller.SessionParams;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.IntConsumer;

import ru.svobodny.catalog.InstallStatusReceiver;

/** Hands a verified APK to the system PackageInstaller (write → fsync → commit). */
public final class ApkInstaller {
    private static final String INSTALL_STATUS_ACTION = "ru.svobodny.catalog.INSTALL_STATUS";

    /**
     * Copies the staged APK into a full-install session and commits it.
     * Runs on a worker thread; the progress callback fires on that thread.
     * On failure the session is abandoned, {@link InstallStatusReceiver#recordResult}
     * stores the error and the exception is rethrown to the caller.
     */
    public static void install(Activity activity, File apk, String packageName,
                               IntConsumer onProgress) throws Exception {
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        int sessionId = -1;
        Exception failure = null;
        try {
            final long packageSize = apk.length();
            SessionParams params = new SessionParams(SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(packageName);
            params.setSize(packageSize);
            if (Build.VERSION.SDK_INT >= 33) params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE);
            sessionId = installer.createSession(params);
            try (Session session = installer.openSession(sessionId)) {
                // PackageInstaller rejects commit while any session file stream is open.
                try (InputStream in = new BufferedInputStream(new FileInputStream(apk));
                     OutputStream out = session.openWrite("base.apk", 0, packageSize)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    long written = 0;
                    while ((count = in.read(buffer)) != -1) {
                        out.write(buffer, 0, count);
                        written += count;
                        if (onProgress != null) onProgress.accept((int) Math.min(1000, written * 1000 / packageSize));
                    }
                    out.flush();
                    session.fsync(out);
                }

                // The input and output streams are closed before commit().
                InstallStatusReceiver.markInstallStarted(activity, packageName);
                Intent callback = new Intent(activity, InstallStatusReceiver.class).setAction(INSTALL_STATUS_ACTION);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                PendingIntent pending = PendingIntent.getBroadcast(activity, sessionId, callback, flags);
                session.commit(pending.getIntentSender());
            }
        } catch (Exception e) {
            failure = e;
        } finally {
            if (failure != null && sessionId >= 0) {
                try { installer.abandonSession(sessionId); } catch (Exception ignored) { }
            }
        }
        if (failure != null) {
            InstallStatusReceiver.recordResult(activity, packageName,
                    InstallStatusReceiver.STATUS_FAILURE, ru.svobodny.catalog.util.FormatUtils.safeError(failure));
            throw failure;
        }
    }
}
