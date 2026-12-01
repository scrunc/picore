package org.illustro.picore.entrance;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Shared cinematic teleport warp service (orbiting BlockDisplay pillars, zap arcs, nausea,
 * and arrival pillars) for use by PixelProfiler (RTP/TPA), PixelUtilities (/spawn), etc.
 */
public final class PiWarps implements Listener {

    public static final class WarpOptions {
        private int durationSeconds = 5;
        private double minTps = 17.0;
        private String pillarBlock = "SEA_LANTERN";
        private int pillarCount = 4;
        private double pillarRadius = 1.8;
        private double pillarHeight = 3.0;
        private int pillarSplitTicks = 12;
        private int arrivalSeconds = 3;
        private String zapParticle = "ELECTRIC_SPARK";
        private boolean nauseaEnabled = true;
        private int nauseaAtSeconds = 1;
        private int nauseaTicks = 20;
        private int nauseaLevel = 1; // PotionEffect amplifier (1 = Nausea II)
        private String warmupParticle = "ENCHANT";
        private String title = "";
        private String subtitle = "";
        private String soundWarmup = "BLOCK_NOTE_BLOCK_PLING";
        private String soundCancel = "BLOCK_NOTE_BLOCK_BASS";
        private boolean cancelOnMove = true;
        private boolean cancelOnDamage = true;
        private String moveCancelMessage = "";
        private String damageCancelMessage = "";
        private Consumer<Player> onStart;
        private BiConsumer<Player, Integer> onTick;
        private BiConsumer<Player, String> onCancel;
        private EntranceStyle entranceStyle;

        public WarpOptions durationSeconds(int v) { this.durationSeconds = Math.max(1, v); return this; }
        public WarpOptions minTps(double v) { this.minTps = v; return this; }
        public WarpOptions pillarBlock(String v) { if (v != null && !v.isBlank()) this.pillarBlock = v; return this; }
        public WarpOptions pillarCount(int v) { this.pillarCount = Math.max(1, v); return this; }
        public WarpOptions pillarRadius(double v) { this.pillarRadius = Math.max(0.5, v); return this; }
        public WarpOptions pillarHeight(double v) { this.pillarHeight = Math.max(0.5, v); return this; }
        public WarpOptions pillarSplitTicks(int v) { this.pillarSplitTicks = Math.max(2, v); return this; }
        public WarpOptions arrivalSeconds(int v) { this.arrivalSeconds = Math.max(0, v); return this; }
        public WarpOptions zapParticle(String v) { this.zapParticle = v != null ? v : ""; return this; }
        public WarpOptions nauseaEnabled(boolean v) { this.nauseaEnabled = v; return this; }
        public WarpOptions nauseaAtSeconds(int v) { this.nauseaAtSeconds = Math.max(1, v); return this; }
        public WarpOptions nauseaTicks(int v) { this.nauseaTicks = Math.max(1, v); return this; }
        public WarpOptions nauseaLevel(int v) { this.nauseaLevel = Math.max(0, v); return this; }
        public WarpOptions warmupParticle(String v) { this.warmupParticle = v != null ? v : ""; return this; }
        public WarpOptions title(String v) { this.title = v != null ? v : ""; return this; }
        public WarpOptions subtitle(String v) { this.subtitle = v != null ? v : ""; return this; }
        public WarpOptions soundWarmup(String v) { this.soundWarmup = v != null ? v : ""; return this; }
        public WarpOptions soundCancel(String v) { this.soundCancel = v != null ? v : ""; return this; }
        public WarpOptions cancelOnMove(boolean v) { this.cancelOnMove = v; return this; }
        public WarpOptions cancelOnDamage(boolean v) { this.cancelOnDamage = v; return this; }
        public WarpOptions moveCancelMessage(String v) { this.moveCancelMessage = v != null ? v : ""; return this; }
        public WarpOptions damageCancelMessage(String v) { this.damageCancelMessage = v != null ? v : ""; return this; }
        public WarpOptions onStart(Consumer<Player> v) { this.onStart = v; return this; }
        public WarpOptions onTick(BiConsumer<Player, Integer> v) { this.onTick = v; return this; }
        public WarpOptions onCancel(BiConsumer<Player, String> v) { this.onCancel = v; return this; }
        public WarpOptions entranceStyle(EntranceStyle v) { this.entranceStyle = v; return this; }

