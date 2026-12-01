package org.illustro.picore.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;
import org.illustro.picore.utils.PiText;

import java.io.File;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * One viewer reviewing one recording. Owns the playback clock and drives the
 * {@link ReplayModel} → {@link BlockRenderer}/{@link EntityRenderer} pipeline:
 * <ul>
 *   <li><b>seek</b> = load the segment holding the target (off-thread), reset the model, apply its records
 *       from the keyframe up to the target, then let the renderers send the difference;</li>
 *   <li><b>play</b> = advance the clock by {@code 50ms × speed} per tick and apply what came due, crossing
 *       into the next segment (preloaded) seamlessly, and following a live session's growing tail;</li>
 *   <li>HUD = boss bar scrubber (time, wall clock, speed) + action bar (health, CPS, reach, keys, held).</li>
 * </ul>
 */
public final class ReplayViewer {

    public enum Camera { FREE, FOLLOW, EYES }

    /** Host callbacks connecting the generic playback viewer to the owning plugin's ghost state, hotbar, and commands. */
    public interface Host {
        JavaPlugin plugin();
        ExecutorService worker();
        long liveDuration(SessionData data);
        void giveControls(Player viewer, boolean playing, double speed, String camera);
        void onLeave(Player viewer, boolean teleportBack);
        default String prefix() { return "&8[&bReplay&8] "; }
        default String commandPrefix() { return "/replay pb"; }
        default InventoryHolder mirrorHolder() { return new ReplayMirrorHolder(); }
        default boolean isMirrorHolder(InventoryHolder h) { return h instanceof ReplayMirrorHolder; }
        default World playbackWorld(String recordedWorld) { return recordedWorld == null ? null : Bukkit.getWorld(recordedWorld); }
    }

    private static final double[] SPEEDS = {0.1, 0.25, 0.5, 1, 2, 4, 8, 16};

    private final Host host;
    public final Player viewer;
    private SessionData data;
    private ReplayModel model;
    private final BlockRenderer blocks;
    private final EntityRenderer ents;
    private final TimelineMenu timeline = new TimelineMenu();
    private final BossBar bar = BossBar.bossBar(Component.empty(), 0f, BossBar.Color.WHITE, BossBar.Overlay.NOTCHED_10);

    private List<Recs.Rec> recs = List.of();
    private int segIdx = -1, cursor = 0;
    private CompletableFuture<List<Recs.Rec>> nextSeg;
    private int nextSegIdx = -1;
    private long t;
    private boolean playing, loading, ended, closed, menuMirror, placed, placedOnActor, placedOnFloor, introCamActive, userBrokeIntroCam;
    private int titleFadeIn = 10, titleStay = 40, titleFadeOut = 10;
    private Component pendingSubtitle = Component.empty();
    private double speed = 1;
    private double preSlowMoSpeed = -1;
    private long slowMoUntil = -1;
    private Camera camera = Camera.FREE;
    private int ticks;
    private long lastLiveRefresh;
    private String lastAlertText;
    private int focusEid = -1;
    private String focusName;

    public ReplayViewer(Host host, Player viewer, SessionData data) {
        this.host = host;
        this.viewer = viewer;
        this.data = data;
        this.model = new ReplayModel(data.airIdx);
        this.blocks = new BlockRenderer(host.plugin(), viewer, host.worker(), data.palette, host::playbackWorld);
        this.ents = new EntityRenderer(viewer, data.uuid, data.player);
    }

    public SessionData data() { return data; }
    public long time() { return t; }
    public boolean playing() { return playing; }
    public Camera camera() { return camera; }
    public double speed() { return speed; }
    public boolean introCamActive() { return introCamActive; }

    public void exitIntroCam() {
        if (!introCamActive) return;
        userBrokeIntroCam = true;
        introCamActive = false;
        resetCamera();
    }

    // ── lifecycle ────────────────────────────────────────────────────────────────────────────────────
    public void open(long startAt) {
        userBrokeIntroCam = false;
        placedOnActor = false;
        placedOnFloor = false;
        viewer.showBossBar(bar);
        host.giveControls(viewer, true, speed, camera.name().toLowerCase());
        say("&aReviewing &f" + data.title + (data.live ? " &a● live" : "") + " &8— "
                + fmtDur(data.to - data.from) + ", " + data.markers.size() + " markers. &7Use the hotbar; &f"
                + host.commandPrefix() + " help &7for commands.");
        if (data.clipNote != null) say("&7Clip note: &f" + data.clipNote + (data.clipBy != null ? " &8(" + data.clipBy + ")" : ""));
        playing = true;
        seek(Math.max(data.from, Math.min(data.to, startAt)));
    }

