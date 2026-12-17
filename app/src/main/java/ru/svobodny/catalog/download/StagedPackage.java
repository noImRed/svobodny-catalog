package ru.svobodny.catalog.download;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.util.SignatureUtils;

/**
 * Synchronized holder of the staged (downloaded and verified) APK.
 * {@link #take()} detaches the current state without deleting the file, so a
 * failed download can hand it back via {@link #set}.
 */
public final class StagedPackage {
    public static final class State {
        public final File apk;
        public final String packageName;
        public final long appId;
        public final long versionCode;
        public final List<String> signatures;

        State(File apk, String packageName, long appId, long versionCode, List<String> signatures) {
            this.apk = apk;
            this.packageName = packageName;
            this.appId = appId;
            this.versionCode = versionCode;
            this.signatures = signatures;
        }
    }

    private static final State EMPTY = new State(null, null, 0, 0, new ArrayList<>());

    private State current = EMPTY;

    public synchronized State get() {
        return current;
    }

    /** Detaches the current state; the old APK file is NOT deleted. */
    public synchronized State take() {
        State state = current;
        current = EMPTY;
        return state;
    }

    public synchronized void set(File apk, String packageName, long appId, long versionCode,
                                 List<String> signatures) {
        current = new State(apk, packageName, appId, versionCode,
                signatures == null ? new ArrayList<>() : signatures);
    }

    /** Deletes the staged APK file (if any) and resets the state. */
    public synchronized void clear() {
        if (current.apk != null) current.apk.delete();
        current = EMPTY;
    }

    /** True when the stored APK still matches the given card data. */
    public synchronized boolean matches(AppInfo app) {
        State s = current;
        return s.apk != null && s.apk.isFile()
                && app.packageName.equals(s.packageName)
                && app.appId == s.appId
                && (app.versionCode <= 0 || app.versionCode == s.versionCode)
                && (app.signatures.isEmpty() || SignatureUtils.normalizeSignatures(app.signatures).equals(s.signatures));
    }
}
