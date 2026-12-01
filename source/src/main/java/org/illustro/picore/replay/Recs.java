package org.illustro.picore.replay;

import org.bukkit.ChunkSnapshot;
import org.bukkit.block.data.BlockData;

import java.util.List;
import java.util.UUID;

/**
 * Every record the Spy v2 stream can hold. Records are immutable values built on whichever thread saw
 * the event (netty for packets, the main thread for Bukkit state) and encoded later on the writer thread
 * via {@link Rec#write}. On disk each record is {@code [u8 type][varlong t][varint len][payload]}, so a
 * reader can skip any type it doesn't understand.
 *
 * <p>{@code actor} is the index of the player the record is about inside its session: 0 is always the
 * watched suspect, 1+ are nearby players (see {@link Actor}).
 */
public final class Recs {

    private Recs() { }

    // ── type ids (stable on disk — never renumber, only append) ─────────────────────────────────────
    public static final int ACTOR = 0x01, WORLD = 0x02, MARKER = 0x04, EVENT = 0x05, SELF = 0x06,
            MENU = 0x07, KEYCHUNK = 0x08, ECLEAR = 0x0A, SEGMENT = 0x0B, SELFPOSE = 0x0C;
    public static final int MOVE = 0x10, INTERACT = 0x11, DIG = 0x12, SWING = 0x13, SLOT = 0x14,
            INPUT = 0x15, ACTION = 0x16, USE = 0x17, PLACE = 0x18, CLICKWIN = 0x19, CLOSEWIN = 0x1A;
    public static final int BLOCK = 0x20, ESPAWN = 0x21, EMOVE = 0x22, ETP = 0x23, EROT = 0x24,
            EHEAD = 0x25, EREMOVE = 0x26, EEQUIP = 0x27, EFLAGS = 0x28, EVEL = 0x29, EANIM = 0x2A,
            EHURT = 0x2B, PINFO = 0x2C, SELFTP = 0x2D, EITEM = 0x2E, EPOSE = 0x2F, EBYTE8 = 0x30,
            SOUND = 0x31, EHEALTH = 0x32, ESTATUS = 0x33, PARTICLE = 0x34, EDISPLAY = 0x35, SLOWMO = 0x36,
            PROFILE_META = 0x37, EXTRA_META = 0x38, CAM_TARGET = 0x39, TITLE = 0x3A;

    /** Human names, for inspection output. */
    public static String name(int type) {
        return switch (type) {
            case ACTOR -> "actor"; case WORLD -> "world"; case MARKER -> "marker"; case EVENT -> "event";
            case SELF -> "self"; case MENU -> "menu"; case KEYCHUNK -> "keychunk"; case ECLEAR -> "entity-clear";
            case SEGMENT -> "segment"; case SELFPOSE -> "self-pose";
            case MOVE -> "move"; case INTERACT -> "interact"; case DIG -> "dig"; case SWING -> "swing";
            case SLOT -> "slot"; case INPUT -> "input"; case ACTION -> "action"; case USE -> "use";
            case PLACE -> "place"; case CLICKWIN -> "click-window"; case CLOSEWIN -> "close-window";
            case BLOCK -> "block"; case ESPAWN -> "entity-spawn"; case EMOVE -> "entity-move";
            case ETP -> "entity-teleport"; case EROT -> "entity-rotate"; case EHEAD -> "entity-head";
            case EREMOVE -> "entity-remove"; case EEQUIP -> "entity-equip"; case EFLAGS -> "entity-flags";
            case EVEL -> "entity-velocity"; case EANIM -> "entity-anim"; case EHURT -> "entity-hurt";
            case PINFO -> "player-info"; case SELFTP -> "server-teleport"; case EITEM -> "entity-item"; case EPOSE -> "entity-pose"; case EBYTE8 -> "entity-state";
            case SOUND -> "sound"; case EHEALTH -> "entity-health"; case ESTATUS -> "entity-status";
            case PARTICLE -> "particle"; case EDISPLAY -> "entity-display"; case SLOWMO -> "slow-mo";
            case PROFILE_META -> "entity-profile"; case EXTRA_META -> "entity-meta";
            case CAM_TARGET -> "cam-target"; case TITLE -> "title";
            default -> "type-" + type;
        };
    }

    /** Things the writer thread lends a record while it encodes (block palette, session stats). */
    public interface Ctx {
        int paletteOf(BlockData data);
        int paletteOfGlobal(Object wrappedBlockState);
    }

    /** One stream record. {@link #t()} is milliseconds since the session started. */
    public interface Rec {
        int type();
        long t();
        void write(Bin.Out o, Ctx ctx);
    }

