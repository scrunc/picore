package org.illustro.picore.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.zip.GZIPInputStream;

/**
 * Spy v2 recording engine (ADR 0077, phase 1). Owns the active {@link Session}s, the packet tap, the
 * single writer thread, the "watched + nearby" routing table, block keyframes, clips, retention and the
 * audit log. The detector ({@code SpyManager}) and listener feed it Bukkit-side state.
 *
 * <p>Threads: packet tap = netty; routing, keyframes and self samples = main (Bukkit timers); encoding,
 * disk, clips, listing and retention = the writer thread. Sessions are only ever closed on the writer.
 */
public final class RecordingService {

    /** A session that wants a given player's inbound packets, and that player's actor index in it. */
    public record Route(Session session, int actor) { }

    /** A summary of one session on disk (read from its index.json). */
    public record SessionInfo(File dir, String player, UUID uuid, long startWall, long durationMs, boolean active,
                              int alerts, int markers, long bytes, String reason,
                              List<String> actors, String winner, int segments, String game,
                              int views, List<String> spectators) {
        public SessionInfo(File dir, String player, UUID uuid, long startWall, long durationMs, boolean active,
                           int alerts, int markers, long bytes, String reason) {
            this(dir, player, uuid, startWall, durationMs, active, alerts, markers, bytes, reason, List.of(), null, 0, null, 0, List.of());
        }
        public SessionInfo(File dir, String player, UUID uuid, long startWall, long durationMs, boolean active,
                           int alerts, int markers, long bytes, String reason,
                           List<String> actors, String winner, int segments, String game) {
            this(dir, player, uuid, startWall, durationMs, active, alerts, markers, bytes, reason, actors, winner, segments, game, 0, List.of());
        }
        public int spectatorCount() { return spectators == null ? 0 : spectators.size(); }
    }

    /** A summary of one saved clip. */
    public record ClipInfo(File dir, String id, String player, long fromWall, long toWall, String note, String by, long bytes) { }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final SimpleDateFormat STAMP = new SimpleDateFormat("yyyyMMdd-HHmmss");