    public void close(boolean teleportBack) {
        if (closed) return;
        closed = true;
        viewer.hideBossBar(bar);
        if (camera == Camera.EYES || introCamActive) resetCamera();
        introCamActive = false;
        if (menuMirror || host.isMirrorHolder(viewer.getOpenInventory().getTopInventory().getHolder())) viewer.closeInventory();
        ents.clearAll();
        blocks.revertAll(true);
        host.onLeave(viewer, teleportBack);
    }

    // ── seeking ──────────────────────────────────────────────────────────────────────────────────────
    public void seek(long target) {
        if (preSlowMoSpeed > 0) {
            speed = preSlowMoSpeed;
            preSlowMoSpeed = -1;
            slowMoUntil = -1;
            host.giveControls(viewer, playing, speed, camera.name().toLowerCase());
        }
        long tgt = Math.max(data.from, Math.min(data.to, target));
        int seg = data.segmentAt(tgt);
        if (seg < 0) { say("&cThis recording has no segments yet."); return; }
        if (seg == segIdx && tgt >= t && !loading) {   // forward inside the loaded segment: just apply
            applyUntil(tgt, false);
            t = tgt;
            ended = false;
            hud();
            return;
        }
        loading = true;
        File f = data.segments.get(seg).file();
        boolean live = data.live;
        File dir = data.dir;
        long liveDur = live ? host.liveDuration(data) : -1;
        host.worker().execute(() -> {
            try {
                SessionData fresh = live ? SessionData.load(dir, liveDur) : null;   // a live palette grows
                List<Recs.Rec> list = SegmentReader.read(f);
                Bukkit.getScheduler().runTask(host.plugin(), () -> landSeek(seg, list, tgt, fresh));
            } catch (Throwable e) {
                Bukkit.getScheduler().runTask(host.plugin(), () -> { loading = false; say("&cCould not read the recording: " + e.getMessage()); });
            }
        });
    }

    private void landSeek(int seg, List<Recs.Rec> list, long tgt, SessionData fresh) {
        if (closed) return;
        if (introCamActive) { introCamActive = false; resetCamera(); }
        placedOnActor = false;
        placedOnFloor = false;
        if (fresh != null) { data = fresh; blocks.palette(fresh.palette); }
        ents.clearAll();
        blocks.revertAll(false);
        model = new ReplayModel(data.airIdx);
        recs = list;
        segIdx = seg;
        cursor = 0;
        nextSeg = null; nextSegIdx = -1;
        t = tgt;
        applyUntil(tgt, false);
        loading = false;
        ended = false;
        place(true);
        hud();
    }

    private void applyUntil(long until, boolean live) {
        while (cursor < recs.size() && recs.get(cursor).t() <= until) {
            model.apply(recs.get(cursor), live);
            cursor++;
        }
    }