    // ── session-level ────────────────────────────────────────────────────────────────────────────────
    public record Actor(long t, int idx, UUID uuid, String name) implements Rec {
        public int type() { return ACTOR; }
        public void write(Bin.Out o, Ctx c) { o.varint(idx).varlong(uuid.getMostSignificantBits()).varlong(uuid.getLeastSignificantBits()).str(name); }
    }

    public record World(long t, String name, int minY, int maxY) implements Rec {
        public int type() { return WORLD; }
        public void write(Bin.Out o, Ctx c) { o.str(name).svarint(minY).svarint(maxY); }
    }

    /** Written first in every segment so a segment is self-describing (its index and wall-clock start). */
    public record Segment(long t, int index, long wallMs) implements Rec {
        public int type() { return SEGMENT; }
        public void write(Bin.Out o, Ctx c) { o.varint(index).varlong(wallMs); }
    }

    public record Marker(long t, String kind, String text, String by) implements Rec {
        public int type() { return MARKER; }
        public void write(Bin.Out o, Ctx c) { o.str(kind).str(text).str(by); }
    }

    /** A detector/listener event — the same fields as the NDJSON evidence log, as one JSON object. */
    public record Event(long t, String kind, String json) implements Rec {
        public int type() { return EVENT; }
        public void write(Bin.Out o, Ctx c) { o.str(kind).str(json); }
    }

    /** Server-side state of the suspect, sampled once a second. */
    public record Self(long t, double x, double y, double z, float yaw, float pitch, double health, int food,
                       String gameMode, int slot, String held, String[] armor, int entityId) implements Rec {
        public int type() { return SELF; }
        public void write(Bin.Out o, Ctx c) {
            o.coord(x).coord(y).coord(z).angle(yaw).angle(pitch).coord(health).varint(food).str(gameMode)
             .varint(slot).str(held).varint(entityId).varint(armor.length);
            for (String a : armor) o.str(a);
        }
    }

    /** Open container / GUI. {@code state}: 0 closed, 1 opened, 2 contents changed. Items are Paper item bytes. */
    public record Menu(long t, int state, String title, String view, int size, byte[][] items) implements Rec {
        public int type() { return MENU; }
        public void write(Bin.Out o, Ctx c) {
            o.u8(state).str(title).str(view).varint(size);
            int n = items == null ? 0 : items.length;
            o.varint(n);
            for (int i = 0; i < n; i++) o.bytes(items[i]);
        }
    }

    /**
     * A block keyframe: one chunk column's sections between {@code fromY} and {@code toY}, captured from a
     * server {@link ChunkSnapshot} (taken on the main thread, read here on the writer thread). Encoded per
     * 16³ section as run-length pairs of palette indices in y→z→x order.
     */
    public record KeyChunk(long t, int cx, int cz, int fromY, int toY, int worldMinY, ChunkSnapshot snap) implements Rec {
        public int type() { return KEYCHUNK; }
        public void write(Bin.Out o, Ctx c) {
            int s0 = Math.floorDiv(fromY, 16), s1 = Math.floorDiv(toY, 16);
            o.svarint(cx).svarint(cz).svarint(s0).varint(s1 - s0 + 1);
            for (int s = s0; s <= s1; s++) {
                int baseY = s * 16;
                if (snap.isSectionEmpty(sectionIndex(s))) { o.varint(0); continue; }   // 0 runs = all air
                int prev = -1, run = 0, runs = 0;
                Bin.Out sec = new Bin.Out(512);
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    int id = c.paletteOf(snap.getBlockData(x, baseY + y, z));
                    if (id == prev) { run++; continue; }
                    if (run > 0) { sec.varint(run).varint(prev); runs++; }
                    prev = id; run = 1;
                }
                sec.varint(run).varint(prev); runs++;
                o.varint(runs);
                o.write(sec.array(), 0, sec.size());
            }
        }