    private final JavaPlugin plugin;
    private final File sessionsRoot, clipsRoot, auditFile;
    private final Map<UUID, Session> active = new ConcurrentHashMap<>();
    private final Map<Session, KeyState> keyStates = new HashMap<>();   // main thread
    private final Deque<Pending> pendingChunks = new ArrayDeque<>();    // main thread
    private volatile Map<UUID, Route[]> inRoutes = Map.of();
    private volatile Map<UUID, Session> outRoutes = Map.of();
    private final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "PixelUtilities-Spy-writer");
        t.setDaemon(true);
        return t;
    });
    private final PacketCapture capture = new PacketCapture(this);
    private final List<BukkitTask> tasks = new ArrayList<>();
    private Predicate<Player> excludeNearby = p -> false;

    // knobs
    private double nearbyRadius = 32;
    private int keyRadiusChunks = 2, keyVertical = 48, chunksPerTick = 2, maxQueue = 400_000;
    private long segmentMs = 60_000;
    private int retentionDays = 14;
    private long maxDiskBytes = 4096L * 1024 * 1024;

    public RecordingService(JavaPlugin plugin) {
        this(plugin, new File(plugin.getDataFolder(), "spy"));
    }

    public RecordingService(JavaPlugin plugin, File root) {
        this.plugin = plugin;
        this.sessionsRoot = new File(root, "sessions");
        this.clipsRoot = new File(root, "clips");
        this.auditFile = new File(root, "audit.log");
        prefetchOnJoin(plugin);
    }

    private static final java.util.concurrent.atomic.AtomicBoolean PREFETCHING = new java.util.concurrent.atomic.AtomicBoolean();

    /** Once per server: fetch SkinsRestorer skins in the background a few seconds after a join (after SR applied
     *  its own), so a match start or replay never waits on that lookup. */
    private static void prefetchOnJoin(JavaPlugin plugin) {
        if (!PREFETCHING.compareAndSet(false, true)) return;
        try {
            Bukkit.getPluginManager().registerEvents(new org.bukkit.event.Listener() {
                @org.bukkit.event.EventHandler
                public void join(org.bukkit.event.player.PlayerJoinEvent e) {
                    Player p = e.getPlayer();
                    Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) prefetchSkin(p); }, 60L);
                }
                @org.bukkit.event.EventHandler
                public void quit(org.bukkit.event.player.PlayerQuitEvent e) { SR_SKINS.remove(e.getPlayer().getUniqueId()); }
            }, plugin);
            Bukkit.getScheduler().runTaskLater(plugin, () -> Bukkit.getOnlinePlayers().forEach(RecordingService::prefetchSkin), 40L);
        } catch (Throwable error) {
            PREFETCHING.set(false);
        }
    }

    public void configure(org.bukkit.configuration.ConfigurationSection c) {
        if (c == null) return;
        nearbyRadius = Math.max(0, c.getDouble("nearby-radius", 32));
        keyRadiusChunks = Math.max(0, Math.min(6, c.getInt("keyframe-radius-chunks", 2)));
        keyVertical = Math.max(16, Math.min(192, c.getInt("keyframe-vertical", 48)));
        chunksPerTick = Math.max(1, Math.min(16, c.getInt("keyframe-chunks-per-tick", 2)));
        segmentMs = Math.max(10, c.getInt("segment-seconds", 60)) * 1000L;
        retentionDays = Math.max(1, c.getInt("retention-days", 14));
        maxDiskBytes = Math.max(64, c.getLong("max-disk-mb", 4096)) * 1024L * 1024L;
        maxQueue = Math.max(10_000, c.getInt("max-queued-records", 400_000));
    }

    /** Staff who must never be recorded as a "nearby" actor (e.g. analysts in ghost mode). */
    public void excludeNearby(Predicate<Player> p) { this.excludeNearby = p == null ? x -> false : p; }

    Map<UUID, Route[]> inRoutes() { return inRoutes; }
    Map<UUID, Session> outRoutes() { return outRoutes; }

    // ── lifecycle ────────────────────────────────────────────────────────────────────────────────────
    public void start() {
        PacketEvents.getAPI().getEventManager().registerListener(capture);
        writer.scheduleWithFixedDelay(this::drainAll, 250, 250, TimeUnit.MILLISECONDS);
        writer.scheduleWithFixedDelay(this::retention, 2, 360, TimeUnit.MINUTES);
        var sch = plugin.getServer().getScheduler();
        tasks.add(sch.runTaskTimer(plugin, this::rebuildRoutes, 10L, 10L));
        tasks.add(sch.runTaskTimer(plugin, this::tickKeyframes, 1L, 1L));
        tasks.add(sch.runTaskTimer(plugin, this::sampleSelf, 20L, 20L));
    }

    public void stop() {
        for (BukkitTask t : tasks) t.cancel();
        tasks.clear();
        try { PacketEvents.getAPI().getEventManager().unregisterListener(capture); } catch (Throwable ignored) { }
        inRoutes = Map.of();
        outRoutes = Map.of();
        List<Session> all = new ArrayList<>(active.values());
        active.clear();
        writer.execute(() -> {
            for (Session s : all) {
                try { s.close(); } catch (Throwable t) { plugin.getLogger().warning("Spy: closing " + s.name + " failed: " + t); }
            }
        });
        writer.shutdown();
        try {
            if (!writer.awaitTermination(15, TimeUnit.SECONDS)) plugin.getLogger().warning("Spy: writer did not finish in 15s.");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void drainAll() {
        for (Session s : active.values()) {
            try { s.drain(); } catch (Throwable t) { plugin.getLogger().warning("Spy: drain failed: " + t); }
        }
    }

    // ── sessions ─────────────────────────────────────────────────────────────────────────────────────
    public Session session(UUID id) { return active.get(id); }

    public boolean recording(UUID id) { return active.containsKey(id); }

    /** The live session recording into {@code dir}, or null if that folder is finished (or a clip). */
    public Session sessionFor(File dir) {
        for (Session s : active.values()) if (s.dir.equals(dir)) return s;
        return null;
    }

    /** Start (or keep) the recording for an online watched player. Main thread. */
    public Session begin(Player p, String reason, String by) {
        Session s = active.get(p.getUniqueId());
        if (s != null) return s;
        s = new Session(p.getUniqueId(), p.getName(), sessionsRoot, segmentMs, maxQueue, reason, by, plugin.getLogger());
        active.put(p.getUniqueId(), s);
        s.actor(p.getUniqueId(), p.getName());
        World w = p.getWorld();
        s.world(w.getName(), w.getMinHeight(), w.getMaxHeight());
        s.suspectEntityId(p.getEntityId());
        recordClientInfo(s, p);
        // the client learned these profiles at login, before routing started — record them from the server
        for (Player o : Bukkit.getOnlinePlayers()) s.add(profileOf(s, o));
        s.marker("start", reason, by);
        rebuildRoutes();
        return s;
    }

    /** Start (or keep) a region/match-scoped recording covering {@code bounds} and {@code initialParticipants}. Main thread. */
    public Session beginRegion(UUID sessionId, String name, String folderGroup, RegionBounds bounds,
                               java.util.Collection<UUID> initialParticipants, String reason, String by) {
        Session s = active.get(sessionId);
        if (s != null) return s;
        s = new Session(sessionId, name, sessionsRoot, segmentMs, maxQueue, reason, by, plugin.getLogger(), bounds, folderGroup);
        if (initialParticipants != null) s.participants.addAll(initialParticipants);
        active.put(sessionId, s);
        World w = Bukkit.getWorld(bounds.world());
        int minY = w != null ? w.getMinHeight() : -64;
        int maxY = w != null ? w.getMaxHeight() : 320;
        s.world(bounds.world(), minY, maxY);
        s.client("kind", "match");
        s.client("title", name);
        s.client("cx", bounds.centerX());
        s.client("cy", bounds.centerY());
        s.client("cz", bounds.centerZ());
        for (Player o : Bukkit.getOnlinePlayers()) s.add(profileOf(s, o));
        s.marker("start", reason, by);
        rebuildRoutes();
        return s;
    }

    /** Update the online/tracked participant set for a region/match session. Main thread. */
    public void setParticipants(UUID sessionId, java.util.Collection<UUID> participants) {
        Session s = active.get(sessionId);
        if (s == null || !s.isRegion()) return;
        s.participants.clear();
        if (participants != null) s.participants.addAll(participants);
        rebuildRoutes();
    }

    /** Suppress these player UUIDs from ever being spawned/captured as entities (e.g. match spectators). Main thread. */
    public void setIgnoredPlayers(UUID sessionId, java.util.Collection<UUID> uuids) {
        Session s = active.get(sessionId);
        if (s == null) return;
        s.ignoredUuids.clear();
        s.ignoredEids.clear();
        if (uuids != null && !uuids.isEmpty()) {
            s.ignoredUuids.addAll(uuids);
            List<Integer> rm = new ArrayList<>();
            for (UUID uid : uuids) {
                Player p = Bukkit.getPlayer(uid);
                if (p != null) {
                    s.ignoredEids.add(p.getEntityId());
                    rm.add(p.getEntityId());
                }
            }
            if (!rm.isEmpty()) s.add(new Recs.ERemove(s.t(), rm.stream().mapToInt(Integer::intValue).toArray()));
        }
    }

    /** Mark whether the match-start cinematic is active: hides flying camera players and hands off cleanly at the end. Main thread. */
    public void setIntro(UUID sessionId, boolean activeFlag) {
        Session s = active.get(sessionId);
        if (s == null || !s.isRegion()) return;
        if (s.introActive() == activeFlag) return;
        s.introActive(activeFlag);
        long t = s.t();
        s.add(new Recs.Event(t, "intro", activeFlag ? "1" : "0"));
        KeyState ks = keyStates.get(s);
        if (activeFlag) {
            List<Integer> rm = new ArrayList<>();
            for (UUID pid : s.participants) {
                Player p = Bukkit.getPlayer(pid);
                if (p != null) {
                    s.introHiddenEids.add(p.getEntityId());
                    rm.add(p.getEntityId());
                }
            }
            if (s.observerEntityId >= 0 && !rm.contains(s.observerEntityId)) {
                s.introHiddenEids.add(s.observerEntityId);
                rm.add(s.observerEntityId);
            }
            if (ks != null) ks.obsUuid = null;
            if (!rm.isEmpty()) s.add(new Recs.ERemove(t, rm.stream().mapToInt(Integer::intValue).toArray()));
        } else {
            s.introHiddenEids.clear();
            if (ks != null) ks.obsUuid = null;
            for (UUID pid : s.participants) {
                Player p = Bukkit.getPlayer(pid);
                if (p == null || !p.getWorld().getName().equals(s.region.world())) continue;
                if (p.getGameMode() == org.bukkit.GameMode.SPECTATOR) continue;
                emitPlayerSnapshot(s, p);
            }
        }
    }

    /** Whether the current observer client supports Mannequin packets (>= 1.21.9). */
    public boolean observerSupportsMannequins(UUID sessionId) {
        Session s = active.get(sessionId);
        if (s == null || s.observerUuid == null) return false;
        Player p = Bukkit.getPlayer(s.observerUuid);
        return p != null && supportsMannequins(p);
    }

    /** Emit a synthetic showcase stand NPC for older clients where server hides real Mannequins. Main thread. */
    public void emitIntroStand(UUID sessionId, int eid, Player p, Location at) {
        Session s = active.get(sessionId);
        if (s == null || p == null || at == null) return;
        long t = s.t();
        String[] tex = resolveSkin(p);
        s.add(profileOf(s, p));
        s.add(new Recs.ESpawn(t, eid, UUID.randomUUID(), "minecraft:mannequin",
                at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(), at.getYaw(), 0));
        s.add(new Recs.EProfileMeta(t, eid, 17, p.getName(), p.getUniqueId(),
                tex != null ? tex[0] : null, tex != null ? tex[1] : null));
        emitEquipment(s, eid, p, t);
    }

    /** Remove synthetic entity IDs recorded via {@link #emitIntroStand}. Main thread. */
    public void removeEntities(UUID sessionId, int[] eids) {
        Session s = active.get(sessionId);
        if (s == null || eids == null || eids.length == 0) return;
        s.add(new Recs.ERemove(s.t(), eids));
    }

    private void emitPlayerSnapshot(Session s, Player p) {
        long t = s.t();
        int eid = p.getEntityId();
        Location l = p.getLocation();
        s.add(profileOf(s, p));
        s.add(new Recs.ESpawn(t, eid, p.getUniqueId(), "minecraft:player", l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(), l.getYaw(), 0));
        int flags = (p.isVisualFire() ? 0x01 : 0) | (p.isSneaking() ? 0x02 : 0) | (p.isSprinting() ? 0x08 : 0)
                | (p.isSwimming() ? 0x10 : 0) | (p.isInvisible() ? 0x20 : 0) | (p.isGliding() ? 0x80 : 0);
        s.add(new Recs.EFlags(t, eid, flags));
        s.add(new Recs.EPose(t, eid, p.getPose().name()));
        String eqSig = emitEquipment(s, eid, p, t);
        if (p.getUniqueId().equals(s.observerUuid)) {
            KeyState ks = keyStates.get(s);
            if (ks != null) {
                ks.obsUuid = p.getUniqueId();
                ks.obsX = l.getX(); ks.obsY = l.getY(); ks.obsZ = l.getZ();
                ks.obsYaw = l.getYaw(); ks.obsPitch = l.getPitch();
                ks.obsHealth = p.getHealth();
                ks.obsFlags = flags;
                ks.obsPose = p.getPose().name();
                ks.obsEquip = eqSig;
            }
        }
    }

    private static String emitEquipment(Session s, int eid, Player p, long t) {
        var inv = p.getInventory();
        ItemStack[] slots = { inv.getItemInMainHand(), inv.getItemInOffHand(), inv.getBoots(), inv.getLeggings(), inv.getChestplate(), inv.getHelmet() };
        String[] slotNames = { "MAIN_HAND", "OFF_HAND", "BOOTS", "LEGGINGS", "CHEST_PLATE", "HELMET" };
        List<String> sn = new ArrayList<>(6), itNames = new ArrayList<>(6);
        List<Integer> amts = new ArrayList<>(6);
        StringBuilder sig = new StringBuilder();
        for (int i = 0; i < slots.length; i++) {
            ItemStack it = slots[i];
            boolean empty = it == null || it.getType().isAir();
            sn.add(slotNames[i]);
            String key = empty ? "" : it.getType().getKey().toString();
            itNames.add(key);
            amts.add(empty ? 0 : it.getAmount());
            sig.append(key).append('|');
        }
        s.add(new Recs.EEquip(t, eid, sn, itNames, amts));
        return sig.toString();
    }

    /** Increment the persisted view count for a replay session folder on disk (and live session if running). */
    public void recordView(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        writer.execute(() -> {
            Session live = sessionFor(dir);
            if (live != null) {
                live.incrementViews();
                live.flushNow();
                return;
            }
            File idx = new File(dir, "index.json");
            if (!idx.isFile()) return;
            try {
                JsonObject o = JsonParser.parseString(Files.readString(idx.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
                int next = (o.has("views") && o.get("views").isJsonPrimitive() ? o.get("views").getAsInt() : 0) + 1;
                o.addProperty("views", next);
                File tmp = new File(dir, "index.json.tmp");
                Files.writeString(tmp.toPath(), GSON.toJson(o), StandardCharsets.UTF_8);
                try { Files.move(tmp.toPath(), idx.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
                catch (IOException atomicUnsupported) { Files.move(tmp.toPath(), idx.toPath(), StandardCopyOption.REPLACE_EXISTING); }
            } catch (Throwable ignored) { }
        });
    }

    /** Trigger an automatic slow-motion highlight window inside a running recording. */
    public void slowMo(UUID sessionId, long durationMs, double speed, String label) {
        Session s = active.get(sessionId);
        if (s == null || s.closed()) return;
        s.add(new Recs.SlowMo(s.t(), durationMs, speed, label));
        if (label != null) s.marker("slowmo", label, null);
    }

    /** Stop recording a player or match (quit / unwatch / match end / disable). Main thread. */
    public void end(UUID id, String why) {
        Session s = active.remove(id);
        if (s == null) return;
        s.marker("end", why, null);
        keyStates.remove(s);
        pendingChunks.removeIf(p -> p.session == s);
        rebuildRoutes();
        writer.execute(s::close);
    }

    /** The suspect changed world (or respawned elsewhere). Main thread. */
    public void worldChanged(Player p) {
        Session s = active.get(p.getUniqueId());
        if (s == null) return;
        World w = p.getWorld();
        s.world(w.getName(), w.getMinHeight(), w.getMaxHeight());
        s.marker("world", w.getName(), null);
        KeyState ks = keyStates.get(s);
        if (ks != null) ks.reset();
    }

    /** A server-side copy of a player's name + skin, for replaying them (any player, any time). */
    static Recs.PInfo profileOf(Session s, Player o) {
        String[] tex = resolveSkin(o);
        return new Recs.PInfo(s.t(), o.getUniqueId(), o.getName(), tex != null ? tex[0] : null, tex != null ? tex[1] : null);
    }

    /** Resolve {value, signature} from Paper PlayerProfile, PacketEvents user profile, or SkinsRestorer if present. */
    static String[] resolveSkin(Player o) {
        try {
            for (var prop : o.getPlayerProfile().getProperties()) {
                if ("textures".equals(prop.getName()) && prop.getValue() != null) return new String[]{prop.getValue(), prop.getSignature()};
            }
        } catch (Throwable ignored) { }
        try {
            var user = PacketEvents.getAPI().getPlayerManager().getUser(o);
            if (user != null && user.getProfile() != null) {
                for (var tp : user.getProfile().getTextureProperties()) {
                    if ("textures".equals(tp.getName()) && tp.getValue() != null) return new String[]{tp.getValue(), tp.getSignature()};
                }
            }
        } catch (Throwable ignored) { }
        // SkinsRestorer's lookup can hit its database or Mojang: never on the main thread (a match start with a few
        // Bedrock/cracked players froze the server ~2 s). Cached per player; the first ask starts it in the background.
        if (!Bukkit.getPluginManager().isPluginEnabled("SkinsRestorer")) return null;
        String[] cached = SR_SKINS.get(o.getUniqueId());
        if (cached != null) return cached.length == 0 ? null : cached;
        if (Bukkit.isPrimaryThread()) {
            UUID id = o.getUniqueId();
            String name = o.getName();
            if (SR_LOOKUPS.add(id)) {
                SR_POOL.execute(() -> {
                    try { SR_SKINS.put(id, java.util.Objects.requireNonNullElse(skinsRestorer(id, name), new String[0])); }
                    finally { SR_LOOKUPS.remove(id); }
                });
            }
            return null;
        }
        String[] found = skinsRestorer(o.getUniqueId(), o.getName());
        SR_SKINS.put(o.getUniqueId(), found == null ? new String[0] : found);
        return found;
    }

    private static final Map<UUID, String[]> SR_SKINS = new ConcurrentHashMap<>();
    private static final java.util.Set<UUID> SR_LOOKUPS = ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.ExecutorService SR_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PiCore-skin-lookup");
        t.setDaemon(true);
        return t;
    });

    /** Start fetching a player's SkinsRestorer skin off-thread (join / match start) so recordings have it. */
    public static void prefetchSkin(Player o) {
        if (o != null && Bukkit.isPrimaryThread()) resolveSkin(o);
    }

    /** SkinsRestorer API by reflection (soft dependency). Any thread but the main one. */
    private static String[] skinsRestorer(UUID id, String name) {
        try {
            {
                Class<?> prov = Class.forName("net.skinsrestorer.api.SkinsRestorerProvider");
                Object api = prov.getMethod("get").invoke(null);
                Object ps = api.getClass().getMethod("getPlayerStorage").invoke(api);
                java.util.Optional<?> opt = (java.util.Optional<?>) ps.getClass()
                        .getMethod("getSkinForPlayer", UUID.class, String.class)
                        .invoke(ps, id, name);
                if (opt.isPresent()) {
                    Object prop = opt.get();
                    String val = strMethod(prop, "getValue", "value");
                    String sig = strMethod(prop, "getSignature", "signature");
                    if (val != null) return new String[]{val, sig};
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static String strMethod(Object target, String primary, String fallback) {
        try { return (String) target.getClass().getMethod(primary).invoke(target); }
        catch (Throwable ignored) {
            try { return (String) target.getClass().getMethod(fallback).invoke(target); }
            catch (Throwable ignored2) { return null; }
        }
    }

    /** The suspect's pose state as a compact key, so it is only written when it changes. */
    private static String poseKey(Player p) {
        int bits = (p.isGliding() ? 1 : 0) | (p.isRiptiding() ? 2 : 0) | (p.isSwimming() ? 4 : 0);
        return p.getPose().name() + "|" + bits;
    }

    private void recordClientInfo(Session s, Player p) {
        try { s.client("brand", p.getClientBrandName()); } catch (Throwable ignored) { }
        try {
            var user = PacketEvents.getAPI().getPlayerManager().getUser(p);
            if (user != null) {
                s.client("version", user.getClientVersion().getReleaseName());
                s.client("protocol", user.getClientVersion().getProtocolVersion());
            }
        } catch (Throwable ignored) { }
        try { s.client("channels", new ArrayList<>(p.getListeningPluginChannels())); } catch (Throwable ignored) { }
        try { s.client("locale", String.valueOf(p.locale())); } catch (Throwable ignored) { }
        try { s.client("viewDistance", p.getClientViewDistance()); } catch (Throwable ignored) { }
        try { s.client("mainHand", p.getMainHand().name()); } catch (Throwable ignored) { }
        try { s.client("address", p.getAddress() == null ? null : p.getAddress().getAddress().getHostAddress()); } catch (Throwable ignored) { }
    }

    // ── main-thread feeds ────────────────────────────────────────────────────────────────────────────
    /** Who routes where: every recorded suspect, plus players within {@code nearbyRadius} of them. */
    private void rebuildRoutes() {
        Map<UUID, List<Route>> in = new HashMap<>();
        Map<UUID, Session> out = new HashMap<>();
        double r2 = nearbyRadius * nearbyRadius;
        Location a = new Location(null, 0, 0, 0), b = new Location(null, 0, 0, 0);
        for (Session s : active.values()) {
            if (s.isRegion()) {
                String worldName = s.region.world();
                Player obs = null;
                for (UUID pid : s.participants) {
                    Player p = Bukkit.getPlayer(pid);
                    if (p == null || !p.getWorld().getName().equals(worldName)) continue;
                    boolean pSpec = p.getGameMode() == org.bukkit.GameMode.SPECTATOR;
                    boolean obsSpec = obs != null && obs.getGameMode() == org.bukkit.GameMode.SPECTATOR;
                    if (obs == null
                            || (obsSpec && !pSpec)
                            || (obsSpec == pSpec && !supportsMannequins(obs) && supportsMannequins(p))) {
                        obs = p;
                    }
                    int idx = s.actor(p.getUniqueId(), p.getName());
                    in.computeIfAbsent(p.getUniqueId(), k -> new ArrayList<>(1)).add(new Route(s, idx));
                }
                s.observerUuid = obs != null ? obs.getUniqueId() : null;
                if (obs != null) {
                    out.put(obs.getUniqueId(), s);
                    s.observerActor = s.actor(obs.getUniqueId(), obs.getName());
                    s.observerEntityId = obs.getEntityId();
                } else {
                    s.observerActor = -1;
                    s.observerEntityId = -1;
                }
                continue;
            }
            Player p = Bukkit.getPlayer(s.uuid);
            if (p == null) continue;
            out.put(s.uuid, s);
            in.computeIfAbsent(s.uuid, k -> new ArrayList<>(1)).add(new Route(s, 0));
            if (r2 <= 0) continue;
            p.getLocation(a);
            for (Player o : p.getWorld().getPlayers()) {
                if (o == p || excludeNearby.test(o)) continue;
                o.getLocation(b);
                double dx = a.getX() - b.getX(), dy = a.getY() - b.getY(), dz = a.getZ() - b.getZ();
                if (dx * dx + dy * dy + dz * dz > r2) continue;
                int idx = s.actor(o.getUniqueId(), o.getName());
                in.computeIfAbsent(o.getUniqueId(), k -> new ArrayList<>(1)).add(new Route(s, idx));
            }
        }
        Map<UUID, Route[]> frozen = new HashMap<>(in.size());
        for (Map.Entry<UUID, List<Route>> e : in.entrySet()) frozen.put(e.getKey(), e.getValue().toArray(new Route[0]));
        inRoutes = Collections.unmodifiableMap(frozen);
        outRoutes = Collections.unmodifiableMap(out);
    }

    private static boolean supportsMannequins(Player p) {
        if (p == null) return false;
        try {
            var vv = Bukkit.getPluginManager().getPlugin("ViaVersion");
            if (vv == null) return true;
            Class<?> via = Class.forName("com.viaversion.viaversion.api.Via", true, vv.getClass().getClassLoader());
            Object api = via.getMethod("getAPI").invoke(null);
            Object v = api.getClass().getMethod("getPlayerVersion", UUID.class).invoke(api, p.getUniqueId());
            return !(v instanceof Integer proto) || proto < 0 || proto >= 773;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Per-session keyframe bookkeeping (main thread). */
    private static final class KeyState {
        int cx = Integer.MIN_VALUE, cz = Integer.MIN_VALUE, keyY = Integer.MIN_VALUE;
        String pose = "";
        UUID obsUuid;
        double obsX, obsY, obsZ, obsHealth = 20;
        float obsYaw, obsPitch;
        int obsFlags = -1;
        String obsPose = "";
        String obsEquip = "";
        final Map<UUID, float[]> participantHealth = new HashMap<>();
        void reset() { cx = cz = keyY = Integer.MIN_VALUE; }
    }

    private record Pending(Session session, int cx, int cz, int keyY) { }

    public static long chunkKey(int cx, int cz) { return ((long) cx << 32) | (cz & 0xFFFFFFFFL); }

    /**
     * Block keyframes: when a session wants one (new segment / new world), or the suspect walked into new
     * chunks, or moved far vertically, queue the chunk columns around them — then snapshot a few per tick.
     */
    private void tickKeyframes() {
        boolean anyRegion = false;
        for (Session s : active.values()) {
            KeyState ks = keyStates.computeIfAbsent(s, k -> new KeyState());
            if (s.isRegion()) {
                anyRegion = true;
                sampleRegionObserver(s, ks);
                if (s.wantsKeyframe()) {
                    s.keyframeTaken();
                    pendingChunks.removeIf(pc -> pc.session == s);
                    s.keyedChunks.clear();
                    queueRegion(s);
                }
                drainResnap(s, ks.keyY);
                continue;
            }
            Player p = Bukkit.getPlayer(s.uuid);
            if (p == null) continue;
            String pk = poseKey(p);
            if (!pk.equals(ks.pose)) {
                ks.pose = pk;
                int bits = (p.isGliding() ? 1 : 0) | (p.isRiptiding() ? 2 : 0) | (p.isSwimming() ? 4 : 0);
                s.add(new Recs.SelfPose(s.t(), p.getPose().name(), bits));
            }
            Location l = p.getLocation();
            int cx = l.getBlockX() >> 4, cz = l.getBlockZ() >> 4, y = l.getBlockY();
            boolean full = s.wantsKeyframe() || ks.keyY == Integer.MIN_VALUE || Math.abs(y - ks.keyY) > keyVertical / 2;
            if (full) {
                s.keyframeTaken();
                pendingChunks.removeIf(pc -> pc.session == s);
                ks.keyY = y;
                ks.cx = cx; ks.cz = cz;
                s.keyedChunks.clear();
                queueRing(s, cx, cz, y, false);
            } else if (cx != ks.cx || cz != ks.cz) {
                ks.cx = cx; ks.cz = cz;
                queueRing(s, cx, cz, ks.keyY, true);   // only the newly entered chunks
            }
            drainResnap(s, ks.keyY);
        }
        int budget = anyRegion ? Math.max(chunksPerTick, 4) : chunksPerTick;
        for (int n = 0; n < budget && !pendingChunks.isEmpty(); n++) {
            Pending pc = pendingChunks.poll();
            Session s = pc.session;
            if (s.closed()) continue;
            World w;
            int from, to;
            if (s.isRegion()) {
                w = Bukkit.getWorld(s.region.world());
                if (w == null) continue;
                from = Math.max(w.getMinHeight(), s.region.minY() - 16);
                to = Math.min(w.getMaxHeight() - 1, s.region.maxY() + 16);
            } else {
                Player p = Bukkit.getPlayer(s.uuid);
                if (p == null) continue;
                w = p.getWorld();
                from = Math.max(w.getMinHeight(), pc.keyY - keyVertical);
                to = Math.min(w.getMaxHeight() - 1, pc.keyY + keyVertical - 1);
            }
            if (!w.isChunkLoaded(pc.cx, pc.cz)) continue;
            ChunkSnapshot snap = w.getChunkAt(pc.cx, pc.cz).getChunkSnapshot(false, false, false);
            s.add(new Recs.KeyChunk(s.t(), pc.cx, pc.cz, from, to, w.getMinHeight(), snap));
            s.keyedChunks.add(chunkKey(pc.cx, pc.cz));
        }
    }

    private void drainResnap(Session s, int keyY) {
        if (s.resnap.isEmpty()) return;
        for (java.util.Iterator<Long> it = s.resnap.iterator(); it.hasNext(); ) {
            long k = it.next();
            it.remove();
            int rx = (int) (k >> 32), rz = (int) k;
            boolean queued = false;
            for (Pending pc : pendingChunks) if (pc.session == s && pc.cx == rx && pc.cz == rz) { queued = true; break; }
            if (!queued) pendingChunks.add(new Pending(s, rx, rz, keyY));
        }
    }

    private void queueRegion(Session s) {
        RegionBounds b = s.region;
        int minCX = b.minX() >> 4, maxCX = b.maxX() >> 4, minCZ = b.minZ() >> 4, maxCZ = b.maxZ() >> 4;
        int midCX = (minCX + maxCX) / 2, midCZ = (minCZ + maxCZ) / 2;
        List<int[]> cols = new ArrayList<>();
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                int dx = cx - midCX, dz = cz - midCZ;
                cols.add(new int[]{cx, cz, dx * dx + dz * dz});
            }
        }
        cols.sort(Comparator.comparingInt(a -> a[2]));
        int midY = (int) Math.round(b.centerY());
        for (int[] c : cols) pendingChunks.add(new Pending(s, c[0], c[1], midY));
    }

    /** Sample the active observer player + all participants' health/absorption in a region/match session. */
    private void sampleRegionObserver(Session s, KeyState ks) {
        long tNow = s.t();
        for (UUID pid : s.participants) {
            Player hpPlayer = Bukkit.getPlayer(pid);
            if (hpPlayer == null || !hpPlayer.getWorld().getName().equals(s.region.world())) continue;
            var maxAttr = hpPlayer.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            float maxHp = maxAttr != null ? (float) maxAttr.getValue() : 20f;
            float hp = (float) hpPlayer.getHealth();
            float abs = (float) hpPlayer.getAbsorptionAmount();
            float[] prev = ks.participantHealth.get(pid);
            if (prev == null || Math.abs(prev[0] - hp) > 0.05f || Math.abs(prev[1] - maxHp) > 0.05f || Math.abs(prev[2] - abs) > 0.05f) {
                ks.participantHealth.put(pid, new float[]{hp, maxHp, abs});
                s.add(new Recs.EHealth(tNow, hpPlayer.getEntityId(), hp, maxHp, abs));
            }
        }
        if (s.introActive()) return;
        UUID obsId = s.observerUuid;
        Player obs = obsId == null ? null : Bukkit.getPlayer(obsId);
        if (obs == null || !obs.getWorld().getName().equals(s.region.world())) return;
        long t = s.t();
        int eid = obs.getEntityId();
        Location l = obs.getLocation();
        if (!obsId.equals(ks.obsUuid)) {
            ks.obsUuid = obsId;
            ks.obsX = l.getX(); ks.obsY = l.getY(); ks.obsZ = l.getZ();
            ks.obsYaw = l.getYaw(); ks.obsPitch = l.getPitch();
            ks.obsHealth = obs.getHealth();
            ks.obsFlags = -1;
            ks.obsPose = "";
            ks.obsEquip = "";
            s.add(profileOf(s, obs));
            s.add(new Recs.ESpawn(t, eid, obsId, "minecraft:player", l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(), l.getYaw(), 0));
        } else {
            double dx = l.getX() - ks.obsX, dy = l.getY() - ks.obsY, dz = l.getZ() - ks.obsZ;
            if (dx * dx + dy * dy + dz * dz > 1e-4 || Math.abs(l.getYaw() - ks.obsYaw) > 0.5f || Math.abs(l.getPitch() - ks.obsPitch) > 0.5f) {
                ks.obsX = l.getX(); ks.obsY = l.getY(); ks.obsZ = l.getZ();
                ks.obsYaw = l.getYaw(); ks.obsPitch = l.getPitch();
                s.add(new Recs.ETeleport(t, eid, l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(), obs.isOnGround()));
                s.add(new Recs.EHead(t, eid, l.getYaw()));
            }
        }
        int flags = (obs.isVisualFire() ? 0x01 : 0) | (obs.isSneaking() ? 0x02 : 0) | (obs.isSprinting() ? 0x08 : 0)
                | (obs.isSwimming() ? 0x10 : 0)
                | ((obs.isInvisible() || obs.getGameMode() == org.bukkit.GameMode.SPECTATOR) ? 0x20 : 0)
                | (obs.isGliding() ? 0x80 : 0);
        if (flags != ks.obsFlags) {
            ks.obsFlags = flags;
            s.add(new Recs.EFlags(t, eid, flags));
        }
        String pose = obs.getPose().name();
        if (!pose.equals(ks.obsPose)) {
            ks.obsPose = pose;
            s.add(new Recs.EPose(t, eid, pose));
        }
        if (obs.getHealth() < ks.obsHealth - 0.01) s.add(new Recs.EHurt(t, eid));
        ks.obsHealth = obs.getHealth();

        var inv = obs.getInventory();
        ItemStack[] slots = { inv.getItemInMainHand(), inv.getItemInOffHand(), inv.getBoots(), inv.getLeggings(), inv.getChestplate(), inv.getHelmet() };
        String[] slotNames = { "MAIN_HAND", "OFF_HAND", "BOOTS", "LEGGINGS", "CHEST_PLATE", "HELMET" };
        StringBuilder sig = new StringBuilder();
        for (ItemStack it : slots) sig.append(it == null || it.getType().isAir() ? "" : it.getType().getKey().toString()).append('|');
        String eqSig = sig.toString();
        if (!eqSig.equals(ks.obsEquip)) {
            ks.obsEquip = eqSig;
            List<String> sn = new ArrayList<>(6), itNames = new ArrayList<>(6);
            List<Integer> amts = new ArrayList<>(6);
            for (int i = 0; i < slots.length; i++) {
                ItemStack it = slots[i];
                boolean empty = it == null || it.getType().isAir();
                sn.add(slotNames[i]);
                itNames.add(empty ? "" : it.getType().getKey().toString());
                amts.add(empty ? 0 : it.getAmount());
            }
            s.add(new Recs.EEquip(t, eid, sn, itNames, amts));
        }
    }

    private void queueRing(Session s, int cx, int cz, int keyY, boolean onlyNew) {
        int r = keyRadiusChunks;
        // nearest-first so the area the suspect stands in is keyed before the edges
        List<int[]> ring = new ArrayList<>();
        for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) ring.add(new int[]{cx + dx, cz + dz, dx * dx + dz * dz});
        ring.sort(Comparator.comparingInt(a -> a[2]));
        for (int[] c : ring) {
            if (onlyNew && s.keyedChunks.contains(chunkKey(c[0], c[1]))) continue;
            pendingChunks.add(new Pending(s, c[0], c[1], keyY));
        }
    }

    /** Once a second: the suspect's server-side state (position, health, gear) and entity id. */
    private void sampleSelf() {
        for (Session s : active.values()) {
            if (s.isRegion()) continue;
            Player p = Bukkit.getPlayer(s.uuid);
            if (p == null) continue;
            Location l = p.getLocation();
            ItemStack held = p.getInventory().getItemInMainHand();
            ItemStack[] arm = p.getInventory().getArmorContents();
            String[] armor = new String[arm.length];
            for (int i = 0; i < arm.length; i++) armor[i] = arm[i] == null || arm[i].getType().isAir() ? "" : arm[i].getType().getKey().toString();
            s.suspectEntityId(p.getEntityId());
            s.add(new Recs.Self(s.t(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(), p.getHealth(),
                    p.getFoodLevel(), p.getGameMode().name(), p.getInventory().getHeldItemSlot(),
                    held.getType().isAir() ? "" : held.getType().getKey().toString(), armor, p.getEntityId()));
        }
    }

    // ── clips, marks, audit ──────────────────────────────────────────────────────────────────────────
    /**
     * Save the last {@code seconds} of a live session as a clip: copies the overlapping segments, the
     * palette and the index into {@code spy/clips/<id>/} with a clip.json. Runs on the writer thread;
     * {@code done} gets the clip folder (or null on failure) back on the main thread.
     */
    public void clip(Session s, int seconds, String note, String by, Consumer<File> done) {
        long now = s.t();
        long from = Math.max(0, now - seconds * 1000L);
        s.marker("clip", note, by);
        writer.execute(() -> {
            File result = null;
            try {
                s.flushNow();
                String id = safe(s.name) + "-" + stamp(System.currentTimeMillis());
                File dir = new File(clipsRoot, id);
                for (int n = 2; dir.exists(); n++) dir = new File(clipsRoot, id + "-" + n);
                if (!dir.mkdirs()) throw new IOException("cannot create " + dir);
                for (File seg : s.segmentsOverlapping(from, now)) copy(seg, new File(dir, seg.getName()));
                copy(new File(s.dir, "palette.txt"), new File(dir, "palette.txt"));
                copy(new File(s.dir, "index.json"), new File(dir, "session-index.json"));
                JsonObject c = new JsonObject();
                c.addProperty("format", Session.FORMAT);
                c.addProperty("id", dir.getName());
                c.addProperty("player", s.name);
                c.addProperty("uuid", s.uuid.toString());
                c.addProperty("session", s.dir.getParentFile().getName() + "/" + s.dir.getName());
                c.addProperty("from", from);
                c.addProperty("to", now);
                c.addProperty("fromWall", s.startWall + from);
                c.addProperty("toWall", s.startWall + now);
                if (note != null) c.addProperty("note", note);
                if (by != null) c.addProperty("by", by);
                c.addProperty("created", System.currentTimeMillis());
                Files.writeString(new File(dir, "clip.json").toPath(), GSON.toJson(c), StandardCharsets.UTF_8);
                result = dir;
                appendAudit(by, "clip", s.name, dir.getName() + " (" + seconds + "s)" + (note == null ? "" : " — " + note));
            } catch (Throwable t) {
                plugin.getLogger().warning("Spy: clip failed for " + s.name + ": " + t);
            }
            File r = result;
            Bukkit.getScheduler().runTask(plugin, () -> done.accept(r));
        });
    }

    /** Append one line to {@code spy/audit.log} (who did what to whom). Any thread. */
    public void audit(String staff, String action, String target, String detail) {
        writer.execute(() -> appendAudit(staff, action, target, detail));
    }

    private void appendAudit(String staff, String action, String target, String detail) {
        try {
            if (!auditFile.getParentFile().isDirectory()) auditFile.getParentFile().mkdirs();
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()) + " | " + (staff == null ? "console" : staff)
                    + " | " + action + " | " + (target == null ? "-" : target) + (detail == null ? "" : " | " + detail) + "\n";
            Files.writeString(auditFile.toPath(), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            plugin.getLogger().warning("Spy: audit write failed: " + e.getMessage());
        }
    }

    // ── listing (async, results on the main thread) ──────────────────────────────────────────────────
    public void listSessions(String player, Consumer<List<SessionInfo>> done) {
        writer.execute(() -> {
            List<SessionInfo> out = new ArrayList<>();
            File[] people = sessionsRoot.listFiles(File::isDirectory);
            if (people != null) for (File person : people) {
                if (player != null && !person.getName().toLowerCase().startsWith(safe(player).toLowerCase() + "-")) continue;
                File[] ss = person.listFiles(File::isDirectory);
                if (ss != null) for (File d : ss) {
                    SessionInfo si = readSession(d);
                    if (si != null) out.add(si);
                }
            }
            out.sort(Comparator.comparingLong(SessionInfo::startWall).reversed());
            Bukkit.getScheduler().runTask(plugin, () -> done.accept(out));
        });
    }

    private SessionInfo readSession(File d) {
        File idx = new File(d, "index.json");
        if (!idx.isFile()) return null;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(idx.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            UUID id = UUID.fromString(o.get("uuid").getAsString());
            Session live = active.get(id);
            boolean isLive = live != null && live.dir.equals(d);
            long dur = isLive ? live.durationMs() : o.get("durationMs").getAsLong();
            List<String> actors = new ArrayList<>();
            if (o.has("actors") && o.get("actors").isJsonArray()) {
                for (var el : o.getAsJsonArray("actors")) {
                    var ao = el.getAsJsonObject();
                    if (ao.has("name")) {
                        String an = ao.get("name").getAsString();
                        if (!actors.contains(an)) actors.add(an);
                    }
                }
            }
            String winner = null;
            int markerCount = 0;
            if (o.has("markers") && o.getAsJsonArray("markers") != null) {
                var ms = o.getAsJsonArray("markers");
                markerCount = ms.size();
                for (var el : ms) {
                    var mo = el.getAsJsonObject();
                    if (mo.has("kind") && "win".equals(mo.get("kind").getAsString()) && mo.has("text")) {
                        winner = mo.get("text").getAsString();
                    }
                }
            }
            int segCount = o.has("segments") && o.get("segments").isJsonArray() ? o.getAsJsonArray("segments").size() : 0;
            JsonObject client = o.has("client") && o.get("client").isJsonObject() ? o.getAsJsonObject("client") : null;
            String game = client != null && client.has("game") ? client.get("game").getAsString() : null;
            int views = isLive ? live.views() : (o.has("views") && o.get("views").isJsonPrimitive() ? o.get("views").getAsInt() : 0);
            List<String> spectators = new ArrayList<>();
            if (client != null && client.has("spectators") && client.get("spectators").isJsonArray()) {
                for (var el : client.getAsJsonArray("spectators")) {
                    if (el.isJsonPrimitive()) spectators.add(el.getAsString());
                }
            }
            return new SessionInfo(d, o.get("player").getAsString(), id, o.get("startWall").getAsLong(), dur, isLive,
                    o.has("alerts") ? o.get("alerts").getAsInt() : 0, markerCount, dirSize(d),
                    o.has("reason") ? o.get("reason").getAsString() : null,
                    Collections.unmodifiableList(actors), winner, segCount, game, views, Collections.unmodifiableList(spectators));
        } catch (Throwable t) {
            return null;
        }
    }

    /** Delete a finished recording directory on the writer thread (refuses live recordings). */
    public void deleteSession(File dir, Consumer<Boolean> done) {
        writer.execute(() -> {
            boolean ok = false;
            if (dir != null && dir.isDirectory() && sessionFor(dir) == null) {
                ok = deleteTree(dir);
            }
            boolean res = ok;
            if (done != null) Bukkit.getScheduler().runTask(plugin, () -> done.accept(res));
        });
    }

    public void listClips(String player, Consumer<List<ClipInfo>> done) {
        writer.execute(() -> {
            List<ClipInfo> out = new ArrayList<>();
            File[] cs = clipsRoot.listFiles(File::isDirectory);
            if (cs != null) for (File d : cs) {
                try {
                    JsonObject o = JsonParser.parseString(Files.readString(new File(d, "clip.json").toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
                    String who = o.get("player").getAsString();
                    if (player != null && !who.equalsIgnoreCase(player)) continue;
                    out.add(new ClipInfo(d, o.get("id").getAsString(), who, o.get("fromWall").getAsLong(), o.get("toWall").getAsLong(),
                            o.has("note") ? o.get("note").getAsString() : null, o.has("by") ? o.get("by").getAsString() : null, dirSize(d)));
                } catch (Throwable ignored) { }
            }
            out.sort(Comparator.comparingLong(ClipInfo::toWall).reversed());
            Bukkit.getScheduler().runTask(plugin, () -> done.accept(out));
        });
    }

    /**
     * Decode a session or clip folder and count its records by type — a format self-check until the
     * phase-2 viewer exists. {@code done} gets {type name → count} plus "_segments"/"_truncated" keys.
     */
    public void inspect(File dir, Consumer<Map<String, Long>> done) {
        writer.execute(() -> {
            Map<String, Long> counts = new TreeMap<>();
            Session live = null;
            for (Session s : active.values()) if (s.dir.equals(dir)) live = s;
            if (live != null) live.flushNow();
            File[] segs = dir.listFiles((d, n) -> n.startsWith("seg-") && n.endsWith(".spy"));
            if (segs != null) {
                java.util.Arrays.sort(segs);
                counts.put("_segments", (long) segs.length);
                for (File f : segs) {
                    try (InputStream in = new GZIPInputStream(new BufferedInputStream(new FileInputStream(f)))) {
                        Bin.In r = new Bin.In(in);
                        byte[] magic = new byte[4];
                        r.readFully(magic);
                        r.u8();   // format
                        while (true) {
                            int type = r.u8OrEnd();
                            if (type < 0) break;
                            r.varlong();
                            int len = r.varint();
                            r.skip(len);
                            counts.merge(Recs.name(type), 1L, Long::sum);
                        }
                    } catch (EOFException truncated) {
                        counts.merge("_truncated", 1L, Long::sum);   // in-progress segment: decodable up to the last flush
                    } catch (IOException e) {
                        counts.merge("_errors", 1L, Long::sum);
                    }
                }
            }
            Bukkit.getScheduler().runTask(plugin, () -> done.accept(counts));
        });
    }

    // ── retention ────────────────────────────────────────────────────────────────────────────────────
    /** Drop finished sessions older than {@code retentionDays}, then the oldest until under {@code maxDiskBytes}. Clips are kept. */
    private void retention() {
        try {
            List<File> finished = new ArrayList<>();
            File[] people = sessionsRoot.listFiles(File::isDirectory);
            if (people == null) return;
            java.util.Set<File> live = new java.util.HashSet<>();
            for (Session s : active.values()) live.add(s.dir);
            for (File person : people) {
                File[] ss = person.listFiles(File::isDirectory);
                if (ss != null) for (File d : ss) if (!live.contains(d)) finished.add(d);
            }
            finished.sort(Comparator.comparingLong(File::lastModified));
            long cutoff = System.currentTimeMillis() - retentionDays * 86_400_000L;
            long total = 0;
            Map<File, Long> sizes = new LinkedHashMap<>();
            for (File d : finished) { long n = dirSize(d); sizes.put(d, n); total += n; }
            for (Session s : active.values()) total += s.bytesOnDisk();
            int removed = 0;
            for (Map.Entry<File, Long> e : sizes.entrySet()) {
                File d = e.getKey();
                boolean old = d.lastModified() < cutoff;
                if (!old && total <= maxDiskBytes) continue;
                if (deleteTree(d)) { total -= e.getValue(); removed++; }
            }
            if (removed > 0) plugin.getLogger().info("Spy: retention removed " + removed + " old session(s).");
        } catch (Throwable t) {
            plugin.getLogger().warning("Spy: retention pass failed: " + t);
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────────────
    private static boolean deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        return f.delete();
    }

    private static long dirSize(File d) {
        File[] fs = d.listFiles();
        long n = 0;
        if (fs != null) for (File f : fs) n += f.isFile() ? f.length() : dirSize(f);
        return n;
    }

    private static void copy(File from, File to) throws IOException {
        if (from.isFile()) Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static synchronized String stamp(long ms) { return STAMP.format(new Date(ms)); }

    private static String safe(String s) { return s == null ? "unknown" : s.replaceAll("[^A-Za-z0-9_]", "_"); }
}
