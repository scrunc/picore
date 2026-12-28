package org.illustro.picore.model;

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Spatial chunk-indexed viewer tracker with distance-based LOD, bundled packet flushing,
 * carrier passenger mounting, and per-player {@link ClientQualityTier} budgeting.
 */
public final class DisplayTracker implements Listener {

    public enum RenderMode { NORMAL, FULL, LOD, HIDE }

    public interface VisibilityPolicy {
        RenderMode resolve(Player viewer, PacketDisplay display);
    }

    private final Plugin plugin;
    private final int renderDistance;
    private final long periodTicks;

    private double fullDetailDistance = 16.0;
    private double farDistance = 32.0;
    private int reducedIntervalTicks = 8;
    private long distantSnapMillis = 1000L;
    private boolean lodEnabled = true;

    private VisibilityPolicy visibilityPolicy;

    private final Map<UUID, ClientQualityTier> playerTiers = new HashMap<>();
    private final Map<UUID, Int2LongOpenHashMap> nextSend = new HashMap<>();
    private final Map<UUID, Int2IntOpenHashMap> lastBand = new HashMap<>();
    /** Per viewer: changes to displays they can see that were held back (distance band, packet budget). */
    private final Map<UUID, Int2ObjectOpenHashMap<Missed>> missed = new HashMap<>();
    private static final int MISSED_TELEPORT = 1 << 30;      // above every PacketDisplay.DIRTY_* bit

    private static final class Missed {
        final PacketDisplay display;
        int bits;
        Missed(PacketDisplay display) { this.display = display; }
    }

    private static final long NO_DUE = Long.MIN_VALUE;
    private static final int NO_BAND = -1;

    private static final int BAND_FULL = 0;
    private static final int BAND_REDUCED = 1;
    private static final int BAND_STATIC = 2;

    private static final class Slot {
        final PacketDisplay display;
        final UUID world;
        int cx, cz;
        final boolean wide, moving;

        Slot(PacketDisplay display, UUID world, int cx, int cz, boolean wide, boolean moving) {
            this.display = display;
            this.world = world;
            this.cx = cx;
            this.cz = cz;
            this.wide = wide;
            this.moving = moving;
        }
    }

    private final Int2ObjectOpenHashMap<Slot> byEntityId = new Int2ObjectOpenHashMap<>();
    private final Map<UUID, Long2ObjectOpenHashMap<List<PacketDisplay>>> grid = new HashMap<>();
    private final Map<UUID, List<PacketDisplay>> wide = new HashMap<>();
    private final Map<UUID, List<PacketDisplay>> moving = new HashMap<>();
    private final Map<UUID, IntOpenHashSet> seen = new HashMap<>();

    private final Location scratch = new Location(null, 0, 0, 0);
    private final PacketBatch batchScratch = new PacketBatch();
    private final Set<PacketDisplay> dirtyCarriersScratch = new HashSet<>();
    private final IntArrayList carrierActiveIdsScratch = new IntArrayList(32);

    private BukkitTask task;

    public DisplayTracker(Plugin plugin, int renderDistance, long periodTicks) {
        this.plugin = plugin;
        this.renderDistance = renderDistance;
        this.periodTicks = periodTicks;
    }

    public void setVisibilityPolicy(VisibilityPolicy policy) { this.visibilityPolicy = policy; }
    public VisibilityPolicy visibilityPolicy() { return visibilityPolicy; }

    public void setQualityTier(UUID playerId, ClientQualityTier tier) {
        if (playerId == null) return;
        if (tier == null || tier == ModelSettings.defaultTier) playerTiers.remove(playerId);
        else playerTiers.put(playerId, tier);
    }

    public ClientQualityTier qualityTier(UUID playerId) {
        return playerId == null ? ModelSettings.defaultTier : playerTiers.getOrDefault(playerId, ModelSettings.defaultTier);
    }

    public void lodConfig(boolean enabled, double fullDetail, double far, int reducedTicks, long snapMillis) {
        this.lodEnabled = enabled;
        this.fullDetailDistance = Math.max(0.0, fullDetail);
        this.farDistance = Math.max(this.fullDetailDistance, far);
        this.reducedIntervalTicks = Math.max(1, reducedTicks);
        this.distantSnapMillis = Math.max(0L, snapMillis);
    }

