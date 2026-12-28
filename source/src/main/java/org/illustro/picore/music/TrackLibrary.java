package org.illustro.picore.music;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.illustro.picore.audio.AudioTrack;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Persistent registry of saved music tracks under {@code plugins/PiCore/music/tracks/<id>.ogg} +
 * {@code plugins/PiCore/music/tracks.yml}. Decoded PCM ({@link AudioTrack}) is LRU-cached in memory.
 */
public final class TrackLibrary {

    /** Immutable metadata for one saved track. */
    public static final class Track {
        public final String id;
        public final String title;
        public final String sourceUrl;
        public final long durationMs;
        public final String addedBy;
        public final long addedAt;

        Track(String id, String title, String sourceUrl, long durationMs, String addedBy, long addedAt) {
            this.id = id;
            this.title = title;
            this.sourceUrl = sourceUrl;
            this.durationMs = durationMs;
            this.addedBy = addedBy;
            this.addedAt = addedAt;
        }
    }

    private static final int CACHE_MAX = 8;

    private final JavaPlugin plugin;
    private final MusicIngest ingest;
    private final File dir;
    private final File indexFile;

    private final Map<String, Track> tracks = new LinkedHashMap<>();
    private final Map<String, AudioTrack> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, AudioTrack> e) {
            return size() > CACHE_MAX;
        }
    };

    public TrackLibrary(JavaPlugin plugin, MusicIngest ingest) {
        this.plugin = plugin;
        this.ingest = ingest;
        File music = new File(plugin.getDataFolder(), "music");
        this.dir = new File(music, "tracks");
        //noinspection ResultOfMethodCallIgnored
        this.dir.mkdirs();
        this.indexFile = new File(music, "tracks.yml");
    }

    public File tracksDir() { return dir; }
    public File fileFor(String id) { return new File(dir, id + ".ogg"); }

    /** Load the index from disk, then scan for dropped files + config-listed tracks. */
    public synchronized void load() {
        tracks.clear();
        if (indexFile.isFile()) {
            YamlConfiguration y = org.illustro.picore.utils.SafeYaml.load(indexFile, plugin.getLogger());
            ConfigurationSection root = y.getConfigurationSection("tracks");
            if (root != null) {
                for (String id : root.getKeys(false)) {
                    ConfigurationSection t = root.getConfigurationSection(id);
                    if (t == null) continue;
                    tracks.put(id, new Track(id,
                            t.getString("title", id),
                            t.getString("source", ""),
                            t.getLong("duration_ms", 0),
                            t.getString("added_by", ""),
                            t.getLong("added_at", 0)));
                }
            }
        }
        scanDroppedFiles();
        scanConfigTracks();
    }

    private synchronized void saveIndex() {
        YamlConfiguration y = new YamlConfiguration();
        for (Track t : tracks.values()) {
            String base = "tracks." + t.id;
            y.set(base + ".title", t.title);
            y.set(base + ".source", t.sourceUrl);
            y.set(base + ".duration_ms", t.durationMs);
            y.set(base + ".added_by", t.addedBy);
            y.set(base + ".added_at", t.addedAt);
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            indexFile.getParentFile().mkdirs();
            y.save(indexFile);
        } catch (Exception e) {
            plugin.getLogger().warning("[PiMusic] Could not save music index: " + e.getMessage());
        }
    }

    public synchronized Track get(String id) { return tracks.get(sanitize(id)); }
    public synchronized boolean has(String id) { return tracks.containsKey(sanitize(id)); }
    public synchronized Track findByUrl(String url) {
        if (url == null || url.isBlank()) return null;
        for (Track t : tracks.values()) if (url.equals(t.sourceUrl)) return t;
        return null;
    }
    public synchronized List<Track> all() { return new ArrayList<>(tracks.values()); }
    public synchronized int size() { return tracks.size(); }

    /** Register a ready-on-disk track (its .ogg already exists) and persist the index. */
    public synchronized void register(String id, String title, String sourceUrl, long durationMs, String addedBy) {
        id = sanitize(id);
        tracks.put(id, new Track(id, title == null || title.isBlank() ? id : title,
                sourceUrl == null ? "" : sourceUrl, Math.max(0, durationMs),
                addedBy == null ? "" : addedBy, System.currentTimeMillis()));
        cache.remove(id);
        saveIndex();
    }

    public synchronized boolean remove(String id) {
        id = sanitize(id);
        Track t = tracks.remove(id);
        if (t == null) return false;
        cache.remove(id);
        //noinspection ResultOfMethodCallIgnored
        fileFor(id).delete();
        saveIndex();
        return true;
    }

    /** Decode a track to PCM (cached). Blocking — call off the main thread. */
    public AudioTrack loadTrack(String id) {
        id = sanitize(id);
        synchronized (this) {
            AudioTrack cached = cache.get(id);
            if (cached != null) return cached;
        }
        File ogg = fileFor(id);
        if (!ogg.isFile()) return null;
        File wav = null;
        try {
            wav = ingest.decodeToWav(ogg);
            AudioTrack track = AudioTrack.load(wav);
            synchronized (this) { cache.put(id, track); }
            return track;
        } catch (Throwable t) {
            plugin.getLogger().warning("[PiMusic] Failed to decode track '" + id + "': " + t.getMessage());
            return null;
        } finally {
            if (wav != null) //noinspection ResultOfMethodCallIgnored
                wav.delete();
        }
    }

    /** Download a URL into the library under {@code id}; {@code cb} fires on completion (background thread). */
    public void downloadUrl(String url, String id, String title, String addedBy, MusicIngest.Callback cb) {
        downloadUrl(url, id, title, addedBy, null, cb);
    }

    /** Download a URL with optional cancellation flag. */
    public void downloadUrl(String url, String id, String title, String addedBy,
                            java.util.concurrent.atomic.AtomicBoolean cancelled, MusicIngest.Callback cb) {
        String sid = sanitize(id);
        File dest = fileFor(sid);
        ingest.captureUrl(url, dest, cancelled, (ok, err) -> {
            if (ok) register(sid, title, url, probeDuration(dest), addedBy);
            cb.done(ok, err);
        });
    }

    /** Download a URL, deriving the id from the video title. */
    public void downloadUrlAutoId(String url, String addedBy, Consumer<String> idCb) {
        ingest.fetchTitle(url, (title, err) -> {
            String id = sanitize(title != null ? title : ("track" + System.currentTimeMillis()));
            String t = title != null ? title : id;
            downloadUrl(url, id, t, addedBy, (ok, e) -> idCb.accept(ok ? id : null));
        });
    }

    /** Normalise a local audio file into the library under {@code id}; {@code cb} fires on completion. */
    public void addFile(File src, String id, String title, String addedBy, MusicIngest.Callback cb) {
        String sid = sanitize(id);
        File dest = fileFor(sid);
        ingest.transcodeFile(src, dest, (ok, err) -> {
            if (ok) register(sid, title, "", probeDuration(dest), addedBy);
            cb.done(ok, err);
        });
    }

    private long probeDuration(File ogg) {
        File wav = null;
        try {
            wav = ingest.decodeToWav(ogg);
            return AudioTrack.load(wav).durationMs();
        } catch (Throwable t) {
            return 0;
        } finally {
            if (wav != null) //noinspection ResultOfMethodCallIgnored
                wav.delete();
        }
    }

    private void scanDroppedFiles() {
        File[] oggs = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".ogg"));
        if (oggs == null) return;
        boolean changed = false;
        for (File f : oggs) {
            String id = sanitize(f.getName().replaceFirst("(?i)\\.ogg$", ""));
            if (tracks.containsKey(id)) continue;
            tracks.put(id, new Track(id, id, "", 0, "", f.lastModified()));
            changed = true;
            plugin.getLogger().info("[PiMusic] Indexed dropped track '" + id + "'.");
        }
        File[] others = dir.listFiles((d, n) -> {
            String l = n.toLowerCase(Locale.ROOT);
            return !l.endsWith(".ogg") && (l.endsWith(".mp3") || l.endsWith(".wav") || l.endsWith(".flac")
                    || l.endsWith(".m4a") || l.endsWith(".opus") || l.endsWith(".webm") || l.endsWith(".aac"));
        });
        if (others != null) {
            for (File src : others) {
                String id = sanitize(src.getName().replaceFirst("\\.[^.]+$", ""));
                if (tracks.containsKey(id) || fileFor(id).isFile()) continue;
                addFile(src, id, id, "", (ok, err) -> {
                    if (ok) plugin.getLogger().info("[PiMusic] Imported dropped file '" + src.getName() + "' as '" + id + "'.");
                    else plugin.getLogger().warning("[PiMusic] Failed to import '" + src.getName() + "': " + err);
                });
            }
        }
        if (changed) saveIndex();
    }

    private void scanConfigTracks() {
        ConfigurationSection sec = plugin.getConfig().getConfigurationSection("music.config-tracks");
        if (sec == null) return;
        for (String id : sec.getKeys(false)) {
            String sid = sanitize(id);
            if (tracks.containsKey(sid) || fileFor(sid).isFile()) continue;
            String value = sec.getString(id, "");
            if (value.isBlank()) continue;
            if (value.toLowerCase(Locale.ROOT).startsWith("http")) {
                downloadUrl(value, sid, sid, "config", (ok, err) -> {
                    if (ok) plugin.getLogger().info("[PiMusic] Downloaded config track '" + sid + "'.");
                    else plugin.getLogger().warning("[PiMusic] Config track '" + sid + "' failed: " + err);
                });
            } else {
                File src = new File(value);
                if (!src.isAbsolute()) src = new File(plugin.getDataFolder(), value);
                addFile(src, sid, sid, "config", (ok, err) -> {
                    if (ok) plugin.getLogger().info("[PiMusic] Imported config track '" + sid + "'.");
                    else plugin.getLogger().warning("[PiMusic] Config track '" + sid + "' failed: " + err);
                });
            }
        }
    }

    /** Lowercase, keep {@code [a-z0-9_-]}, collapse everything else to {@code '_'}. */
    public static String sanitize(String id) {
        if (id == null) return "track";
        String s = id.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        return s.isEmpty() ? "track" : s;
    }
}
