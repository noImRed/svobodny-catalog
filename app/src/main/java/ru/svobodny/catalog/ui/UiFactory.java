package ru.svobodny.catalog.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.util.LruCache;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

import ru.svobodny.catalog.R;
import ru.svobodny.catalog.data.AppInfo;
import ru.svobodny.catalog.util.Urls;

/**
 * Lazy app-icon loading shared by the catalog, search and details screens.
 * Icons are fetched only for views that are actually on screen while the
 * activity is visible; nothing is preloaded.
 */
public final class UiFactory {
    private final android.app.Activity activity;
    private final Context context;
    private final ExecutorService executor;
    private final LruCache<String, Bitmap> iconCache = new LruCache<>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    };
    private final Set<HttpURLConnection> activeConnections = java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicBoolean activityVisible = new AtomicBoolean(true);

    public UiFactory(android.app.Activity activity, ExecutorService executor) {
        this.activity = activity;
        this.context = activity;
        this.executor = executor;
    }

    public void setActivityVisible(boolean visible) {
        activityVisible.set(visible);
        if (!visible) cancelActiveRequests();
    }

    /** Cancels every in-flight icon connection (navigation or teardown). */
    public void cancelActiveRequests() {
        for (HttpURLConnection connection : activeConnections) {
            try { connection.disconnect(); } catch (Exception ignored) { }
        }
        activeConnections.clear();
    }

    public ImageView iconView(AppInfo app, int sizeDp) {
        ImageView icon = imagePlaceholder(sizeDp, sizeDp, true);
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
        ImageView view = imagePlaceholder(widthDp, heightDp, false);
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

    private ImageView imagePlaceholder(int widthDp, int heightDp, boolean useLauncherIcon) {
        ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (useLauncherIcon) view.setImageDrawable(activity.getDrawable(R.drawable.ic_launcher));
        else view.setBackgroundColor(0xFFDDDDDD);
        int width = (int) (widthDp * context.getResources().getDisplayMetrics().density + 0.5f);
        int height = (int) (heightDp * context.getResources().getDisplayMetrics().density + 0.5f);
        view.setLayoutParams(new android.widget.LinearLayout.LayoutParams(width, height));
        return view;
    }

    /**
     * Loads a remote image only when its view is actually on screen and the
     * activity is visible; no preloading and no background fetches. When
     * {@code maxPixels} is positive the decoded bitmap is downsampled to stay
     * within that pixel budget (screenshots share the icon bitmap cache).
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
                executor.execute(() -> {
                    if (!activityVisible.get()) return;
                    try {
                        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                        if (!activityVisible.get()) {
                            c.disconnect();
                            return;
                        }
                        activeConnections.add(c);
                        c.setConnectTimeout(9000);
                        c.setReadTimeout(12000);
                        c.setInstanceFollowRedirects(false);
                        c.setRequestProperty("User-Agent", Urls.USER_AGENT);
                        try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                            byte[] buffer = new byte[8192];
                            int n;
                            while ((n = in.read(buffer)) != -1 && out.size() < 2_000_000) out.write(buffer, 0, n);
                            Bitmap bitmap = maxPixels > 0
                                    ? decodeBounded(out.toByteArray(), maxPixels)
                                    : BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size());
                            if (bitmap != null) {
                                iconCache.put(url, bitmap);
                                activity.runOnUiThread(() -> {
                                    if (activityVisible.get() && url.equals(icon.getTag()) && icon.isAttachedToWindow()) {
                                        icon.setImageBitmap(bitmap);
                                    }
                                });
                            }
                        } finally {
                            c.disconnect();
                            activeConnections.remove(c);
                        }
                    } catch (Exception ignored) {
                        // Keep the local placeholder; never disable certificate verification.
                    }
                });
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
