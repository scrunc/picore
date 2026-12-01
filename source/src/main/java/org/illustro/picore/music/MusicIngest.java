package org.illustro.picore.music;

import org.bukkit.plugin.java.JavaPlugin;
import org.illustro.picore.audio.MediaTools;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * On-box media ingest for PiCore's {@code /music} library — fetches via {@code yt-dlp} (when HTTP(S))
 * and transcodes via {@code ffmpeg} to compact mono <b>Opus-in-Ogg</b> files under {@code music/tracks/}.
 * Uses {@link PiCore}'s shared {@link MediaTools} binaries ({@code plugins/PiCore/bin/} by default) and
 * auto-downloads missing tools ({@code ffmpeg}, {@code yt-dlp}, {@code deno}) from GitHub.
 */
public final class MusicIngest {

    /** Completion callback, invoked on a background thread. */
    public interface Callback {
        void done(boolean ok, String error);
    }

    /** One entry of a YouTube playlist. */
    public static final class Entry {
        public final String url;
        public final String title;

        public Entry(String url, String title) {
            this.url = url;
            this.title = title;
        }
    }

    /** Playlist-enumeration callback (background thread); {@code entries} null on failure. */
    public interface PlaylistCallback {
        void done(String playlistTitle, List<Entry> entries, String error);
    }

    /** Title-probe callback (background thread); {@code title} null on failure. */
    public interface TitleCallback {
        void done(String title, String error);
    }

    private final JavaPlugin plugin;
    private final MediaTools media;
    private final MediaToolDownloader downloader;
    private final Set<Process> activeProcesses = ConcurrentHashMap.newKeySet();

    public MusicIngest(JavaPlugin plugin, MediaTools media) {
        this.plugin = plugin;
        this.media = media;
        this.downloader = new MediaToolDownloader(plugin, media);
    }

    /** Where ffmpeg/yt-dlp come from, for status lines. */
    public String toolsSource() {
        File ff = ffmpegBin();
        return ff.isFile() ? ff.getParentFile().getPath() : "MISSING (" + ff.getPath() + ")";
    }

    private File binDir() {
        return downloader.binDir();
    }

    public File ffmpegBin() {
        String cfg = plugin.getConfig().getString("music.ffmpeg-path");
        if (cfg != null && !cfg.isBlank()) return new File(cfg);
        if (media != null) {
            File m = media.ffmpeg();
            if (m.isFile() || m.getParentFile().equals(binDir())) return m;
        }
        return resolveInBin("ffmpeg");
    }

    public File ytdlpBin() {
        String cfg = plugin.getConfig().getString("music.ytdlp-path");
        if (cfg != null && !cfg.isBlank()) return new File(cfg);
        if (media != null) {
            File m = media.ytdlp();
            if (m.isFile() || m.getParentFile().equals(binDir())) return m;
        }
        return resolveInBin("yt-dlp");
    }

    public File denoBin() {
        return downloader.denoBin();
    }

    private File resolveInBin(String name) {
        File f = new File(binDir(), name);
        if (!f.isFile()) {
            File exe = new File(binDir(), name + ".exe");
            if (exe.isFile()) return exe;
        }
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") && !f.isFile()
                ? new File(binDir(), name + ".exe")
                : f;
    }

    private void ensureExecutable(File f) {
        if (media != null) {
            media.ensureExecutable(f);
        } else {
            //noinspection ResultOfMethodCallIgnored
            f.setExecutable(true, false);
        }
    }

    /** True if ffmpeg is present (ingest/decode need it). */
    public boolean available() {
        return ffmpegBin().isFile();
    }

    /** True when ffmpeg, yt-dlp, and deno are all present on disk. */
    public boolean allToolsReady() {
        return !downloader.missingAny(ffmpegBin(), ytdlpBin());
    }

    /** Ensure ffmpeg, yt-dlp, and deno exist, downloading missing binaries from GitHub asynchronously. */
    public CompletableFuture<String> ensureToolsAsync(Consumer<String> progress) {
        return downloader.ensureAsync(ffmpegBin(), ytdlpBin(), progress);
    }

    /**
     * The YouTube cookies file to use, or null. Honours {@code music.cookies-file} when set; otherwise
     * auto-detects a {@code cookies.txt} dropped into the plugin folder or bin dir.
     */
    public File cookiesFile() {
        String cookies = plugin.getConfig().getString("music.cookies-file", "");
        if (cookies != null && !cookies.isBlank()) {
            File cf = new File(cookies);
            if (!cf.isAbsolute()) cf = new File(plugin.getDataFolder(), cookies);
            return cf.isFile() ? cf : null;
        }
        for (File f : new File[]{ new File(plugin.getDataFolder(), "cookies.txt"), new File(binDir(), "cookies.txt") }) {
            if (f.isFile()) return f;
        }
        return null;
    }

