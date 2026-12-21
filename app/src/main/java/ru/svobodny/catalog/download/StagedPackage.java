package ru.svobodny.catalog.download;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.util.SignatureUtils;

/**
 * Synchronized holder of downloaded and verified APKs, one per app (keyed by appId). Leaving
 * one app's card or downloading another app never touches another app's APK.
 * {@link #take(long)} detaches the state without deleting the file, so a failed download can
 * hand it back via {@link #set}.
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

    private final Map<Long, State> current = new HashMap<>();

    public synchronized State get(long appId) {
        State state = current.get(appId);
        return state == null ? EMPTY : state;
    }

    /** Every staged APK, for orphan cleanup. */
    public synchronized List<State> all() {
        return new ArrayList<>(current.values());
    }

    /** Detaches the state of one app; the old APK file is NOT deleted. */
    public synchronized State take(long appId) {
        State state = current.remove(appId);
        return state == null ? EMPTY : state;
    }

    public synchronized void set(File apk, String packageName, long appId, long versionCode,
                                 List<String> signatures) {
        current.put(appId, new State(apk, packageName, appId, versionCode,
                signatures == null ? new ArrayList<>() : signatures));
    }

    /** Deletes the staged APK file of one app (if any) and forgets it. */
    public synchronized void clear(long appId) {
        State state = current.remove(appId);
        if (state != null && state.apk != null) state.apk.delete();
    }

    /** True when the stored APK of this app still matches the given card data. */
    public synchronized boolean matches(AppInfo app) {
        State s = current.get(app.appId);
        return s != null && s.apk != null && s.apk.isFile()
                && app.packageName.equals(s.packageName)
                && (app.versionCode <= 0 || app.versionCode == s.versionCode)
                && (app.signatures.isEmpty() || SignatureUtils.normalizeSignatures(app.signatures).equals(s.signatures));
    }
}