        private int sectionIndex(int s) {
            // ChunkSnapshot#isSectionEmpty takes a 0-based index from the world's lowest section. The
            // requester clamps fromY/toY to the world's height range, so this is always in bounds.
            return s - Math.floorDiv(worldMinY, 16);
        }
    }

    /**
     * The suspect's body pose, sampled server-side every tick and written on change (the client never
     * receives its own pose). {@code bits}: 1 gliding (elytra), 2 riptide spin (trident), 4 swimming.
     */
    public record SelfPose(long t, String pose, int bits) implements Rec {
        public int type() { return SELFPOSE; }
        public void write(Bin.Out o, Ctx c) { o.str(pose).u8(bits); }
    }

    public record EntityClear(long t) implements Rec {
        public int type() { return ECLEAR; }
        public void write(Bin.Out o, Ctx c) { }
    }

    // ── inbound: what the client sent (suspect = actor 0, nearby players 1+) ───────────────────────────
    public record Move(long t, int actor, boolean hasPos, boolean hasRot, boolean onGround, boolean hColl,
                       double x, double y, double z, float yaw, float pitch) implements Rec {
        public int type() { return MOVE; }
        public void write(Bin.Out o, Ctx c) {
            o.varint(actor).u8((hasPos ? 1 : 0) | (hasRot ? 2 : 0) | (onGround ? 4 : 0) | (hColl ? 8 : 0));
            if (hasPos) o.coord(x).coord(y).coord(z);
            if (hasRot) o.angle(yaw).angle(pitch);
        }
    }

    /** Attack / interact on an entity. {@code sneaking}: 0 no, 1 yes, 2 unknown (older clients). */
    public record Interact(long t, int actor, int entityId, String action, String hand, int sneaking,
                           boolean hasTarget, float tx, float ty, float tz) implements Rec {
        public int type() { return INTERACT; }
        public void write(Bin.Out o, Ctx c) {
            o.varint(actor).varint(entityId).str(action).str(hand).u8(sneaking).bool(hasTarget);
            if (hasTarget) o.f32(tx).f32(ty).f32(tz);
        }
    }

    public record Dig(long t, int actor, String action, int x, int y, int z, String face) implements Rec {
        public int type() { return DIG; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).str(action).svarint(x).svarint(y).svarint(z).str(face); }
    }

    public record Swing(long t, int actor, String hand) implements Rec {
        public int type() { return SWING; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).str(hand); }
    }

    public record Slot(long t, int actor, int slot) implements Rec {
        public int type() { return SLOT; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).varint(slot); }
    }

    /** Movement keys: bit 0 forward, 1 back, 2 left, 3 right, 4 jump, 5 sneak, 6 sprint. */
    public record Input(long t, int actor, int bits) implements Rec {
        public int type() { return INPUT; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).u8(bits); }
    }

    public record Action(long t, int actor, String action) implements Rec {
        public int type() { return ACTION; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).str(action); }
    }

    public record Use(long t, int actor, String hand, float yaw, float pitch) implements Rec {
        public int type() { return USE; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).str(hand).angle(yaw).angle(pitch); }
    }

    public record Place(long t, int actor, String hand, int x, int y, int z, String face) implements Rec {
        public int type() { return PLACE; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).str(hand).svarint(x).svarint(y).svarint(z).str(face); }
    }

    public record ClickWindow(long t, int actor, int window, int slot, int button, String mode) implements Rec {
        public int type() { return CLICKWIN; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor).varint(window).svarint(slot).varint(button).str(mode); }
    }

    public record CloseWindow(long t, int actor) implements Rec {
        public int type() { return CLOSEWIN; }
        public void write(Bin.Out o, Ctx c) { o.varint(actor); }
    }

    // ── outbound: what the suspect's client was shown ───────────────────────────────────────────────────
    /** One block change. {@code state} is a packetevents WrappedBlockState, palette-resolved on write. */
    public record Block(long t, int x, int y, int z, Object state) implements Rec {
        public int type() { return BLOCK; }
        public void write(Bin.Out o, Ctx c) { o.svarint(x).svarint(y).svarint(z).varint(c.paletteOfGlobal(state)); }
    }

    public record ESpawn(long t, int eid, UUID uuid, String entityType, double x, double y, double z,
                         float yaw, float pitch, float headYaw, int data) implements Rec {
        public int type() { return ESPAWN; }
        public void write(Bin.Out o, Ctx c) {
            o.varint(eid).bool(uuid != null);
            if (uuid != null) o.varlong(uuid.getMostSignificantBits()).varlong(uuid.getLeastSignificantBits());
            o.str(entityType).coord(x).coord(y).coord(z).angle(yaw).angle(pitch).angle(headYaw).svarint(data);
        }
    }

    public record EMove(long t, int eid, double dx, double dy, double dz, boolean hasRot, float yaw, float pitch,
                        boolean onGround) implements Rec {
        public int type() { return EMOVE; }
        public void write(Bin.Out o, Ctx c) {
            o.varint(eid).coord(dx).coord(dy).coord(dz).u8((hasRot ? 1 : 0) | (onGround ? 2 : 0));
            if (hasRot) o.angle(yaw).angle(pitch);
        }
    }

    public record ETeleport(long t, int eid, double x, double y, double z, float yaw, float pitch, boolean onGround) implements Rec {
        public int type() { return ETP; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).coord(x).coord(y).coord(z).angle(yaw).angle(pitch).bool(onGround); }
    }

    public record ERotate(long t, int eid, float yaw, float pitch) implements Rec {
        public int type() { return EROT; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).angle(yaw).angle(pitch); }
    }

    public record EHead(long t, int eid, float yaw) implements Rec {
        public int type() { return EHEAD; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).angle(yaw); }
    }

    public record ERemove(long t, int[] eids) implements Rec {
        public int type() { return EREMOVE; }
        public void write(Bin.Out o, Ctx c) { o.varint(eids.length); for (int e : eids) o.varint(e); }
    }

    /** Equipment: parallel slot names / item ids ("minecraft:diamond_sword", "" = empty) / amounts. */
    public record EEquip(long t, int eid, List<String> slots, List<String> items, List<Integer> amounts) implements Rec {
        public int type() { return EEQUIP; }
        public void write(Bin.Out o, Ctx c) {
            o.varint(eid).varint(slots.size());
            for (int i = 0; i < slots.size(); i++) o.str(slots.get(i)).str(items.get(i)).varint(amounts.get(i));
        }
    }

    /** Entity flags byte (metadata index 0): 0x02 sneaking, 0x08 sprinting, 0x20 invisible, 0x40 glowing. */
    public record EFlags(long t, int eid, int flags) implements Rec {
        public int type() { return EFLAGS; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).u8(flags); }
    }

    /** Velocity the server sent for an entity — for the suspect's own id, this is the knockback they were given. */
    public record EVelocity(long t, int eid, double vx, double vy, double vz) implements Rec {
        public int type() { return EVEL; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).coord(vx).coord(vy).coord(vz); }
    }

    public record EAnim(long t, int eid, String anim) implements Rec {
        public int type() { return EANIM; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).str(anim); }
    }

    public record EHurt(long t, int eid) implements Rec {
        public int type() { return EHURT; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid); }
    }

    /** The stack a dropped-item entity carries (metadata index 8), so replayed items show what they were. */
    public record EItem(long t, int eid, String item, int amount) implements Rec {
        public int type() { return EITEM; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).str(item).varint(amount); }
    }

    /** Entity pose (metadata index 6): STANDING, CROUCHING, FALL_FLYING, SWIMMING, SPIN_ATTACK, SLEEPING… */
    public record EPose(long t, int eid, String pose) implements Rec {
        public int type() { return EPOSE; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).str(pose); }
    }

    /**
     * Metadata index 8 when it is a byte: for living entities the hand/riptide flags (0x01 using an item,
     * 0x02 off-hand, 0x04 riptide spin), for arrows their crit/flags. Replayed raw to the same entity type.
     */
    public record EByte8(long t, int eid, int value) implements Rec {
        public int type() { return EBYTE8; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).u8(value); }
    }

    /** A player profile the client learned (name + skin), so replayed player entities can be skinned. */
    public record PInfo(long t, UUID uuid, String name, String skinValue, String skinSig) implements Rec {
        public int type() { return PINFO; }
        public void write(Bin.Out o, Ctx c) {
            o.varlong(uuid.getMostSignificantBits()).varlong(uuid.getLeastSignificantBits()).str(name).str(skinValue).str(skinSig);
        }
    }

    /** The server moved the suspect (teleport or a movement correction / setback). */
    public record SelfTeleport(long t, double x, double y, double z, float yaw, float pitch, int relMask) implements Rec {
        public int type() { return SELFTP; }
        public void write(Bin.Out o, Ctx c) { o.coord(x).coord(y).coord(z).angle(yaw).angle(pitch).varint(relMask); }
    }

    /** A sound effect played in the arena. */
    public record SoundFx(long t, String sound, String category, double x, double y, double z, float volume, float pitch) implements Rec {
        public int type() { return SOUND; }
        public void write(Bin.Out o, Ctx c) { o.str(sound).str(category).coord(x).coord(y).coord(z).f32(volume).f32(pitch); }
    }

    /** Entity health + absorption update (used for overhead HP bars and floating damage numbers). */
    public record EHealth(long t, int eid, float health, float maxHealth, float absorption) implements Rec {
        public int type() { return EHEALTH; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).f32(health).f32(maxHealth).f32(absorption); }
    }

    /** Entity status byte (e.g. 35 = Totem of Undying resurrection). */
    public record EStatus(long t, int eid, int status) implements Rec {
        public int type() { return ESTATUS; }
        public void write(Bin.Out o, Ctx c) { o.varint(eid).u8(status); }
    }

    /** A particle burst played in the arena. */
    public record ParticleFx(long t, String particle, double x, double y, double z,
                             float ox, float oy, float oz, float speed, int count, int colorRgb) implements Rec {
        public int type() { return PARTICLE; }
        public void write(Bin.Out o, Ctx c) {
            o.str(particle).coord(x).coord(y).coord(z).f32(ox).f32(oy).f32(oz).f32(speed).varint(count).svarint(colorRgb);
        }
    }

    /** Bitmasked Display entity metadata (BlockDisplay, ItemDisplay, TextDisplay). */
    public record EDisplay(long t, int eid, int mask,
                           int interpDelay, int interpDur, int posRotDur,
                           float tx, float ty, float tz,
                           float sx, float sy, float sz,
                           float lrx, float lry, float lrz, float lrw,
                           float rrx, float rry, float rrz, float rrw,
                           byte billboard, int brightness, float viewRange,
                           String blockData, String itemMat, byte itemDisplayType,
                           String textJson, int lineWidth, int bgColor, byte textOpacity, byte textFlags) implements Rec {
        public static final int INTERP = 1, TRANS = 2, SCALE = 4, LROT = 8, RROT = 16,
                STYLE = 32, BLOCK_DATA = 64, ITEM_DATA = 128, TEXT_DATA = 256;

        public int type() { return EDISPLAY; }

        public void write(Bin.Out o, Ctx c) {
            o.varint(eid).varint(mask);
            if ((mask & INTERP) != 0) o.svarint(interpDelay).svarint(interpDur).svarint(posRotDur);
            if ((mask & TRANS) != 0) o.f32(tx).f32(ty).f32(tz);
            if ((mask & SCALE) != 0) o.f32(sx).f32(sy).f32(sz);
            if ((mask & LROT) != 0) o.f32(lrx).f32(lry).f32(lrz).f32(lrw);
            if ((mask & RROT) != 0) o.f32(rrx).f32(rry).f32(rrz).f32(rrw);
            if ((mask & STYLE) != 0) o.u8(billboard).svarint(brightness).f32(viewRange);
            if ((mask & BLOCK_DATA) != 0) o.str(blockData);
            if ((mask & ITEM_DATA) != 0) o.str(itemMat).u8(itemDisplayType);
            if ((mask & TEXT_DATA) != 0) o.str(textJson).svarint(lineWidth).svarint(bgColor).u8(textOpacity).u8(textFlags);
        }
    }

    /** Automatic slow-motion highlight window (e.g. 0.10x during a custom kill finisher). */
    public record SlowMo(long t, long durationMs, double speed, String label) implements Rec {
        public int type() { return SLOWMO; }
        public void write(Bin.Out o, Ctx c) { o.varlong(durationMs).f32((float) speed).str(label); }
    }

    /** Mannequin / Avatar ResolvableProfile skin metadata at index {@code idx}. */
    public record EProfileMeta(long t, int eid, int idx, String name, UUID uuid, String skinVal, String skinSig) implements Rec {
        public int type() { return PROFILE_META; }
        public void write(Bin.Out o, Ctx c) {
            o.varint(eid).varint(idx).str(name).bool(uuid != null);
            if (uuid != null) o.varlong(uuid.getMostSignificantBits()).varlong(uuid.getLeastSignificantBits());
            o.str(skinVal).str(skinSig);
        }
    }

    /** Extra entity metadata (0=Optional<Component>, 1=Boolean, 2=Byte skin layers) at exact index {@code idx}. */
    public record EExtraMeta(long t, int eid, int idx, int kind, String strVal, int numVal) implements Rec {
        public int type() { return EXTRA_META; }
        public void write(Bin.Out o, Ctx c) {
            o.varint(eid).varint(idx).u8(kind);
            if (kind == 0) o.str(strVal);
            else o.svarint(numVal);
        }
    }

    /** Server-driven camera target (e.g. PiCinematic starting flyover); {@code eid < 0} releases camera. */
    public record CamTarget(long t, int eid) implements Rec {
        public int type() { return CAM_TARGET; }
        public void write(Bin.Out o, Ctx c) { o.svarint(eid); }
    }

    /** On-screen title/subtitle/times cue ({@code kind}: 0 title, 1 subtitle, 2 times, 3 clear). */
    public record TitleFx(long t, int kind, String json, int fadeIn, int stay, int fadeOut) implements Rec {
        public int type() { return TITLE; }
        public void write(Bin.Out o, Ctx c) {
            o.u8(kind);
            if (kind == 0 || kind == 1) o.str(json);
            else if (kind == 2) o.svarint(fadeIn).svarint(stay).svarint(fadeOut);
        }
    }
}
