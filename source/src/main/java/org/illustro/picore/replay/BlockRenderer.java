package org.illustro.picore.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * The viewer's fake-block layer. Keeps what it has painted (per chunk column) and only ever sends cells
 * whose recorded state differs from the REAL world right now — so a replay of an unchanged area costs
 * nothing, and reverting is "send the real block" for each painted cell.
 *
 * <p>Single-cell updates (recorded block changes) are compared on the main thread. A wholesale column
 * (a keyframe) is diffed against a fresh snapshot of the real chunk on the worker thread. Everything is
 * sent through a per-tick budget, grouped per 16³ section into multi-block-change packets.
 */
final class BlockRenderer {

    private static final int SEND_BUDGET = 12_000;      // cells per tick
    private static final int COLUMNS_PER_TICK = 3;     // keyframe columns diffed per tick

    private final JavaPlugin plugin;
    private final Player viewer;
    private final ExecutorService worker;
    private final java.util.function.Function<String, World> worldLookup;
    private List<String> palette;
    private World world;

    private final Map<Long, Map<Long, Integer>> painted = new HashMap<>();   // chunk -> pos -> palette idx
    private final LinkedHashMap<Long, WrappedBlockState> outbox = new LinkedHashMap<>();
    private final Map<Integer, WrappedBlockState> stateByIdx = new HashMap<>();
    private final Map<Long, Integer> inFlight = new HashMap<>();   // column -> generation of a running diff
    private int generation = 0;

    public BlockRenderer(JavaPlugin plugin, Player viewer, ExecutorService worker, List<String> palette) {
        this(plugin, viewer, worker, palette, name -> name == null ? null : Bukkit.getWorld(name));
    }

    public BlockRenderer(JavaPlugin plugin, Player viewer, ExecutorService worker, List<String> palette,
                         java.util.function.Function<String, World> worldLookup) {
        this.plugin = plugin;
        this.viewer = viewer;
        this.worker = worker;
        this.palette = palette;
        this.worldLookup = worldLookup != null ? worldLookup : (name -> name == null ? null : Bukkit.getWorld(name));
    }

    /** A live session's palette grows — swap in the reloaded list (indices are stable, append-only). */
    void palette(List<String> p) { this.palette = p; }

    /** Main thread, every tick. */
    void sync(ReplayModel m) {
        if (m.worldChanged || world == null || (m.world != null && !world.equals(worldLookup.apply(m.world)))) {
            // the client dropped the old world's chunks on the teleport — nothing to revert there
            painted.clear(); outbox.clear(); inFlight.clear(); generation++;
            world = m.world == null ? null : worldLookup.apply(m.world);
            m.worldChanged = false;
        }
        if (world == null) { m.dirtyCells.clear(); m.dirtyColumns.clear(); return; }

        if (!m.dirtyCells.isEmpty()) {
            for (long p : m.dirtyCells) {
                int x = ReplayModel.posX(p), y = ReplayModel.posY(p), z = ReplayModel.posZ(p);
                if (m.dirtyColumns.contains(ReplayModel.key(x >> 4, z >> 4))) continue;   // a full diff is coming
                cell(x, y, z, m.blockAt(x, y, z));
            }
            m.dirtyCells.clear();
        }

        int started = 0;
        for (Iterator<Long> it = m.dirtyColumns.iterator(); it.hasNext() && started < COLUMNS_PER_TICK; ) {
            long key = it.next();
            if (inFlight.containsKey(key)) continue;
            int cx = ReplayModel.keyX(key), cz = ReplayModel.keyZ(key);
            if (!world.isChunkLoaded(cx, cz)) continue;   // not loaded yet (viewer just arrived) — retry next tick
            it.remove();
            diffColumn(m, key, cx, cz);
            started++;
        }
        flush(SEND_BUDGET);
    }

    /** One recorded cell: paint it if it differs from the real block, otherwise un-paint it. */
    private void cell(int x, int y, int z, int idx) {
        if (idx < 0 || idx >= palette.size()) return;
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return;   // never sync-load a chunk from the main thread
        long chunk = ReplayModel.key(x >> 4, z >> 4), pos = ReplayModel.pos(x, y, z);
        BlockData real = world.getBlockAt(x, y, z).getBlockData();
        Map<Long, Integer> pc = painted.computeIfAbsent(chunk, k -> new HashMap<>());
        if (real.getAsString().equals(palette.get(idx))) {
            if (pc.remove(pos) != null) outbox.put(pos, SpigotConversionUtil.fromBukkitBlockData(real));
        } else {
            pc.put(pos, idx);
            outbox.put(pos, state(idx));
        }
    }

    /** Diff a whole keyframed column against the real chunk, off-thread, then queue the result. */
    private void diffColumn(ReplayModel m, long key, int cx, int cz) {
        ReplayModel.Column col = m.columns.get(key);
        if (col == null) return;
        ChunkSnapshot snap = world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
        Map<Integer, int[]> copy = new HashMap<>();
        for (Map.Entry<Integer, int[]> e : col.sections.entrySet()) copy.put(e.getKey(), e.getValue().clone());
        List<String> pal = palette;
        int gen = generation;
        int minY = world.getMinHeight(), maxY = world.getMaxHeight();
        inFlight.put(key, gen);
        worker.execute(() -> {
            List<long[]> diffs = new ArrayList<>();   // {pos, idx}
            Map<BlockData, String> str = new HashMap<>();
            for (Map.Entry<Integer, int[]> e : copy.entrySet()) {
                int baseY = e.getKey() * 16;
                if (baseY < minY || baseY >= maxY) continue;
                int[] cells = e.getValue();
                for (int i = 0; i < 4096; i++) {
                    int idx = cells[i];
                    if (idx < 0 || idx >= pal.size()) continue;
                    int lx = i & 15, lz = (i >> 4) & 15, ly = i >> 8;
                    BlockData real = snap.getBlockData(lx, baseY + ly, lz);
                    String rs = str.computeIfAbsent(real, BlockData::getAsString);
                    if (!rs.equals(pal.get(idx))) diffs.add(new long[]{ReplayModel.pos((cx << 4) + lx, baseY + ly, (cz << 4) + lz), idx});
                }
            }
            Bukkit.getScheduler().runTask(plugin, () -> applyColumn(key, gen, copy.keySet(), diffs));
        });
    }

