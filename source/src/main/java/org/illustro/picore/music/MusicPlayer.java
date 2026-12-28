package org.illustro.picore.music;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.illustro.picore.audio.AudioHandle;
import org.illustro.picore.audio.AudioMode;
import org.illustro.picore.audio.AudioTrack;
import org.illustro.picore.audio.PiAudio;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Owns active music playback sessions on top of {@link PiAudio} (locational, personal, server radio).
 * Supports pause/resume from sample offset, seek, live speed change, shuffle, loop, and auto-advance.
 */
public final class MusicPlayer implements Listener {

    public static final String RADIO_KEY = "radio";

    private enum Mode { LOCATIONAL, PERSONAL, RADIO }

    private static final class Session {
        final String key;
        final Mode mode;
        World world; double x, y, z; float distance;
        UUID listener;
        List<String> queue;
        int index;
        boolean loopQueue;
        boolean shuffle;
        int[] order;
        int orderPos;
        Runnable onEnd;
        AudioTrack track;
        double startSample;
        double speed = 1.0;
        long startedAt;
        boolean paused;
        int epoch;
        int unloadable;                     // tracks in a row that would not decode
        AudioHandle single;
        final Map<UUID, AudioHandle> radio = new HashMap<>();
        BukkitTask advanceTask;

        Session(String key, Mode mode) { this.key = key; this.mode = mode; }

        String currentTrackId() { return (queue != null && index < queue.size()) ? queue.get(index) : null; }
    }

    private final JavaPlugin plugin;
    private final TrackLibrary library;
    private final PiAudio audio;
    private final Map<String, Session> sessions = new HashMap<>();

    public MusicPlayer(JavaPlugin plugin, TrackLibrary library, PiAudio audio) {
        this.plugin = plugin;
        this.library = library;
        this.audio = audio;
    }

    public boolean available() { return audio != null && audio.available(); }

    public boolean isActive(String key) { return sessions.containsKey(key); }
    public boolean isPlaying(String key) { Session s = sessions.get(key); return s != null && !s.paused; }
    public boolean isPaused(String key) { Session s = sessions.get(key); return s != null && s.paused; }
    public boolean radioActive() { return sessions.containsKey(RADIO_KEY); }

    public boolean setLocationalDistance(String key, float distance) {
        Session s = sessions.get(key);
        if (s == null || s.mode != Mode.LOCATIONAL) return false;
        s.distance = distance;
        if (s.single != null) s.single.setDistance(distance);
        return true;
    }

    public boolean setLoopQueue(String key, boolean loop) {
        Session s = sessions.get(key);
        if (s == null) return false;
        s.loopQueue = loop;
        return true;
    }

    public String currentTrackId(String key) { Session s = sessions.get(key); return s == null ? null : s.currentTrackId(); }
    public int queueSize(String key) { Session s = sessions.get(key); return s == null || s.queue == null ? 0 : s.queue.size(); }
    public int queueIndex(String key) { Session s = sessions.get(key); return s == null ? 0 : s.index; }
    public boolean loopQueue(String key) { Session s = sessions.get(key); return s != null && s.loopQueue; }
    public double speed(String key) { Session s = sessions.get(key); return s == null ? 1.0 : s.speed; }

    public long positionMs(String key) {
        Session s = sessions.get(key);
        if (s == null || s.track == null) return 0;
        return (long) (currentSample(s) * 1000.0 / AudioTrack.SAMPLE_RATE);
    }

    public long trackLengthMs(String key) {
        Session s = sessions.get(key);
        return s == null || s.track == null ? 0 : s.track.durationMs();
    }

    public void playLocational(String key, List<String> queue, Location loc, float distance,
                               boolean loopQueue, boolean shuffle, double speed, Runnable onEnd, Consumer<Boolean> result) {
        if (!available() || loc.getWorld() == null || queue == null || queue.isEmpty()) { result.accept(false); return; }
        Session s = new Session(key, Mode.LOCATIONAL);
        s.world = loc.getWorld(); s.x = loc.getX(); s.y = loc.getY(); s.z = loc.getZ(); s.distance = distance;
        s.queue = new ArrayList<>(queue); s.loopQueue = loopQueue; s.shuffle = shuffle; s.speed = clampSpeed(speed); s.onEnd = onEnd;
        begin(s, result);
    }

    public void playPersonal(Player player, List<String> queue, boolean loopQueue, Consumer<Boolean> result) {
        if (!available() || queue == null || queue.isEmpty()) { result.accept(false); return; }
        Session s = new Session("personal:" + player.getUniqueId(), Mode.PERSONAL);
        s.listener = player.getUniqueId();
        s.queue = new ArrayList<>(queue); s.loopQueue = loopQueue;
        begin(s, result);
    }