    /** Make sure the viewer is in the scene's world and near the avatar or arena center. */
    private void place(boolean force) {
        if (model.world == null || camera != Camera.FREE) return;
        World w = host.playbackWorld(model.world);
        if (w == null) return;
        if (model.avatar.known) {
            Location av = new Location(w, model.avatar.x, model.avatar.y, model.avatar.z);
            boolean wrongWorld = !viewer.getWorld().equals(w);
            if (force && placed && !wrongWorld && viewer.getLocation().distanceSquared(av) < 48 * 48) return;
            if (!force && !wrongWorld && viewer.getLocation().distanceSquared(av) < 96 * 96) return;
            Location eye = behind(av, model.avatar.yaw, 5, 2.5);
            viewer.teleport(eye);
            viewer.setAllowFlight(true);
            viewer.setFlying(true);
            placed = true;
            return;
        }
        if (!model.avatar.known) {
            ReplayModel.Ent actor = focusEnt();
            if (actor != null && (!placedOnActor || force || !viewer.getWorld().equals(w))) {
                Location av = new Location(w, actor.x, actor.y, actor.z);
                Location eye = behind(av, actor.yaw, 5.0, 2.8);
                int floor = model.arenaFloorY((int) Math.floor(actor.x), (int) Math.floor(actor.z));
                if (floor != Integer.MIN_VALUE && eye.getY() < floor + 2.5) eye.setY(floor + 3.0);
                eye.setDirection(av.clone().add(0, 1.0, 0).toVector().subtract(eye.toVector()));
                viewer.teleport(eye);
                viewer.setAllowFlight(true);
                viewer.setFlying(true);
                placed = true;
                placedOnActor = true;
                placedOnFloor = true;
                return;
            }
        }
        if (data.client.has("cx") && data.client.has("cy") && data.client.has("cz")) {
            double cx = data.client.get("cx").getAsDouble();
            double cy = data.client.get("cy").getAsDouble();
            double cz = data.client.get("cz").getAsDouble();
            int floor = model.arenaFloorY((int) Math.round(cx), (int) Math.round(cz));
            boolean liftedFloor = !placedOnFloor && floor != Integer.MIN_VALUE;
            double effectiveY = floor != Integer.MIN_VALUE ? Math.max(cy, floor + 1.0) : cy;
            Location center = new Location(w, cx, effectiveY, cz);
            boolean wrongWorld = !viewer.getWorld().equals(w);
            if (!force && !liftedFloor && !wrongWorld && viewer.getLocation().distanceSquared(center) < 128 * 128) return;
            if (force && placed && !liftedFloor && !wrongWorld && viewer.getLocation().distanceSquared(center) < 64 * 64) return;
            Location eye = center.clone().add(0, 5.5, -7);
            eye.setDirection(center.clone().add(0, 1.0, 0).toVector().subtract(eye.toVector()));
            viewer.teleport(eye);
            viewer.setAllowFlight(true);
            viewer.setFlying(true);
            placed = true;
            if (floor != Integer.MIN_VALUE) placedOnFloor = true;
        }
    }

    // ── tick ─────────────────────────────────────────────────────────────────────────────────────────
    public void tick() {
        if (closed || !viewer.isOnline()) return;
        ticks++;
        if (!loading && playing && !ended) advance();
        if (!loading) {
            blocks.sync(model);
            ents.sync(model);
            fx();
            if ((!placedOnActor || !placedOnFloor) && !introCamActive && data.match && camera == Camera.FREE && !model.avatar.known) place(false);
            if (model.worldChanged || ticks % 40 == 0) place(false);
            if (ticks % 40 == 0) {
                if (model.avatar.known) blocks.dropFar(model, (int) Math.floor(model.avatar.x) >> 4, (int) Math.floor(model.avatar.z) >> 4, 6);
                else if (placed) blocks.dropFar(model, viewer.getLocation().getBlockX() >> 4, viewer.getLocation().getBlockZ() >> 4, 12);
            }
            narrate();
            menu();
            cameraTick();
        }
        if (ticks % 2 == 0) hud();
    }