    private void applyColumn(long key, int gen, java.util.Set<Integer> sections, List<long[]> diffs) {
        Integer running = inFlight.get(key);
        if (running == null || running != gen || gen != generation || world == null) return;   // superseded
        inFlight.remove(key);
        Map<Long, Integer> old = painted.getOrDefault(key, Map.of());
        Map<Long, Integer> now = new HashMap<>();
        for (long[] d : diffs) {
            now.put(d[0], (int) d[1]);
            if (!Integer.valueOf((int) d[1]).equals(old.get(d[0]))) outbox.put(d[0], state((int) d[1]));
        }
        // cells we painted before in these sections that now match reality → send the real block back
        for (Map.Entry<Long, Integer> e : old.entrySet()) {
            long p = e.getKey();
            if (now.containsKey(p)) continue;
            int y = ReplayModel.posY(p);
            if (!sections.contains(Math.floorDiv(y, 16))) { now.put(p, e.getValue()); continue; }   // outside this keyframe's range: keep
            if (world.isChunkLoaded(ReplayModel.keyX(key), ReplayModel.keyZ(key))) outbox.put(p, real(p));
        }
        painted.put(key, now);
    }

    /** Revert painted columns farther than {@code radius} chunks from the avatar (bounds memory + packets). */
    void dropFar(ReplayModel m, int acx, int acz, int radius) {
        for (Iterator<Map.Entry<Long, Map<Long, Integer>>> it = painted.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Long, Map<Long, Integer>> e = it.next();
            int cx = ReplayModel.keyX(e.getKey()), cz = ReplayModel.keyZ(e.getKey());
            if (Math.abs(cx - acx) <= radius && Math.abs(cz - acz) <= radius) continue;
            if (world != null && world.isChunkLoaded(cx, cz)) for (long p : e.getValue().keySet()) outbox.put(p, real(p));
            it.remove();
            m.columns.remove(e.getKey());
            m.dirtyColumns.remove(e.getKey());
            inFlight.remove(e.getKey());
        }
    }

    /** Forget everything painted and queue the real blocks back (seek reset keeps the client honest). */
    void revertAll(boolean sendNow) {
        generation++;
        inFlight.clear();
        if (world != null) for (Map.Entry<Long, Map<Long, Integer>> e : painted.entrySet()) {
            int cx = ReplayModel.keyX(e.getKey()), cz = ReplayModel.keyZ(e.getKey());
            if (!world.isChunkLoaded(cx, cz)) continue;
            for (long p : e.getValue().keySet()) outbox.put(p, real(p));
        }
        painted.clear();
        if (sendNow) flush(Integer.MAX_VALUE);
    }

    int paintedCount() { int n = 0; for (Map<Long, Integer> m : painted.values()) n += m.size(); return n; }

    // ── sending ──────────────────────────────────────────────────────────────────────────────────────
    private void flush(int budget) {
        if (outbox.isEmpty() || !viewer.isOnline()) return;
        Map<Long, List<WrapperPlayServerMultiBlockChange.EncodedBlock>> bySection = new LinkedHashMap<>();
        int n = 0;
        for (Iterator<Map.Entry<Long, WrappedBlockState>> it = outbox.entrySet().iterator(); it.hasNext() && n < budget; n++) {
            Map.Entry<Long, WrappedBlockState> e = it.next();
            it.remove();
            long p = e.getKey();
            int x = ReplayModel.posX(p), y = ReplayModel.posY(p), z = ReplayModel.posZ(p);
            long sec = ReplayModel.pos(x >> 4, y >> 4, z >> 4);
            bySection.computeIfAbsent(sec, k -> new ArrayList<>()).add(new WrapperPlayServerMultiBlockChange.EncodedBlock(e.getValue(), x, y, z));
        }
        for (Map.Entry<Long, List<WrapperPlayServerMultiBlockChange.EncodedBlock>> e : bySection.entrySet()) {
            long s = e.getKey();
            Vector3i secPos = new Vector3i(ReplayModel.posX(s), ReplayModel.posY(s), ReplayModel.posZ(s));
            try {
                PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, new WrapperPlayServerMultiBlockChange(secPos, true,
                        e.getValue().toArray(new WrapperPlayServerMultiBlockChange.EncodedBlock[0])));
            } catch (Throwable ignored) { }
        }
    }

    private WrappedBlockState state(int idx) {
        return stateByIdx.computeIfAbsent(idx, i -> {
            try { return SpigotConversionUtil.fromBukkitBlockData(Bukkit.createBlockData(palette.get(i))); }
            catch (Throwable t) { return SpigotConversionUtil.fromBukkitBlockData(Bukkit.createBlockData("minecraft:air")); }
        });
    }

    private WrappedBlockState real(long p) {
        int x = ReplayModel.posX(p), y = ReplayModel.posY(p), z = ReplayModel.posZ(p);
        // unloaded: never sync-load; the client ignores changes in chunks it doesn't have and gets the real one on load
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return state(-1);
        return SpigotConversionUtil.fromBukkitBlockData(world.getBlockAt(x, y, z).getBlockData());
    }
}