        public int durationSeconds() { return durationSeconds; }
        public double minTps() { return minTps; }
        public int arrivalSeconds() { return arrivalSeconds; }
    }

    private static final class ActiveWarp {
        final Plugin owner;
        final UUID playerId;
        final WarpOptions opts;
        final Runnable onDone;
        final Location anchor;
        final int bx, by, bz;
        int remaining;
        BukkitTask task;
        BukkitTask rayTask;
        BukkitTask completeTask;
        List<BlockDisplay> pillars;
        PiEntrances.Playback entrancePlayback;

        ActiveWarp(Plugin owner, UUID playerId, WarpOptions opts, Runnable onDone, Location anchor) {
            this.owner = owner;
            this.playerId = playerId;
            this.opts = opts;
            this.onDone = onDone;
            this.anchor = anchor;
            this.bx = anchor.getBlockX();
            this.by = anchor.getBlockY();
            this.bz = anchor.getBlockZ();
            this.remaining = opts.entranceStyle != null
                    ? Math.max(1, (opts.entranceStyle.duration() + 19) / 20)
                    : opts.durationSeconds;
        }
    }

    private final Plugin plugin;
    private final Map<UUID, ActiveWarp> active = new ConcurrentHashMap<>();
    private final Set<Entity> warpEntities = ConcurrentHashMap.newKeySet();

    public PiWarps(Plugin plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getServicesManager().register(PiWarps.class, this, plugin, ServicePriority.Normal);
    }

    public static PiWarps service() {
        return Bukkit.getServicesManager().load(PiWarps.class);
    }

    public void shutdown() {
        for (UUID id : List.copyOf(active.keySet())) {
            ActiveWarp w = active.remove(id);
            if (w != null) cleanupWarp(w);
        }
        for (Entity e : List.copyOf(warpEntities)) {
            try { if (e != null) e.remove(); } catch (Throwable ignored) { }
        }
        warpEntities.clear();
        Bukkit.getServicesManager().unregister(PiWarps.class, this);
    }

    public boolean isWarping(UUID playerId) {
        return active.containsKey(playerId);
    }

    public boolean tpsOk(double minTps) {
        try { return Bukkit.getTPS()[0] >= minTps; } catch (Throwable t) { return true; }
    }

    /**
     * Start a cinematic warp charge-up on {@code target}. The animation itself acts as the timer;
     * when it finishes, {@code onDone} runs on the main thread.
     *
     * @return false if the player is already warping; true otherwise.
     */
    public boolean startWarp(Plugin owner, Player target, WarpOptions opts, Runnable onDone) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Start warps on the server thread");
        UUID id = target.getUniqueId();
        if (active.containsKey(id)) return false;

        WarpOptions o = opts != null ? opts : new WarpOptions();
        boolean visual = tpsOk(o.minTps);
        PiEntrances entrances = o.entranceStyle != null ? PiEntrances.service() : null;
        boolean useEntrance = visual && o.entranceStyle != null && entrances != null;

        ActiveWarp w = new ActiveWarp(owner, id, o, onDone, target.getLocation().clone());
        active.put(id, w);

        if (o.onStart != null) {
            try { o.onStart.accept(target); } catch (Throwable ignored) { }
        }
        tickWarp(target, w);

