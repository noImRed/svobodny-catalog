package ru.svobodny.catalog.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.util.Urls;

/**
 * Lazy image loading shared by the catalog, search, updates and details screens.
 * Images are fetched only for views that are on screen while the activity is visible.
 * Decoded bitmaps live in a memory cache; the encoded bytes are kept in a bounded disk
 * cache so that icons are not downloaded again when the screen is rebuilt.
 */
public final class UiFactory {
    private static final String TAG = "SvobodnyCatalog";
    private static final int MAX_IMAGE_BYTES = 2_000_000;
    private static final long DISK_CACHE_TRIM_ABOVE = 24L * 1024 * 1024;
    private static final long DISK_CACHE_TARGET = 16L * 1024 * 1024;
    private static final String DISK_CACHE_DIR = "images";

    private final android.app.Activity activity;
    private final Context context;
    private final ExecutorService imageExecutor;
    private final LruCache<String, Bitmap> iconCache = new LruCache<>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    };
    private final Set<HttpURLConnection> activeConnections = java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicBoolean activityVisible = new AtomicBoolean(true);
    /** URL -> views waiting for its bitmap; guarded by itself. */
    private final Map<String, List<WeakReference<ImageView>>> waiters = new HashMap<>();

    /**
     * @param imageExecutor a pool dedicated to images, separate from the API pool, so that
     *                      icons never delay requests or an APK download
     */
    public UiFactory(android.app.Activity activity, ExecutorService imageExecutor) {
        this.activity = activity;
        this.context = activity;
        this.imageExecutor = imageExecutor;
    }

    public void setActivityVisible(boolean visible) {
        activityVisible.set(visible);
        if (!visible) cancelActiveRequests();
    }

    /** Cancels every in-flight image connection (navigation or teardown). */
    public void cancelActiveRequests() {
        for (HttpURLConnection connection : activeConnections) {
            try { connection.disconnect(); } catch (Exception ignored) { }
        }
        activeConnections.clear();
    }

    public android.widget.ImageView iconView(AppInfo app, int sizeDp) {
        ImageView icon = imagePlaceholder(sizeDp, sizeDp);
        if (app.icon != null && !app.icon.isEmpty() && Urls.isAllowedStaticUrl(app.icon)) {
            Bitmap cached = iconCache.get(app.icon);
            if (cached != null) icon.setImageBitmap(cached);
            else {
                icon.setTag(app.icon);
                loadWhenVisible(icon, app.icon, 0);
            }
        }
        return icon;
    }

    /** A lazy-loaded screenshot tile with a neutral placeholder; large images are downsampled. */
    public ImageView screenshotView(String url, int widthDp, int heightDp) {
        ImageView view = imagePlaceholder(widthDp, heightDp);
        if (url != null && !url.isEmpty() && Urls.isAllowedStaticUrl(url)) {
            Bitmap cached = iconCache.get(url);
            if (cached != null) view.setImageBitmap(cached);
            else {
                view.setTag(url);
                loadWhenVisible(view, url, 1_200_000);
            }
        }
        return view;
    }

    /** Neutral grey tile shown until the image arrives (not the app's own launcher icon). */
    private ImageView imagePlaceholder(int widthDp, int heightDp) {
        ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setBackgroundColor(0xFFE3E7E5);
        int width = (int) (widthDp * context.getResources().getDisplayMetrics().density + 0.5f);
        int height = (int) (heightDp * context.getResources().getDisplayMetrics().density + 0.5f);
        view.setLayoutParams(new android.widget.LinearLayout.LayoutParams(width, height));
        return view;
    }

    /**
     * Loads a remote image only when its view is actually on screen and the activity is
     * visible. When {@code maxPixels} is positive the bitmap is downsampled to that budget.
     */
    private void loadWhenVisible(ImageView icon, String url, long maxPixels) {
        ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (!url.equals(icon.getTag())) {
                    remove();
                    return true;
                }
                Rect visible = new Rect();
                if (!icon.getGlobalVisibleRect(visible) || visible.isEmpty()) return true;
                remove();
                try {
                    requestImage(icon, url, maxPixels);
                } catch (RejectedExecutionException e) {
                    // The activity is shutting down; nothing to show.
                }
                return true;
            }

            private void remove() {
                ViewTreeObserver observer = icon.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnPreDrawListener(this);
            }
        };
        icon.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                ViewTreeObserver observer = icon.getViewTreeObserver();
                if (observer.isAlive()) observer.addOnPreDrawListener(listener);
            }

            @Override
            public void onViewDetachedFromWindow(View view) {
                ViewTreeObserver observer = icon.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnPreDrawListener(listener);
            }
        });
        if (icon.isAttachedToWindow()) {
            ViewTreeObserver observer = icon.getViewTreeObserver();
            if (observer.isAlive()) observer.addOnPreDrawListener(listener);
        }
    }

    /**
     * Queues one fetch per URL. A card redrawn while its image is still loading adds another
     * view to the waiting list instead of starting a second download.
     */
    private void requestImage(ImageView view, String url, long maxPixels) {
        boolean first;
        synchronized (waiters) {
            List<WeakReference<ImageView>> list = waiters.get(url);
            first = list == null;
            if (first) {
                list = new ArrayList<>();
                waiters.put(url, list);
            }
            list.add(new WeakReference<>(view));
        }
        if (!first) return;
        try {
            imageExecutor.execute(() -> fetchAndDeliver(url, maxPixels));
        } catch (RejectedExecutionException e) {
            // The activity is shutting down; nothing to show.
            synchronized (waiters) {
                waiters.remove(url);
            }
        }
    }

    /** Runs on the image pool: loads the bitmap and hands it to every view still waiting for it. */
    private void fetchAndDeliver(String url, long maxPixels) {
        Bitmap bitmap = null;
        if (activityVisible.get()) {
            try {
                bitmap = loadBitmap(url, maxPixels);
            } catch (Exception e) {
                // Keep the placeholder; certificate checks are never bypassed here.
                Log.w(TAG, "Image not loaded: " + e.getClass().getSimpleName());
            }
        }
        List<WeakReference<ImageView>> waiting;
        synchronized (waiters) {
            waiting = waiters.remove(url);
        }
        if (bitmap == null || waiting == null) return;
        iconCache.put(url, bitmap);
        Bitmap ready = bitmap;
        activity.runOnUiThread(() -> {
            if (!activityVisible.get()) return;
            for (WeakReference<ImageView> ref : waiting) {
                ImageView view = ref.get();
                if (view != null && url.equals(view.getTag()) && view.isAttachedToWindow()) {
                    view.setImageBitmap(ready);
                }
            }
        });
    }

    private Bitmap loadBitmap(String url, long maxPixels) throws IOException {
        File cached = diskFile(url);
        byte[] bytes = cached.isFile() ? readFile(cached) : null;
        if (bytes == null) {
            bytes = download(url);
            writeAtomically(cached, bytes);
            trimDiskCache();
        } else {
            cached.setLastModified(System.currentTimeMillis());
        }
        Bitmap bitmap = maxPixels > 0
                ? decodeBounded(bytes, maxPixels)
                : BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (bitmap == null && cached.isFile()) cached.delete(); // corrupt cache entry
        return bitmap;
    }

    private byte[] download(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        if (!activityVisible.get()) {
            connection.disconnect();
            throw new IOException("Activity is not visible");
        }
        activeConnections.add(connection);
        try {
            connection.setConnectTimeout(9000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", Urls.USER_AGENT);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("Image HTTP " + connection.getResponseCode());
            }
            long length = connection.getContentLengthLong();
            if (length > MAX_IMAGE_BYTES) throw new IOException("Image too large");
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    // A truncated image would decode to a broken bitmap; reject it instead.
                    if (out.size() > MAX_IMAGE_BYTES) throw new IOException("Image too large");
                }
                return out.toByteArray();
            }
        } finally {
            connection.disconnect();
            activeConnections.remove(connection);
        }
    }

    // ---- disk cache -----------------------------------------------------------

    private File diskFile(String url) {
        File dir = new File(context.getCacheDir(), DISK_CACHE_DIR);
        if (!dir.isDirectory()) dir.mkdirs();
        return new File(dir, sha256Hex(url));
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] readFile(File file) {
        try (InputStream in = new java.io.FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeAtomically(File target, byte[] bytes) throws IOException {
        File temp = new File(target.getParentFile(), target.getName() + ".part");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(bytes);
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            throw new IOException("Cannot store image");
        }
    }

    /** Keeps the image cache near {@link #DISK_CACHE_TARGET}, removing the least recently used files. */
    private void trimDiskCache() {
        File[] files = new File(context.getCacheDir(), DISK_CACHE_DIR).listFiles();
        if (files == null) return;
        long total = 0;
        for (File file : files) total += file.length();
        if (total <= DISK_CACHE_TRIM_ABOVE) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            if (total <= DISK_CACHE_TARGET) break;
            total -= file.length();
            file.delete();
        }
    }

    /** Decodes a large image with an inSampleSize that keeps it under the pixel budget. */
    private static Bitmap decodeBounded(byte[] bytes, long maxPixels) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        long pixels = (long) bounds.outWidth * bounds.outHeight;
        int sample = 1;
        while (pixels / ((long) sample * sample) > maxPixels) sample *= 2;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }
}