    private void addYtdlpAuth(List<String> args) {
        File deno = denoBin();
        if (deno.isFile()) {
            args.add("--js-runtimes");
            args.add("deno:" + deno.getAbsolutePath());
        }
        File cf = cookiesFile();
        if (cf != null) {
            args.add("--cookies");
            args.add(cf.getAbsolutePath());
        }
        for (String extra : plugin.getConfig().getStringList("music.ytdlp-extra-args")) {
            if (extra != null && !extra.isBlank()) {
                for (String tok : extra.trim().split("\\s+")) {
                    if (!tok.isEmpty()) args.add(tok);
                }
            }
        }
    }

    private File cacheDir() {
        File c = new File(plugin.getDataFolder(), "music/cache");
        //noinspection ResultOfMethodCallIgnored
        c.mkdirs();
        return c;
    }

    /** True if a URL looks like a YouTube (or generic) playlist we should expand. */
    public static boolean isPlaylistUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(Locale.ROOT);
        return u.contains("/playlist?") || u.contains("list=");
    }

    /** Fetch just the video title (yt-dlp), for deriving a default track id. Runs async. */
    public void fetchTitle(String url, TitleCallback cb) {
        Thread t = new Thread(() -> {
            try {
                File yt = ytdlpBin();
                if (!yt.isFile()) { cb.done(null, "yt-dlp binary missing at " + yt.getPath()); return; }
                ensureExecutable(yt);
                List<String> a = new ArrayList<>(List.of(yt.getAbsolutePath(),
                        "--no-playlist", "--skip-download", "--print", "%(title)s", "--no-warnings"));
                addYtdlpAuth(a);
                a.add(url);
                ProcessBuilder pb = new ProcessBuilder(a);
                applyTempEnv(pb);
                Process p = pb.start();
                String out = readAll(p.getInputStream());
                String err = drain(p.getErrorStream());
                int code = p.waitFor();
                String title = out.isBlank() ? null : out.trim().lines().findFirst().orElse("").trim();
                if (code != 0 || title == null || title.isEmpty()) cb.done(null, err.isBlank() ? "no title" : err);
                else cb.done(title, null);
            } catch (Throwable e) {
                cb.done(null, String.valueOf(e.getMessage()));
            }
        }, "picore-title-probe");
        t.setDaemon(true);
        t.start();
    }

    /** Enumerate a YouTube playlist's entries (id + title) without downloading. Runs async. */
    public void enumeratePlaylist(String url, PlaylistCallback cb) {
        Thread t = new Thread(() -> {
            try {
                File yt = ytdlpBin();
                if (!yt.isFile()) { cb.done(null, null, "yt-dlp binary missing at " + yt.getPath()); return; }
                ensureExecutable(yt);
                List<String> a = new ArrayList<>(List.of(yt.getAbsolutePath(),
                        "--flat-playlist", "--print", "%(playlist_title)s\t%(id)s\t%(title)s", "--no-warnings"));
                addYtdlpAuth(a);
                a.add(url);
                ProcessBuilder pb = new ProcessBuilder(a);
                applyTempEnv(pb);
                Process p = pb.start();
                String out = readAll(p.getInputStream());
                String err = drain(p.getErrorStream());
                int code = p.waitFor();
                List<Entry> entries = new ArrayList<>();
                String playlistTitle = null;
                for (String line : out.split("\n")) {
                    String s = line.trim();
                    if (s.isEmpty()) continue;
                    String[] parts = s.split("\t", 3);
                    if (parts.length < 3) continue;
                    if (playlistTitle == null && !parts[0].isBlank() && !parts[0].equals("NA")) playlistTitle = parts[0].trim();
                    String id = parts[1].trim();
                    if (id.isBlank() || id.equals("NA")) continue;
                    entries.add(new Entry("https://www.youtube.com/watch?v=" + id, parts[2].trim()));
                }
                if (code != 0 && entries.isEmpty()) cb.done(null, null, err.isBlank() ? "enumerate failed" : err);
                else cb.done(playlistTitle, entries, null);
            } catch (Throwable e) {
                cb.done(null, null, String.valueOf(e.getMessage()));
            }
        }, "picore-playlist-enum");
        t.setDaemon(true);
        t.start();
    }

    /** Terminate any currently running ingest subprocesses (e.g. when a playlist download is cancelled). */
    public void cancelAll() {
        for (Process p : new ArrayList<>(activeProcesses)) {
            try { p.destroyForcibly(); } catch (Throwable ignored) { }
        }
        activeProcesses.clear();
    }

    /** Condense noisy multiline yt-dlp / ffmpeg stderr into a single readable chat line. */
    public static String cleanError(String raw) {
        if (raw == null || raw.isBlank()) return "unknown error";
        String low = raw.toLowerCase(Locale.ROOT);
        if (low.contains("sign in to confirm") || low.contains("not a bot") || low.contains("cookies-from-browser"))
            return "YouTube bot check — update cookies.txt (/music login)";
        if (low.contains("http error 429") || low.contains("too many requests"))
            return "YouTube rate-limited (HTTP 429)";
        if (low.contains("private video")) return "private video";
        if (low.contains("video unavailable") || low.contains("has been removed")) return "video unavailable";
        if (low.contains("age") && low.contains("confirm")) return "age-restricted video (/music login)";
        StringBuilder sb = new StringBuilder();
        for (String line : raw.split("\\R")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("See https://") || t.startsWith("Also see https://")) continue;
            if (t.startsWith("ERROR:")) t = t.substring(6).trim();
            if (sb.length() > 0) sb.append(' ');
            sb.append(t);
            if (sb.length() >= 140) break;
        }
        String out = sb.toString().trim();
        if (out.isEmpty()) out = raw.replaceAll("\\s+", " ").trim();
        return out.length() > 140 ? out.substring(0, 137) + "..." : out;
    }

    /** True when the failure is a host-wide YouTube block/rate-limit rather than one bad video. */
    public static boolean isAuthOrRateError(String raw) {
        if (raw == null) return false;
        String low = raw.toLowerCase(Locale.ROOT);
        return low.contains("sign in to confirm") || low.contains("not a bot")
                || low.contains("cookies") || low.contains("http error 429") || low.contains("too many requests");
    }

    /** Download {@code url} (yt-dlp) and transcode its audio to {@code dest} (.ogg). Runs async. */
    public void captureUrl(String url, File dest, Callback cb) {
        captureUrl(url, dest, null, cb);
    }

    /** Download {@code url} with optional cancellation flag. Runs async. */
    public void captureUrl(String url, File dest, AtomicBoolean cancelled, Callback cb) {
        Thread t = new Thread(() -> {
            if (cancelled != null && cancelled.get()) { cb.done(false, "cancelled"); return; }
            try {
                File ff = ffmpegBin();
                if (!ff.isFile()) { cb.done(false, "ffmpeg binary missing at " + ff.getPath()); return; }
                ensureExecutable(ff);
                if (needsYtdlp(url)) {
                    File yt = ytdlpBin();
                    if (!yt.isFile()) { cb.done(false, "yt-dlp binary missing at " + yt.getPath()); return; }
                    ensureExecutable(yt);
                    runPiped(yt, ff, url, dest, cancelled, cb);
                } else {
                    runFfmpeg(ff, url, dest, cb);
                }
            } catch (Throwable e) {
                cb.done(false, String.valueOf(e.getMessage()));
            }
        }, "picore-track-ingest");
        t.setDaemon(true);
        t.start();
    }

    /** Transcode a local audio file (mp3/wav/flac/...) to a normalised {@code dest} (.ogg). Runs async. */
    public void transcodeFile(File src, File dest, Callback cb) {
        Thread t = new Thread(() -> {
            try {
                File ff = ffmpegBin();
                if (!ff.isFile()) { cb.done(false, "ffmpeg binary missing at " + ff.getPath()); return; }
                ensureExecutable(ff);
                runFfmpeg(ff, src.getAbsolutePath(), dest, cb);
            } catch (Throwable e) {
                cb.done(false, String.valueOf(e.getMessage()));
            }
        }, "picore-track-transcode");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Decode a stored track file to a temp 48 kHz mono WAV for {@link org.illustro.picore.audio.AudioTrack#load}.
     * Blocking — call off the main thread. Caller deletes the returned file when done.
     */
    public File decodeToWav(File src) throws IOException, InterruptedException {
        if (media != null && media.hasFfmpeg()) {
            return media.decodeToWav(src, cacheDir());
        }
        File ff = ffmpegBin();
        if (!ff.isFile()) throw new IOException("ffmpeg binary missing at " + ff.getPath());
        ensureExecutable(ff);
        File out = File.createTempFile("picore-track-", ".wav", cacheDir());
        List<String> args = List.of(
                ff.getAbsolutePath(), "-hide_banner", "-loglevel", "error", "-y",
                "-i", src.getAbsolutePath(),
                "-ar", "48000", "-ac", "1", "-f", "wav",
                out.getAbsolutePath());
        ProcessBuilder pb = new ProcessBuilder(args);
        applyTempEnv(pb);
        Process p = pb.start();
        String err = drain(p.getErrorStream());
        int code = p.waitFor();
        if (code != 0) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw new IOException("ffmpeg decode failed (" + code + "): " + err);
        }
        return out;
    }

    private void runPiped(File ytdlpBin, File ffmpegBin, String url, File dest, AtomicBoolean cancelled, Callback cb)
            throws IOException, InterruptedException {
        String ffDir = ffmpegBin.getParentFile().getAbsolutePath();
        List<String> ytArgs = new ArrayList<>(List.of(
                ytdlpBin.getAbsolutePath(),
                "-o", "-",
                "-f", "bestaudio/best",
                "--hls-prefer-native",
                "--ffmpeg-location", ffDir,
                "--quiet", "--no-warnings", "--no-playlist", "--no-part"));
        addYtdlpAuth(ytArgs);
        ytArgs.add(url);
        ProcessBuilder yt = new ProcessBuilder(ytArgs);
        ProcessBuilder ff = new ProcessBuilder(ffmpegArgs(ffmpegBin, "pipe:0", dest));
        applyTempEnv(yt);
        applyTempEnv(ff);
        List<Process> ps = ProcessBuilder.startPipeline(List.of(yt, ff));
        Process ytp = ps.get(0);
        Process ffp = ps.get(1);
        activeProcesses.add(ytp);
        activeProcesses.add(ffp);
        try {
            if (cancelled != null && cancelled.get()) {
                ytp.destroyForcibly();
                ffp.destroyForcibly();
                cb.done(false, "cancelled");
                return;
            }
            String ytErr = drain(ytp.getErrorStream());
            String ffErr = drain(ffp.getErrorStream());
            int code = ffp.waitFor();
            ytp.waitFor();
            if (cancelled != null && cancelled.get()) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
                cb.done(false, "cancelled");
                return;
            }
            if (code != 0 || !dest.isFile() || dest.length() == 0) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
                String detail = !ytErr.isBlank() ? ytErr : ffErr;
                cb.done(false, cleanError(detail.isBlank() ? ("exit " + code) : detail));
                return;
            }
            cb.done(true, null);
        } finally {
            activeProcesses.remove(ytp);
            activeProcesses.remove(ffp);
        }
    }

    private void runFfmpeg(File ffmpegBin, String input, File dest, Callback cb)
            throws IOException, InterruptedException {
        ProcessBuilder ff = new ProcessBuilder(ffmpegArgs(ffmpegBin, input, dest));
        applyTempEnv(ff);
        Process ffp = ff.start();
        String ffErr = drain(ffp.getErrorStream());
        int code = ffp.waitFor();
        if (code != 0 || !dest.isFile() || dest.length() == 0) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            cb.done(false, "transcode failed (" + code + "): " + ffErr);
            return;
        }
        cb.done(true, null);
    }

    private List<String> ffmpegArgs(File ffmpegBin, String inputSpec, File dest) {
        List<String> ff = new ArrayList<>();
        ff.add(ffmpegBin.getAbsolutePath());
        ff.add("-hide_banner");
        ff.add("-loglevel"); ff.add("warning");
        ff.add("-y");
        ff.add("-i"); ff.add(inputSpec);
        ff.add("-vn");
        ff.add("-map"); ff.add("0:a:0?");
        ff.add("-ar"); ff.add("48000");
        ff.add("-ac"); ff.add("1");
        ff.add("-c:a"); ff.add("libopus");
        ff.add("-b:a"); ff.add(plugin.getConfig().getString("music.opus-bitrate", "96k"));
        ff.add("-f"); ff.add("ogg");
        ff.add(dest.getAbsolutePath());
        return ff;
    }

    private void applyTempEnv(ProcessBuilder pb) {
        String dir = cacheDir().getAbsolutePath();
        pb.environment().put("TMPDIR", dir);
        pb.environment().put("TMP", dir);
        pb.environment().put("TEMP", dir);
        String bin = binDir().getAbsolutePath();
        String curPath = pb.environment().get("PATH");
        pb.environment().put("PATH", curPath == null || curPath.isBlank() ? bin : (bin + File.pathSeparator + curPath));
    }

    private static String readAll(InputStream in) {
        StringBuilder sb = new StringBuilder();
        try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(in))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        } catch (IOException ignored) { }
        return sb.toString();
    }

    private static String drain(InputStream stream) {
        StringBuilder sb = new StringBuilder();
        try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(stream))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() < 2000) sb.append(line).append('\n');
            }
        } catch (IOException ignored) { }
        return sb.toString().trim();
    }

    private static boolean needsYtdlp(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        if (u.startsWith("rtmp") || u.startsWith("rtsp")) return false;
        return u.startsWith("http");
    }
}
