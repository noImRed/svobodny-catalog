package ru.svobodny.catalog.download;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Reproduces the reported bug: a download that breaks off must keep its bytes, and the next
 * attempt must continue from them with a Range request instead of starting over.
 *
 * <p>A minimal HTTP server on a plain socket is used, because the Android unit-test classpath
 * does not expose {@code com.sun.net.httpserver}.
 */
public class ApkDownloaderResumeTest {
    private static final int SIZE = 100_000;
    /** Bytes the broken server sends before cutting the connection. */
    private static final int CHUNK = 30_000;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private ServerSocket serverSocket;
    private Thread serverThread;
    private byte[] body;
    private volatile boolean breaking;
    private final List<String> ranges = new ArrayList<>();

    @Before
    public void startServer() throws IOException {
        body = new byte[SIZE];
        new Random(42).nextBytes(body);
        serverSocket = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        serverThread = new Thread(() -> {
            while (!serverSocket.isClosed()) {
                try (Socket socket = serverSocket.accept()) {
                    serve(socket);
                } catch (IOException e) {
                    // socket closed by the test or a client that went away
                }
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();
    }

    @After
    public void stopServer() throws IOException {
        serverSocket.close();
    }

    private void serve(Socket socket) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        String range = null;
        for (String line = in.readLine(); line != null && !line.isEmpty(); line = in.readLine()) {
            if (line.regionMatches(true, 0, "Range:", 0, 6)) range = line.substring(6).trim();
        }
        int from = range == null ? 0 : Integer.parseInt(range.replace("bytes=", "").replace("-", ""));
        synchronized (ranges) {
            ranges.add(range == null ? "" : range);
        }
        int remaining = body.length - from;
        StringBuilder head = new StringBuilder();
        head.append(from > 0 ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        if (from > 0) {
            head.append("Content-Range: bytes ").append(from).append('-').append(body.length - 1)
                    .append('/').append(body.length).append("\r\n");
        }
        head.append("Content-Length: ").append(remaining).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        OutputStream out = socket.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        int send = breaking ? Math.min(CHUNK, remaining) : remaining;
        out.write(body, from, send);
        out.flush();
        // when breaking, the connection closes here with the body incomplete
    }

    @Test
    public void interruptedDownloadKeepsBytesAndResumesFromThem() throws Exception {
        File dir = folder.newFolder("cache");
        String url = "http://127.0.0.1:" + serverSocket.getLocalPort() + "/app.apk";
        ApkDownloader downloader = new ApkDownloader(dir, () -> false, (received, total) -> { }, uri -> { });
        File partial = new File(dir, "catalog-install-1-" + SIZE + ".part");

        // First call: every attempt is cut off after CHUNK bytes, so the call fails...
        breaking = true;
        try {
            downloader.download(url, SIZE, partial);
            fail("a broken connection must fail the call");
        } catch (ApkDownloader.TransferInterruptedException expected) {
            // expected: the failure is resumable
        }
        // ...but the bytes stay on disk (three attempts of CHUNK each).
        assertEquals(3L * CHUNK, partial.length());

        // Second call (the user presses Continue): resumes from the kept bytes.
        breaking = false;
        synchronized (ranges) {
            ranges.clear();
        }
        File done = downloader.download(url, SIZE, partial);

        assertEquals("catalog-install-1-" + SIZE + ".apk", done.getName());
        assertArrayEquals(body, Files.readAllBytes(done.toPath()));
        synchronized (ranges) {
            assertEquals("bytes=" + (3 * CHUNK) + "-", ranges.get(0));
        }
    }
}