    public void startRadio(List<String> queue, boolean loopQueue, Consumer<Boolean> result) {
        if (!available() || queue == null || queue.isEmpty()) { result.accept(false); return; }
        Session s = new Session(RADIO_KEY, Mode.RADIO);
        s.queue = new ArrayList<>(queue); s.loopQueue = loopQueue;
        begin(s, result);
    }

    private void begin(Session s, Consumer<Boolean> result) {
        stop(s.key);
        if (s.shuffle && s.queue.size() > 1) reshuffle(s);
        sessions.put(s.key, s);
        startCurrent(s, result);
    }

    private static double clampSpeed(double v) { return Math.max(0.5, Math.min(2.0, v)); }

    private void reshuffle(Session s) {
        int n = s.queue.size();
        int[] o = new int[n];
        for (int i = 0; i < n; i++) o[i] = i;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = n - 1; i > 0; i--) { int j = r.nextInt(i + 1); int t = o[i]; o[i] = o[j]; o[j] = t; }
        s.order = o; s.orderPos = 0; s.index = o[0];
    }

    private void startCurrent(Session s, Consumer<Boolean> result) {
        String id = s.currentTrackId();
        if (id == null) { endSession(s); if (result != null) result.accept(false); return; }
        final int epoch = s.epoch;
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            AudioTrack track = library.loadTrack(id);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (sessions.get(s.key) != s || s.epoch != epoch) { if (result != null) result.accept(false); return; }
                if (track == null) {
                    // a looping queue where nothing decodes (ffmpeg missing) must end, not retry forever
                    boolean allTried = ++s.unloadable >= s.queue.size() * (s.shuffle ? 2 : 1);
                    if (!allTried && advanceIndex(s)) startCurrent(s, result);
                    else { endSession(s); if (result != null) result.accept(false); }
                    return;
                }
                s.unloadable = 0;
                s.track = track;
                s.startSample = 0;
                startSegment(s);
                if (result != null) result.accept(true);
            });
        });
    }

    private void startSegment(Session s) {
        s.startedAt = System.currentTimeMillis();
        s.paused = false;
        switch (s.mode) {
            case LOCATIONAL -> s.single = audio.startLocational(s.world, s.x, s.y, s.z, s.distance, AudioMode.MUSIC,
                    supplierFrom(s.track, s.startSample, s.speed), null);
            case PERSONAL -> {
                Player p = plugin.getServer().getPlayer(s.listener);
                if (p != null) s.single = audio.startStatic(p, AudioMode.MUSIC, supplierFrom(s.track, s.startSample, s.speed), null);
            }
            case RADIO -> {
                for (Player p : plugin.getServer().getOnlinePlayers()) {
                    AudioHandle h = audio.startStatic(p, AudioMode.MUSIC, supplierFrom(s.track, s.startSample, s.speed), null);
                    if (h != null) s.radio.put(p.getUniqueId(), h);
                }
            }
        }
        scheduleAdvance(s);
    }

    private static Supplier<short[]> supplierFrom(AudioTrack track, double startSample, double speed) {
        double[] pos = { startSample };
        double step = speed <= 0 ? 1.0 : speed;
        return () -> {
            if (pos[0] >= track.totalSamples()) return null;
            short[] out = new short[AudioTrack.FRAME_SAMPLES];
            track.fill(out, pos[0], step);
            pos[0] += AudioTrack.FRAME_SAMPLES * step;
            return out;
        };
    }

    private static double currentSample(Session s) {
        if (s.track == null) return 0;
        if (s.paused) return s.startSample;
        double elapsedSec = (System.currentTimeMillis() - s.startedAt) / 1000.0;
        return s.startSample + elapsedSec * AudioTrack.SAMPLE_RATE * s.speed;
    }

    private void scheduleAdvance(Session s) {
        cancelAdvance(s);
        double remainingSamples = Math.max(0, s.track.totalSamples() - s.startSample);
        long remainingMs = (long) (remainingSamples / (AudioTrack.SAMPLE_RATE * Math.max(0.1, s.speed)) * 1000.0);
        long ticks = Math.max(1, (remainingMs + 200) / 50);
        final int epoch = s.epoch;
        s.advanceTask = plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (sessions.get(s.key) != s || s.epoch != epoch || s.paused) return;
            stopHandles(s);
            if (advanceIndex(s)) startCurrent(s, null);
            else endSession(s);
        }, ticks);
    }

    private void reseat(Session s, double newStartSample) {
        if (s.track == null) return;
        double clamped = Math.max(0, Math.min(newStartSample, s.track.totalSamples()));
        boolean wasPaused = s.paused;
        s.epoch++;
        cancelAdvance(s);
        stopHandles(s);
        s.startSample = clamped;
        if (!wasPaused) startSegment(s);
        else s.paused = true;
    }

    public boolean seek(String key, long deltaMs) {
        Session s = sessions.get(key);
        if (s == null || s.track == null) return false;
        double cur = currentSample(s);
        double delta = deltaMs / 1000.0 * AudioTrack.SAMPLE_RATE;
        reseat(s, cur + delta);
        return true;
    }

    public boolean setSpeed(String key, double speed) {
        Session s = sessions.get(key);
        if (s == null) return false;
        double cur = currentSample(s);
        s.speed = clampSpeed(speed);
        reseat(s, cur);
        return true;
    }

    private boolean advanceIndex(Session s) {
        s.epoch++;
        if (s.shuffle && s.queue.size() > 1) {
            if (s.order == null || s.order.length != s.queue.size()) { reshuffle(s); return true; }
            s.orderPos++;
            if (s.orderPos < s.order.length) { s.index = s.order[s.orderPos]; return true; }
            if (s.loopQueue) { reshuffle(s); return true; }
            return false;
        }
        s.index++;
        if (s.index < s.queue.size()) return true;
        if (s.loopQueue) { s.index = 0; return true; }
        return false;
    }

    public void stop(String key) {
        Session s = sessions.remove(key);
        if (s == null) return;
        s.epoch++;
        cancelAdvance(s);
        stopHandles(s);
    }

    public void stopAll() {
        for (String key : new ArrayList<>(sessions.keySet())) stop(key);
    }

    public boolean pause(String key) {
        Session s = sessions.get(key);
        if (s == null || s.paused) return false;
        s.epoch++;
        cancelAdvance(s);
        s.startSample = currentSample(s);
        s.paused = true;
        stopHandles(s);
        return true;
    }

    public boolean resume(String key) {
        Session s = sessions.get(key);
        if (s == null || !s.paused || s.track == null) return false;
        if (s.startSample >= s.track.totalSamples()) {
            if (advanceIndex(s)) { startCurrent(s, null); return true; }
            endSession(s);
            return false;
        }
        startSegment(s);
        return true;
    }

    public boolean skip(String key) {
        Session s = sessions.get(key);
        if (s == null || s.queue == null || s.queue.isEmpty()) return false;
        boolean shuffle = s.shuffle && s.queue.size() > 1;
        boolean hasNext = shuffle || (s.index + 1) < s.queue.size() || s.loopQueue;
        if (!hasNext) return false;
        boolean wasPaused = s.paused;
        cancelAdvance(s);
        stopHandles(s);
        if (shuffle) {
            s.epoch++;
            if (s.order == null || s.order.length != s.queue.size() || s.orderPos + 1 >= s.order.length) reshuffle(s);
            else { s.orderPos++; s.index = s.order[s.orderPos]; }
        } else {
            advanceIndex(s);
        }
        if (wasPaused) startCurrentPaused(s);
        else startCurrent(s, null);
        return true;
    }

    private void startCurrentPaused(Session s) {
        String id = s.currentTrackId();
        if (id == null) { endSession(s); return; }
        final int epoch = s.epoch;
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            AudioTrack track = library.loadTrack(id);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (sessions.get(s.key) != s || s.epoch != epoch) return;
                if (track == null) {
                    if (advanceIndex(s)) startCurrentPaused(s);
                    else endSession(s);
                    return;
                }
                s.track = track;
                s.startSample = 0;
                s.paused = true;
            });
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Session s = sessions.get(RADIO_KEY);
        if (s == null || s.paused || s.track == null) return;
        double pos = currentSample(s);
        AudioHandle h = audio.startStatic(e.getPlayer(), AudioMode.MUSIC, supplierFrom(s.track, pos, s.speed), null);
        if (h != null) s.radio.put(e.getPlayer().getUniqueId(), h);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID uid = e.getPlayer().getUniqueId();
        Session radio = sessions.get(RADIO_KEY);
        if (radio != null) {
            AudioHandle h = radio.radio.remove(uid);
            if (h != null) h.stop();
        }
        stop("personal:" + uid);
    }

    private void endSession(Session s) {
        cancelAdvance(s);
        stopHandles(s);
        sessions.remove(s.key);
        if (s.onEnd != null) plugin.getServer().getScheduler().runTask(plugin, s.onEnd);
    }

    private void stopHandles(Session s) {
        if (s.single != null) { s.single.stop(); s.single = null; }
        for (AudioHandle h : s.radio.values()) h.stop();
        s.radio.clear();
    }

    private void cancelAdvance(Session s) {
        if (s.advanceTask != null) { s.advanceTask.cancel(); s.advanceTask = null; }
    }
}
