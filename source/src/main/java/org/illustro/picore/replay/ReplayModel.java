package org.illustro.picore.replay;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The reconstructed scene at the playback cursor: block columns around the
 * suspect, the entities their
 * client knew, the suspect's own avatar, the open menu and a few live stats.
 * Pure state — records go in
 * via {@link #apply}, and the renderers read it plus the dirty sets to send
 * only what changed.
 *
 * <p>
 * Main thread only. A seek builds state by applying a segment's records from
 * its keyframe forward.
 */
public final class ReplayModel {

    // ── blocks
    // ───────────────────────────────────────────────────────────────────────────────────────
    /** One chunk column's known sections (palette idx per cell, -1 = unknown). */
    public static final class Column {
        public final Map<Integer, int[]> sections = new HashMap<>(); // section y -> 4096 idx (y→z→x)
    }

    public final Map<Long, Column> columns = new HashMap<>();
    public final Set<Long> dirtyColumns = new HashSet<>(); // replaced wholesale → full diff against the real world
    public final Set<Long> dirtyCells = new HashSet<>(); // single block updates
    public String world;
    public boolean worldChanged;
    public final int airIdx;

    // ── entities
    // ─────────────────────────────────────────────────────────────────────────────────────
    public static final class Ent {
        public final int eid;
        public UUID uuid;
        public String type;
        public int data; // spawn data: facing for paintings/item frames, block for falling blocks
        public double x, y, z;
        public float yaw, pitch, head;
        public int flags = -1;
        public String pose; // metadata 6 (null = never sent)
        public int byte8 = -1; // metadata 8 byte (living: 0x04 riptide)
        public String item;
        public int itemAmount;
        public final Map<String, String> equip = new LinkedHashMap<>(); // slot -> item id ("" = empty)
        public float health = -1, maxHealth = 20f, absorption = 0f;
        public Recs.EDisplay display;
        public Recs.EProfileMeta profileMeta;
        public final Map<Integer, Recs.EExtraMeta> extraMeta = new LinkedHashMap<>();
        public boolean moved = true, looked = true, equipChanged, flagsChanged, itemChanged, healthChanged,
                displayChanged, profileMetaChanged, extraMetaChanged;

        public Ent(int eid) {
            this.eid = eid;
        }
    }

    public record Popup(double x, double y, double z, String text) {
    }

    public record SlowMoWin(long t, long durationMs, double speed, String label) {
    }

    public final Map<Integer, Ent> entities = new LinkedHashMap<>();
    public final Map<UUID, Recs.PInfo> profiles = new HashMap<>();
    /**
     * Live-only effects to play once (swing/hurt), as {eid, kind}. Cleared after
     * rendering.
     */
    public final List<Object[]> effects = new ArrayList<>();
    public final List<Popup> popups = new ArrayList<>();
    public final List<Recs.SoundFx> sounds = new ArrayList<>();
    public final List<Recs.ParticleFx> particles = new ArrayList<>();
    public final List<Recs.TitleFx> titles = new ArrayList<>();
    public int camTargetEid = -1;
    public SlowMoWin slowMo;
    public boolean introActive;
    private final java.util.Set<Integer> deferredIntroRemovals = new java.util.HashSet<>();

    // ── the suspect
    // ──────────────────────────────────────────────────────────────────────────────────
    public static final class Avatar {
        public boolean known;
        public double x, y, z;
        public float yaw, pitch;
        public boolean onGround, sneak, sprint;
        public int keys; // Recs.Input bits
        public String held = "";
        public String[] armor = new String[0];
        public String pose = "STANDING";
        public int poseBits; // Recs.SelfPose bits: 1 gliding, 2 riptide, 4 swimming
        public double health = 20;
        public int food = 20;
        public String gameMode = "SURVIVAL";
        public boolean moved = true, poseChanged = true, gearChanged = true, swing;
    }

    public final Avatar avatar = new Avatar();
    public int suspectEid = -1;

    // ── menu
    // ─────────────────────────────────────────────────────────────────────────────────────────
    public Recs.Menu menu; // open menu (state 1/2) or null
    public boolean menuChanged;

    // ── live stats (HUD)
    // ─────────────────────────────────────────────────────────────────────────────
    public final Deque<Long> swings = new ArrayDeque<>(); // suspect arm swings (t) within the last second
    public long lastT;
    public double lastReach = -1;
    public long lastReachT = -1;
    public String lastTarget;
    public int lastTargetEid = -1;
    public final Map<Integer, String> actors = new HashMap<>();

    /**
     * Narration queued while playing (events, markers) — the viewer prints and
     * clears it.
     */
    public final List<String> narration = new ArrayList<>();

    public ReplayModel(int airIdx) {
        this.airIdx = airIdx;
    }

    // ── apply
    // ────────────────────────────────────────────────────────────────────────────────────────
    public void apply(Recs.Rec r, boolean live) {
        lastT = r.t();
        switch (r) {
            case SegmentReader.DKeyChunk k -> {
                long key = key(k.cx(), k.cz());
                Column c = columns.computeIfAbsent(key, x -> new Column());
                for (int i = 0; i < k.sections().length; i++) {
                    int[] cells = k.sections()[i];
                    if (cells == null) {
                        cells = new int[4096];
                        java.util.Arrays.fill(cells, airIdx);
                    }
                    c.sections.put(k.s0() + i, cells);
                }
                dirtyColumns.add(key);
            }
            case SegmentReader.DBlock b -> {
                Column c = columns.get(key(b.x() >> 4, b.z() >> 4));
                if (c == null)
                    return;
                int[] sec = c.sections.get(Math.floorDiv(b.y(), 16));
                if (sec == null)
                    return;
                int i = cell(b.x(), b.y(), b.z());
                if (sec[i] == b.idx())
                    return;
                sec[i] = b.idx();
                dirtyCells.add(pos(b.x(), b.y(), b.z()));
            }
            case Recs.World w -> {
                if (!w.name().equals(world)) {
                    world = w.name();
                    worldChanged = true;
                    columns.clear();
                    dirtyColumns.clear();
                    dirtyCells.clear();
                }
                entities.clear();
                camTargetEid = -1;
                introActive = false;
                deferredIntroRemovals.clear();
            }
            case Recs.EntityClear c -> {
                entities.clear();
                camTargetEid = -1;
                introActive = false;
                deferredIntroRemovals.clear();
            }
            case Recs.Actor a -> actors.put(a.idx(), a.name());
            case Recs.PInfo p -> profiles.put(p.uuid(), p);
            case Recs.ESpawn s -> {
                if (introActive && "minecraft:player".equals(s.entityType()))
                    return;
                deferredIntroRemovals.remove(s.eid());
                Ent e = entities.get(s.eid());
                boolean fresh = e == null || !s.entityType().equals(e.type);
                if (fresh) {
                    e = new Ent(s.eid());
                    entities.put(s.eid(), e);
                }
                e.uuid = s.uuid();
                e.type = s.entityType();
                e.data = s.data();
                e.x = s.x();
                e.y = s.y();
                e.z = s.z();
                e.yaw = s.yaw();
                e.pitch = s.pitch();
                e.head = s.headYaw();
                e.moved = true;
                e.looked = true;
            }
            case Recs.EMove m -> {
                Ent e = entities.get(m.eid());
                if (e == null)
                    return;
                e.x += m.dx();
                e.y += m.dy();
                e.z += m.dz();
                if (m.hasRot()) {
                    e.yaw = m.yaw();
                    e.pitch = m.pitch();
                    e.looked = true;
                }
                e.moved = true;
            }
            case Recs.ETeleport tp -> {
                Ent e = entities.get(tp.eid());
                if (e == null)
                    return;
                e.x = tp.x();
                e.y = tp.y();
                e.z = tp.z();
                e.yaw = tp.yaw();
                e.pitch = tp.pitch();
                e.moved = true;
                e.looked = true;
            }
            case Recs.ERotate ro -> {
                Ent e = entities.get(ro.eid());
                if (e != null) {
                    e.yaw = ro.yaw();
                    e.pitch = ro.pitch();
                    e.looked = true;
                }
            }
            case Recs.EHead h -> {
                Ent e = entities.get(h.eid());
                if (e != null) {
                    e.head = h.yaw();
                    e.looked = true;
                }
            }
            case Recs.ERemove rm -> {
                for (int id : rm.eids()) {
                    Ent cur = entities.get(id);
                    if (introActive && cur != null && "minecraft:mannequin".equals(cur.type)) {
                        deferredIntroRemovals.add(id);
                    } else {
                        entities.remove(id);
                    }
                }
            }
            case Recs.EEquip eq -> {
                Ent e = entities.get(eq.eid());
                if (e == null)
                    return;
                for (int i = 0; i < eq.slots().size(); i++)
                    e.equip.put(eq.slots().get(i), eq.items().get(i));
                e.equipChanged = true;
            }
            case Recs.EFlags f -> {
                Ent e = entities.get(f.eid());
                if (e != null && e.flags != f.flags()) {
                    e.flags = f.flags();
                    e.flagsChanged = true;
                }
            }
            case Recs.EPose ps -> {
                Ent e = entities.get(ps.eid());
                if (e != null && !ps.pose().equals(e.pose)) {
                    e.pose = ps.pose();
                    e.flagsChanged = true;
                }
            }
            case Recs.EByte8 b8 -> {
                Ent e = entities.get(b8.eid());
                if (e != null && e.byte8 != b8.value()) {
                    e.byte8 = b8.value();
                    e.flagsChanged = true;
                }
            }
            case Recs.SelfPose sp -> {
                if (!sp.pose().equals(avatar.pose) || sp.bits() != avatar.poseBits) {
                    avatar.pose = sp.pose();
                    avatar.poseBits = sp.bits();
                    avatar.poseChanged = true;
                }
            }
            case Recs.EItem it -> {
                Ent e = entities.get(it.eid());
                if (e != null) {
                    e.item = it.item();
                    e.itemAmount = it.amount();
                    e.itemChanged = true;
                }
            }
            case Recs.EAnim an -> {
                if (live && entities.containsKey(an.eid()))
                    effects.add(new Object[] { an.eid(), an.anim() });
            }
            case Recs.EHurt hu -> {
                if (live && entities.containsKey(hu.eid()))
                    effects.add(new Object[] { hu.eid(), "HURT" });
            }
            case Recs.Move mv -> {
                if (mv.actor() != 0)
                    return;
                if (mv.hasPos()) {
                    avatar.x = mv.x();
                    avatar.y = mv.y();
                    avatar.z = mv.z();
                    avatar.known = true;
                    avatar.moved = true;
                }
                if (mv.hasRot()) {
                    avatar.yaw = mv.yaw();
                    avatar.pitch = mv.pitch();
                    avatar.moved = true;
                }
                avatar.onGround = mv.onGround();
            }
            case Recs.SelfTeleport st -> {
                // relative flags (rare for plugin teleports) are ignored: treat as absolute
                avatar.x = st.x();
                avatar.y = st.y();
                avatar.z = st.z();
                avatar.yaw = st.yaw();
                avatar.pitch = st.pitch();
                avatar.known = true;
                avatar.moved = true;
            }
            case Recs.Self s -> {
                if (!avatar.known) {
                    avatar.x = s.x();
                    avatar.y = s.y();
                    avatar.z = s.z();
                    avatar.yaw = s.yaw();
                    avatar.pitch = s.pitch();
                    avatar.known = true;
                    avatar.moved = true;
                }
                if (!s.held().equals(avatar.held) || !java.util.Arrays.equals(s.armor(), avatar.armor)) {
                    avatar.held = s.held();
                    avatar.armor = s.armor();
                    avatar.gearChanged = true;
                }
                avatar.health = s.health();
                avatar.food = s.food();
                avatar.gameMode = s.gameMode();
                suspectEid = s.entityId();
            }
            case Recs.Input in -> {
                if (in.actor() != 0)
                    return;
                avatar.keys = in.bits();
                boolean sn = (in.bits() & 32) != 0;
                if (sn != avatar.sneak) {
                    avatar.sneak = sn;
                    avatar.poseChanged = true;
                }
            }
            case Recs.Action ac -> {
                if (ac.actor() != 0)
                    return;
                switch (ac.action()) {
                    case "START_SNEAKING" -> {
                        avatar.sneak = true;
                        avatar.poseChanged = true;
                    }
                    case "STOP_SNEAKING" -> {
                        avatar.sneak = false;
                        avatar.poseChanged = true;
                    }
                    case "START_SPRINTING" -> avatar.sprint = true;
                    case "STOP_SPRINTING" -> avatar.sprint = false;
                    default -> {
                    }
                }
            }
            case Recs.Swing sw -> {
                if (sw.actor() != 0)
                    return;
                if (live)
                    avatar.swing = true;
                swings.addLast(sw.t());
            }
            case Recs.Interact ia -> {
                if (ia.actor() != 0 || !"ATTACK".equals(ia.action()))
                    return;
                Ent target = entities.get(ia.entityId());
                if (target == null)
                    return;
                lastReach = reach(target);
                lastReachT = ia.t();
                lastTargetEid = ia.entityId();
                lastTarget = target.type.replace("minecraft:", "")
                        + (target.uuid != null && profiles.containsKey(target.uuid)
                                ? " " + profiles.get(target.uuid).name()
                                : "");
                if (live)
                    narration.add("&c⚔ hit &f" + lastTarget + " &7reach &f" + String.format("%.2f", lastReach));
            }
            case Recs.Menu mn -> {
                menu = mn.state() == 0 ? null : mn;
                menuChanged = true;
            }
            case Recs.EHealth eh -> {
                Ent e = entities.get(eh.eid());
                if (e == null)
                    return;
                float prevEff = e.health >= 0 ? e.health + e.absorption : -1f;
                float nextEff = eh.health() + eh.absorption();
                if (live && prevEff >= 0 && prevEff - nextEff >= 0.4f) {
                    float dmg = prevEff - nextEff;
                    String col = dmg >= 8f ? "&c&l" : dmg >= 4f ? "&6" : "&e";
                    popups.add(new Popup(e.x, e.y + 2.05, e.z, col + "-" + fmtHp(dmg) + " ❤"));
                }
                boolean ch = Math.abs(e.health - eh.health()) > 0.01f
                        || Math.abs(e.maxHealth - eh.maxHealth()) > 0.01f
                        || Math.abs(e.absorption - eh.absorption()) > 0.01f;
                e.health = eh.health();
                e.maxHealth = Math.max(1f, eh.maxHealth());
                e.absorption = Math.max(0f, eh.absorption());
                if (ch)
                    e.healthChanged = true;
            }
            case Recs.EStatus st -> {
                Ent e = entities.get(st.eid());
                if (live && e != null && st.status() == 35) {
                    popups.add(new Popup(e.x, e.y + 2.2, e.z, "&e&l✦ TOTEM!"));
                    particles.add(new Recs.ParticleFx(st.t(), "minecraft:totem_of_undying", e.x, e.y + 1.0, e.z, 0.4f,
                            0.5f, 0.4f, 0.4f, 40, 0));
                    sounds.add(
                            new Recs.SoundFx(st.t(), "minecraft:item.totem.use", "PLAYERS", e.x, e.y, e.z, 1.0f, 1.0f));
                } else if (live && e != null && st.status() == 17) {
                    effects.add(new Object[] { st.eid(), "FIREWORK" });
                    particles.add(new Recs.ParticleFx(st.t(), "minecraft:firework", e.x, e.y + 0.3, e.z, 0.6f, 0.6f,
                            0.6f, 0.25f, 32, 0));
                }
            }
            case Recs.SoundFx fx -> {
                if (live)
                    sounds.add(fx);
            }
            case Recs.ParticleFx pf -> {
                if (live)
                    particles.add(pf);
            }
            case Recs.EDisplay ed -> {
                Ent e = entities.get(ed.eid());
                if (e == null)
                    return;
                e.display = mergeDisplay(e.display, ed);
                e.displayChanged = true;
            }
            case Recs.SlowMo sm -> {
                if (live)
                    slowMo = new SlowMoWin(sm.t(), sm.durationMs(), sm.speed(), sm.label());
            }
            case Recs.EProfileMeta pm -> {
                Ent e = entities.get(pm.eid());
                if (e == null)
                    return;
                e.profileMeta = pm;
                e.profileMetaChanged = true;
            }
            case Recs.EExtraMeta em -> {
                Ent e = entities.get(em.eid());
                if (e == null)
                    return;
                e.extraMeta.put(em.idx(), em);
                e.extraMetaChanged = true;
            }
            case Recs.CamTarget ct -> camTargetEid = ct.eid();
            case Recs.TitleFx tf -> {
                if (live)
                    titles.add(tf);
            }
            case Recs.Event ev -> {
                if ("intro".equals(ev.kind())) {
                    if ("1".equals(ev.json())) {
                        introActive = true;
                        entities.values().removeIf(e -> "minecraft:player".equals(e.type));
                    } else {
                        introActive = false;
                        for (int id : deferredIntroRemovals)
                            entities.remove(id);
                        deferredIntroRemovals.clear();
                    }
                    return;
                }
                if (live) {
                    String n = Narration.of(ev.kind(), ev.json());
                    if (n != null)
                        narration.add(n);
                }
            }
            case Recs.Marker mk -> {
                if (live)
                    narration.add(Narration.marker(mk.kind(), mk.text(), mk.by()));
            }
            default -> {
            }
        }
    }

    private static String fmtHp(float v) {
        return Math.abs(v - Math.round(v)) < 0.05f ? Integer.toString(Math.round(v))
                : String.format(java.util.Locale.US, "%.1f", v);
    }

    private static Recs.EDisplay mergeDisplay(Recs.EDisplay cur, Recs.EDisplay u) {
        if (cur == null)
            return u;
        int m = cur.mask() | u.mask();
        int um = u.mask();
        return new Recs.EDisplay(
                u.t(), u.eid(), m,
                (um & Recs.EDisplay.INTERP) != 0 ? u.interpDelay() : cur.interpDelay(),
                (um & Recs.EDisplay.INTERP) != 0 ? u.interpDur() : cur.interpDur(),
                (um & Recs.EDisplay.INTERP) != 0 ? u.posRotDur() : cur.posRotDur(),
                (um & Recs.EDisplay.TRANS) != 0 ? u.tx() : cur.tx(),
                (um & Recs.EDisplay.TRANS) != 0 ? u.ty() : cur.ty(),
                (um & Recs.EDisplay.TRANS) != 0 ? u.tz() : cur.tz(),
                (um & Recs.EDisplay.SCALE) != 0 ? u.sx() : cur.sx(),
                (um & Recs.EDisplay.SCALE) != 0 ? u.sy() : cur.sy(),
                (um & Recs.EDisplay.SCALE) != 0 ? u.sz() : cur.sz(),
                (um & Recs.EDisplay.LROT) != 0 ? u.lrx() : cur.lrx(),
                (um & Recs.EDisplay.LROT) != 0 ? u.lry() : cur.lry(),
                (um & Recs.EDisplay.LROT) != 0 ? u.lrz() : cur.lrz(),
                (um & Recs.EDisplay.LROT) != 0 ? u.lrw() : cur.lrw(),
                (um & Recs.EDisplay.RROT) != 0 ? u.rrx() : cur.rrx(),
                (um & Recs.EDisplay.RROT) != 0 ? u.rry() : cur.rry(),
                (um & Recs.EDisplay.RROT) != 0 ? u.rrz() : cur.rrz(),
                (um & Recs.EDisplay.RROT) != 0 ? u.rrw() : cur.rrw(),
                (um & Recs.EDisplay.STYLE) != 0 ? u.billboard() : cur.billboard(),
                (um & Recs.EDisplay.STYLE) != 0 ? u.brightness() : cur.brightness(),
                (um & Recs.EDisplay.STYLE) != 0 ? u.viewRange() : cur.viewRange(),
                (um & Recs.EDisplay.BLOCK_DATA) != 0 ? u.blockData() : cur.blockData(),
                (um & Recs.EDisplay.ITEM_DATA) != 0 ? u.itemMat() : cur.itemMat(),
                (um & Recs.EDisplay.ITEM_DATA) != 0 ? u.itemDisplayType() : cur.itemDisplayType(),
                (um & Recs.EDisplay.TEXT_DATA) != 0 ? u.textJson() : cur.textJson(),
                (um & Recs.EDisplay.TEXT_DATA) != 0 ? u.lineWidth() : cur.lineWidth(),
                (um & Recs.EDisplay.TEXT_DATA) != 0 ? u.bgColor() : cur.bgColor(),
                (um & Recs.EDisplay.TEXT_DATA) != 0 ? u.textOpacity() : cur.textOpacity(),
                (um & Recs.EDisplay.TEXT_DATA) != 0 ? u.textFlags() : cur.textFlags());
    }

    /** Clicks per second (suspect swings in the last 1000 ms of playback). */
    public int cps() {
        while (!swings.isEmpty() && swings.peekFirst() < lastT - 1000)
            swings.pollFirst();
        return swings.size();
    }

    /**
     * Distance from the suspect's eye to the nearest point of the target's hitbox
     * (players 0.6×1.8, other
     * entities approximated as 0.6×1.8 too) — vanilla survival reach is 3.0 for
     * entities.
     */
    private double reach(Ent t) {
        double eyeY = avatar.y + (avatar.sneak ? 1.27 : 1.62);
        double hw = 0.3, h = 1.8;
        double cx = clamp(avatar.x, t.x - hw, t.x + hw);
        double cy = clamp(eyeY, t.y, t.y + h);
        double cz = clamp(avatar.z, t.z - hw, t.z + hw);
        double dx = avatar.x - cx, dy = eyeY - cy, dz = avatar.z - cz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * Palette idx at a world position, or -1 if that cell isn't in a keyed column.
     */
    int blockAt(int x, int y, int z) {
        Column c = columns.get(key(x >> 4, z >> 4));
        if (c == null)
            return -1;
        int[] sec = c.sections.get(Math.floorDiv(y, 16));
        return sec == null ? -1 : sec[cell(x, y, z)];
    }

    /**
     * Highest solid surface Y near (cx, cz) with at least 3 open air blocks above
     * it, or {@link Integer#MIN_VALUE} if no relevant columns are loaded yet.
     */
    public int arenaFloorY(int cx, int cz) {
        if (columns.isEmpty())
            return Integer.MIN_VALUE;
        int[] offs = { 0, -6, 6, -12, 12 };
        int best = Integer.MIN_VALUE;
        for (int dx : offs) {
            for (int dz : offs) {
                int x = cx + dx, z = cz + dz;
                Column c = columns.get(key(x >> 4, z >> 4));
                if (c == null || c.sections.isEmpty())
                    continue;
                int minSec = Integer.MAX_VALUE, maxSec = Integer.MIN_VALUE;
                for (int sy : c.sections.keySet()) {
                    if (sy < minSec)
                        minSec = sy;
                    if (sy > maxSec)
                        maxSec = sy;
                }
                int minY = minSec * 16, maxY = maxSec * 16 + 15;
                for (int y = maxY; y >= minY; y--) {
                    int b = blockAt(x, y, z);
                    if (b < 0 || b == airIdx)
                        continue;
                    if (isOpenAir(x, y + 1, z, maxSec)
                            && isOpenAir(x, y + 2, z, maxSec)
                            && isOpenAir(x, y + 3, z, maxSec)) {
                        if (dx == 0 && dz == 0)
                            return y;
                        if (y > best)
                            best = y;
                        break;
                    }
                }
            }
        }
        return best;
    }

    private boolean isOpenAir(int x, int y, int z, int maxSec) {
        int b = blockAt(x, y, z);
        if (b == airIdx)
            return true;
        return b < 0 && Math.floorDiv(y, 16) > maxSec;
    }

    public static long key(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public static int keyX(long key) {
        return (int) (key >> 32);
    }

    public static int keyZ(long key) {
        return (int) key;
    }

    public static int cell(int x, int y, int z) {
        return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
    }

    public static long pos(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFFL);
    }

    public static int posX(long p) {
        return (int) (p >> 38);
    }

    public static int posY(long p) {
        return (int) (p << 52 >> 52);
    }

    public static int posZ(long p) {
        return (int) (p << 26 >> 38);
    }
}
