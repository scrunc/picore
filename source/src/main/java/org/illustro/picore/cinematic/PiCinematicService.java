package org.illustro.picore.cinematic;

import com.destroystokyo.paper.event.player.PlayerStopSpectatingEntityEvent;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** PiCore's {@link PiCinematic}: spectator-locked camera entity + body doubles + timeline effects. */
public final class PiCinematicService implements PiCinematic, Listener {

    public static final String CINEMATIC_DISPLAY_KEY = "cinematic_display";

    private final Plugin plugin;
    private final NamespacedKey doubleTag;
    private final NamespacedKey displayTag;
    private final Map<UUID, Playback> active = new HashMap<>();
    private final List<Playback> running = new ArrayList<>();

    public PiCinematicService(Plugin plugin) {
        this.plugin = plugin;
        this.doubleTag = new NamespacedKey(plugin, "cinematic_double");
        this.displayTag = new NamespacedKey(plugin, CINEMATIC_DISPLAY_KEY);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getServicesManager().register(PiCinematic.class, this, plugin, ServicePriority.Normal);
        exportLensFolder();
        int swept = 0;
        for (World w : Bukkit.getWorlds()) for (Mannequin m : w.getEntitiesByClass(Mannequin.class)) if (isDouble(m)) { m.remove(); swept++; }
        plugin.getLogger().info("[PiCinematic] Camera engine ready." + (swept > 0 ? " Swept " + swept + " stray body double(s)." : ""));
    }

    public void shutdown() {
        for (Playback pb : new ArrayList<>(running)) pb.stop();
        HandlerList.unregisterAll(this);
        plugin.getServer().getServicesManager().unregister(PiCinematic.class, this);
    }

    // ---- the tour pack: letterbox + fade overlays (PiCore:cinema), pushed per viewer through PiPacks

    private org.illustro.picore.pack.PiPacks.Pack lensPack;
    private boolean lensPackTried;

    /** The registered tour pack, built on first use (null when the packs module or its HTTP host is off). */
    private org.illustro.picore.pack.PiPacks.Pack lensPack() {
        if (lensPack != null || lensPackTried) return lensPack;
        lensPackTried = true;
        if (!plugin.getConfig().getBoolean("cinematic.lens.enabled", true)) return null;
        if (!(plugin instanceof org.illustro.picore.PiCore core) || core.getPacks() == null) return null;
        try {
            java.io.File zip = new java.io.File(plugin.getDataFolder(), "cinema/lens-pack.zip");
            CinematicLens.buildPack(zip, Math.max(0.03, Math.min(0.3, plugin.getConfig().getDouble("cinematic.lens.bar-height", 0.12))));
            lensPack = core.getPacks().register(plugin, CinematicLens.PACK_ID, zip);
            if (lensPack == null) plugin.getLogger().warning("[PiCinematic] tour pack not hosted (packs.http) - films play without bars and fades.");
        } catch (java.io.IOException | RuntimeException ex) {
            plugin.getLogger().warning("[PiCinematic] couldn't build the tour pack: " + ex);
        }
        return lensPack;
    }

    private org.illustro.picore.pack.PiPacks packs() {
        return plugin instanceof org.illustro.picore.PiCore core ? core.getPacks() : null;
    }

    /**
     * {@code cinematic.lens.in-server-pack: true}: the lens art ships inside the server's own pack (e.g. merged by
     * ItemsAdder from {@code plugins/PiCore/cinema/lens-pack/}), so PiCore never pushes a second pack for it.
     */
    private boolean inServerPack() {
        return plugin.getConfig().getBoolean("cinematic.lens.in-server-pack", false);
    }

