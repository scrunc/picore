package org.illustro.picore.replay;

import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.block.data.BlockData;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

/**
 * One recording session: a watched player from login (or {@code /spy watch}) to logout (or unwatch).
 *
 * <p>Any thread may {@link #add} records. Only the writer thread drains them: it sorts each batch by time,
 * rolls to a new segment file every {@code segmentMs}, and starts every segment with a full keyframe of
 * what the client knew at that moment (entities, profiles, open menu, last self state) rebuilt from an
 * {@link Mirror}. Block keyframes come from the main thread ({@link #wantsKeyframe()}). So a viewer can
 * seek by opening a single segment instead of replaying the session from the start.
 *
 * <p>Layout: {@code spy/sessions/<name>-<uuid8>/<yyyyMMdd-HHmmss>/} holding {@code seg-NNNNN.spy}
 * (gzip, sync-flushed so in-progress sessions are readable), {@code palette.txt} (block states, one per
 * line, line number = palette index) and {@code index.json}.
 */
public final class Session implements Recs.Ctx {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final byte[] MAGIC = {'S', 'P', 'Y', '2'};
    public static final int FORMAT = 1;

    // ── identity (immutable) ─────────────────────────────────────────────────────────────────────────
    public final UUID uuid;
    public final String name;
    public final File dir;
    public final long startWall;
    private final long startNano = System.nanoTime();
    private final long segmentMs;
    private final int maxQueue;
    private final Logger log;

    // ── shared (any thread) ──────────────────────────────────────────────────────────────────────────
    private final ConcurrentLinkedQueue<Recs.Rec> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicInteger dropped = new AtomicInteger();
    private final AtomicInteger alerts = new AtomicInteger();
    private final List<JsonObject> markers = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Object> client = new ConcurrentHashMap<>();
    /** Chunk keys with a block keyframe in the current segment — outbound block changes elsewhere are dropped. */
    final Set<Long> keyedChunks = ConcurrentHashMap.newKeySet();
    /** Keyed chunks the server just resent wholesale (arena morphs, big edits) — re-snapshot them. */
    final Set<Long> resnap = ConcurrentHashMap.newKeySet();
    private volatile boolean wantKeyframe = true;
    private volatile boolean closed = false;
    private volatile long bytesOnDisk = 0;
    private volatile int suspectEntityId = -1;
    final String reason, watchedBy;
    final RegionBounds region;
    final Set<UUID> participants = ConcurrentHashMap.newKeySet();
    final Set<UUID> ignoredUuids = ConcurrentHashMap.newKeySet();
    final Set<Integer> ignoredEids = ConcurrentHashMap.newKeySet();
    final Set<Integer> introHiddenEids = ConcurrentHashMap.newKeySet();
    final AtomicInteger views = new AtomicInteger();
    volatile boolean introActive;
    volatile UUID observerUuid;
    volatile int observerActor = -1;
    volatile int observerEntityId = -1;

    // ── main-thread only ─────────────────────────────────────────────────────────────────────────────
    private final Map<UUID, Integer> actorIdx = new HashMap<>();
    private final List<String[]> actors = new java.util.concurrent.CopyOnWriteArrayList<>();   // idx -> {uuid, name}; read by the writer
    private final List<String> worlds = new java.util.concurrent.CopyOnWriteArrayList<>();

    // ── writer-thread only ───────────────────────────────────────────────────────────────────────────
    private DataOutputStream seg;
    private int segIndex = -1;
    private long segStartT = 0, lastT = 0, records = 0;
    private final List<JsonObject> segments = new ArrayList<>();
    private final Bin.Out payload = new Bin.Out(4096);
    private final Bin.Out head = new Bin.Out(32);
    private final Map<String, Integer> palette = new HashMap<>();
    private final Map<BlockData, Integer> paletteByData = new HashMap<>();
    private final Map<Integer, Integer> paletteByGlobal = new HashMap<>();
    private BufferedWriter paletteOut;
    private final Mirror mirror = new Mirror();

