package org.illustro.picore.music;

import org.bukkit.plugin.java.JavaPlugin;
import org.illustro.picore.audio.MediaTools;
import org.illustro.picore.audio.PiAudioService;

/**
 * Owns PiCore's built-in {@code /music} system: track storage, playlist storage, YouTube/URL
 * ingest via shared {@link MediaTools}, and Simple Voice Chat playback via {@link PiAudioService}.
 */
public final class PiMusic {

    private final MusicIngest ingest;
    private final TrackLibrary tracks;
    private final PlaylistLibrary playlists;
    private final MusicPlayer player;

    public PiMusic(JavaPlugin plugin, PiAudioService audio) {
        this.ingest = new MusicIngest(plugin, audio.media());
        this.tracks = new TrackLibrary(plugin, ingest);
        this.tracks.load();
        this.playlists = new PlaylistLibrary(plugin);
        this.playlists.load();
        this.player = new MusicPlayer(plugin, tracks, audio);
        plugin.getServer().getPluginManager().registerEvents(player, plugin);
        new MusicCommand(plugin, ingest, tracks, playlists, player).register(plugin);
        plugin.getLogger().info("[PiMusic] Loaded " + tracks.size() + " track(s), " + playlists.size()
                + " playlist(s) (media tools: " + ingest.toolsSource() + ").");
        if (plugin.getConfig().getBoolean("music.auto-download-tools", true) && !ingest.allToolsReady()) {
            plugin.getLogger().info("[PiMusic] Missing audio/YouTube tools — downloading from GitHub in the background…");
            ingest.ensureToolsAsync(null).thenAccept(err -> {
                if (err != null) {
                    plugin.getLogger().warning("[PiMusic] Auto-download of media tools failed: " + err);
                } else {
                    plugin.getLogger().info("[PiMusic] Audio/YouTube tools ready (" + ingest.toolsSource() + ").");
                    plugin.getServer().getScheduler().runTask(plugin, tracks::load);
                }
            });
        }
    }

    public MusicIngest ingest() { return ingest; }
    public TrackLibrary tracks() { return tracks; }
    public PlaylistLibrary playlists() { return playlists; }
    public MusicPlayer player() { return player; }

    public void reload() {
        tracks.load();
        playlists.load();
    }

    public void shutdown() {
        player.stopAll();
        ingest.cancelAll();
    }
}