    /** Writes the lens art unpacked to plugins/PiCore/cinema/lens-pack/ (for ItemsAdder's merge list). */
    void exportLensFolder() {
        if (!inServerPack() || !plugin.getConfig().getBoolean("cinematic.lens.enabled", true)) return;
        try {
            java.io.File zip = new java.io.File(plugin.getDataFolder(), "cinema/lens-pack.zip");
            CinematicLens.buildPack(zip, Math.max(0.03, Math.min(0.3, plugin.getConfig().getDouble("cinematic.lens.bar-height", 0.12))));
            java.io.File dir = new java.io.File(plugin.getDataFolder(), "cinema/lens-pack");
            int n = 0;
            try (var zin = new java.util.zip.ZipInputStream(new java.io.FileInputStream(zip))) {
                java.util.zip.ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    if (e.isDirectory() || e.getName().contains("..")) continue;
                    java.io.File out = new java.io.File(dir, e.getName());
                    out.getParentFile().mkdirs();
                    byte[] data = zin.readAllBytes();
                    if (out.isFile() && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(out.toPath()), data)) continue;
                    java.nio.file.Files.write(out.toPath(), data);
                    n++;
                }
            }
            plugin.getLogger().info("[PiCinematic] lens art in plugins/" + plugin.getName() + "/cinema/lens-pack "
                    + (n > 0 ? "updated (" + n + " file(s)): merge it into the server pack (ItemsAdder: /iazip)." : "is up to date."));
        } catch (java.io.IOException | RuntimeException ex) {
            plugin.getLogger().warning("[PiCinematic] couldn't write the lens folder: " + ex);
        }
    }

    boolean hasLensPack(Player p) {
        if (inServerPack()) return plugin.getConfig().getBoolean("cinematic.lens.enabled", true);
        var pack = lensPack(); var packs = packs();
        return pack != null && packs != null && packs.isLoaded(p, plugin, CinematicLens.PACK_ID);
    }

    /** Start sending the tour pack to {@code p} unless they have it, can't take it, or already said no. */
    private boolean pushLensPack(Player p) {
        if (inServerPack()) return false;                                      // it's in the main pack already
        var pack = lensPack(); var packs = packs();
        if (pack == null || packs == null || !packs.supports(p)) return false;
        var st = packs.status(p, plugin, CinematicLens.PACK_ID);
        if (st == org.illustro.picore.pack.PackStatus.LOADED || st == org.illustro.picore.pack.PackStatus.PENDING) return st == org.illustro.picore.pack.PackStatus.PENDING;
        if (st == org.illustro.picore.pack.PackStatus.DECLINED || st == org.illustro.picore.pack.PackStatus.UNSUPPORTED) return false;
        packs.load(p, plugin, CinematicLens.PACK_ID, true);                     // kept for the session: one reload only
        return true;
    }

    /** Preload the tour pack once the player's main server pack is on, so a film never waits for it. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPackLoaded(org.bukkit.event.player.PlayerResourcePackStatusEvent e) {
        if (e.getStatus() != org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED) return;
        if (inServerPack() || !plugin.getConfig().getBoolean("cinematic.lens.preload-on-join", true)) return;
        var pack = lensPack();
        if (pack == null || pack.uuid().equals(e.getID())) return;
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline() && !active.containsKey(p.getUniqueId())) pushLensPack(p); }, 40L);
    }

    // ---- crash safety: what a viewer had is also written on the player, so a crash mid-shot can't strand them

    private NamespacedKey savedKey() { return new NamespacedKey(plugin, "cinematic_saved"); }

    private void remember(Player p, GameMode mode, Location at, boolean allowFlight, boolean flying) {
        if (at.getWorld() == null) return;
        String v = mode.name() + ";" + at.getWorld().getName() + ";" + at.getX() + ";" + at.getY() + ";" + at.getZ() + ";"
                + at.getYaw() + ";" + at.getPitch() + ";" + allowFlight + ";" + flying;
        p.getPersistentDataContainer().set(savedKey(), PersistentDataType.STRING, v);
    }

    private void forget(Player p) { p.getPersistentDataContainer().remove(savedKey()); }

    /** Joined with a record but no running shot (the server stopped mid-cinematic): put them back. */
    private void recover(Player p) {
        String v = p.getPersistentDataContainer().get(savedKey(), PersistentDataType.STRING);
        if (v == null || active.containsKey(p.getUniqueId())) return;
        forget(p);
        try {
            String[] f = v.split(";");
            World w = Bukkit.getWorld(f[1]);
            GameMode mode = GameMode.valueOf(f[0]);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!p.isOnline()) return;
                p.setGameMode(mode);
                if (w != null) p.teleport(new Location(w, Double.parseDouble(f[2]), Double.parseDouble(f[3]), Double.parseDouble(f[4]),
                        Float.parseFloat(f[5]), Float.parseFloat(f[6])));
                if (mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE) {
                    p.setAllowFlight(Boolean.parseBoolean(f[7]));
                    if (p.getAllowFlight()) p.setFlying(Boolean.parseBoolean(f[8]));
                }
                plugin.getLogger().info("[PiCinematic] " + p.getName() + " was in a cinematic when the server stopped - put back.");
            });
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("[PiCinematic] couldn't restore " + p.getName() + ": " + ex);
        }
    }

    private boolean isDouble(Entity e) {
        return e instanceof Mannequin && e.getPersistentDataContainer().has(doubleTag, PersistentDataType.BYTE);
    }

    @Override
    public CinematicPlayback play(Plugin owner, Cinematic shot, Collection<? extends Player> viewers, Runnable onEnd) {
        for (Player p : viewers) release(p);
        Playback pb = new Playback(shot, onEnd);
        running.add(pb);
        for (Player p : viewers) if (p.isOnline()) pb.add(p);           // any world: they're brought there and back
        try {
            pb.begin();
        } catch (RuntimeException ex) {                 // e.g. the start world is gone: don't keep the viewers in it
            plugin.getLogger().log(java.util.logging.Level.WARNING, "[PiCinematic] could not start - viewers put back", ex);
            pb.running = true;
            pb.stop();
        }
        return pb;
    }

    @Override public boolean inCinematic(Player p) { return active.containsKey(p.getUniqueId()); }

    @Override
    public void release(Player p) {
        Playback pb = active.get(p.getUniqueId());
        if (pb != null) pb.release(p);
    }

    // ---- the viewer can't shift out of the camera, and quitting hands them back before their data is saved

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onStopSpectating(PlayerStopSpectatingEntityEvent e) {
        Playback pb = active.get(e.getPlayer().getUniqueId());
        if (pb == null || !pb.running || pb.camera == null || !pb.camera.equals(e.getSpectatorTarget())) return;
        if (pb.shot.skippable() && pb.started) { pb.release(e.getPlayer()); return; }   // sneak = skip
        e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent e) { release(e.getPlayer()); }

    /** A client too old for Mannequins joining while a double stands somewhere: hide it from them (protocol error). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent e) {
        recover(e.getPlayer());
        for (Playback pb : running) pb.hideActorsFrom(e.getPlayer());
        for (Playback pb : running) {
            if (pb.doubles.isEmpty() || pb.knowsMannequins(e.getPlayer())) continue;
            for (Mannequin m : pb.doubles) e.getPlayer().hideEntity(plugin, m);
        }
    }

    /** True only while PiCinematic itself spawns a body double. */
    private boolean spawningDouble;

    /** WorldGuard's {@code mob-spawning: deny} (with block-plugin-spawning) kills plugin-spawned creatures,
     *  Mannequins included — our own body double always gets through. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDoubleSpawn(org.bukkit.event.entity.CreatureSpawnEvent e) {
        if (spawningDouble && e.getEntity() instanceof Mannequin) e.setCancelled(false);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDoubleSpawnGeneric(org.bukkit.event.entity.EntitySpawnEvent e) {
        if (spawningDouble && e.getEntity() instanceof Mannequin) e.setCancelled(false);
    }

    /** Until a viewer is locked onto the camera they're a free spectator — keep them where the camera is. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(org.bukkit.event.player.PlayerMoveEvent e) {
        Playback pb = active.get(e.getPlayer().getUniqueId());
        if (pb == null || pb.attached.contains(e.getPlayer().getUniqueId())) return;
        var to = e.getTo();
        if (to.getX() != e.getFrom().getX() || to.getY() != e.getFrom().getY() || to.getZ() != e.getFrom().getZ()) {
            e.setTo(e.getFrom().clone().setDirection(to.getDirection()));
        }
    }

    // ---- the client must have the camera entity loaded before it'll accept "spectate this"; the server sends the
    //      spawn right after this event, so the viewer is locked on two ticks later.

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTrack(io.papermc.paper.event.player.PlayerTrackEntityEvent e) {
        Playback pb = active.get(e.getPlayer().getUniqueId());
        if (pb != null && pb.camera != null && pb.camera.equals(e.getEntity())) pb.tracked(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onUntrack(io.papermc.paper.event.player.PlayerUntrackEntityEvent e) {
        Playback pb = active.get(e.getPlayer().getUniqueId());
        if (pb != null && pb.camera != null && pb.camera.equals(e.getEntity())) pb.untracked(e.getPlayer());
    }

    // =====================================================================================================

    private final class Playback implements CinematicPlayback {

        private record Saved(GameMode mode, Location at, boolean allowFlight, boolean flying) { }

        private final Cinematic shot;
        private final Runnable onEnd;
        private final Map<UUID, Saved> saved = new LinkedHashMap<>();
        private final Map<UUID, Integer> vignetteUntil = new HashMap<>(), frostUntil = new HashMap<>();
        private final List<Mannequin> doubles = new ArrayList<>();
        private final List<Location> doubleSpots = new ArrayList<>();
        private BlockDisplay camera;
        private BukkitTask task;
        private int tick;
        private int age;                                       // ticks since begin (the timeline waits for attach)
        private boolean started;
        private final Map<UUID, Integer> attachAt = new HashMap<>();   // viewer -> age to lock them on
        private final java.util.Set<UUID> attached = new java.util.HashSet<>();
        private final Map<UUID, Integer> lastLock = new HashMap<>();
        private final java.util.Set<UUID> lastViewers = new java.util.LinkedHashSet<>();   // everyone who ever watched
        private boolean running;
        private final Map<CinematicActor, Mannequin> actorEnts = new HashMap<>();
        private final Map<org.bukkit.entity.TextDisplay, Integer> bubbles = new HashMap<>();
        private final java.util.Set<CinematicActor> actorDone = new java.util.HashSet<>();
        private int shakeLeft, shakeTotal;
        private double shakeStrength;
        // ---- v3: the lens, the chapter HUD, subtitles, floating labels, outlines
        private CinematicLens lens;
        private final java.util.Set<UUID> packWait = new java.util.HashSet<>();   // viewers still loading the tour pack
        private net.kyori.adventure.bossbar.BossBar hud;
        private Cinematic.Chapter hudChapter;
        private record Caption(String speaker, String text, int start, int end, boolean typewriter) { }
        private final Map<UUID, Caption> captions = new HashMap<>();
        private final Map<UUID, Integer> captionShown = new HashMap<>();
        private record Label(org.bukkit.entity.Display display, int born, int end, float scale) { }
        private final List<Label> labels = new ArrayList<>();
        private final java.util.Random rng = new java.util.Random();

        Playback(Cinematic shot, Runnable onEnd) {
            this.shot = shot;
            this.onEnd = onEnd;
        }

        private CinematicStyle style() { return shot.style(); }

        /** Viewer-only sky, weather, music and chapter bar. Also for late joiners. */
        private void applyStyle(Player p, boolean music) {
            CinematicStyle s = style();
            if (s.changesSky()) p.setPlayerTime(s.timeAt(shot.length() <= 0 ? 0 : tick / (double) shot.length()), false);
            if ("clear".equalsIgnoreCase(s.weather())) p.setPlayerWeather(org.bukkit.WeatherType.CLEAR);
            else if ("rain".equalsIgnoreCase(s.weather())) p.setPlayerWeather(org.bukkit.WeatherType.DOWNFALL);
            if (hud != null) p.showBossBar(hud);
            if (music && s.hasMusic()) p.playSound(p, s.music(), org.bukkit.SoundCategory.RECORDS, s.musicVolume(), s.musicPitch());
        }

        private void unapplyStyle(Player p) {
            CinematicStyle s = style();
            if (s.changesSky()) p.resetPlayerTime();
            if (!s.weather().isBlank()) p.resetPlayerWeather();
            if (hud != null) p.hideBossBar(hud);
            if (s.hasMusic()) p.stopSound(s.music(), org.bukkit.SoundCategory.RECORDS);
            if (captions.remove(p.getUniqueId()) != null) p.sendActionBar(Component.empty());
            captionShown.remove(p.getUniqueId());
        }

        private Component hudTitle() {
            String chapter = hudChapter == null ? "" : hudChapter.name();
            String t = style().hudTitle().isBlank() ? "" : style().hudTitle();
            String line = t + (!t.isEmpty() && !chapter.isEmpty() ? " &8· " : "") + (chapter.isEmpty() ? "" : "&f" + chapter)
                    + (shot.skippable() ? "   &8⇧ sneak to skip" : "");
            return CinematicEffect.personal(null, line);
        }

        private void tickHud() {
            if (hud == null) return;
            Cinematic.Chapter c = shot.chapterAt(tick);
            if (c != hudChapter) { hudChapter = c; hud.name(hudTitle()); }
            if (tick % 4 == 0) hud.progress((float) Math.max(0, Math.min(1, tick / (double) Math.max(1, shot.length()))));
        }

        /** Petals, ash, motes ... drifting through the frame, just ahead of the lens (viewers only). */
        private void tickAtmosphere(Location pose, List<Player> vs) {
            CinematicStyle s = style();
            if (s.atmosphere() == null || s.atmosphereCount() <= 0) return;
            double r = Math.max(1, s.atmosphereRadius());
            org.bukkit.util.Vector ahead = pose.getDirection().multiply(r * 0.6);
            for (int i = 0; i < s.atmosphereCount(); i++) {
                Location at = pose.clone().add(ahead).add((rng.nextDouble() - 0.5) * 2 * r, (rng.nextDouble() - 0.3) * r, (rng.nextDouble() - 0.5) * 2 * r);
                for (Player p : vs) {
                    try { p.spawnParticle(s.atmosphere(), at, 1, 0.1, 0.1, 0.1, 0.005); } catch (RuntimeException ignored) { }
                }
            }
        }

        private void tickCaptions(List<Player> vs) {
            for (Player p : vs) {
                Caption c = captions.get(p.getUniqueId());
                if (c == null) continue;
                if (tick >= c.end) {
                    captions.remove(p.getUniqueId());
                    captionShown.remove(p.getUniqueId());
                    p.sendActionBar(Component.empty());
                    continue;
                }
                int visible = visibleLength(c.text);
                int shown = c.typewriter ? Math.min(visible, (int) Math.ceil((tick - c.start + 1) * 1.6)) : visible;
                Integer last = captionShown.get(p.getUniqueId());
                boolean typing = last == null || shown != last;
                if (!typing && (tick - c.start) % 20 != 0) continue;                // hold: refresh before it fades
                captionShown.put(p.getUniqueId(), shown);
                String speaker = c.speaker == null || c.speaker.isBlank() ? "" : c.speaker + " &8· &f";
                p.sendActionBar(CinematicEffect.personal(p, speaker + prefix(c.text, shown)));
                if (typing && c.typewriter && shown < visible && shown % 3 == 0)
                    p.playSound(p, Sound.BLOCK_NOTE_BLOCK_HAT, 0.06f, 1.9f);
            }
        }

        /** Characters a reader sees in a & coloured string ({player} counts as a name's worth). */
        private static int visibleLength(String s) { return prefixVisible(s, Integer.MAX_VALUE).length(); }

        private static String prefix(String s, int n) { return new String(prefixVisible(s, n).text); }

        private record Cut(char[] text, int length) { }

        private static Cut prefixVisible(String s, int n) {
            StringBuilder out = new StringBuilder();
            int seen = 0;
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch == '&' && i + 1 < s.length()) { out.append(ch).append(s.charAt(++i)); continue; }
                if (ch == '{') {                                     // keep {player} whole
                    int close = s.indexOf('}', i);
                    if (close > i) {
                        if (seen >= n) break;
                        out.append(s, i, close + 1); seen += 6; i = close; continue;
                    }
                }
                if (seen >= n) break;
                out.append(ch);
                seen++;
            }
            return new Cut(out.toString().toCharArray(), seen);
        }

        private void tickLabels() {
            for (Label l : new ArrayList<>(labels)) {
                var d = l.display;
                if (!d.isValid()) { labels.remove(l); continue; }
                if (tick == l.born + 1) scaleLabel(d, l.scale, 7);
                else if (tick == l.end - 6) scaleLabel(d, 0.001f, 6);
                else if (tick >= l.end) { d.remove(); labels.remove(l); }
            }
        }

        private void scaleLabel(org.bukkit.entity.Display d, float scale, int ticks) {
            if (d instanceof org.bukkit.entity.BlockDisplay) return;       // outlines don't pop
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(ticks);
            d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                    new org.joml.Vector3f(scale, scale, scale), new org.joml.AxisAngle4f()));
        }

        private void removeLabels() {
            for (Label l : labels) l.display.remove();
            labels.clear();
        }

        void add(Player p) {
            if (shot.bodyDouble() && p.getGameMode() != GameMode.SPECTATOR) spawnDouble(p);
            saved.put(p.getUniqueId(), new Saved(p.getGameMode(), p.getLocation(), p.getAllowFlight(), p.isFlying()));
            remember(p, p.getGameMode(), p.getLocation(), p.getAllowFlight(), p.isFlying());
            active.put(p.getUniqueId(), this);
            lastViewers.add(p.getUniqueId());
        }

        private final java.util.Set<Long> tickets = new java.util.HashSet<>();
        private World ticketWorld;

        /** Load the chunks along the camera path first, so viewers don't stare at the void where the camera flies. */
        private void preload() {
            ticketWorld = shot.start().getWorld();
            if (ticketWorld == null || !plugin.getConfig().getBoolean("cinematic.preload-chunks", true)) return;
            List<Location> poses = shot.staticPoses();
            final int cap = 256;
            for (int i = 0; i < poses.size() && tickets.size() < cap; i++) {
                Location a = poses.get(i), b = i + 1 < poses.size() ? poses.get(i + 1) : a;
                // 3x3 ring around each keyframe pose
                int acx = a.getBlockX() >> 4, acz = a.getBlockZ() >> 4;
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = -1; dz <= 1; dz++) {
                        long key = (((long) (acx + dx)) << 32) ^ ((acz + dz) & 0xffffffffL);
                        if (tickets.size() < cap && tickets.add(key)) ticketWorld.addPluginChunkTicket(acx + dx, acz + dz, plugin);
                    }
                if (b.getWorld() != ticketWorld) continue;
                double d = a.distance(b);
                int steps = Math.max(1, (int) Math.ceil(d / 16.0));
                for (int st = 1; st < steps && tickets.size() < cap; st++) {
                    double f = st / (double) steps;
                    int cx = (int) Math.floor(a.getX() + (b.getX() - a.getX()) * f) >> 4;
                    int cz = (int) Math.floor(a.getZ() + (b.getZ() - a.getZ()) * f) >> 4;
                    long key = (((long) cx) << 32) ^ (cz & 0xffffffffL);
                    if (tickets.size() < cap && tickets.add(key)) ticketWorld.addPluginChunkTicket(cx, cz, plugin);
                }
            }
        }

        private void releaseTickets() {
            if (ticketWorld != null) for (long k : tickets) ticketWorld.removePluginChunkTicket((int) (k >> 32), (int) k, plugin);
            tickets.clear();
        }

        void begin() {
            preload();
            if (shot.skippable()) for (Player p : viewers()) p.sendActionBar(Component.text("Sneak to skip"));
            Location start = shot.start();
            camera = start.getWorld().spawn(start, BlockDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(displayTag, PersistentDataType.BYTE, (byte) 1);
                d.setTeleportDuration(4);                   // client glides each per-tick move over 4 ticks: soaks up ping jitter
                d.setViewRange(0.1f);
            });
            running = true;
            if (shot.lens()) {
                lens = new CinematicLens(PiCinematicService.this::hasLensPack, style().fadeIn() > 0);
                for (Player p : viewers()) if (pushLensPack(p)) packWait.add(p.getUniqueId());
            }
            if (style().hud()) {
                net.kyori.adventure.bossbar.BossBar.Color color;
                try { color = net.kyori.adventure.bossbar.BossBar.Color.valueOf(style().hudColor().toUpperCase(java.util.Locale.ROOT)); }
                catch (IllegalArgumentException ex) { color = net.kyori.adventure.bossbar.BossBar.Color.YELLOW; }
                hud = net.kyori.adventure.bossbar.BossBar.bossBar(Component.empty(), 0f, color, net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS);
                hud.name(hudTitle());
            }
            for (Player p : viewers()) {
                p.setGameMode(GameMode.SPECTATOR);
                p.teleport(start);
                applyStyle(p, false);
            }
            task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 1L);
        }

        void tracked(Player p) { attachAt.put(p.getUniqueId(), age + 2); }

        void untracked(Player p) { attached.remove(p.getUniqueId()); attachAt.remove(p.getUniqueId()); }

        /** Lock viewers on once their client has the camera; re-lock (at most once a second) if something knocked
         *  them off. Never spams it — every lock is a camera packet + position sync on the client. */
        private void attach(Player p) {
            UUID id = p.getUniqueId();
            Entity target = p.getSpectatorTarget();
            if (target != null && target.equals(camera)) { attached.add(id); return; }
            attached.remove(id);
            Integer at = attachAt.get(id);
            if (at == null && age >= 20) at = 20;                       // no track event seen: try anyway
            if (at == null || age < at) return;
            Integer last = lastLock.get(id);
            if (last != null && age - last < 20) return;
            lastLock.put(id, age);
            if (p.getGameMode() != GameMode.SPECTATOR) p.setGameMode(GameMode.SPECTATOR);
            p.setSpectatorTarget(camera);
        }

        private void step() {
            if (!running) return;
            if (saved.isEmpty()) { stop(); return; }
            if (camera == null || !camera.isValid()) {
                plugin.getLogger().warning("[PiCinematic] Camera entity invalidated at tick " + tick + " — stopping playback.");
                stop();
                return;
            }
            age++;
            List<Player> vs = new ArrayList<>(viewers());
            for (Player p : vs) attach(p);
            if (!started) {
                // hold the first pose until every viewer is really watching through the camera (3 s at most)
                if (attached.size() < vs.size() && age < 60) return;
                // ... and for the tour pack (its reload screen), up to 20 s; without it the film plays bare
                packWait.removeIf(id -> {
                    Player w = Bukkit.getPlayer(id);
                    var packs = packs();
                    return w == null || packs == null || packs.status(w, plugin, CinematicLens.PACK_ID).isFinal();
                });
                if (!packWait.isEmpty() && age < 400) return;
                started = true;
                onStarted(vs);
            }
            Location pose = shot.poseAt(tick);
            if (style().sway() > 0) {
                // handheld drift: slow layered sines, never a jitter
                double s = style().sway(), t = tick;
                pose.add(s * (Math.sin(t * 0.031) * 0.6 + Math.sin(t * 0.071 + 0.4) * 0.4),
                        s * (Math.sin(t * 0.043 + 1.0) * 0.6 + Math.sin(t * 0.089) * 0.4),
                        s * (Math.sin(t * 0.037 + 2.0) * 0.6 + Math.sin(t * 0.061 + 1.3) * 0.4));
                pose.setYaw(pose.getYaw() + (float) (s * 14 * Math.sin(t * 0.027 + 0.7)));
                pose.setPitch(pose.getPitch() + (float) (s * 10 * Math.sin(t * 0.033 + 1.9)));
            }
            if (shakeLeft > 0) {
                // smooth rumble: layered sines (no per-tick random jitter), fading out
                double f = shakeLeft / (double) shakeTotal, s = shakeStrength * f * f, t = age;
                pose.add(s * (Math.sin(t * 1.9) * 0.6 + Math.sin(t * 3.7) * 0.4),
                        s * (Math.sin(t * 2.3 + 1.1) * 0.6 + Math.sin(t * 4.1) * 0.4),
                        s * (Math.sin(t * 1.6 + 2.0) * 0.6 + Math.sin(t * 3.3) * 0.4));
                pose.setPitch(pose.getPitch() + (float) (s * 6 * Math.sin(t * 2.7)));
                pose.setYaw(pose.getYaw() + (float) (s * 6 * Math.sin(t * 2.1 + 0.5)));
                shakeLeft--;
            }
            camera.teleport(pose);
            if (!shot.actors().isEmpty()) actors(vs);
            tickStyle(pose, vs);
            for (CinematicEffect fx : shot.effectsAt(tick)) {
                try {
                    if (fx instanceof CinematicEffect.World) fx.play(vs.isEmpty() ? null : vs.get(0), this);   // once
                    else for (Player p : vs) fx.play(p, this);
                } catch (RuntimeException ex) { plugin.getLogger().warning("[PiCinematic] effect failed: " + ex); }
            }
            for (Player p : vs) expireEffects(p);
            if (++tick > shot.length()) stop();
        }

        private void expireEffects(Player p) {
            UUID id = p.getUniqueId();
            Integer v = vignetteUntil.get(id);
            if (v != null && tick >= v) { vignetteUntil.remove(id); p.setWorldBorder(null); }
            Integer f = frostUntil.get(id);
            if (f != null && tick >= f) { frostUntil.remove(id); p.lockFreezeTicks(false); p.setFreezeTicks(0); }
        }

        @Override public int tick() { return tick; }
        @Override public boolean running() { return running; }

        @Override
        public Collection<Player> viewers() {
            List<Player> out = new ArrayList<>(saved.size());
            for (UUID id : saved.keySet()) { Player p = Bukkit.getPlayer(id); if (p != null) out.add(p); }
            return out;
        }

        @Override
        public void stop() {
            if (!running && task == null) return;
            running = false;
            if (task != null) { task.cancel(); task = null; }
            removeDoubles(false);
            for (UUID id : new ArrayList<>(saved.keySet())) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) restore(p);
                else dropRecord(id);
            }
            lens = null;
            removeLabels();
            if (camera != null) camera.remove();
            removeActors();
            releaseTickets();
            // belt and braces: a tick later nobody may still be spectating the (now removed) camera
            List<UUID> was = new ArrayList<>(lastViewers);
            if (plugin.isEnabled()) Bukkit.getScheduler().runTaskLater(plugin, () -> {
                for (UUID id : was) {
                    Player p = Bukkit.getPlayer(id);
                    if (p == null || p.getGameMode() != GameMode.SPECTATOR || active.containsKey(id)) continue;
                    Entity t = p.getSpectatorTarget();
                    if (t != null && (!t.isValid() || t.equals(camera))) p.setSpectatorTarget(null);
                }
            }, 2L);
            finished();
        }

        private void finished() {
            PiCinematicService.this.running.remove(this);
            if (onEnd != null) {
                try { onEnd.run(); } catch (RuntimeException ex) { plugin.getLogger().warning("[PiCinematic] end callback failed: " + ex); }
            }
        }

        @Override
        public void release(Player viewer) {
            if (!saved.containsKey(viewer.getUniqueId())) return;
            restore(viewer);
            if (saved.isEmpty() && running) stop();
        }

        private void restore(Player p) {
            Saved s = saved.get(p.getUniqueId());
            dropRecord(p.getUniqueId());
            forget(p);
            if (s == null) return;
            if (p.getGameMode() == GameMode.SPECTATOR) {
                // The client can still be riding the camera while the server already counts it as free (a lock the
                // client refused, a re-lock in flight). setSpectatorTarget(null) only sends a camera packet when the
                // SERVER's camera changes, so such a viewer kept looking through a camera that is about to vanish -
                // frozen until they rejoined. Force the packet both ways while the camera still exists.
                if (camera != null && camera.isValid() && camera.getWorld().equals(p.getWorld()) && !camera.equals(p.getSpectatorTarget()))
                    p.setSpectatorTarget(camera);
                p.setSpectatorTarget(null);
            }
            p.setWorldBorder(null);
            p.lockFreezeTicks(false);
            p.setFreezeTicks(0);
            if (lens != null) lens.clear(p);
            packWait.remove(p.getUniqueId());
            try { unapplyStyle(p); } catch (RuntimeException ex) { plugin.getLogger().warning("[PiCinematic] couldn't undo style for " + p.getName() + ": " + ex); }
            p.setGameMode(s.mode);
            p.teleport(s.at);
            p.setFallDistance(0);
            if (s.mode == GameMode.SURVIVAL || s.mode == GameMode.ADVENTURE) {
                p.setAllowFlight(s.allowFlight);
                if (s.allowFlight) p.setFlying(s.flying);
            }
        }

        private void dropRecord(UUID id) {
            saved.remove(id);
            active.remove(id, this);
            attachAt.remove(id);
            attached.remove(id);
            lastLock.remove(id);
            vignetteUntil.remove(id);
            frostUntil.remove(id);
        }

        /** Remove every body double — by reference, then by tag around where they stood (also one tick later, in
         *  case the world finished adding one after we looked). */
        private void removeDoubles(boolean poof) {
            for (Mannequin m : doubles) {
                if (poof && m.isValid()) {
                    Location l = m.getLocation().add(0, 1, 0);
                    l.getWorld().spawnParticle(Particle.POOF, l, 30, 0.35, 0.6, 0.35, 0.02);
                    l.getWorld().spawnParticle(Particle.END_ROD, l, 12, 0.3, 0.6, 0.3, 0.05);
                    l.getWorld().playSound(l, Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 1.2f);
                }
                m.remove();
            }
            doubles.clear();
            List<Location> spots = new ArrayList<>(doubleSpots);
            Runnable sweep = () -> {
                for (Location l : spots) {
                    if (l.getWorld() == null) continue;
                    for (Entity e : l.getWorld().getNearbyEntities(l, 3, 3, 3)) if (isDouble(e)) e.remove();
                }
            };
            sweep.run();
            if (plugin.isEnabled()) Bukkit.getScheduler().runTaskLater(plugin, sweep, 1L);
        }

        @Override public void vanishDoubles() { removeDoubles(true); }

        // ---- actors: skinned Mannequins only the viewers see

        private void actors(List<Player> viewers) {
            World w = shot.start().getWorld();
            for (CinematicActor a : shot.actors()) {
                boolean alive = tick >= a.spawn && (a.despawn < 0 || tick < a.despawn) && !actorDone.contains(a);
                Mannequin m = actorEnts.get(a);
                if (!alive) {
                    if (m != null) { puff(m.getLocation()); m.remove(); actorEnts.remove(a); if (a.despawn >= 0 && tick >= a.despawn) actorDone.add(a); }
                    continue;
                }
                Location at = a.poseAt(w, tick);
                if (m == null) {
                    if (at == null) continue;
                    m = spawnActor(a, at, viewers);
                    if (m == null) { actorDone.add(a); continue; }
                    actorEnts.put(a, m);
                }
                if (at != null) {
                    m.teleport(at);
                    m.setRotation(at.getYaw(), at.getPitch());
                    m.setBodyYaw(at.getYaw());
                }
                int i = a.stepAt(tick);
                if (i >= 0) {
                    CinematicActor.Step st = a.path.get(i);
                    org.bukkit.entity.Pose targetPose = st.pose() != null ? st.pose() : (st.sneak() ? org.bukkit.entity.Pose.SNEAKING : org.bukkit.entity.Pose.STANDING);
                    m.setPose(targetPose, true);
                    if (st.tick() == tick && st.swing()) m.swingMainHand();
                }
                for (CinematicActor.Line l : a.lines) if (l.at() == tick) say(m, l, viewers);
            }
            for (var e : new ArrayList<>(bubbles.entrySet())) if (tick >= e.getValue()) { e.getKey().remove(); bubbles.remove(e.getKey()); }
        }

        private Mannequin spawnActor(CinematicActor a, Location at, List<Player> viewers) {
            spawningDouble = true;
            try {
                Mannequin made = at.getWorld().spawn(at, Mannequin.class, m -> {
                    m.getPersistentDataContainer().set(doubleTag, PersistentDataType.BYTE, (byte) 1);
                    m.setPersistent(false);
                    if (!a.skin.isBlank()) {
                        try { m.setProfile(ResolvableProfile.resolvableProfile().name(a.skin).build()); } catch (RuntimeException ignored) { }
                    }
                    m.setImmovable(true);
                    m.setInvulnerable(true);
                    m.setSilent(true);
                    m.setGravity(false);
                    m.setAI(false);
                    m.setDescription(Component.empty());
                    if (!a.name.isBlank()) {
                        m.customName(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand().deserialize(a.name));
                        m.setCustomNameVisible(true);
                    }
                    EntityEquipment eq = m.getEquipment();
                    if (a.hand != null) eq.setItemInMainHand(new org.bukkit.inventory.ItemStack(a.hand));
                    if (a.helmet != null) eq.setHelmet(new org.bukkit.inventory.ItemStack(a.helmet));
                    if (a.chest != null) eq.setChestplate(new org.bukkit.inventory.ItemStack(a.chest));
                    if (a.legs != null) eq.setLeggings(new org.bukkit.inventory.ItemStack(a.legs));
                    if (a.boots != null) eq.setBoots(new org.bukkit.inventory.ItemStack(a.boots));
                    for (var slot : org.bukkit.inventory.EquipmentSlot.values()) {
                        try { eq.setDropChance(slot, 0f); } catch (IllegalArgumentException ignored) { }
                    }
                    m.setRotation(at.getYaw(), at.getPitch());
                });
                if (made != null) {
                    hideFromOthers(made, viewers);
                    puff(at);
                }
                return made;
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("[PiCinematic] actor " + a.id + " unavailable: " + ex);
                return null;
            } finally {
                spawningDouble = false;
            }
        }

        /** Visible by default (a per-viewer reveal never reached 26.2 clients), hidden from everyone not watching. */
        private void hideFromOthers(Entity e, List<Player> viewers) {
            for (Player o : Bukkit.getOnlinePlayers())
                if (!viewers.contains(o) || (e instanceof Mannequin && !knowsMannequins(o))) o.hideEntity(plugin, e);
        }

        void hideActorsFrom(Player p) {
            if (saved.containsKey(p.getUniqueId())) return;
            for (Mannequin m : actorEnts.values()) p.hideEntity(plugin, m);
            for (var t : bubbles.keySet()) p.hideEntity(plugin, t);
            for (Label l : labels) p.hideEntity(plugin, l.display);
        }

        private void say(Mannequin m, CinematicActor.Line l, List<Player> viewers) {
            Location above = m.getLocation().add(0, 2.3, 0);
            var td = above.getWorld().spawn(above, org.bukkit.entity.TextDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(displayTag, PersistentDataType.BYTE, (byte) 1);
                d.text(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand().deserialize(l.text()));
                d.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                d.setBackgroundColor(org.bukkit.Color.fromARGB(150, 0, 0, 0));
                d.setLineWidth(180);
            });
            m.addPassenger(td);                                   // rides along over its head
            hideFromOthers(td, viewers);
            bubbles.put(td, tick + Math.max(10, l.ticks()));
            if (l.sound() != null && !l.sound().isBlank()) for (Player v : viewers) v.playSound(m.getLocation(), l.sound(), 1f, 1f);
        }

        private void puff(Location l) {
            if (l.getWorld() == null) return;
            for (Player v : viewers()) v.spawnParticle(Particle.POOF, l.clone().add(0, 1, 0), 18, 0.3, 0.6, 0.3, 0.02);
        }

        private void removeActors() {
            for (Mannequin m : actorEnts.values()) m.remove();
            actorEnts.clear();
            for (var t : bubbles.keySet()) t.remove();
            bubbles.clear();
        }

        @Override
        public void join(Player p) {
            if (!running || saved.containsKey(p.getUniqueId())) return;
            Playback other = active.get(p.getUniqueId());
            if (other != null) other.release(p);
            saved.put(p.getUniqueId(), new Saved(p.getGameMode(), p.getLocation(), p.getAllowFlight(), p.isFlying()));
            remember(p, p.getGameMode(), p.getLocation(), p.getAllowFlight(), p.isFlying());
            active.put(p.getUniqueId(), this);
            lastViewers.add(p.getUniqueId());
            // A late joiner must NOT be locked on at once (the "try anyway after 20 ticks" fallback is long past):
            // their client doesn't have the camera yet and would refuse - half-attached, the shot looked broken.
            // Wait for the track event (it moves this to age + 2), or 1 s at most.
            attachAt.put(p.getUniqueId(), age + 20);
            p.setGameMode(GameMode.SPECTATOR);
            p.teleport(camera.getLocation());
            applyStyle(p, started);
        }

        /** The timeline's first tick: fade up, bars in, music on. */
        private void onStarted(List<Player> vs) {
            CinematicStyle s = style();
            if (lens != null) {
                if (s.fadeIn() > 0) lens.fade(0, 0x000000, s.fadeIn(), tick);
                if (s.letterbox()) lens.letterbox(true, 28, tick);
            }
            if (s.hasMusic()) for (Player p : vs) p.playSound(p, s.music(), org.bukkit.SoundCategory.RECORDS, s.musicVolume(), s.musicPitch());
        }

        private void tickStyle(Location pose, List<Player> vs) {
            CinematicStyle s = style();
            if (lens != null && s.fadeOut() > 0 && tick == Math.max(0, shot.length() - s.fadeOut())) lens.fade(255, 0x000000, s.fadeOut(), tick);
            if (lens != null) lens.tick(tick, vs);
            if (s.changesSky()) {
                long t = s.timeAt(tick / (double) Math.max(1, shot.length()));
                for (Player p : vs) p.setPlayerTime(t, false);
            }
            tickHud();
            tickAtmosphere(pose, vs);
            if (!captions.isEmpty()) tickCaptions(vs);
            if (!labels.isEmpty()) tickLabels();
        }

        @Override
        public void fade(int alpha, int rgb, int ticks) { if (lens != null) lens.fade(alpha, rgb, ticks, tick); }

        @Override
        public void letterbox(boolean on, int ticks) { if (lens != null) lens.letterbox(on, ticks, tick); }

        @Override
        public void caption(Player viewer, String speaker, String text, int ticks, boolean typewriter) {
            if (!saved.containsKey(viewer.getUniqueId())) return;
            captions.put(viewer.getUniqueId(), new Caption(speaker, text == null ? "" : text, tick, tick + Math.max(10, ticks), typewriter));
            captionShown.remove(viewer.getUniqueId());
        }

        @Override
        public void callout(Location at, String title, String subtitle, int ticks) {
            if (at.getWorld() == null || camera == null) return;
            double dist = camera.getWorld().equals(at.getWorld()) ? camera.getLocation().distance(at) : 12;
            float scale = (float) Math.max(1.0, Math.min(6.0, dist / 9.0));
            String body = (title == null ? "" : title) + (subtitle == null || subtitle.isBlank() ? "" : "\n" + subtitle);
            List<Player> vs = new ArrayList<>(viewers());
            var td = at.getWorld().spawn(at, org.bukkit.entity.TextDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(displayTag, PersistentDataType.BYTE, (byte) 1);
                d.text(CinematicEffect.personal(null, body));
                d.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                d.setAlignment(org.bukkit.entity.TextDisplay.TextAlignment.CENTER);
                d.setShadowed(true);
                d.setDefaultBackground(false);
                d.setBackgroundColor(org.bukkit.Color.fromARGB(0x9A0E0F16));
                d.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
                d.setLineWidth(240);
                d.setViewRange(3f);
                d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                        new org.joml.Vector3f(0.001f, 0.001f, 0.001f), new org.joml.AxisAngle4f()));
            });
            hideFromOthers(td, vs);
            labels.add(new Label(td, tick, tick + Math.max(16, ticks), scale));
            for (Player p : vs) p.playSound(at, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.5f);
            for (Player p : vs) p.spawnParticle(Particle.END_ROD, at, 14, 0.25, 0.25, 0.25, 0.03);
        }

        @Override
        public void highlight(Location at, int ticks, org.bukkit.Color color) {
            if (at.getWorld() == null) return;
            org.bukkit.block.Block b = at.getBlock();
            Location corner = b.getLocation();
            List<Player> vs = new ArrayList<>(viewers());
            var bd = at.getWorld().spawn(corner, org.bukkit.entity.BlockDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(displayTag, PersistentDataType.BYTE, (byte) 1);
                d.setBlock(b.getType().isAir() ? org.bukkit.Material.GLASS.createBlockData() : b.getBlockData());
                d.setGlowing(true);
                d.setGlowColorOverride(color == null ? org.bukkit.Color.YELLOW : color);
                d.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
                d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(-0.01f, -0.01f, -0.01f), new org.joml.AxisAngle4f(),
                        new org.joml.Vector3f(1.02f, 1.02f, 1.02f), new org.joml.AxisAngle4f()));
            });
            hideFromOthers(bd, vs);
            labels.add(new Label(bd, tick, tick + Math.max(10, ticks), 1f));
        }

        @Override
        public void shake(int ticks, double strength) {
            shakeLeft = shakeTotal = Math.max(1, ticks);
            shakeStrength = strength;
        }

        @Override
        public void vignette(Player viewer, int ticks) {
            WorldBorder wb = Bukkit.createWorldBorder();
            wb.setCenter(camera.getLocation());
            wb.setSize(4000);
            wb.setWarningDistance(1_000_000);
            viewer.setWorldBorder(wb);
            vignetteUntil.put(viewer.getUniqueId(), tick + ticks);
        }

        @Override
        public void frost(Player viewer, int ticks) {
            viewer.lockFreezeTicks(true);
            viewer.setFreezeTicks(Math.max(0, viewer.getMaxFreezeTicks() - 1));
            frostUntil.put(viewer.getUniqueId(), tick + ticks);
        }

        /**
         * Mannequins only exist from 1.21.9 (protocol 773). Older clients joining through ViaBackwards get a protocol
         * error and drop when one is sent to them (seen on 1.21.1 players at every match intro), so they never get
         * the body double - they still see the camera shot. Without ViaVersion everyone is on the server's version.
         */
        private boolean knowsMannequins(Player o) {
            int min = plugin.getConfig().getInt("cinematic.body-double-min-protocol", 773);
            try {
                var vv = Bukkit.getPluginManager().getPlugin("ViaVersion");
                if (vv == null) return true;
                Class<?> via = Class.forName("com.viaversion.viaversion.api.Via", true, vv.getClass().getClassLoader());
                Object api = via.getMethod("getAPI").invoke(null);
                Object v = api.getClass().getMethod("getPlayerVersion", java.util.UUID.class).invoke(api, o.getUniqueId());
                return !(v instanceof Integer proto) || proto < 0 || proto >= min;
            } catch (Throwable t) {
                return true;
            }
        }

        private void spawnDouble(Player p) {
            Location at = p.getLocation();
            doubleSpots.add(at.clone());
            spawningDouble = true;
            try {
                Mannequin made = at.getWorld().spawn(at, Mannequin.class, m -> {
                    m.getPersistentDataContainer().set(doubleTag, PersistentDataType.BYTE, (byte) 1);
                    m.setPersistent(false);
                    m.setProfile(ResolvableProfile.resolvableProfile(p.getPlayerProfile()));
                    m.setImmovable(true);
                    m.setInvulnerable(true);
                    m.setSilent(true);
                    m.setGravity(false);
                    m.setAI(false);
                    m.setMainHand(p.getMainHand());
                    m.setDescription(Component.empty());
                    m.customName(p.displayName());
                    m.setCustomNameVisible(true);
                    m.setBodyYaw(at.getYaw());
                    m.setRotation(at.getYaw(), at.getPitch());
                    EntityEquipment src = p.getEquipment(), dst = m.getEquipment();
                    dst.setHelmet(src.getHelmet());
                    dst.setChestplate(src.getChestplate());
                    dst.setLeggings(src.getLeggings());
                    dst.setBoots(src.getBoots());
                    dst.setItemInMainHand(src.getItemInMainHand());
                    dst.setItemInOffHand(src.getItemInOffHand());
                    for (var slot : org.bukkit.inventory.EquipmentSlot.values()) {
                        try { dst.setDropChance(slot, 0f); } catch (IllegalArgumentException ignored) { }
                    }
                });
                if (made != null) {
                    doubles.add(made);                      // kept even if not yet valid: removal must never miss it
                    // Visible by default, hidden only from clients that can't decode a Mannequin. (It used to be
                    // hidden by default + showEntity per viewer - on 26.2 the reveal never reached the client, so the
                    // camera swooped onto an empty spawn.)
                    for (Player o : Bukkit.getOnlinePlayers()) if (!knowsMannequins(o)) o.hideEntity(plugin, made);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("[PiCinematic] body double unavailable: " + ex);
            } finally {
                spawningDouble = false;
            }
        }
    }
}