    Session(UUID uuid, String name, File root, long segmentMs, int maxQueue, String reason, String watchedBy, Logger log) {
        this(uuid, name, root, segmentMs, maxQueue, reason, watchedBy, log, null, null);
    }

    Session(UUID uuid, String name, File root, long segmentMs, int maxQueue, String reason, String watchedBy,
            Logger log, RegionBounds region, String folderOverride) {
        this.uuid = uuid;
        this.name = name;
        this.startWall = System.currentTimeMillis();
        this.segmentMs = Math.max(10_000L, segmentMs);
        this.maxQueue = Math.max(10_000, maxQueue);
        this.reason = reason;
        this.watchedBy = watchedBy;
        this.log = log;
        this.region = region;
        String folder = folderOverride != null && !folderOverride.isBlank()
                ? safe(folderOverride) + "-" + uuid.toString().substring(0, 8)
                : safe(name) + "-" + uuid.toString().substring(0, 8);
        this.dir = new File(new File(root, folder), new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date(startWall)));
    }

    public boolean isRegion() { return region != null; }
    int observerActor() { return observerActor; }
    int observerEntityId() { return observerEntityId; }
    public boolean introActive() { return introActive; }
    void introActive(boolean active) { this.introActive = active; }
    public int views() { return views.get(); }
    int incrementViews() { return views.incrementAndGet(); }

    /** Milliseconds since the session began (monotonic). */
    public long t() { return (System.nanoTime() - startNano) / 1_000_000L; }

    public boolean closed() { return closed; }
    public int alerts() { return alerts.get(); }
    public long bytesOnDisk() { return bytesOnDisk; }
    public long durationMs() { return t(); }
    public int suspectEntityId() { return suspectEntityId; }
    void suspectEntityId(int id) { this.suspectEntityId = id; }

    /** Enqueue a record (any thread). Drops — and counts — past the queue cap so a stalled disk can't eat RAM. */
    public void add(Recs.Rec r) {
        if (closed) return;
        java.util.function.Consumer<Recs.Rec> tp = tap;
        if (tp != null) tp.accept(r);   // live analysis sees every record as it happens
        if (queued.incrementAndGet() > maxQueue) { queued.decrementAndGet(); dropped.incrementAndGet(); return; }
        queue.add(r);
    }

    private volatile java.util.function.Consumer<Recs.Rec> tap;

    /** Live-analysis hook: receives every record on the thread that produced it (must be thread-safe). */
    public void tap(java.util.function.Consumer<Recs.Rec> consumer) { this.tap = consumer; }

    // ── main-thread helpers ──────────────────────────────────────────────────────────────────────────
    /** The actor index for a player inside this session (0 = the suspect), announcing new ones. */
    int actor(UUID id, String playerName) {
        Integer idx = actorIdx.get(id);
        if (idx != null) return idx;
        int n = actors.size();
        actorIdx.put(id, n);
        actors.add(new String[]{id.toString(), playerName});
        add(new Recs.Actor(t(), n, id, playerName));
        return n;
    }

    void world(String worldName, int minY, int maxY) {
        if (!worlds.contains(worldName)) worlds.add(worldName);
        add(new Recs.World(t(), worldName, minY, maxY));
        keyedChunks.clear();
        wantKeyframe = true;   // a new world needs fresh blocks
    }

    /** A timeline marker (alert, staff mark, clip, join/quit…) — also lands in index.json. */
    public void marker(String kind, String text, String by) {
        long t = t();
        JsonObject m = new JsonObject();
        m.addProperty("t", t);
        m.addProperty("wall", startWall + t);
        m.addProperty("kind", kind);
        if (text != null) m.addProperty("text", text);
        if (by != null) m.addProperty("by", by);
        markers.add(m);
        if (kind.equals("alert") || kind.equals("money-alert")) alerts.incrementAndGet();
        add(new Recs.Marker(t, kind, text, by));
    }

    public void client(String key, Object value) { if (value != null) client.put(key, value); }

    boolean wantsKeyframe() { return wantKeyframe; }
    void keyframeTaken() { wantKeyframe = false; }

    // ── writer thread ────────────────────────────────────────────────────────────────────────────────
    /** Drain queued records to the current segment. Writer thread only. */
    void drain() {
        if (queue.isEmpty()) return;
        List<Recs.Rec> batch = new ArrayList<>(Math.min(queued.get(), 65_536));
        Recs.Rec r;
        while ((r = queue.poll()) != null) { batch.add(r); queued.decrementAndGet(); }
        batch.sort(Comparator.comparingLong(Recs.Rec::t));   // packet + main threads interleave by a few ms
        try {
            for (Recs.Rec rec : batch) {
                long t = Math.max(rec.t(), lastT);
                if (seg == null || t - segStartT >= segmentMs) roll(t);
                try {
                    write(rec, t);
                    mirror.apply(rec);
                } catch (RuntimeException bad) {             // encoded into a buffer first: skipping one record leaves the file intact
                    dropped.incrementAndGet();
                }
            }
            seg.flush();   // gzip SYNC_FLUSH: everything so far is decodable by a reader
            if (paletteOut != null) paletteOut.flush();
            bytesOnDisk = dirSize();
        } catch (IOException e) {
            log.warning("Spy: write failed for " + name + " (" + dir.getName() + "): " + e.getMessage());
        }
    }

    private void write(Recs.Rec rec, long t) throws IOException {
        payload.reset();
        rec.write(payload, this);
        head.reset();
        head.u8(rec.type()).varlong(t).varint(payload.size());
        seg.write(head.array(), 0, head.size());
        seg.write(payload.array(), 0, payload.size());
        lastT = t;
        records++;
    }

    private void roll(long t) throws IOException {
        if (seg != null) {
            closeSegment(t);
            keyedChunks.clear();    // clear BEFORE raising the flag, so the main thread's re-request survives
            wantKeyframe = true;    // ask the main thread for fresh block keyframes for the new segment
        }
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        segIndex++;
        segStartT = t;
        File f = new File(dir, String.format("seg-%05d.spy", segIndex));
        seg = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(new FileOutputStream(f), 65_536), 65_536, true));
        seg.write(MAGIC);
        seg.write(FORMAT);
        JsonObject s = new JsonObject();
        s.addProperty("file", f.getName());
        s.addProperty("index", segIndex);
        s.addProperty("t0", t);
        s.addProperty("wall0", startWall + t);
        segments.add(s);
        write(new Recs.Segment(t, segIndex, startWall + t), t);
        // keyframe: everything the client already knew, so this segment replays on its own
        for (Recs.Rec k : mirror.keyframe(t)) write(k, t);
        writeIndex(false);
    }

    private void closeSegment(long t) throws IOException {
        seg.close();
        seg = null;
        JsonObject s = segments.get(segments.size() - 1);
        s.addProperty("t1", t);
    }

    /** Finish the session: drain, close the segment, write the final index. Writer thread only. */
    void close() {
        closed = true;
        drain();
        try {
            if (seg != null) closeSegment(lastT);
            if (paletteOut != null) { paletteOut.close(); paletteOut = null; }
            if (segIndex >= 0) writeIndex(true);
        } catch (IOException e) {
            log.warning("Spy: could not close session " + dir + ": " + e.getMessage());
        }
    }

    /** Flush pending records so a reader or a clip sees everything up to now. Writer thread only. */
    void flushNow() {
        if (closed) return;   // already finalised — never overwrite the finished index with active:true
        drain();
        try { if (segIndex >= 0) writeIndex(false); } catch (IOException ignored) { }
    }

    /** Segment files that overlap {@code [from, to]} (session ms), oldest first. Writer thread only. */
    List<File> segmentsOverlapping(long from, long to) {
        List<File> out = new ArrayList<>();
        for (JsonObject s : segments) {
            long t0 = s.get("t0").getAsLong();
            long t1 = s.has("t1") ? s.get("t1").getAsLong() : Long.MAX_VALUE;
            if (t1 >= from && t0 <= to) out.add(new File(dir, s.get("file").getAsString()));
        }
        return out;
    }

    /** The newest {@code t} written so far. Writer thread only. */
    long lastT() { return lastT; }

    void writeIndex(boolean finished) throws IOException {
        if (!dir.isDirectory()) return;
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("player", name);
        o.addProperty("uuid", uuid.toString());
        o.addProperty("startWall", startWall);
        o.addProperty("durationMs", lastT);
        if (finished) o.addProperty("endWall", startWall + lastT);
        o.addProperty("active", !finished);
        if (reason != null) o.addProperty("reason", reason);
        if (watchedBy != null) o.addProperty("watchedBy", watchedBy);
        o.addProperty("records", records);
        o.addProperty("dropped", dropped.get());
        o.addProperty("alerts", alerts.get());
        o.addProperty("views", views.get());
        o.addProperty("suspectEntityId", suspectEntityId);
        JsonArray w = new JsonArray();
        for (String s : worlds) w.add(s);
        o.add("worlds", w);
        JsonArray segs = new JsonArray();
        for (JsonObject s : segments) segs.add(s);
        o.add("segments", segs);
        JsonArray ms = new JsonArray();
        synchronized (markers) { for (JsonObject m : markers) ms.add(m); }
        o.add("markers", ms);
        o.add("client", GSON.toJsonTree(new LinkedHashMap<>(client)));
        JsonArray as = new JsonArray();
        List<String[]> snapshot = new ArrayList<>(actors);
        for (int i = 0; i < snapshot.size(); i++) {
            JsonObject a = new JsonObject();
            a.addProperty("idx", i);
            a.addProperty("uuid", snapshot.get(i)[0]);
            a.addProperty("name", snapshot.get(i)[1]);
            as.add(a);
        }
        o.add("actors", as);
        File tmp = new File(dir, "index.json.tmp");
        Files.writeString(tmp.toPath(), GSON.toJson(o), StandardCharsets.UTF_8);
        try { Files.move(tmp.toPath(), new File(dir, "index.json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        catch (IOException atomicUnsupported) { Files.move(tmp.toPath(), new File(dir, "index.json").toPath(), StandardCopyOption.REPLACE_EXISTING); }
    }

    private long dirSize() {
        File[] fs = dir.listFiles();
        long n = 0;
        if (fs != null) for (File f : fs) n += f.length();
        return n;
    }

    // ── palette (Recs.Ctx, writer thread) ─────────────────────────────────────────────────────────────
    @Override
    public int paletteOf(BlockData data) {
        Integer i = paletteByData.get(data);
        if (i != null) return i;
        int idx = paletteIdx(data.getAsString());
        paletteByData.put(data, idx);
        return idx;
    }

    @Override
    public int paletteOfGlobal(Object state) {
        WrappedBlockState ws = (WrappedBlockState) state;
        Integer i = paletteByGlobal.get(ws.getGlobalId());
        if (i != null) return i;
        String s;
        try { s = SpigotConversionUtil.toBukkitBlockData(ws).getAsString(); }
        catch (Throwable t) { s = "minecraft:air"; }   // unmappable state → air rather than lose the record
        int idx = paletteIdx(s);
        paletteByGlobal.put(ws.getGlobalId(), idx);
        return idx;
    }

    private int paletteIdx(String s) {
        Integer i = palette.get(s);
        if (i != null) return i;
        int idx = palette.size();
        palette.put(s, idx);
        try {
            if (paletteOut == null) {
                if (!dir.isDirectory()) dir.mkdirs();
                paletteOut = Files.newBufferedWriter(new File(dir, "palette.txt").toPath(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            paletteOut.write(s);
            paletteOut.write('\n');
        } catch (IOException e) {
            log.warning("Spy: palette write failed for " + name + ": " + e.getMessage());
        }
        return idx;
    }

    private static String safe(String s) { return s == null ? "unknown" : s.replaceAll("[^A-Za-z0-9_]", "_"); }

    /**
     * What the suspect's client currently knows — entities, their equipment and flags, player profiles,
     * actors, the world, the open menu and the last self sample — maintained from the records as they are
     * written, so each new segment can start with a complete keyframe.
     */
    private static final class Mirror {
        private final Map<Integer, Recs.ESpawn> entities = new LinkedHashMap<>();
        private final Map<Integer, double[]> pos = new HashMap<>();          // eid -> x,y,z,yaw,pitch,head
        private final Map<Integer, Map<String, String[]>> equip = new HashMap<>();   // eid -> slot -> {item, amount}
        private final Map<Integer, Integer> flags = new HashMap<>();
        private final Map<Integer, Recs.EItem> items = new HashMap<>();
        private final Map<Integer, String> poses = new HashMap<>();
        private final Map<Integer, Integer> byte8 = new HashMap<>();
        private final Map<Integer, Recs.EHealth> healths = new HashMap<>();
        private final Map<Integer, Recs.EDisplay> displays = new HashMap<>();
        private final Map<Integer, Recs.EProfileMeta> profileMetas = new HashMap<>();
        private final Map<Integer, Map<Integer, Recs.EExtraMeta>> extraMetas = new HashMap<>();
        private int camTarget = -1;
        private Recs.SelfPose selfPose;
        private final Map<UUID, Recs.PInfo> profiles = new LinkedHashMap<>();
        private final List<Recs.Actor> actors = new ArrayList<>();
        private Recs.World world;
        private Recs.Self self;
        private Recs.Menu menu;   // last open-state menu (null when closed)

        void apply(Recs.Rec r) {
            switch (r) {
                case Recs.ESpawn s -> { entities.put(s.eid(), s); pos.put(s.eid(), new double[]{s.x(), s.y(), s.z(), s.yaw(), s.pitch(), s.headYaw()}); }
                case Recs.EMove m -> {
                    double[] p = pos.get(m.eid());
                    if (p != null) { p[0] += m.dx(); p[1] += m.dy(); p[2] += m.dz(); if (m.hasRot()) { p[3] = m.yaw(); p[4] = m.pitch(); } }
                }
                case Recs.ETeleport tp -> {
                    double[] p = pos.get(tp.eid());
                    if (p != null) { p[0] = tp.x(); p[1] = tp.y(); p[2] = tp.z(); p[3] = tp.yaw(); p[4] = tp.pitch(); }
                }
                case Recs.ERotate ro -> { double[] p = pos.get(ro.eid()); if (p != null) { p[3] = ro.yaw(); p[4] = ro.pitch(); } }
                case Recs.EHead h -> { double[] p = pos.get(h.eid()); if (p != null) p[5] = h.yaw(); }
                case Recs.ERemove rm -> { for (int e : rm.eids()) { entities.remove(e); pos.remove(e); equip.remove(e); flags.remove(e); items.remove(e); poses.remove(e); byte8.remove(e); healths.remove(e); displays.remove(e); profileMetas.remove(e); extraMetas.remove(e); } }
                case Recs.EItem it -> items.put(it.eid(), it);
                case Recs.EPose ps -> poses.put(ps.eid(), ps.pose());
                case Recs.EByte8 b8 -> byte8.put(b8.eid(), b8.value());
                case Recs.EHealth eh -> healths.put(eh.eid(), eh);
                case Recs.EDisplay ed -> displays.put(ed.eid(), mergeDisplay(displays.get(ed.eid()), ed));
                case Recs.EProfileMeta pm -> profileMetas.put(pm.eid(), pm);
                case Recs.EExtraMeta em -> extraMetas.computeIfAbsent(em.eid(), k -> new HashMap<>()).put(em.idx(), em);
                case Recs.CamTarget ct -> camTarget = ct.eid();
                case Recs.SelfPose sp -> selfPose = sp;
                case Recs.EEquip eq -> {
                    Map<String, String[]> m = equip.computeIfAbsent(eq.eid(), k -> new LinkedHashMap<>());
                    for (int i = 0; i < eq.slots().size(); i++) m.put(eq.slots().get(i), new String[]{eq.items().get(i), String.valueOf(eq.amounts().get(i))});
                }
                case Recs.EFlags f -> flags.put(f.eid(), f.flags());
                case Recs.PInfo pi -> profiles.put(pi.uuid(), pi);
                case Recs.Actor a -> actors.add(a);
                case Recs.World w -> { world = w; clearEntities(); }
                case Recs.EntityClear c -> clearEntities();
                case Recs.Self s -> self = s;
                case Recs.Menu mn -> menu = mn.state() == 0 ? null : (mn.state() == 1 ? mn : new Recs.Menu(mn.t(), 1, menu != null ? menu.title() : mn.title(), mn.view(), mn.size(), mn.items()));
                default -> { }
            }
        }

        private void clearEntities() { entities.clear(); pos.clear(); equip.clear(); flags.clear(); items.clear(); poses.clear(); byte8.clear(); healths.clear(); displays.clear(); profileMetas.clear(); extraMetas.clear(); camTarget = -1; }

        private static Recs.EDisplay mergeDisplay(Recs.EDisplay old, Recs.EDisplay nw) {
            if (old == null) return nw;
            int m = old.mask() | nw.mask();
            return new Recs.EDisplay(nw.t(), nw.eid(), m,
                    (nw.mask() & Recs.EDisplay.INTERP) != 0 ? nw.interpDelay() : old.interpDelay(),
                    (nw.mask() & Recs.EDisplay.INTERP) != 0 ? nw.interpDur() : old.interpDur(),
                    (nw.mask() & Recs.EDisplay.INTERP) != 0 ? nw.posRotDur() : old.posRotDur(),
                    (nw.mask() & Recs.EDisplay.TRANS) != 0 ? nw.tx() : old.tx(),
                    (nw.mask() & Recs.EDisplay.TRANS) != 0 ? nw.ty() : old.ty(),
                    (nw.mask() & Recs.EDisplay.TRANS) != 0 ? nw.tz() : old.tz(),
                    (nw.mask() & Recs.EDisplay.SCALE) != 0 ? nw.sx() : old.sx(),
                    (nw.mask() & Recs.EDisplay.SCALE) != 0 ? nw.sy() : old.sy(),
                    (nw.mask() & Recs.EDisplay.SCALE) != 0 ? nw.sz() : old.sz(),
                    (nw.mask() & Recs.EDisplay.LROT) != 0 ? nw.lrx() : old.lrx(),
                    (nw.mask() & Recs.EDisplay.LROT) != 0 ? nw.lry() : old.lry(),
                    (nw.mask() & Recs.EDisplay.LROT) != 0 ? nw.lrz() : old.lrz(),
                    (nw.mask() & Recs.EDisplay.LROT) != 0 ? nw.lrw() : old.lrw(),
                    (nw.mask() & Recs.EDisplay.RROT) != 0 ? nw.rrx() : old.rrx(),
                    (nw.mask() & Recs.EDisplay.RROT) != 0 ? nw.rry() : old.rry(),
                    (nw.mask() & Recs.EDisplay.RROT) != 0 ? nw.rrz() : old.rrz(),
                    (nw.mask() & Recs.EDisplay.RROT) != 0 ? nw.rrw() : old.rrw(),
                    (nw.mask() & Recs.EDisplay.STYLE) != 0 ? nw.billboard() : old.billboard(),
                    (nw.mask() & Recs.EDisplay.STYLE) != 0 ? nw.brightness() : old.brightness(),
                    (nw.mask() & Recs.EDisplay.STYLE) != 0 ? nw.viewRange() : old.viewRange(),
                    (nw.mask() & Recs.EDisplay.BLOCK_DATA) != 0 ? nw.blockData() : old.blockData(),
                    (nw.mask() & Recs.EDisplay.ITEM_DATA) != 0 ? nw.itemMat() : old.itemMat(),
                    (nw.mask() & Recs.EDisplay.ITEM_DATA) != 0 ? nw.itemDisplayType() : old.itemDisplayType(),
                    (nw.mask() & Recs.EDisplay.TEXT_DATA) != 0 ? nw.textJson() : old.textJson(),
                    (nw.mask() & Recs.EDisplay.TEXT_DATA) != 0 ? nw.lineWidth() : old.lineWidth(),
                    (nw.mask() & Recs.EDisplay.TEXT_DATA) != 0 ? nw.bgColor() : old.bgColor(),
                    (nw.mask() & Recs.EDisplay.TEXT_DATA) != 0 ? nw.textOpacity() : old.textOpacity(),
                    (nw.mask() & Recs.EDisplay.TEXT_DATA) != 0 ? nw.textFlags() : old.textFlags());
        }

        List<Recs.Rec> keyframe(long t) {
            List<Recs.Rec> out = new ArrayList<>();
            if (world != null) out.add(new Recs.World(t, world.name(), world.minY(), world.maxY()));
            for (Recs.Actor a : actors) out.add(new Recs.Actor(t, a.idx(), a.uuid(), a.name()));
            for (Recs.PInfo p : profiles.values()) out.add(new Recs.PInfo(t, p.uuid(), p.name(), p.skinValue(), p.skinSig()));
            for (Map.Entry<Integer, Recs.ESpawn> e : entities.entrySet()) {
                Recs.ESpawn s = e.getValue();
                double[] p = pos.getOrDefault(e.getKey(), new double[]{s.x(), s.y(), s.z(), s.yaw(), s.pitch(), s.headYaw()});
                out.add(new Recs.ESpawn(t, s.eid(), s.uuid(), s.entityType(), p[0], p[1], p[2], (float) p[3], (float) p[4], (float) p[5], s.data()));
                Map<String, String[]> eq = equip.get(e.getKey());
                if (eq != null && !eq.isEmpty()) {
                    List<String> slots = new ArrayList<>(), items = new ArrayList<>();
                    List<Integer> amounts = new ArrayList<>();
                    for (Map.Entry<String, String[]> q : eq.entrySet()) { slots.add(q.getKey()); items.add(q.getValue()[0]); amounts.add(Integer.parseInt(q.getValue()[1])); }
                    out.add(new Recs.EEquip(t, s.eid(), slots, items, amounts));
                }
                Integer f = flags.get(e.getKey());
                if (f != null) out.add(new Recs.EFlags(t, s.eid(), f));
                Recs.EItem it = items.get(e.getKey());
                if (it != null) out.add(new Recs.EItem(t, it.eid(), it.item(), it.amount()));
                String ps = poses.get(e.getKey());
                if (ps != null) out.add(new Recs.EPose(t, s.eid(), ps));
                Integer b8 = byte8.get(e.getKey());
                if (b8 != null) out.add(new Recs.EByte8(t, s.eid(), b8));
                Recs.EHealth eh = healths.get(e.getKey());
                if (eh != null) out.add(new Recs.EHealth(t, eh.eid(), eh.health(), eh.maxHealth(), eh.absorption()));
                Recs.EDisplay ed = displays.get(e.getKey());
                if (ed != null) out.add(new Recs.EDisplay(t, ed.eid(), ed.mask(), ed.interpDelay(), ed.interpDur(), ed.posRotDur(),
                        ed.tx(), ed.ty(), ed.tz(), ed.sx(), ed.sy(), ed.sz(), ed.lrx(), ed.lry(), ed.lrz(), ed.lrw(),
                        ed.rrx(), ed.rry(), ed.rrz(), ed.rrw(), ed.billboard(), ed.brightness(), ed.viewRange(),
                        ed.blockData(), ed.itemMat(), ed.itemDisplayType(), ed.textJson(), ed.lineWidth(), ed.bgColor(),
                        ed.textOpacity(), ed.textFlags()));
                Recs.EProfileMeta pm = profileMetas.get(e.getKey());
                if (pm != null) out.add(new Recs.EProfileMeta(t, pm.eid(), pm.idx(), pm.name(), pm.uuid(), pm.skinVal(), pm.skinSig()));
                Map<Integer, Recs.EExtraMeta> ems = extraMetas.get(e.getKey());
                if (ems != null) for (Recs.EExtraMeta em : ems.values()) out.add(new Recs.EExtraMeta(t, em.eid(), em.idx(), em.kind(), em.strVal(), em.numVal()));
            }
            if (camTarget >= 0) out.add(new Recs.CamTarget(t, camTarget));
            if (self != null) out.add(self);
            if (selfPose != null) out.add(selfPose);
            if (menu != null) out.add(menu);
            return out;
        }
    }
}