    private void fx() {
        if (model.slowMo != null) {
            ReplayModel.SlowMoWin sw = model.slowMo;
            model.slowMo = null;
            long until = sw.t() + Math.max(200L, sw.durationMs());
            if (playing && t < until) {
                if (preSlowMoSpeed < 0) preSlowMoSpeed = speed;
                slowMoUntil = Math.max(slowMoUntil, until);
                speed = Math.max(0.1, Math.min(1.0, sw.speed()));
                host.giveControls(viewer, playing, speed, camera.name().toLowerCase());
                String lbl = sw.label() != null && !sw.label().isBlank() ? " &7— &f" + sw.label() : "";
                say("&d✦ Slow-Mo &b" + ReplayControls.fmt(speed) + "x" + lbl);
            }
        }
        if (preSlowMoSpeed > 0 && t >= slowMoUntil) {
            speed = preSlowMoSpeed;
            preSlowMoSpeed = -1;
            slowMoUntil = -1;
            host.giveControls(viewer, playing, speed, camera.name().toLowerCase());
            say("&7Returning to &bx" + ReplayControls.fmt(speed) + " &7speed.");
        }
        World w = viewer.getWorld();
        if (!model.sounds.isEmpty()) {
            if (playing && speed <= 4.0) {
                int cap = Math.min(16, model.sounds.size());
                for (int i = 0; i < cap; i++) {
                    Recs.SoundFx fx = model.sounds.get(i);
                    NamespacedKey k = NamespacedKey.fromString(fx.sound().toLowerCase(Locale.ROOT));
                    Sound snd = k == null ? null : Registry.SOUNDS.get(k);
                    if (snd == null) continue;
                    SoundCategory cat = SoundCategory.MASTER;
                    if (fx.category() != null) {
                        try { cat = SoundCategory.valueOf(fx.category().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ignored) { }
                    }
                    viewer.playSound(new Location(w, fx.x(), fx.y(), fx.z()), snd, cat, fx.volume(), fx.pitch());
                }
            }
            model.sounds.clear();
        }
        if (!model.particles.isEmpty()) {
            if (playing && speed <= 8.0) {
                int cap = Math.min(32, model.particles.size());
                for (int i = 0; i < cap; i++) {
                    Recs.ParticleFx pf = model.particles.get(i);
                    NamespacedKey k = NamespacedKey.fromString(pf.particle().toLowerCase(Locale.ROOT));
                    Particle pt = k == null ? null : Registry.PARTICLE_TYPE.get(k);
                    if (pt == null) {
                        try { pt = Particle.valueOf(pf.particle().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ignored) { }
                    }
                    if (pt == null) continue;
                    try {
                        if (pt == Particle.DUST) {
                            Color c = Color.fromRGB(pf.colorRgb() >= 0 ? pf.colorRgb() : 0xFF55FF);
                            viewer.spawnParticle(pt, pf.x(), pf.y(), pf.z(), pf.count(), pf.ox(), pf.oy(), pf.oz(), pf.speed(),
                                    new Particle.DustOptions(c, 1.0f));
                        } else {
                            viewer.spawnParticle(pt, pf.x(), pf.y(), pf.z(), pf.count(), pf.ox(), pf.oy(), pf.oz(), pf.speed());
                        }
                    } catch (Throwable ignored) { }
                }
            }
            model.particles.clear();
        }
        if (!model.titles.isEmpty()) {
            if (playing && speed <= 4.0) {
                boolean shownAnyTitle = false;
                for (Recs.TitleFx tf : model.titles) {
                    switch (tf.kind()) {
                        case 2 -> { titleFadeIn = tf.fadeIn(); titleStay = tf.stay(); titleFadeOut = tf.fadeOut(); }
                        case 3 -> { viewer.clearTitle(); pendingSubtitle = Component.empty(); }
                        case 1 -> {
                            try { pendingSubtitle = GsonComponentSerializer.gson().deserialize(tf.json()); } catch (Throwable ignored) { }
                        }
                        case 0 -> {
                            try {
                                Component main = GsonComponentSerializer.gson().deserialize(tf.json());
                                Title.Times tm = Title.Times.times(Duration.ofMillis(Math.max(0, titleFadeIn) * 50L),
                                        Duration.ofMillis(Math.max(5, titleStay) * 50L),
                                        Duration.ofMillis(Math.max(0, titleFadeOut) * 50L));
                                viewer.showTitle(Title.title(main, pendingSubtitle, tm));
                                pendingSubtitle = Component.empty();
                                shownAnyTitle = true;
                            } catch (Throwable ignored) { }
                        }
                        default -> { }
                    }
                }
                if (!shownAnyTitle && !Component.empty().equals(pendingSubtitle)) {
                    Title.Times tm = Title.Times.times(Duration.ofMillis(Math.max(0, titleFadeIn) * 50L),
                            Duration.ofMillis(Math.max(5, titleStay) * 50L),
                            Duration.ofMillis(Math.max(0, titleFadeOut) * 50L));
                    viewer.showTitle(Title.title(Component.empty(), pendingSubtitle, tm));
                    pendingSubtitle = Component.empty();
                }
            }
            model.titles.clear();
        }
    }

    private void advance() {
        t += Math.max(1L, Math.round(50 * speed));
        if (t >= data.to) {
            t = data.to;
            applyUntil(t, true);
            if (data.live) { followLive(); return; }
            ended = true;
            playing = false;
            if (preSlowMoSpeed > 0) { speed = preSlowMoSpeed; preSlowMoSpeed = -1; slowMoUntil = -1; }
            host.giveControls(viewer, false, speed, camera.name().toLowerCase());
            viewer.sendMessage(PiText.component(host.prefix() + "&eEnd of recording. ")
                    .append(button("&a[Replay from start]", host.commandPrefix() + " seek 0:00", "Back to the beginning"))
                    .append(PiText.component(" "))
                    .append(button("&c[Exit]", host.commandPrefix() + " exit", "Leave the replay")));
            return;
        }
        applyUntil(t, true);
        // into the next segment?
        if (cursor >= recs.size() && segIdx + 1 < data.segments.size() && t >= data.segments.get(segIdx + 1).t0()) {
            List<Recs.Rec> nxt = nextSegReady();
            if (nxt == null) { if (nextSeg == null) preload(); return; }   // still decoding — hold a tick
            recs = nxt;
            segIdx++;
            cursor = 0;
            nextSeg = null; nextSegIdx = -1;
            applyUntil(t, true);
        } else if (segIdx + 1 < data.segments.size() && nextSeg == null) {
            long t0 = data.segments.get(segIdx).t0(), t1 = data.segments.get(segIdx + 1).t0();
            if (t - t0 > (t1 - t0) * 0.6) preload();
        }
    }

    private void preload() {
        int n = segIdx + 1;
        if (n >= data.segments.size()) return;
        File f = data.segments.get(n).file();
        nextSegIdx = n;
        nextSeg = CompletableFuture.supplyAsync(() -> {
            try { return SegmentReader.read(f); } catch (Exception e) { return List.of(); }
        }, host.worker());
    }

    private List<Recs.Rec> nextSegReady() {
        if (nextSeg == null || nextSegIdx != segIdx + 1 || !nextSeg.isDone()) return null;
        return nextSeg.getNow(null);
    }

    /** Live tail: every 2 s, re-read the index and the current segment and keep playing what's new. */
    private void followLive() {
        long now = System.currentTimeMillis();
        if (now - lastLiveRefresh < 2000) return;
        lastLiveRefresh = now;
        long liveDur = host.liveDuration(data);
        if (liveDur < 0) { data = reloadedFinished(); return; }
        File dir = data.dir;
        int seg = segIdx;
        host.worker().execute(() -> {
            try {
                SessionData fresh = SessionData.load(dir, liveDur);
                int last = fresh.segments.size() - 1;
                int use = Math.min(Math.max(seg, 0), last);
                List<Recs.Rec> list = SegmentReader.read(fresh.segments.get(use).file());
                Bukkit.getScheduler().runTask(host.plugin(), () -> {
                    if (closed) return;
                    data = fresh;
                    blocks.palette(fresh.palette);
                    long applied = model.lastT;
                    if (use != segIdx) { segIdx = use; }
                    recs = list;
                    cursor = 0;
                    while (cursor < recs.size() && recs.get(cursor).t() <= applied) cursor++;
                });
            } catch (Throwable ignored) { }
        });
    }

    private SessionData reloadedFinished() {
        // the session ended while we were tailing it — keep the data, just stop being "live"
        say("&7The live session has ended.");
        try { return SessionData.load(data.dir, -1); } catch (Exception e) { return data; }
    }

    // ── controls ─────────────────────────────────────────────────────────────────────────────────────
    public void togglePlay() {
        if (ended) { seek(data.from); ended = false; playing = true; }
        else playing = !playing;
        host.giveControls(viewer, playing, speed, camera.name().toLowerCase());
        hud();
    }

    public void jump(long deltaMs) { seek(t + deltaMs); }

    public void faster(boolean up) {
        int i = 0;
        for (int k = 0; k < SPEEDS.length; k++) if (Math.abs(SPEEDS[k] - speed) < 1e-6) i = k;
        i = Math.max(0, Math.min(SPEEDS.length - 1, i + (up ? 1 : -1)));
        setSpeed(SPEEDS[i]);
    }

    public void setSpeed(double s) {
        preSlowMoSpeed = -1;
        slowMoUntil = -1;
        speed = Math.max(0.1, Math.min(16, s));
        host.giveControls(viewer, playing, speed, camera.name().toLowerCase());
        hud();
    }

    public void marker(boolean next) {
        SessionData.Marker best = null;
        for (SessionData.Marker m : data.markers) {
            if (next && m.t() > t + 3500) { best = m; break; }
            if (!next && m.t() < t - 4000) best = m;
        }
        if (best == null) { say("&7No " + (next ? "later" : "earlier") + " marker."); return; }
        say(Narration.marker(best.kind(), best.text(), best.by()) + " &8@ " + clock(best.wall()));
        seek(best.t() - 3000);
    }

    public void cycleCamera() {
        setCamera(switch (camera) { case FREE -> Camera.FOLLOW; case FOLLOW -> Camera.EYES; case EYES -> Camera.FREE; });
    }

    /** Cycle which recorded player is tracked by FOLLOW / EYES camera (match replays). */
    public void cycleFocus() {
        List<ReplayModel.Ent> players = new ArrayList<>();
        for (ReplayModel.Ent e : model.entities.values()) {
            if ("minecraft:player".equals(e.type)) players.add(e);
        }
        if (players.isEmpty()) { say("&7No players in view right now."); return; }
        int idx = -1;
        for (int i = 0; i < players.size(); i++) if (players.get(i).eid == focusEid) { idx = i; break; }
        ReplayModel.Ent next = players.get((idx + 1) % players.size());
        focusEid = next.eid;
        focusName = playerName(next);
        say("&bCamera target: &f" + focusName);
        if (camera == Camera.EYES) {
            int fid = ents.fakeIdOf(next.eid);
            if (fid >= 0) sendCamera(fid);
        } else if (camera == Camera.FREE) {
            World w = host.playbackWorld(model.world == null ? viewer.getWorld().getName() : model.world);
            if (w != null) {
                Location av = new Location(w, next.x, next.y, next.z);
                Location eye = behind(av, next.yaw, 4, 2);
                Vector look = av.clone().add(0, 1.4, 0).toVector().subtract(eye.toVector());
                eye.setDirection(look);
                viewer.teleport(eye);
            }
        }
        hud();
    }

    private ReplayModel.Ent focusEnt() {
        if (focusEid >= 0) {
            ReplayModel.Ent e = model.entities.get(focusEid);
            if (e != null && ("minecraft:player".equals(e.type) || "minecraft:mannequin".equals(e.type))) return e;
        }
        for (ReplayModel.Ent e : model.entities.values()) {
            if ("minecraft:player".equals(e.type) && (e.flags < 0 || (e.flags & 0x20) == 0)) {
                focusEid = e.eid;
                focusName = playerName(e);
                return e;
            }
        }
        for (ReplayModel.Ent e : model.entities.values()) {
            if ("minecraft:player".equals(e.type)) {
                focusEid = e.eid;
                focusName = playerName(e);
                return e;
            }
        }
        for (ReplayModel.Ent e : model.entities.values()) {
            if ("minecraft:mannequin".equals(e.type)) return e;
        }
        return null;
    }

    private String playerName(ReplayModel.Ent e) {
        if (e.uuid != null && model.profiles.containsKey(e.uuid)) return model.profiles.get(e.uuid).name();
        if (e.profileMeta != null && e.profileMeta.name() != null && !e.profileMeta.name().isBlank()) return e.profileMeta.name();
        if (e.profileMeta != null && e.profileMeta.uuid() != null && model.profiles.containsKey(e.profileMeta.uuid()))
            return model.profiles.get(e.profileMeta.uuid()).name();
        return "Player";
    }

    public void setCamera(Camera c) {
        if (introCamActive) {
            introCamActive = false;
            userBrokeIntroCam = true;
            resetCamera();
        }
        if (c == camera) return;
        if (camera == Camera.EYES || introCamActive) resetCamera();
        introCamActive = false;
        camera = c;
        if (c == Camera.EYES) {
            int targetId;
            String targetName;
            if (model.avatar.known) {
                targetId = ents.avatarId();
                targetName = data.player;
            } else {
                ReplayModel.Ent fe = focusEnt();
                targetId = fe == null ? -1 : ents.fakeIdOf(fe.eid);
                targetName = fe == null ? "Player" : playerName(fe);
            }
            if (targetId < 0) { say("&7No player visible yet — wait a moment."); camera = Camera.FREE; return; }
            viewer.setGameMode(GameMode.SPECTATOR);
            sendCamera(targetId);
            say("&dEyes view &7— you're looking through " + targetName + "'s camera. &fSneak &7to leave.");
        }
        host.giveControls(viewer, playing, speed, camera.name().toLowerCase());
    }

    private void resetCamera() {
        sendCamera(viewer.getEntityId());
        viewer.setGameMode(GameMode.ADVENTURE);
        viewer.setAllowFlight(true);
        viewer.setFlying(true);
        host.giveControls(viewer, playing, speed, Camera.FREE.name().toLowerCase());
    }

    private int eyesTarget = -1;

    private void cameraTick() {
        World w = host.playbackWorld(model.world == null ? viewer.getWorld().getName() : model.world);
        if (w == null) return;
        if (data.match && camera == Camera.FREE && !userBrokeIntroCam && !model.avatar.known) {
            if (model.camTargetEid >= 0) {
                ReplayModel.Ent ce = model.entities.get(model.camTargetEid);
                int fid = ce == null ? -1 : ents.fakeIdOf(ce.eid);
                if (ce != null && fid >= 0) {
                    if (!introCamActive) {
                        introCamActive = true;
                        viewer.setGameMode(GameMode.SPECTATOR);
                    }
                    Location camLoc = new Location(w, ce.x, ce.y, ce.z, ce.yaw, ce.pitch);
                    if (!viewer.getWorld().equals(w) || viewer.getLocation().distanceSquared(camLoc) > 16) viewer.teleport(camLoc);
                    if (fid != eyesTarget) sendCamera(fid);
                    return;
                }
            } else if (introCamActive) {
                introCamActive = false;
                resetCamera();
                placed = true;
                placedOnActor = true;
                return;
            }
        }
        double tx, ty, tz;
        float tyaw;
        int clientTargetId;
        if (model.avatar.known) {
            tx = model.avatar.x; ty = model.avatar.y; tz = model.avatar.z;
            tyaw = model.avatar.yaw;
            clientTargetId = ents.avatarId();
        } else {
            ReplayModel.Ent fe = focusEnt();
            if (fe == null) return;
            tx = fe.x; ty = fe.y; tz = fe.z;
            tyaw = fe.yaw;
            clientTargetId = ents.fakeIdOf(fe.eid);
        }
        Location av = new Location(w, tx, ty, tz);
        if (camera == Camera.FOLLOW) {
            if (!viewer.getWorld().equals(w)) { viewer.teleport(av); return; }
            Location eye = behind(av, tyaw, 4, 2);
            Vector look = av.clone().add(0, 1.4, 0).toVector().subtract(eye.toVector());
            eye.setDirection(look);
            viewer.teleport(eye);
        } else if (camera == Camera.EYES) {
            // keep the real (spectator) body on the target so chunks and entity tracking follow it
            if (!viewer.getWorld().equals(w) || viewer.getLocation().distanceSquared(av) > 4) viewer.teleport(av);
            if (clientTargetId >= 0 && clientTargetId != eyesTarget) sendCamera(clientTargetId);   // respawned (seek)
        }
    }

    private void sendCamera(int entityId) {
        eyesTarget = entityId;
        try { PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerCamera(entityId)); } catch (Throwable ignored) { }
    }

    public void toggleMenuMirror() {
        if (data.match) { cycleFocus(); return; }
        menuMirror = !menuMirror;
        say(menuMirror ? "&aMirroring the subject's open menu." : "&7Menu mirror off.");
        if (menuMirror) model.menuChanged = true;
        else if (host.isMirrorHolder(viewer.getOpenInventory().getTopInventory().getHolder())) viewer.closeInventory();
    }

    public void timeline(int page) { timeline.open(this, page); }

    // ── narration, menus, HUD ────────────────────────────────────────────────────────────────────────
    private void narrate() {
        if (model.narration.isEmpty()) return;
        int n = 0;
        for (String line : model.narration) {
            if (data.match && line.startsWith("&c⚔ hit ")) continue;   // suppress Spy anti-cheat hit/reach spam in match replays
            if (n++ >= 8) { say("&8… (" + (model.narration.size() - 8) + " more at this speed)"); break; }
            boolean alert = line.contains("ALERT") || line.contains("MONEY");
            if (alert) lastAlertText = line;
            String tag = data.match ? "&8[" + clock(data.startWall + t) + "] " : "&8[&f" + data.player + " &8" + clock(data.startWall + t) + "] ";
            viewer.sendMessage(PiText.component(tag + line));
        }
        model.narration.clear();
    }

    private void menu() {
        if (data.match) { model.menuChanged = false; return; }
        if (!model.menuChanged) return;
        model.menuChanged = false;
        Inventory top = viewer.getOpenInventory().getTopInventory();
        boolean ours = host.isMirrorHolder(top.getHolder());
        if (model.menu == null) { if (ours) viewer.closeInventory(); return; }
        if (!menuMirror) {
            if (model.menu.state() == 1)
                viewer.sendMessage(PiText.component("&8[&f" + data.player + "&8] &7menu open: &f'" + strip(model.menu.title()) + "' ")
                        .append(button("&b[mirror it]", host.commandPrefix() + " menu", "Show the subject's menus on your screen as they change")));
            return;
        }
        Inventory inv = ours && top.getSize() == round9(model.menu.size()) ? top
                : Bukkit.createInventory(host.mirrorHolder(), round9(model.menu.size()),
                PiText.component("&8" + data.player + ": &7" + clip30(strip(model.menu.title()))));
        inv.clear();
        byte[][] items = model.menu.items();
        for (int i = 0; items != null && i < items.length && i < inv.getSize(); i++) {
            if (items[i] == null) continue;
            try { inv.setItem(i, ItemStack.deserializeBytes(items[i])); } catch (Throwable ignored) { }
        }
        if (inv != top) viewer.openInventory(inv);
    }

    public void hud() {
        long span = Math.max(1, data.to - data.from);
        float prog = (float) Math.max(0, Math.min(1, (double) (t - data.from) / span));
        String state = loading ? "&e⏳" : ended ? "&7■" : playing ? "&a▶" : "&e⏸";
        bar.name(PiText.component(state + " &f" + data.player + " &8· &7" + clock(data.startWall + t) + " &8· &f"
                + fmtDur(t - data.from) + "&7/&f" + fmtDur(span) + " &8· &bx" + ReplayControls.fmt(speed)
                + (data.live ? " &a● live" : "") + (camera != Camera.FREE ? " &8· &d" + camera.name().toLowerCase() : "")));
        bar.progress(prog);
        bar.color(lastAlertText != null ? BossBar.Color.RED : BossBar.Color.WHITE);

        if (introCamActive) {
            viewer.sendActionBar(PiText.component("&d✦ Starting Cinematic &8| &7Press &fSneak &7to skip / free cam &8| &7Speed &bx" + ReplayControls.fmt(speed)));
            return;
        }
        if (data.match || !model.avatar.known) {
            ReplayModel.Ent fe = focusEnt();
            String who = fe != null ? playerName(fe) : "Free view";
            viewer.sendActionBar(PiText.component("&b" + camera.name().toLowerCase() + " &8| &f" + who
                    + " &8| &7Speed &bx" + ReplayControls.fmt(speed)
                    + " &8| &f" + host.commandPrefix() + " focus"));
            return;
        }
        ReplayModel.Avatar a = model.avatar;
        StringBuilder sb = new StringBuilder();
        sb.append("&c❤ ").append(String.format("%.0f", a.health)).append(" &6🍖 ").append(a.food);
        sb.append(" &8| &fCPS ").append(model.cps());
        if (model.lastReach >= 0 && t - model.lastReachT < 3000)
            sb.append(" &8| ").append(model.lastReach > 3.05 ? "&c" : "&f").append("reach ").append(String.format("%.2f", model.lastReach));
        sb.append(" &8| ").append(keys(a.keys));
        if (a.held != null && !a.held.isEmpty()) sb.append(" &8| &7").append(a.held.replace("minecraft:", ""));
        if (!"SURVIVAL".equals(a.gameMode)) sb.append(" &8| &e").append(a.gameMode.toLowerCase());
        viewer.sendActionBar(PiText.component(sb.toString()));
    }

    private static String keys(int b) {
        return k(b, 1, "W") + k(b, 4, "A") + k(b, 2, "S") + k(b, 8, "D") + " " + k(b, 16, "⬆") + k(b, 32, "⇧") + k(b, 64, "»");
    }

    private static String k(int bits, int mask, String label) { return ((bits & mask) != 0 ? "&a" : "&8") + label; }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────────────
    private static Location behind(Location at, float yaw, double back, double up) {
        double rad = Math.toRadians(yaw);
        double dx = -Math.sin(rad), dz = Math.cos(rad);
        Location l = at.clone().add(-dx * back, up, -dz * back);
        l.setYaw(yaw);
        l.setPitch(20);
        return l;
    }

    void say(String s) { viewer.sendMessage(PiText.component(host.prefix() + s)); }

    public static Component button(String label, String cmd, String hover) {
        return PiText.component(label).clickEvent(ClickEvent.runCommand(cmd)).hoverEvent(HoverEvent.showText(PiText.component("&7" + hover)));
    }

    public static String clock(long wall) { return new SimpleDateFormat("HH:mm:ss").format(new Date(wall)); }

    public static String fmtDur(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60) : String.format("%d:%02d", s / 60, s % 60);
    }

    private static int round9(int size) { return Math.max(9, Math.min(54, (int) Math.ceil(size / 9.0) * 9)); }
    private static String strip(String s) { return s == null ? "menu" : org.bukkit.ChatColor.stripColor(s); }
    private static String clip30(String s) { return s.length() > 30 ? s.substring(0, 30) : s; }
}
