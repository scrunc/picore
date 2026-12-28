package org.illustro.picore.music;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Named, ordered playlists of track ids persisted under {@code plugins/PiCore/music/playlists.yml}.
 */
public final class PlaylistLibrary {

    /** Synthetic category name for tracks not in any playlist. */
    public static final String UNLISTED = "\u0000unlisted";

    private final JavaPlugin plugin;
    private final File file;
    private final Map<String, List<String>> playlists = new LinkedHashMap<>();

    public PlaylistLibrary(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(new File(plugin.getDataFolder(), "music"), "playlists.yml");
    }

    public synchronized void load() {
        playlists.clear();
        if (!file.isFile()) return;
        YamlConfiguration y = org.illustro.picore.utils.SafeYaml.load(file, plugin.getLogger());
        ConfigurationSection root = y.getConfigurationSection("playlists");
        if (root != null) {
            for (String name : root.getKeys(false)) {
                playlists.put(name, new ArrayList<>(root.getStringList(name)));
            }
        }
    }

    private synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<String, List<String>> e : playlists.entrySet()) {
            y.set("playlists." + e.getKey(), e.getValue());
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            file.getParentFile().mkdirs();
            y.save(file);
        } catch (Exception e) {
            plugin.getLogger().warning("[PiMusic] Could not save playlists: " + e.getMessage());
        }
    }

    public synchronized boolean has(String name) { return playlists.containsKey(sanitize(name)); }

    public synchronized List<String> get(String name) {
        List<String> l = playlists.get(sanitize(name));
        return l == null ? null : new ArrayList<>(l);
    }

    public synchronized List<String> names() { return new ArrayList<>(playlists.keySet()); }
    public synchronized int size() { return playlists.size(); }

    public synchronized Set<String> allTrackIds() {
        Set<String> s = new HashSet<>();
        for (List<String> l : playlists.values()) s.addAll(l);
        return s;
    }

    public synchronized List<String> unlisted(TrackLibrary lib) {
        Set<String> listed = allTrackIds();
        List<String> out = new ArrayList<>();
        if (lib != null) {
            for (TrackLibrary.Track t : lib.all()) {
                if (!listed.contains(t.id)) out.add(t.id);
            }
        }
        return out;
    }

    public synchronized String create(String name) {
        String n = sanitize(name);
        playlists.putIfAbsent(n, new ArrayList<>());
        save();
        return n;
    }

    public synchronized String set(String name, List<String> trackIds) {
        String n = sanitize(name);
        playlists.put(n, new ArrayList<>(trackIds));
        save();
        return n;
    }

    public synchronized boolean delete(String name) {
        boolean removed = playlists.remove(sanitize(name)) != null;
        if (removed) save();
        return removed;
    }

    public synchronized boolean add(String name, String trackId) {
        String n = sanitize(name);
        List<String> l = playlists.computeIfAbsent(n, k -> new ArrayList<>());
        if (l.contains(trackId)) return false;
        l.add(trackId);
        save();
        return true;
    }

    public synchronized boolean removeTrack(String name, String trackId) {
        List<String> l = playlists.get(sanitize(name));
        if (l == null || !l.remove(trackId)) return false;
        save();
        return true;
    }

    public synchronized void purgeTrack(String trackId) {
        boolean changed = false;
        for (List<String> l : playlists.values()) changed |= l.remove(trackId);
        if (changed) save();
    }

    public static String sanitize(String name) {
        if (name == null) return "playlist";
        String s = name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        return s.isEmpty() ? "playlist" : s;
    }
}