    public double fullDetailDistance() { return lodEnabled ? fullDetailDistance : renderDistance; }
    public boolean lodEnabled() { return lodEnabled; }
    public int count() { return byEntityId.size(); }
    public int renderDistance() { return renderDistance; }

    public int visibleCount(UUID playerId) {
        IntOpenHashSet s = seen.get(playerId);
        return s == null ? 0 : s.size();
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, periodTicks, periodTicks);
    }

    public void stop() {
        if (task != null) { task.cancel(); task = null; }
        HandlerList.unregisterAll(this);
        clearAll();
    }

    public PacketDisplay register(PacketDisplay display) {
        int eid = display.entityId();
        if (byEntityId.containsKey(eid)) return display;
        World w = display.world();
        Double customRd = display.customRenderDistance();
        boolean isMoving = display.isMoving();
        boolean isWide = !isMoving && customRd != null && customRd > renderDistance;
        Slot slot = new Slot(display, w == null ? null : w.getUID(), display.chunkX(), display.chunkZ(), isWide, isMoving);
        byEntityId.put(eid, slot);
        if (slot.world != null) bucketOf(slot, true).add(display);
        return display;
    }

    public void unregister(PacketDisplay display) {
        int eid = display.entityId();
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            IntOpenHashSet s = seen.get(p.getUniqueId());
            if (s != null && s.remove(eid)) display.despawn(p);
            forget(p.getUniqueId(), eid);
        }
        removeSlotOnly(display);
    }

    public void unregisterAll(List<PacketDisplay> displays, PacketDisplay carrier) {
        if ((displays == null || displays.isEmpty()) && carrier == null) return;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            UUID uid = p.getUniqueId();
            IntOpenHashSet s = seen.get(uid);
            if (s == null) continue;
            batchScratch.clear();
            if (displays != null) {
                for (int i = 0, n = displays.size(); i < n; i++) {
                    int eid = displays.get(i).entityId();
                    if (s.remove(eid)) batchScratch.addDespawn(eid);
                    forget(uid, eid);
                }
            }
            if (carrier != null && s.remove(carrier.entityId())) {
                batchScratch.addDespawn(carrier.entityId());
                forget(uid, carrier.entityId());
            }
            batchScratch.flush(p, true);
        }
        if (displays != null) {
            for (int i = 0, n = displays.size(); i < n; i++) {
                removeSlotOnly(displays.get(i));
            }
        }
    }

    private void removeSlotOnly(PacketDisplay display) {
        Slot slot = byEntityId.remove(display.entityId());
        if (slot == null || slot.world == null) return;
        List<PacketDisplay> bucket = bucketOf(slot, false);
        if (bucket == null) return;
        bucket.remove(display);
        if (!bucket.isEmpty()) return;
        if (slot.moving) moving.remove(slot.world);
        else if (slot.wide) wide.remove(slot.world);
        else {
            Long2ObjectOpenHashMap<List<PacketDisplay>> chunks = grid.get(slot.world);
            if (chunks != null) {
                chunks.remove(chunkKey(slot.cx, slot.cz));
                if (chunks.isEmpty()) grid.remove(slot.world);
            }
        }
    }

    public void clearAll() {
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            IntOpenHashSet s = seen.get(p.getUniqueId());
            if (s == null || s.isEmpty()) continue;
            batchScratch.clear();
            IntIterator it = s.iterator();
            while (it.hasNext()) batchScratch.addDespawn(it.nextInt());
            batchScratch.flush(p, true);
        }
        byEntityId.clear();
        grid.clear();
        wide.clear();
        moving.clear();
        seen.clear();
        nextSend.clear();
        lastBand.clear();
        missed.clear();
    }

    public void refresh(PacketDisplay display) { refresh(display, 2); }
    public void refresh(PacketDisplay display, int interpTicks) { refresh(display, interpTicks, false); }

    public void refresh(PacketDisplay display, int interpTicks, boolean teleportMoved) {
        int mask = display.consumeDirtyMask();
        if (mask == 0) mask = PacketDisplay.DIRTY_ALL;
        refreshMask(display, interpTicks, teleportMoved, mask);
    }

    public void refreshMask(PacketDisplay display, int interpTicks, boolean teleportMoved, int mask) {
        if (mask == 0 && !teleportMoved) return;
        if (mask == 0) mask = PacketDisplay.DIRTY_TRANSLATION;

        boolean critical = ModelSettings.criticalContentBypass
                && (teleportMoved || (mask & (PacketDisplay.DIRTY_CONTENT | PacketDisplay.DIRTY_STYLE)) != 0);

        World dWorld = display.world();
        if (dWorld == null) return;
        double ox = display.originX(), oy = display.originY(), oz = display.originZ();
        int eid = display.entityId();
        Double minRd = display.minRenderDistance();
        int bits = teleportMoved ? mask | MISSED_TELEPORT : mask;
        Location pl = scratch;

        long nowTick = plugin.getServer().getCurrentTick();
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            UUID uid = p.getUniqueId();
            IntOpenHashSet s = seen.get(uid);
            if (s == null || !s.contains(eid) || p.getWorld() != dWorld) continue;

            ClientQualityTier tier = qualityTier(uid);
            double effRd = display.effectiveRenderDistance(renderDistance) * tier.distanceMultiplier();
            // scaled like in diff(): a low-tier client is shown the far model earlier, so it needs its updates earlier too
            double effMin = minRd != null && minRd > 0.0 ? minRd * tier.distanceMultiplier() : 0.0;
            double d2 = distSq(ox, oy, oz, p.getLocation(pl));
            if (d2 > effRd * effRd || d2 < effMin * effMin) {
                miss(uid, display, bits);        // about to despawn - or back in range before the tracker notices
                continue;
            }

            if (!lodEnabled || (visibilityPolicy != null && visibilityPolicy.resolve(p, display) == RenderMode.FULL)) {
                sendUpdate(p, uid, display, interpTicks, bits, critical);
                continue;
            }

            int band = bandFor(d2, tier);
            int prev = lastBandOf(uid, eid);
            boolean bandChanged = prev != NO_BAND && prev != band;

            if (band == BAND_FULL) {
                sendUpdate(p, uid, display, interpTicks, bits, critical);
                if (bandChanged) remember(uid, eid, band, nowTick, tier);
                continue;
            }

            if (band == BAND_STATIC && distantSnapMillis <= 0L && !critical) {
                miss(uid, display, bits);
                if (bandChanged) remember(uid, eid, band, nowTick, tier);
                continue;
            }

            long due = nextDue(uid, eid);
            if (due != NO_DUE && nowTick < due && !bandChanged && !critical) {
                miss(uid, display, bits);
                continue;
            }

            sendUpdate(p, uid, display, bandInterp(band, interpTicks, tier), bits, critical);
            remember(uid, eid, band, nowTick, tier);
        }
    }

    private int bandInterp(int band, int interpTicks, ClientQualityTier tier) {
        if (band == BAND_FULL) return interpTicks;
        return band == BAND_REDUCED ? Math.max(interpTicks, reducedIntervalTicks * Math.max(1, tier.animCadenceMultiplier())) : 0;
    }

    /** Sends {@code bits} plus everything this viewer missed before; what the packet budget refuses is kept for later. */
    private boolean sendUpdate(Player p, UUID uid, PacketDisplay display, int interpTicks, int bits, boolean critical) {
        Int2ObjectOpenHashMap<Missed> per = missed.get(uid);
        Missed m = per == null ? null : per.get(display.entityId());
        if (m != null) {
            bits |= m.bits;
            m.bits = 0;
        }
        int mask = bits & ~MISSED_TELEPORT;
        batchScratch.clear();
        if ((bits & MISSED_TELEPORT) != 0) batchScratch.add(display.buildTeleportPacket());
        if (mask != 0) batchScratch.add(display.buildMetadataPacket(p, interpTicks, mask));
        if (batchScratch.tryFlush(p, critical)) return true;
        miss(uid, display, bits);
        return false;
    }

    private void miss(UUID uid, PacketDisplay display, int bits) {
        missed.computeIfAbsent(uid, k -> new Int2ObjectOpenHashMap<>())
                .computeIfAbsent(display.entityId(), k -> new Missed(display)).bits |= bits;
    }

    /**
     * Distant viewers get fewer updates and busy ones run into the packet budget. An animation that stops in between
     * would leave them on an old pose for good (a door half open), so the rest goes out here once it is due.
     */
    private void flushMissed(Player p, UUID uid, IntOpenHashSet s, double px, double py, double pz,
                             ClientQualityTier tier, long nowTick) {
        Int2ObjectOpenHashMap<Missed> per = missed.get(uid);
        if (per == null || per.isEmpty()) return;
        ObjectIterator<Int2ObjectMap.Entry<Missed>> it = per.int2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            Int2ObjectMap.Entry<Missed> e = it.next();
            int eid = e.getIntKey();
            Missed m = e.getValue();
            if (!s.contains(eid)) { it.remove(); continue; }
            if (m.bits == 0) continue;
            PacketDisplay d = m.display;
            if (!lodEnabled || d.isCarrier() || (visibilityPolicy != null && visibilityPolicy.resolve(p, d) == RenderMode.FULL)) {
                if (!sendUpdate(p, uid, d, 2, 0, false)) return;      // budget used up: the rest next time
                continue;
            }
            double dx = d.originX() - px, dy = d.originY() - py, dz = d.originZ() - pz;
            int band = bandFor(dx * dx + dy * dy + dz * dz, tier);
            if (band == BAND_STATIC && distantSnapMillis <= 0L) continue;
            if (band != BAND_FULL) {
                long due = nextDue(uid, eid);
                if (due != NO_DUE && nowTick < due) continue;
            }
            if (!sendUpdate(p, uid, d, bandInterp(band, 2, tier), 0, false)) return;
            remember(uid, eid, band, nowTick, tier);
        }
    }

    public void sendTeleportToViewers(PacketDisplay display) {
        World dWorld = display.world();
        if (dWorld == null) return;
        int eid = display.entityId();
        var pkt = display.buildTeleportPacket();
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            UUID uid = p.getUniqueId();
            IntOpenHashSet s = seen.get(uid);
            if (s != null && s.contains(eid) && p.getWorld() == dWorld) {
                batchScratch.clear();
                batchScratch.add(pkt);
                if (!batchScratch.tryFlush(p, false)) {
                    miss(uid, display, MISSED_TELEPORT);
                } else {
                    Int2ObjectOpenHashMap<Missed> per = missed.get(uid);
                    Missed m = per == null ? null : per.get(eid);
                    if (m != null) m.bits &= ~MISSED_TELEPORT;
                }
            }
        }
    }

    public void forEachViewer(PacketDisplay display, Consumer<Player> fn) {
        int eid = display.entityId();
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            IntOpenHashSet s = seen.get(p.getUniqueId());
            if (s != null && s.contains(eid)) fn.accept(p);
        }
    }

    public boolean hasViewers(PacketDisplay display) {
        if (display == null) return false;
        int eid = display.entityId();
        for (IntOpenHashSet s : seen.values()) {
            if (s != null && s.contains(eid)) return true;
        }
        return false;
    }

    private void tick() {
        int ring = ringRadius();
        long nowTick = plugin.getServer().getCurrentTick();
        Location pl = scratch;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            UUID uid = p.getUniqueId();
            IntOpenHashSet s = seen.computeIfAbsent(uid, k -> new IntOpenHashSet());
            ClientQualityTier tier = qualityTier(uid);
            UUID wid = p.getWorld().getUID();
            p.getLocation(pl);
            double px = pl.getX(), py = pl.getY(), pz = pl.getZ();
            int pcx = pl.getBlockX() >> 4, pcz = pl.getBlockZ() >> 4;

            batchScratch.clear();
            dirtyCarriersScratch.clear();

            Long2ObjectOpenHashMap<List<PacketDisplay>> chunks = grid.get(wid);
            if (chunks != null) {
                for (int dx = -ring; dx <= ring; dx++) {
                    for (int dz = -ring; dz <= ring; dz++) {
                        List<PacketDisplay> bucket = chunks.get(chunkKey(pcx + dx, pcz + dz));
                        if (bucket == null) continue;
                        for (int i = 0, n = bucket.size(); i < n; i++) {
                            diff(p, uid, s, bucket.get(i), px, py, pz, tier);
                        }
                    }
                }
            }
            List<PacketDisplay> far = wide.get(wid);
            if (far != null) {
                for (int i = 0, n = far.size(); i < n; i++) diff(p, uid, s, far.get(i), px, py, pz, tier);
            }
            List<PacketDisplay> dyn = moving.get(wid);
            if (dyn != null) {
                for (int i = 0, n = dyn.size(); i < n; i++) {
                    PacketDisplay d = dyn.get(i);
                    Slot sl = byEntityId.get(d.entityId());
                    if (sl != null) {
                        sl.cx = d.chunkX();
                        sl.cz = d.chunkZ();
                    }
                    diff(p, uid, s, d, px, py, pz, tier);
                }
            }

            if (!s.isEmpty()) {
                IntIterator it = s.iterator();
                while (it.hasNext()) {
                    int eid = it.nextInt();
                    Slot slot = byEntityId.get(eid);
                    if (slot == null) continue; // carrier entity
                    if (wid.equals(slot.world)
                            && (slot.moving || slot.wide || (Math.abs(slot.cx - pcx) <= ring && Math.abs(slot.cz - pcz) <= ring))) {
                        continue;
                    }
                    batchScratch.addDespawn(eid);
                    it.remove();
                    forget(uid, eid);
                    if (slot.display.carrier() != null) dirtyCarriersScratch.add(slot.display.carrier());
                }
            }

            if (!dirtyCarriersScratch.isEmpty()) {
                for (PacketDisplay carrier : dirtyCarriersScratch) {
                    syncCarrierForViewer(p, s, carrier);
                }
            }

            batchScratch.flush(p, true);
            flushMissed(p, uid, s, px, py, pz, tier, nowTick);
        }
    }

    /** O(model parts) carrier sync using the carrier's direct passenger list. */
    private void syncCarrierForViewer(Player p, IntOpenHashSet s, PacketDisplay carrier) {
        int cid = carrier.entityId();
        carrierActiveIdsScratch.clear();
        List<PacketDisplay> children = carrier.passengers();
        for (int i = 0, n = children.size(); i < n; i++) {
            int peid = children.get(i).entityId();
            if (s.contains(peid)) carrierActiveIdsScratch.add(peid);
        }
        if (carrierActiveIdsScratch.isEmpty()) {
            if (s.remove(cid)) {
                batchScratch.addDespawn(cid);
                forget(p.getUniqueId(), cid);
            }
        } else {
            if (!s.contains(cid)) {
                carrier.appendSpawn(batchScratch, p);
                s.add(cid);
            }
            batchScratch.add(new WrapperPlayServerSetPassengers(cid, carrierActiveIdsScratch.toIntArray()));
        }
    }

    private void diff(Player p, UUID uid, IntOpenHashSet s, PacketDisplay d,
                      double px, double py, double pz, ClientQualityTier tier) {
        int eid = d.entityId();
        Double customRd = d.customRenderDistance();
        boolean hiddenByTier = !d.isMoving() && d.button() == null && !d.isLod()
                && !(d.baseContent() instanceof TextContent)
                && tier.minPartSize() > 0f && d.boundingExtent() < tier.minPartSize();

        if (hiddenByTier || (customRd != null && customRd <= 0.0) || !d.canSee(p)) {
            if (s.remove(eid)) {
                batchScratch.addDespawn(eid);
                forget(uid, eid);
                if (d.carrier() != null) dirtyCarriersScratch.add(d.carrier());
            }
            return;
        }

        RenderMode effMode = visibilityPolicy != null ? visibilityPolicy.resolve(p, d) : RenderMode.NORMAL;
        boolean inRange;
        if (effMode == RenderMode.HIDE) {
            inRange = false;
        } else {
            double dx = d.originX() - px, dy = d.originY() - py, dz = d.originZ() - pz;
            double distSq = dx * dx + dy * dy + dz * dz;
            double effRd = d.effectiveRenderDistance(renderDistance) * tier.distanceMultiplier();
            double effRdSq = effRd * effRd;

            if (distSq > effRdSq) {
                inRange = false;
            } else if (effMode == RenderMode.FULL) {
                inRange = !d.isLod();
            } else if (effMode == RenderMode.LOD) {
                if (d.baseContent() instanceof TextContent || d.isLod()) {
                    inRange = true;
                } else if (!d.hasLodProxy()) {
                    Double minRd = d.minRenderDistance();
                    inRange = (minRd == null || minRd <= 0.0 || distSq >= (minRd * minRd));
                } else {
                    inRange = false;
                }
            } else {
                Double minRd = d.minRenderDistance();
                double scaledMin = (minRd != null && minRd > 0.0) ? minRd * tier.distanceMultiplier() : 0.0;
                inRange = scaledMin <= 0.0 || distSq >= (scaledMin * scaledMin);
            }
        }

        boolean shown = s.contains(eid);
        if (inRange && !shown) {
            if (ModelSettings.enforceDisplayCaps && d.button() == null
                    && !(ModelSettings.exemptTextDisplays && d.baseContent() instanceof TextContent)
                    && !(ModelSettings.exemptMovingModels && d.isMoving())
                    && s.size() >= tier.maxVisibleDisplays()) {
                return;
            }
            if (d.carrier() != null && !s.contains(d.carrier().entityId())) {
                d.carrier().appendSpawn(batchScratch, p);
                s.add(d.carrier().entityId());
            }
            d.appendSpawn(batchScratch, p);
            s.add(eid);
            if (d.carrier() != null) dirtyCarriersScratch.add(d.carrier());
        } else if (!inRange && shown) {
            batchScratch.addDespawn(eid);
            s.remove(eid);
            forget(uid, eid);
            if (d.carrier() != null) dirtyCarriersScratch.add(d.carrier());
        }
    }

    private static long chunkKey(int cx, int cz) { return ((long) cx << 32) | (cz & 0xFFFFFFFFL); }

    private List<PacketDisplay> bucketOf(Slot slot, boolean create) {
        if (slot.moving) return create ? moving.computeIfAbsent(slot.world, k -> new ArrayList<>()) : moving.get(slot.world);
        if (slot.wide) return create ? wide.computeIfAbsent(slot.world, k -> new ArrayList<>()) : wide.get(slot.world);
        Long2ObjectOpenHashMap<List<PacketDisplay>> chunks = create
                ? grid.computeIfAbsent(slot.world, k -> new Long2ObjectOpenHashMap<>())
                : grid.get(slot.world);
        if (chunks == null) return null;
        long key = chunkKey(slot.cx, slot.cz);
        List<PacketDisplay> bucket = chunks.get(key);
        if (bucket == null && create) { bucket = new ArrayList<>(); chunks.put(key, bucket); }
        return bucket;
    }

    private int ringRadius() { return (renderDistance >> 4) + 1; }

    private static double distSq(double ox, double oy, double oz, Location pl) {
        double dx = ox - pl.getX(), dy = oy - pl.getY(), dz = oz - pl.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private int bandFor(double d2, ClientQualityTier tier) {
        double full = fullDetailDistance * tier.distanceMultiplier();
        double far = farDistance * tier.distanceMultiplier();
        if (d2 <= full * full) return BAND_FULL;
        if (d2 <= far * far) return BAND_REDUCED;
        return BAND_STATIC;
    }

    private long nextDue(UUID uid, int eid) {
        Int2LongOpenHashMap per = nextSend.get(uid);
        return per == null ? NO_DUE : per.get(eid);
    }

    private int lastBandOf(UUID uid, int eid) {
        Int2IntOpenHashMap per = lastBand.get(uid);
        return per == null ? NO_BAND : per.get(eid);
    }

    private void remember(UUID uid, int eid, int band, long nowTick, ClientQualityTier tier) {
        lastBand.computeIfAbsent(uid, k -> { Int2IntOpenHashMap m = new Int2IntOpenHashMap(); m.defaultReturnValue(NO_BAND); return m; })
                .put(eid, band);
        int mult = Math.max(1, tier.animCadenceMultiplier());
        long next = (band == BAND_REDUCED)
                ? nowTick + (long) reducedIntervalTicks * mult
                : nowTick + Math.max(1L, Math.round(distantSnapMillis / 50.0)) * mult;
        nextSend.computeIfAbsent(uid, k -> { Int2LongOpenHashMap m = new Int2LongOpenHashMap(); m.defaultReturnValue(NO_DUE); return m; })
                .put(eid, next);
    }

    private void forget(UUID uid, int eid) {
        Int2LongOpenHashMap a = nextSend.get(uid);
        if (a != null) a.remove(eid);
        Int2IntOpenHashMap b = lastBand.get(uid);
        if (b != null) b.remove(eid);
        Int2ObjectOpenHashMap<Missed> c = missed.get(uid);
        if (c != null) c.remove(eid);
    }

    private void forgetAll(UUID uid) {
        nextSend.remove(uid);
        lastBand.remove(uid);
        missed.remove(uid);
        PacketBatch.clearPlayer(uid);
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) { UUID uid = e.getPlayer().getUniqueId(); seen.remove(uid); playerTiers.remove(uid); forgetAll(uid); }
    @EventHandler public void onRespawn(PlayerRespawnEvent e) { UUID uid = e.getPlayer().getUniqueId(); seen.remove(uid); forgetAll(uid); }
    @EventHandler public void onWorldChange(PlayerChangedWorldEvent e) { UUID uid = e.getPlayer().getUniqueId(); seen.remove(uid); forgetAll(uid); }
}