        if (useEntrance) {
            Location at = w.anchor;
            w.entrancePlayback = entrances.playArrival(owner, o.entranceStyle, at,
                    () -> at.getWorld() == null ? List.of() : at.getWorld().getNearbyPlayers(at, 24).stream()
                            .filter(viewer -> viewer.equals(target) || viewer.canSee(target)).toList(),
                    null);
            int totalTicks = Math.max(1, o.entranceStyle.duration());
            w.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                ActiveWarp cur = active.get(id);
                if (cur == null) return;
                cur.remaining--;
                if (cur.opts.nauseaEnabled && cur.remaining == cur.opts.nauseaAtSeconds && target.isOnline()) {
                    target.addPotionEffect(new PotionEffect(
                            PotionEffectType.NAUSEA, cur.opts.nauseaTicks, cur.opts.nauseaLevel, true, false, false));
                }
                if (cur.remaining > 0) tickWarp(target, cur);
            }, 20L, 20L);
            w.completeTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
                ActiveWarp cur = active.remove(id);
                if (cur == null) return;
                if (cur.task != null) cur.task.cancel();
                if (cur.entrancePlayback != null) {
                    try { cur.entrancePlayback.close(); } catch (Throwable ignored) { }
                    cur.entrancePlayback = null;
                }
                if (cur.onDone != null) cur.onDone.run();
            }, totalTicks);
            return true;
        }

        if (visual) {
            w.pillars = spawnWarpPillars(w.anchor, o);
            final int[] step = {0};
            w.rayTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                if (!active.containsKey(id) || !target.isOnline()) return;
                rotateAndZap(target, w, ++step[0]);
            }, 2L, 2L);
        }

        w.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            ActiveWarp cur = active.get(id);
            if (cur == null) return;
            cur.remaining--;
            if (visual && cur.opts.nauseaEnabled && cur.remaining == cur.opts.nauseaAtSeconds && target.isOnline()) {
                target.addPotionEffect(new PotionEffect(
                        PotionEffectType.NAUSEA, cur.opts.nauseaTicks, cur.opts.nauseaLevel, true, false, false));
            }
            if (cur.remaining <= 0) {
                active.remove(id);
                if (cur.task != null) cur.task.cancel();
                if (cur.rayTask != null) cur.rayTask.cancel();
                splitOutPillars(cur.pillars, cur.opts);
                if (cur.onDone != null) cur.onDone.run();
            } else {
                tickWarp(target, cur);
            }
        }, 20L, 20L);

        return true;
    }

    public void cancel(Player target, String reason) {
        if (target == null) return;
        ActiveWarp w = active.remove(target.getUniqueId());
        if (w == null) return;
        cleanupWarp(w);
        if (target.isOnline()) {
            playSound(target, w.opts.soundCancel, 1.0f);
            if ("move".equals(reason) && !w.opts.moveCancelMessage.isEmpty()) {
                target.sendMessage(color(w.opts.moveCancelMessage));
            } else if ("damage".equals(reason) && !w.opts.damageCancelMessage.isEmpty()) {
                target.sendMessage(color(w.opts.damageCancelMessage));
            }
        }
        if (w.opts.onCancel != null) {
            try { w.opts.onCancel.accept(target, reason); } catch (Throwable ignored) { }
        }
    }

    /** Spawn arrival pillars at {@code center} that rise, orbit for {@code arrivalSeconds}, then burst outward. */
    public void playArrivalPillars(Location center, WarpOptions opts) {
        if (center == null || center.getWorld() == null) return;
        WarpOptions o = opts != null ? opts : new WarpOptions();
        if (o.arrivalSeconds <= 0 || !tpsOk(o.minTps)) return;
        final List<BlockDisplay> pillars = spawnWarpPillars(center, o);
        if (pillars.isEmpty()) return;
        final int holdSteps = Math.max(1, o.arrivalSeconds * 20 / 2);
        final int count = pillars.size();
        new BukkitRunnable() {
            int step = 0;
            @Override public void run() {
                double turn = ++step * 0.12;
                for (int i = 0; i < count; i++) {
                    BlockDisplay d = pillars.get(i);
                    if (d == null || !d.isValid()) continue;
                    double a = turn + (Math.PI * 2 * i / count);
                    d.setInterpolationDelay(0);
                    d.setInterpolationDuration(2);
                    d.setTransformation(pillarTransform(a, o.pillarRadius, 0.3f, (float) o.pillarHeight));
                }
                if (step >= holdSteps) {
                    cancel();
                    splitOutPillars(pillars, o);
                }
            }
        }.runTaskTimer(plugin, 1L, 2L);
    }

    private void tickWarp(Player p, ActiveWarp w) {
        if (!w.opts.title.isEmpty() || !w.opts.subtitle.isEmpty()) {
            p.sendTitle(
                    color(w.opts.title.replace("%seconds%", String.valueOf(w.remaining))),
                    color(w.opts.subtitle.replace("%seconds%", String.valueOf(w.remaining))),
                    0, 25, 5);
        }
        spawnNamedParticle(p.getLocation().add(0, 1, 0), w.opts.warmupParticle, 24, 0.5, 0.9, 0.5, 0.02);
        float pitch = Math.min(2.0f, 0.8f + (w.opts.durationSeconds - w.remaining) * 0.2f);
        playSound(p, w.opts.soundWarmup, pitch);
        if (w.opts.onTick != null) {
            try { w.opts.onTick.accept(p, w.remaining); } catch (Throwable ignored) { }
        }
    }

    private void cleanupWarp(ActiveWarp w) {
        if (w.task != null) w.task.cancel();
        if (w.rayTask != null) w.rayTask.cancel();
        if (w.completeTask != null) w.completeTask.cancel();
        if (w.entrancePlayback != null) {
            try { w.entrancePlayback.close(); } catch (Throwable ignored) { }
            w.entrancePlayback = null;
        }
        if (w.pillars != null) {
            for (BlockDisplay d : w.pillars) {
                if (d != null) {
                    try { d.remove(); } catch (Throwable ignored) { }
                    warpEntities.remove(d);
                }
            }
            w.pillars.clear();
        }
    }

    private List<BlockDisplay> spawnWarpPillars(Location center, WarpOptions o) {
        final List<BlockDisplay> pillars = new ArrayList<>();
        final World w = center.getWorld();
        if (w == null) return pillars;
        BlockData block;
        try {
            Material bm = Material.matchMaterial(o.pillarBlock);
            block = (bm != null ? bm : Material.SEA_LANTERN).createBlockData();
        } catch (Throwable t) {
            block = Material.SEA_LANTERN.createBlockData();
        }
        final BlockData bd = block;
        final int count = Math.max(1, o.pillarCount);
        final Location base = center.clone();
        for (int i = 0; i < count; i++) {
            final double a0 = Math.PI * 2 * i / count;
            BlockDisplay d = w.spawn(base, BlockDisplay.class, e -> {
                e.setBlock(bd);
                e.setPersistent(false);
                try { e.setBrightness(new Display.Brightness(15, 15)); } catch (Throwable ignored) { }
                e.setTransformation(pillarTransform(a0, o.pillarRadius, 0.3f, (float) o.pillarHeight));
            });
            pillars.add(d);
            warpEntities.add(d);
        }
        return pillars;
    }

    private void rotateAndZap(Player target, ActiveWarp w, int step) {
        if (w.pillars == null || w.pillars.isEmpty()) return;
        Location anchor = w.anchor;
        Location hit = target.getLocation().add(0, 1, 0);
        double turn = step * 0.12;
        int count = w.pillars.size();
        for (int i = 0; i < count; i++) {
            BlockDisplay d = w.pillars.get(i);
            if (d == null || !d.isValid()) continue;
            double a = turn + (Math.PI * 2 * i / count);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(2);
            d.setTransformation(pillarTransform(a, w.opts.pillarRadius, 0.3f, (float) w.opts.pillarHeight));
            Location from = new Location(anchor.getWorld(),
                    anchor.getX() + Math.cos(a) * w.opts.pillarRadius,
                    anchor.getY() + w.opts.pillarHeight * 0.75,
                    anchor.getZ() + Math.sin(a) * w.opts.pillarRadius);
            drawZap(from, hit, w.opts.zapParticle);
        }
    }

    private void drawZap(Location from, Location to, String particleName) {
        if (from.getWorld() == null) return;
        Particle particle = parseParticle(particleName);
        if (particle == null) return;
        int pts = 8;
        double dx = (to.getX() - from.getX()) / pts;
        double dy = (to.getY() - from.getY()) / pts;
        double dz = (to.getZ() - from.getZ()) / pts;
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (int i = 0; i <= pts; i++) {
            double jitter = (i == 0 || i == pts) ? 0 : 0.18;
            double x = from.getX() + dx * i + rnd.nextGaussian() * jitter;
            double y = from.getY() + dy * i + rnd.nextGaussian() * jitter;
            double z = from.getZ() + dz * i + rnd.nextGaussian() * jitter;
            try { from.getWorld().spawnParticle(particle, x, y, z, 1, 0, 0, 0, 0); } catch (Throwable ignored) { }
        }
    }

    private void splitOutPillars(List<BlockDisplay> pillars, WarpOptions o) {
        if (pillars == null || pillars.isEmpty()) return;
        final int splitSteps = Math.max(1, o.pillarSplitTicks / 2);
        final int count = pillars.size();
        new BukkitRunnable() {
            int step = 0;
            @Override public void run() {
                double f = Math.min(1.0, step / (double) splitSteps);
                for (int i = 0; i < count; i++) {
                    BlockDisplay d = pillars.get(i);
                    if (d == null || !d.isValid()) continue;
                    double a = Math.PI * 2 * i / count;
                    double r = o.pillarRadius * (1 + f * 1.8);
                    float sc = (float) (0.3 * (1 - f));
                    float h = (float) (o.pillarHeight * (1 - f));
                    d.setInterpolationDelay(0);
                    d.setInterpolationDuration(2);
                    d.setTransformation(pillarTransform(a, r, Math.max(0.001f, sc), Math.max(0.001f, h)));
                }
                if (++step > splitSteps) {
                    for (BlockDisplay d : pillars) {
                        if (d != null) {
                            try { d.remove(); } catch (Throwable ignored) { }
                            warpEntities.remove(d);
                        }
                    }
                    pillars.clear();
                    cancel();
                }
            }
        }.runTaskTimer(plugin, 1L, 2L);
    }

    private static Transformation pillarTransform(double a, double radius, float widthScale, float heightScale) {
        float tx = (float) (Math.cos(a) * radius - widthScale / 2);
        float tz = (float) (Math.sin(a) * radius - widthScale / 2);
        Vector3f translation = new Vector3f(tx, 0f, tz);
        Quaternionf spin = new Quaternionf().rotateY((float) a);
        Vector3f scale = new Vector3f(widthScale, heightScale, widthScale);
        return new Transformation(translation, spin, scale, new Quaternionf());
    }

    private static void spawnNamedParticle(Location loc, String name, int count, double dx, double dy, double dz, double speed) {
        Particle particle = parseParticle(name);
        if (particle == null || loc.getWorld() == null) return;
        try { loc.getWorld().spawnParticle(particle, loc, count, dx, dy, dz, speed); } catch (Throwable ignored) { }
    }

    private static Particle parseParticle(String name) {
        if (name == null || name.isBlank()) return null;
        try { return Particle.valueOf(name.toUpperCase()); } catch (Throwable t) { return null; }
    }

    private static void playSound(Player p, String name, float pitch) {
        if (name == null || name.isBlank()) return;
        try { p.playSound(p.getLocation(), Sound.valueOf(name.toUpperCase()), 1.0f, pitch); } catch (Throwable ignored) { }
    }

    @SuppressWarnings("deprecation")
    private static String color(String s) {
        return s == null ? "" : ChatColor.translateAlternateColorCodes('&', s);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (active.isEmpty()) return;
        ActiveWarp w = active.get(e.getPlayer().getUniqueId());
        if (w == null || !w.opts.cancelOnMove || e.getTo() == null) return;
        if (e.getTo().getBlockX() != w.bx || e.getTo().getBlockY() != w.by || e.getTo().getBlockZ() != w.bz) {
            cancel(e.getPlayer(), "move");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (active.isEmpty() || !(e.getEntity() instanceof Player p)) return;
        ActiveWarp w = active.get(p.getUniqueId());
        if (w == null || !w.opts.cancelOnDamage) return;
        cancel(p, "damage");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        cancel(e.getPlayer(), "quit");
    }

    @EventHandler
    public void onOwnerDisable(PluginDisableEvent e) {
        for (UUID id : List.copyOf(active.keySet())) {
            ActiveWarp w = active.get(id);
            if (w != null && w.owner == e.getPlugin()) {
                active.remove(id);
                cleanupWarp(w);
            }
        }
    }
}
