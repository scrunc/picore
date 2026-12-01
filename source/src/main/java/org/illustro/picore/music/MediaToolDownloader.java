package org.illustro.picore.music;

import org.bukkit.plugin.java.JavaPlugin;
import org.illustro.picore.audio.MediaTools;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Automatically fetches missing YouTube/audio runtime binaries ({@code ffmpeg}, {@code yt-dlp}, and
 * {@code deno} for YouTube JS challenge solving) from their official GitHub releases into PiCore's
 * shared {@code bin/} directory.
 */
public final class MediaToolDownloader {

    private static final String YTDLP_BASE = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
    private static final String FFMPEG_BASE = "https://github.com/eugeneware/ffmpeg-static/releases/latest/download/";
    private static final String DENO_BASE = "https://github.com/denoland/deno/releases/latest/download/";

    private final JavaPlugin plugin;
    private final MediaTools media;
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    private CompletableFuture<String> inFlight;

    public MediaToolDownloader(JavaPlugin plugin, MediaTools media) {
        this.plugin = plugin;
        this.media = media;
    }

    public File binDir() {
        String cfg = plugin.getConfig().getString("music.bin-dir");
        if (cfg != null && !cfg.isBlank()) return new File(cfg);
        return media != null ? media.binDir() : new File(plugin.getDataFolder(), "bin");
    }

    public File denoBin() {
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        File dir = binDir();
        File f = new File(dir, win ? "deno.exe" : "deno");
        if (!f.isFile() && !win) {
            File exe = new File(dir, "deno.exe");
            if (exe.isFile()) return exe;
        }
        return f;
    }

    public boolean missingAny(File ffmpeg, File ytdlp) {
        return !ffmpeg.isFile() || !ytdlp.isFile() || !denoBin().isFile();
    }

    /**
     * Ensure {@code ffmpeg}, {@code yt-dlp}, and {@code deno} exist in {@link #binDir()}, downloading any
     * missing binary from GitHub asynchronously. Coalesces concurrent calls; completes with {@code null} on
     * success or an error message on failure.
     */
    public synchronized CompletableFuture<String> ensureAsync(File ffmpegTarget, File ytdlpTarget, Consumer<String> progress) {
        if (!missingAny(ffmpegTarget, ytdlpTarget)) {
            return CompletableFuture.completedFuture(null);
        }
        if (inFlight != null && !inFlight.isDone()) {
            return inFlight;
        }
        CompletableFuture<String> future = new CompletableFuture<>();
        inFlight = future;
        Thread t = new Thread(() -> {
            try {
                String err = downloadMissing(ffmpegTarget, ytdlpTarget, progress);
                future.complete(err);
            } catch (Throwable e) {
                future.complete(String.valueOf(e.getMessage()));
            }
        }, "picore-media-tools-dl");
        t.setDaemon(true);
        t.start();
        return future;
    }

    private String downloadMissing(File ffmpegTarget, File ytdlpTarget, Consumer<String> progress) {
        Platform plat = detectPlatform();
        if (plat == null) {
            return "Unsupported OS/architecture for auto-download ("
                    + System.getProperty("os.name") + " / " + System.getProperty("os.arch") + ").";
        }
        File dir = binDir();
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();

        List<String> errors = new ArrayList<>();
        if (!ffmpegTarget.isFile()) {
            notify(progress, "Downloading ffmpeg from GitHub (" + plat.ffmpegAsset + ")…");
            try {
                downloadGzip(FFMPEG_BASE + plat.ffmpegAsset, ffmpegTarget);
                makeExec(ffmpegTarget);
                notify(progress, "Installed ffmpeg -> " + ffmpegTarget.getPath());
            } catch (Exception e) {
                errors.add("ffmpeg: " + e.getMessage());
            }
        }
        if (!ytdlpTarget.isFile()) {
            notify(progress, "Downloading yt-dlp from GitHub (" + plat.ytdlpAsset + ")…");
            try {
                downloadRaw(YTDLP_BASE + plat.ytdlpAsset, ytdlpTarget);
                makeExec(ytdlpTarget);
                notify(progress, "Installed yt-dlp -> " + ytdlpTarget.getPath());
            } catch (Exception e) {
                errors.add("yt-dlp: " + e.getMessage());
            }
        }
        File denoTarget = denoBin();
        if (!denoTarget.isFile()) {
            notify(progress, "Downloading deno from GitHub (" + plat.denoAsset + ")…");
            try {
                String entryName = plat.windows ? "deno.exe" : "deno";
                downloadZipEntry(DENO_BASE + plat.denoAsset, entryName, denoTarget);
                makeExec(denoTarget);
                notify(progress, "Installed deno -> " + denoTarget.getPath());
            } catch (Exception e) {
                errors.add("deno: " + e.getMessage());
            }
        }
        return errors.isEmpty() ? null : String.join("; ", errors);
    }

