package org.illustro.picore.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Tiny read-only HTTP host for registered packs: {@code GET /p/<sha1>.zip}. Only files registered through
 * {@link PiPacks} are reachable (by hash), nothing else on disk. Streams directly from disk with a small
 * transfer buffer so idle packs hold zero bytes in JVM heap.
 */
final class PackHttpServer {

    /** A thread is busy for one client's whole download, so a few slow ones must not make everybody else time out. */
    private static final int MIN_THREADS = 8;
    private static final int STREAM_BUFFER_BYTES = 16 * 1024;

    private final Logger log;
    private final Map<String, Path> files = new ConcurrentHashMap<>();
    private HttpServer server;
    private ExecutorService pool;
    private final AtomicInteger served = new AtomicInteger();

    PackHttpServer(Logger log) { this.log = log; }

    boolean start(String bind, int port, int threads) {
        try {
            server = HttpServer.create(new InetSocketAddress(bind == null || bind.isBlank() ? "0.0.0.0" : bind, port), 16);
            AtomicInteger n = new AtomicInteger();
            int size = Math.max(MIN_THREADS, threads);
            ThreadPoolExecutor workers = new ThreadPoolExecutor(size, size, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "PiCore-PackHttp-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            workers.allowCoreThreadTimeOut(true);        // idle: no threads at all
            pool = workers;
            server.setExecutor(pool);
            server.createContext("/p/", this::handle);
            server.start();
            return true;
        } catch (IOException | RuntimeException e) {
            log.warning("[Packs] HTTP host could not bind " + bind + ":" + port + " - " + e.getMessage());
            server = null;
            if (pool != null) pool.shutdownNow();
            pool = null;
            return false;
        }
    }

    boolean running() { return server != null; }

    int served() { return served.get(); }

    void put(String sha1, File zip) throws IOException {
        Path p = zip.toPath().toAbsolutePath().normalize();
        if (!Files.isRegularFile(p)) throw new IOException("not a file: " + zip);
        files.put(sha1.toLowerCase(Locale.ROOT), p);
    }

    void remove(String sha1) {
        if (sha1 != null) files.remove(sha1.toLowerCase(Locale.ROOT));
    }

    void stop() {
        if (server != null) server.stop(0);
        if (pool != null) pool.shutdownNow();
        files.clear();
        server = null;
        pool = null;
    }

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String method = ex.getRequestMethod();
            if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
                ex.sendResponseHeaders(405, -1);
                return;
            }
            String path = ex.getRequestURI().getPath();
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (name.endsWith(".zip")) name = name.substring(0, name.length() - 4);
            Path file = files.get(name.toLowerCase(Locale.ROOT));
            if (file == null || !Files.isRegularFile(file)) {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            long len = Files.size(file);
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.getResponseHeaders().set("Cache-Control", "public, max-age=31536000, immutable");
            if ("HEAD".equalsIgnoreCase(method)) {
                ex.sendResponseHeaders(200, -1);
                return;
            }
            ex.sendResponseHeaders(200, len);
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            try (InputStream in = Files.newInputStream(file); OutputStream out = ex.getResponseBody()) {
                for (int r; (r = in.read(buf)) > 0; ) {
                    out.write(buf, 0, r);
                }
            }
            served.incrementAndGet();
        }
    }
}
