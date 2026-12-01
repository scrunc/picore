package org.illustro.picore.replay;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/**
 * Decodes one {@code seg-NNNNN.spy} file back into records — the read side of {@link Recs}. Blocks and
 * chunk keyframes come back as {@link DBlock}/{@link DKeyChunk} (palette indices instead of live block
 * objects); every other type returns the same record class it was written as. A truncated tail (the
 * segment a live session is still writing) simply ends the list. Unknown types are skipped by length.
 */
public final class SegmentReader {

    private SegmentReader() { }

    /** A block change, decoded: {@code idx} is the session palette index. */
    public record DBlock(long t, int x, int y, int z, int idx) implements Recs.Rec {
        public int type() { return Recs.BLOCK; }
        public void write(Bin.Out o, Recs.Ctx c) { throw new UnsupportedOperationException(); }
    }

    /**
     * A chunk keyframe, decoded: sections {@code s0 .. s0+sections.length-1}, each 4096 palette indices in
     * y→z→x order, or {@code null} for an all-air section.
     */
    public record DKeyChunk(long t, int cx, int cz, int s0, int[][] sections) implements Recs.Rec {
        public int type() { return Recs.KEYCHUNK; }
        public void write(Bin.Out o, Recs.Ctx c) { throw new UnsupportedOperationException(); }
    }

    public static List<Recs.Rec> read(File seg) throws IOException {
        List<Recs.Rec> out = new ArrayList<>();
        try (InputStream raw = new GZIPInputStream(new BufferedInputStream(new FileInputStream(seg), 65_536), 65_536)) {
            Bin.In in = new Bin.In(raw);
            byte[] magic = new byte[4];
            in.readFully(magic);
            if (magic[0] != 'S' || magic[1] != 'P' || magic[2] != 'Y' || magic[3] != '2') throw new IOException("not a Spy v2 segment: " + seg);
            in.u8();   // format
            while (true) {
                int type = in.u8OrEnd();
                if (type < 0) break;
                long t = in.varlong();
                int len = in.varint();
                byte[] payload = new byte[len];
                in.readFully(payload);
                try {
                    Recs.Rec r = decode(type, t, new Bin.In(new ByteArrayInputStream(payload)));
                    if (r != null) out.add(r);
                } catch (IOException bad) {
                    // one malformed record — skip it, keep the rest of the segment
                }
            }
        } catch (EOFException truncated) {
            // live segment: everything up to the last sync-flush is already in `out`
        }
        return out;
    }

    private static UUID uuid(Bin.In i) throws IOException { return new UUID(i.varlong(), i.varlong()); }