    private void downloadRaw(String url, File dest) throws IOException, InterruptedException {
        File tmp = tempFor(dest);
        try (InputStream in = openStream(url)) {
            Files.copy(in, tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | InterruptedException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        finishFile(tmp, dest);
    }

    private void downloadGzip(String url, File dest) throws IOException, InterruptedException {
        File tmp = tempFor(dest);
        try (InputStream raw = openStream(url);
             GZIPInputStream gz = new GZIPInputStream(raw);
             OutputStream out = Files.newOutputStream(tmp.toPath())) {
            gz.transferTo(out);
        } catch (IOException | InterruptedException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        finishFile(tmp, dest);
    }

    private void downloadZipEntry(String url, String targetName, File dest) throws IOException, InterruptedException {
        File tmp = tempFor(dest);
        boolean found = false;
        try (InputStream raw = openStream(url);
             ZipInputStream zip = new ZipInputStream(raw)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory() && (entry.getName().equals(targetName) || entry.getName().endsWith("/" + targetName))) {
                    try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
                        zip.transferTo(out);
                    }
                    found = true;
                    break;
                }
            }
        } catch (IOException | InterruptedException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (!found) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("'" + targetName + "' not found in archive " + url);
        }
        finishFile(tmp, dest);
    }

    private InputStream openStream(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", "PiCore-MusicIngest/1.6")
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();
        HttpResponse<InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            res.body().close();
            throw new IOException("HTTP " + res.statusCode() + " for " + url);
        }
        return res.body();
    }

    private static File tempFor(File dest) {
        if (dest.getParentFile() != null) //noinspection ResultOfMethodCallIgnored
            dest.getParentFile().mkdirs();
        return new File(dest.getParentFile(), dest.getName() + ".part");
    }

    private static void finishFile(File tmp, File dest) throws IOException {
        if (!tmp.isFile() || tmp.length() < 10_000) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("downloaded file unexpectedly small for " + dest.getName());
        }
        Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private void makeExec(File f) {
        if (media != null) {
            media.ensureExecutable(f);
        } else {
            //noinspection ResultOfMethodCallIgnored
            f.setExecutable(true, false);
        }
    }

    private void notify(Consumer<String> progress, String msg) {
        plugin.getLogger().info("[PiMusic] " + msg);
        if (progress != null) progress.accept(msg);
    }

    private record Platform(boolean windows, String ffmpegAsset, String ytdlpAsset, String denoAsset) { }

    private static Platform detectPlatform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean arm64 = arch.contains("aarch64") || arch.contains("arm64");
        boolean x64 = arch.contains("amd64") || arch.contains("x86_64") || arch.equals("x64");
        if (!arm64 && !x64) return null;

        if (os.contains("win")) {
            if (!x64) return new Platform(true, "ffmpeg-win32-x64.gz", "yt-dlp_arm64.exe", "deno-aarch64-pc-windows-msvc.zip");
            return new Platform(true, "ffmpeg-win32-x64.gz", "yt-dlp.exe", "deno-x86_64-pc-windows-msvc.zip");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return new Platform(false,
                    arm64 ? "ffmpeg-darwin-arm64.gz" : "ffmpeg-darwin-x64.gz",
                    "yt-dlp_macos",
                    arm64 ? "deno-aarch64-apple-darwin.zip" : "deno-x86_64-apple-darwin.zip");
        }
        if (os.contains("linux") || os.contains("nix") || os.contains("nux")) {
            boolean musl = new File("/etc/alpine-release").isFile()
                    || new File("/lib/ld-musl-x86_64.so.1").isFile()
                    || new File("/lib/ld-musl-aarch64.so.1").isFile();
            String ytdlp = musl
                    ? (arm64 ? "yt-dlp_musllinux_aarch64" : "yt-dlp_musllinux")
                    : (arm64 ? "yt-dlp_linux_aarch64" : "yt-dlp_linux");
            return new Platform(false,
                    arm64 ? "ffmpeg-linux-arm64.gz" : "ffmpeg-linux-x64.gz",
                    ytdlp,
                    arm64 ? "deno-aarch64-unknown-linux-gnu.zip" : "deno-x86_64-unknown-linux-gnu.zip");
        }
        return null;
    }
}
