package ru.svobodny.catalog.network;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import ru.svobodny.catalog.download.DownloadCancelledException;
import ru.svobodny.catalog.util.Urls;

/**
 * Small JSON-over-HTTPS client for the RuStore API hosts.
 * Tracks its connections so the caller can interrupt them (cancellation or teardown).
 */
public final class RuStoreClient {
    /** Cancellation probe for download jobs tied to a request. */
    public interface CancelCheck {
        boolean isCancelled(int job);
    }

    private final Set<HttpURLConnection> activeConnections = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Object publicGetLock = new Object();
    private long lastPublicGetCompletedAt;
    private boolean publicGetInFlight;
    /** The connection of the currently running download request, if any. */
    public volatile HttpURLConnection activeRequestConnection;

    /** Plain JSON request (catalog, search, details). */
    public Object request(String method, String url, JSONObject json) throws Exception {
        return request(method, url, json, -1, job -> false);
    }

    /**
     * Performs a JSON request; the result is the parsed JSON value.
     *
     * @param job     when &gt;= 0, ties the request to a cancellable download job
     *                (checked after the response code arrives) and exposes the
     *                connection through {@link #activeRequestConnection}.
     * @param cancel  probe for the download job
     */
    public Object request(String method, String url, JSONObject json, int job, CancelCheck cancel) throws Exception {
        if (!Urls.isAllowedApiUrl(url)) throw new IOException("Запрос направлен на неожиданный сервер");
        boolean publicGet = "GET".equalsIgnoreCase(method);
        if (publicGet) awaitPublicGetSlot();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            if (job >= 0) activeRequestConnection = connection;
            connection.setRequestMethod(method);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(18000);
            connection.setInstanceFollowRedirects(false);
            activeConnections.add(connection);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", Urls.USER_AGENT);
            connection.setRequestProperty("ruStoreVerCode", Urls.STORE_VERSION_CODE);
            if (json != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] payload = json.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
            }
            int status = connection.getResponseCode();
            if (job >= 0 && cancel.isCancelled(job)) throw new DownloadCancelledException();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (stream == null) throw new IllegalStateException("HTTP " + status);
            try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1 && out.size() < 6_000_000) out.write(buffer, 0, n);
                String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                if (status < 200 || status >= 300) throw new IllegalStateException("HTTP " + status + " " + text.substring(0, Math.min(140, text.length())));
                return new org.json.JSONTokener(text).nextValue();
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
                activeConnections.remove(connection);
                if (job >= 0 && activeRequestConnection == connection) activeRequestConnection = null;
            }
            if (publicGet) {
                synchronized (publicGetLock) {
                    lastPublicGetCompletedAt = System.currentTimeMillis();
                    publicGetInFlight = false;
                    publicGetLock.notifyAll();
                }
            }
        }
    }

    /** v2.2 §15.4 recommends one public GET at a time with at least 1 s idle. */
    private void awaitPublicGetSlot() throws InterruptedException {
        synchronized (publicGetLock) {
            while (true) {
                if (publicGetInFlight) {
                    publicGetLock.wait();
                    continue;
                }
                long idle = System.currentTimeMillis() - lastPublicGetCompletedAt;
                if (lastPublicGetCompletedAt > 0 && idle < 1000) {
                    publicGetLock.wait(1000 - idle);
                    continue;
                }
                publicGetInFlight = true;
                return;
            }
        }
    }

    /** Disconnects every in-flight connection (navigation or teardown). */
    public void cancelActiveRequests() {
        for (HttpURLConnection connection : activeConnections) {
            try { connection.disconnect(); } catch (Exception ignored) { }
        }
        activeConnections.clear();
    }
}