    static Recs.Rec decode(int type, long t, Bin.In i) throws IOException {
        switch (type) {
            case Recs.ACTOR: { int idx = i.varint(); UUID u = uuid(i); return new Recs.Actor(t, idx, u, i.str()); }
            case Recs.WORLD: return new Recs.World(t, i.str(), i.svarint(), i.svarint());
            case Recs.SEGMENT: return new Recs.Segment(t, i.varint(), i.varlong());
            case Recs.MARKER: return new Recs.Marker(t, i.str(), i.str(), i.str());
            case Recs.EVENT: return new Recs.Event(t, i.str(), i.str());
            case Recs.SELF: {
                double x = i.coord(), y = i.coord(), z = i.coord();
                float yaw = i.angle(), pitch = i.angle();
                double hp = i.coord(); int food = i.varint(); String gm = i.str(); int slot = i.varint(); String held = i.str();
                int eid = i.varint(); int n = i.varint();
                String[] armor = new String[n];
                for (int k = 0; k < n; k++) armor[k] = i.str();
                return new Recs.Self(t, x, y, z, yaw, pitch, hp, food, gm, slot, held, armor, eid);
            }
            case Recs.MENU: {
                int state = i.u8(); String title = i.str(), view = i.str(); int size = i.varint(); int n = i.varint();
                byte[][] items = new byte[n][];
                for (int k = 0; k < n; k++) items[k] = i.bytes();
                return new Recs.Menu(t, state, title, view, size, items);
            }
            case Recs.KEYCHUNK: {
                int cx = i.svarint(), cz = i.svarint(), s0 = i.svarint(), count = i.varint();
                int[][] secs = new int[count][];
                for (int s = 0; s < count; s++) {
                    int runs = i.varint();
                    if (runs == 0) continue;   // all air
                    int[] cells = new int[4096];
                    int p = 0;
                    for (int r = 0; r < runs; r++) {
                        int len = i.varint(), id = i.varint();
                        int end = Math.min(4096, p + len);
                        java.util.Arrays.fill(cells, p, end, id);
                        p = end;
                    }
                    secs[s] = cells;
                }
                return new DKeyChunk(t, cx, cz, s0, secs);
            }
            case Recs.ECLEAR: return new Recs.EntityClear(t);
            case Recs.SELFPOSE: return new Recs.SelfPose(t, i.str(), i.u8());
            case Recs.MOVE: {
                int actor = i.varint(), f = i.u8();
                boolean pos = (f & 1) != 0, rot = (f & 2) != 0;
                double x = 0, y = 0, z = 0; float yaw = 0, pitch = 0;
                if (pos) { x = i.coord(); y = i.coord(); z = i.coord(); }
                if (rot) { yaw = i.angle(); pitch = i.angle(); }
                return new Recs.Move(t, actor, pos, rot, (f & 4) != 0, (f & 8) != 0, x, y, z, yaw, pitch);
            }
            case Recs.INTERACT: {
                int actor = i.varint(), eid = i.varint(); String action = i.str(), hand = i.str(); int sneak = i.u8(); boolean ht = i.bool();
                float tx = 0, ty = 0, tz = 0;
                if (ht) { tx = i.f32(); ty = i.f32(); tz = i.f32(); }
                return new Recs.Interact(t, actor, eid, action, hand, sneak, ht, tx, ty, tz);
            }
            case Recs.DIG: { int a = i.varint(); String act = i.str(); return new Recs.Dig(t, a, act, i.svarint(), i.svarint(), i.svarint(), i.str()); }
            case Recs.SWING: return new Recs.Swing(t, i.varint(), i.str());
            case Recs.SLOT: return new Recs.Slot(t, i.varint(), i.varint());
            case Recs.INPUT: return new Recs.Input(t, i.varint(), i.u8());
            case Recs.ACTION: return new Recs.Action(t, i.varint(), i.str());
            case Recs.USE: { int a = i.varint(); String h = i.str(); return new Recs.Use(t, a, h, i.angle(), i.angle()); }
            case Recs.PLACE: { int a = i.varint(); String h = i.str(); return new Recs.Place(t, a, h, i.svarint(), i.svarint(), i.svarint(), i.str()); }
            case Recs.CLICKWIN: { int a = i.varint(); return new Recs.ClickWindow(t, a, i.varint(), i.svarint(), i.varint(), i.str()); }
            case Recs.CLOSEWIN: return new Recs.CloseWindow(t, i.varint());
            case Recs.BLOCK: return new DBlock(t, i.svarint(), i.svarint(), i.svarint(), i.varint());
            case Recs.ESPAWN: {
                int eid = i.varint(); UUID u = i.bool() ? uuid(i) : null; String et = i.str();
                double x = i.coord(), y = i.coord(), z = i.coord();
                return new Recs.ESpawn(t, eid, u, et, x, y, z, i.angle(), i.angle(), i.angle(), i.svarint());
            }
            case Recs.EMOVE: {
                int eid = i.varint(); double dx = i.coord(), dy = i.coord(), dz = i.coord(); int f = i.u8();
                boolean rot = (f & 1) != 0; float yaw = 0, pitch = 0;
                if (rot) { yaw = i.angle(); pitch = i.angle(); }
                return new Recs.EMove(t, eid, dx, dy, dz, rot, yaw, pitch, (f & 2) != 0);
            }
            case Recs.ETP: {
                int eid = i.varint(); double x = i.coord(), y = i.coord(), z = i.coord();
                return new Recs.ETeleport(t, eid, x, y, z, i.angle(), i.angle(), i.bool());
            }
            case Recs.EROT: return new Recs.ERotate(t, i.varint(), i.angle(), i.angle());
            case Recs.EHEAD: return new Recs.EHead(t, i.varint(), i.angle());
            case Recs.EREMOVE: { int n = i.varint(); int[] e = new int[n]; for (int k = 0; k < n; k++) e[k] = i.varint(); return new Recs.ERemove(t, e); }
            case Recs.EEQUIP: {
                int eid = i.varint(), n = i.varint();
                List<String> slots = new ArrayList<>(n), items = new ArrayList<>(n);
                List<Integer> amounts = new ArrayList<>(n);
                for (int k = 0; k < n; k++) { slots.add(i.str()); items.add(i.str()); amounts.add(i.varint()); }
                return new Recs.EEquip(t, eid, slots, items, amounts);
            }
            case Recs.EFLAGS: return new Recs.EFlags(t, i.varint(), i.u8());
            case Recs.EVEL: { int eid = i.varint(); return new Recs.EVelocity(t, eid, i.coord(), i.coord(), i.coord()); }
            case Recs.EANIM: return new Recs.EAnim(t, i.varint(), i.str());
            case Recs.EHURT: return new Recs.EHurt(t, i.varint());
            case Recs.EITEM: return new Recs.EItem(t, i.varint(), i.str(), i.varint());
            case Recs.EPOSE: return new Recs.EPose(t, i.varint(), i.str());
            case Recs.EBYTE8: return new Recs.EByte8(t, i.varint(), i.u8());
            case Recs.PINFO: { UUID u = uuid(i); return new Recs.PInfo(t, u, i.str(), i.str(), i.str()); }
            case Recs.SELFTP: {
                double x = i.coord(), y = i.coord(), z = i.coord();
                return new Recs.SelfTeleport(t, x, y, z, i.angle(), i.angle(), i.varint());
            }
            case Recs.SOUND: {
                String s = i.str(), cat = i.str();
                return new Recs.SoundFx(t, s, cat, i.coord(), i.coord(), i.coord(), i.f32(), i.f32());
            }
            case Recs.EHEALTH: return new Recs.EHealth(t, i.varint(), i.f32(), i.f32(), i.f32());
            case Recs.ESTATUS: return new Recs.EStatus(t, i.varint(), i.u8());
            case Recs.PARTICLE: {
                String p = i.str();
                return new Recs.ParticleFx(t, p, i.coord(), i.coord(), i.coord(), i.f32(), i.f32(), i.f32(), i.f32(), i.varint(), i.svarint());
            }
            case Recs.EDISPLAY: {
                int eid = i.varint(), mask = i.varint();
                int idel = 0, idur = 0, prdur = 0;
                if ((mask & Recs.EDisplay.INTERP) != 0) { idel = i.svarint(); idur = i.svarint(); prdur = i.svarint(); }
                float tx = 0, ty = 0, tz = 0;
                if ((mask & Recs.EDisplay.TRANS) != 0) { tx = i.f32(); ty = i.f32(); tz = i.f32(); }
                float sx = 1, sy = 1, sz = 1;
                if ((mask & Recs.EDisplay.SCALE) != 0) { sx = i.f32(); sy = i.f32(); sz = i.f32(); }
                float lrx = 0, lry = 0, lrz = 0, lrw = 1;
                if ((mask & Recs.EDisplay.LROT) != 0) { lrx = i.f32(); lry = i.f32(); lrz = i.f32(); lrw = i.f32(); }
                float rrx = 0, rry = 0, rrz = 0, rrw = 1;
                if ((mask & Recs.EDisplay.RROT) != 0) { rrx = i.f32(); rry = i.f32(); rrz = i.f32(); rrw = i.f32(); }
                byte bill = 0; int bright = -1; float vr = 1f;
                if ((mask & Recs.EDisplay.STYLE) != 0) { bill = (byte) i.u8(); bright = i.svarint(); vr = i.f32(); }
                String bd = (mask & Recs.EDisplay.BLOCK_DATA) != 0 ? i.str() : null;
                String im = null; byte idt = 8;
                if ((mask & Recs.EDisplay.ITEM_DATA) != 0) { im = i.str(); idt = (byte) i.u8(); }
                String txt = null; int lw = 200, bg = 0x40000000; byte op = -1, tf = 0;
                if ((mask & Recs.EDisplay.TEXT_DATA) != 0) { txt = i.str(); lw = i.svarint(); bg = i.svarint(); op = (byte) i.u8(); tf = (byte) i.u8(); }
                return new Recs.EDisplay(t, eid, mask, idel, idur, prdur, tx, ty, tz, sx, sy, sz, lrx, lry, lrz, lrw, rrx, rry, rrz, rrw,
                        bill, bright, vr, bd, im, idt, txt, lw, bg, op, tf);
            }
            case Recs.SLOWMO: return new Recs.SlowMo(t, i.varlong(), i.f32(), i.str());
            case Recs.PROFILE_META: {
                int eid = i.varint(), idx = i.varint();
                String nm = i.str();
                UUID u = i.bool() ? uuid(i) : null;
                return new Recs.EProfileMeta(t, eid, idx, nm, u, i.str(), i.str());
            }
            case Recs.EXTRA_META: {
                int eid = i.varint(), idx = i.varint(), kind = i.u8();
                String sv = kind == 0 ? i.str() : null;
                int nv = kind == 0 ? 0 : i.svarint();
                return new Recs.EExtraMeta(t, eid, idx, kind, sv, nv);
            }
            case Recs.CAM_TARGET: return new Recs.CamTarget(t, i.svarint());
            case Recs.TITLE: {
                int kind = i.u8();
                if (kind == 0 || kind == 1) return new Recs.TitleFx(t, kind, i.str(), 0, 0, 0);
                if (kind == 2) return new Recs.TitleFx(t, kind, null, i.svarint(), i.svarint(), i.svarint());
                return new Recs.TitleFx(t, kind, null, 0, 0, 0);
            }
            default: return null;   // newer record type — skipped
        }
    }
}
