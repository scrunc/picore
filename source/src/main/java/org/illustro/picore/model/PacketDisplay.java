package org.illustro.picore.model;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Packet-only display entity (block, item/head/resource-pack, or text) with baked frustum
 * culling bounds, delta-only metadata updates, automatic size-based LOD culling, and
 * carrier passenger support for moving rigs.
 */
public final class PacketDisplay {

    private static final int META_FLAGS = 0;
    private static final int META_INTERP_DELAY = 8;
    private static final int META_INTERP_DURATION = 9;
    private static final int META_POS_ROT_INTERP = 10;
    private static final int META_TRANSLATION = 11;
    private static final int META_SCALE = 12;
    private static final int META_LEFT_ROTATION = 13;
    private static final int META_BILLBOARD = 15;
    private static final int META_BRIGHTNESS = 16;
    private static final int META_VIEW_RANGE = 17;
    private static final int META_SHADOW_RADIUS = 18;
    private static final int META_SHADOW_STRENGTH = 19;
    private static final int META_WIDTH = 20;
    private static final int META_HEIGHT = 21;
    private static final int META_GLOW_COLOR = 22;
    private static final int META_TEXT_OPACITY = 26;

    public static final int DIRTY_TRANSLATION = 1;
    public static final int DIRTY_SCALE       = 1 << 1;
    public static final int DIRTY_ROTATION    = 1 << 2;
    public static final int DIRTY_CONTENT     = 1 << 3;
    public static final int DIRTY_STYLE       = 1 << 4;
    public static final int DIRTY_ALL        = DIRTY_TRANSLATION | DIRTY_SCALE | DIRTY_ROTATION | DIRTY_CONTENT | DIRTY_STYLE;

    private final int entityId = SpigotReflectionUtil.generateEntityId();
    private final UUID uuid = UUID.randomUUID();
    private final Location origin;
    private DisplayContent baseContent;
    private volatile DisplayContent content;
    private volatile MTransform transform;
    private byte billboard = 0;
    private float bakeX, bakeY, bakeZ;
    private boolean originBaked;
    private volatile int dirtyMask = DIRTY_ALL;
    private volatile boolean originDirty = false;
    private boolean moving = false;
    private int posRotInterpTicks = 2;

    private PacketDisplay carrier;
    private boolean isCarrier;
    private List<PacketDisplay> passengers;

    private float cullWidth = -1f;
    private float cullHeight = -1f;
    private float viewRange = -1f;
    private float shadowRadius = 0f;
    private float shadowStrength = 1f;
    private int interpDelay = 0;

    private String partName;
    private ButtonSpec button;
    private Double customRenderDistance = null;
    private Double minRenderDistance = null;
    private boolean isLod = false;
    private boolean hasLodProxy = false;
    private int brightness = -1;
    private boolean locked;
    private boolean pinned;
    private boolean warnedKind;
    private Predicate<Player> viewerFilter;
    private Object tag;

    public PacketDisplay(Location origin, DisplayContent content, MTransform transform) {
        this.origin = origin.clone();
        this.baseContent = content;
        this.content = content;
        this.transform = transform;
    }

    public static PacketDisplay block(Location origin, BlockData block, float uniformScale) {
        return new PacketDisplay(origin, new BlockContent(block),
                new MTransform(0, 0, 0, uniformScale, uniformScale, uniformScale, 0, 0, 0, 1));
    }

    static PacketDisplay createCarrier(Location origin, float width, float height) {
        PacketDisplay c = new PacketDisplay(origin,
                new ItemContent(new ItemStack(Material.AIR), (byte) 8), MTransform.IDENTITY);
        c.isCarrier = true;
        c.moving = true;
        c.cullWidth = Math.max(0.5f, width);
        c.cullHeight = Math.max(0.5f, height);
        c.viewRange = 1.0f;
        c.passengers = new ArrayList<>();
        return c;
    }

    public int entityId() { return entityId; }
    public Location origin() { return origin.clone(); }
    /** Null when the display's world has been unloaded ({@code Location.getWorld()} throws then). */
    public World world() { return origin.isWorldLoaded() ? origin.getWorld() : null; }
    public double originX() { return origin.getX() + bakeX; }
    public double originY() { return origin.getY() + bakeY; }
    public double originZ() { return origin.getZ() + bakeZ; }
    public int chunkX() { return ((int) Math.floor(origin.getX() + bakeX)) >> 4; }
    public int chunkZ() { return ((int) Math.floor(origin.getZ() + bakeZ)) >> 4; }

    public PacketDisplay moving(boolean moving) {
        this.moving = moving;
        if (moving) unbakeOrigin();
        return this;
    }

    public boolean isMoving() { return moving; }
    public boolean isCarrier() { return isCarrier; }
    public PacketDisplay carrier() { return carrier; }
    List<PacketDisplay> passengers() { return passengers == null ? Collections.emptyList() : passengers; }

    void attachCarrier(PacketDisplay carrier) {
        this.carrier = carrier;
        this.moving = true;
        unbakeOrigin();
        if (carrier.passengers != null && !carrier.passengers.contains(this)) {
            carrier.passengers.add(this);
        }
    }

    public PacketDisplay posRotInterpTicks(int ticks) { this.posRotInterpTicks = Math.max(0, ticks); return this; }
    public PacketDisplay interpDelay(int delay) { this.interpDelay = Math.max(0, delay); return this; }

    public PacketDisplay cullingBounds(float width, float height) {
        this.cullWidth = Math.max(0f, width);
        this.cullHeight = Math.max(0f, height);
        this.dirtyMask |= DIRTY_STYLE;
        return this;
    }

    public PacketDisplay viewRange(float range) {
        this.viewRange = Math.max(0.05f, range);
        this.dirtyMask |= DIRTY_STYLE;
        return this;
    }

    public PacketDisplay shadow(float radius, float strength) {
        this.shadowRadius = Math.max(0f, radius);
        this.shadowStrength = Math.max(0f, strength);
        this.dirtyMask |= DIRTY_STYLE;
        return this;
    }

    public void bakeOrigin() {
        if (!ModelSettings.bakeOrigin || moving || carrier != null || originBaked || transform == null) return;
        this.bakeX = transform.tx;
        this.bakeY = transform.ty;
        this.bakeZ = transform.tz;
        this.originBaked = true;
        this.dirtyMask |= DIRTY_TRANSLATION | DIRTY_STYLE;
    }

    private void unbakeOrigin() {
        if (!originBaked) return;
        this.bakeX = 0f;
        this.bakeY = 0f;
        this.bakeZ = 0f;
        this.originBaked = false;
        this.dirtyMask |= DIRTY_TRANSLATION | DIRTY_STYLE;
    }

    public void setOrigin(Location next) {
        setOrigin(next, carrier == null);
    }

    void setOrigin(Location next, boolean markTeleportDirty) {
        if (next == null || next.getWorld() == null) return;
        if (world() == next.getWorld()
                && Math.abs(origin.getX() - next.getX()) < 1e-5
                && Math.abs(origin.getY() - next.getY()) < 1e-5
                && Math.abs(origin.getZ() - next.getZ()) < 1e-5) {
            return;
        }
        origin.setWorld(next.getWorld());
        origin.setX(next.getX());
        origin.setY(next.getY());
        origin.setZ(next.getZ());
        if (markTeleportDirty) originDirty = true;
    }

    public boolean consumeOriginDirty() {
        boolean d = originDirty;
        originDirty = false;
        return d;
    }

    public WrapperPlayServerEntityTeleport buildTeleportPacket() {
        com.github.retrooper.packetevents.protocol.world.Location pos =
                new com.github.retrooper.packetevents.protocol.world.Location(
                        origin.getX() + bakeX, origin.getY() + bakeY, origin.getZ() + bakeZ, 0f, 0f);
        return new WrapperPlayServerEntityTeleport(entityId, pos, false);
    }

    public void sendTeleport(Player viewer) {
        send(viewer, buildTeleportPacket());
    }

    public PacketDisplay viewerFilter(Predicate<Player> filter) { this.viewerFilter = filter; return this; }
    /** A filter that throws hides the display from that viewer - it must not stop tracking for everyone else. */
    public boolean canSee(Player viewer) {
        if (viewerFilter == null) return true;
        try {
            return viewerFilter.test(viewer);
        } catch (RuntimeException | LinkageError ex) {
            org.illustro.picore.utils.FaultLog.warn(org.illustro.picore.PiCore.getInstance(), "[PiModels] viewer filter", ex);
            return false;
        }
    }

    public PacketDisplay tag(Object tag) { this.tag = tag; return this; }
    public Object tag() { return tag; }

    public PacketDisplay button(ButtonSpec b) { this.button = b; return this; }
    public ButtonSpec button() { return button; }
    public PacketDisplay customRenderDistance(Double d) { this.customRenderDistance = d; return this; }
    public Double customRenderDistance() { return customRenderDistance; }
    public PacketDisplay minRenderDistance(Double d) { this.minRenderDistance = d; return this; }
    public Double minRenderDistance() { return minRenderDistance; }
    public PacketDisplay lod(boolean lod) { this.isLod = lod; return this; }
    public boolean isLod() { return isLod; }
    public PacketDisplay hasLodProxy(boolean hasLod) { this.hasLodProxy = hasLod; return this; }
    public boolean hasLodProxy() { return hasLodProxy; }
    public PacketDisplay partName(String name) { this.partName = name; return this; }
    public String partName() { return partName; }
    public MTransform transform() { return transform; }
    public DisplayContent baseContent() { return baseContent; }
    public DisplayContent content() { return content; }

    public float boundingExtent() {
        if (transform == null) return 1.0f;
        if (baseContent instanceof TextContent) return 1.2f;
        float maxScale = Math.max(Math.abs(transform.sx), Math.max(Math.abs(transform.sy), Math.abs(transform.sz)));
        return maxScale > 0f ? maxScale : 0.25f;
    }

    public double effectiveRenderDistance(double defaultRenderDistance) {
        if (customRenderDistance != null) return customRenderDistance;
        if (!ModelSettings.autoDistanceCulling || moving || isCarrier || button != null) return defaultRenderDistance;

        float ext = boundingExtent();
        double cap = defaultRenderDistance;
        if (ext < 0.14f) cap = Math.min(cap, 16.0);
        else if (ext < 0.30f) cap = Math.min(cap, 24.0);
        else if (ext < 0.60f) cap = Math.min(cap, 34.0);

        if (baseContent instanceof TextContent) {
            cap = Math.min(cap, 26.0);
        } else if (baseContent instanceof ItemContent ic && ic.intrinsicFill()[0] >= 2f) {
            cap = Math.min(cap, 30.0);
        }
        return cap;
    }

    public PacketDisplay brightness(int level) {
        if (this.brightness != level) {
            this.brightness = level;
            this.dirtyMask |= DIRTY_STYLE;
        }
        return this;
    }

    public PacketDisplay billboard(byte billboard) {
        if (this.billboard != billboard) {
            this.billboard = billboard;
            this.dirtyMask |= DIRTY_STYLE | DIRTY_TRANSLATION;
        }
        if (billboard != 0 && !moving && carrier == null && ModelSettings.bakeOrigin) {
            bakeX = transform.tx; bakeY = transform.ty; bakeZ = transform.tz;
            originBaked = true;
        }
        return this;
    }

    public void setTransform(MTransform next) {
        if (locked || next == null) return;
        MTransform prev = this.transform;
        if (prev == null) {
            this.transform = next;
            this.dirtyMask |= DIRTY_TRANSLATION | DIRTY_SCALE | DIRTY_ROTATION;
            return;
        }
        float eps = ModelSettings.transformEpsilon;
        if (prev.nearSame(next, eps)) return;
        int mask = 0;
        if (Math.abs(prev.tx - next.tx) > eps || Math.abs(prev.ty - next.ty) > eps || Math.abs(prev.tz - next.tz) > eps) {
            mask |= DIRTY_TRANSLATION;
        }
        if (Math.abs(prev.sx - next.sx) > eps || Math.abs(prev.sy - next.sy) > eps || Math.abs(prev.sz - next.sz) > eps) {
            mask |= DIRTY_SCALE;
        }
        if (Math.abs(prev.qx - next.qx) > eps || Math.abs(prev.qy - next.qy) > eps
                || Math.abs(prev.qz - next.qz) > eps || Math.abs(prev.qw - next.qw) > eps) {
            mask |= DIRTY_ROTATION;
        }
        this.transform = next;
        this.dirtyMask |= mask;
    }

    public void lock(boolean on) { this.locked = on || pinned; }
    public boolean locked() { return locked; }
    public void pin() { this.pinned = true; this.locked = true; }
    public boolean pinned() { return pinned; }

    public void forceTransform(MTransform t) {
        if (t == null) return;
        if (this.transform == null || !this.transform.same(t)) {
            this.dirtyMask |= DIRTY_TRANSLATION | DIRTY_SCALE | DIRTY_ROTATION;
        }
        this.transform = t;
    }

    public void forceContent(DisplayContent c) {
        DisplayContent next = c == null ? baseContent : c;
        if (next != null && content != null && next.entityType() != content.entityType()) {
            if (!warnedKind) {
                warnedKind = true;
                java.util.logging.Logger.getLogger("PiCore").warning("[PiModels] Refused to show "
                        + next.entityType().getName() + " content on part '" + partName + "', which is a "
                        + content.entityType().getName() + ".");
            }
            return;
        }
        if (next != this.content) this.dirtyMask |= DIRTY_CONTENT;
        this.content = next;
    }

    public void rebase(DisplayContent next) {
        this.baseContent = next;
        this.content = next;
        this.dirtyMask |= DIRTY_CONTENT | DIRTY_STYLE;
    }

    public void setContent(DisplayContent content) {
        if (locked) return;
        DisplayContent next = (content == null) ? baseContent : content;
        if (next != this.content) this.dirtyMask |= DIRTY_CONTENT;
        this.content = next;
    }

    public int consumeDirtyMask() {
        int m = dirtyMask;
        dirtyMask = 0;
        return m;
    }

    public boolean consumeDirty() {
        return consumeDirtyMask() != 0;
    }

    public void markDirty() { this.dirtyMask = DIRTY_ALL; }

    public void sendTextFor(Player viewer, DisplayContent oneOff) {
        List<EntityData<?>> data = new ArrayList<>(6);
        oneOff.appendMeta(data, viewer);
        send(viewer, new WrapperPlayServerEntityMetadata(entityId, data));
    }

    public void sendTextOpacity(Player viewer, byte alpha) {
        if (!(content instanceof TextContent)) return;
        List<EntityData<?>> data = new ArrayList<>(1);
        data.add(new EntityData<>(META_TEXT_OPACITY, EntityDataTypes.BYTE, alpha));
        send(viewer, new WrapperPlayServerEntityMetadata(entityId, data));
    }

    public void sendGlow(Player viewer, boolean on) {
        List<EntityData<?>> data = new ArrayList<>(2);
        data.add(new EntityData<>(META_FLAGS, EntityDataTypes.BYTE, (byte) (on ? 0x40 : 0)));
        data.add(new EntityData<>(META_GLOW_COLOR, EntityDataTypes.INT, on && button != null ? button.hoverArgb() : -1));
        send(viewer, new WrapperPlayServerEntityMetadata(entityId, data));
    }

    public void sendGlowArgb(Player viewer, Integer argb) {
        List<EntityData<?>> data = new ArrayList<>(2);
        data.add(new EntityData<>(META_FLAGS, EntityDataTypes.BYTE, (byte) (argb != null ? 0x40 : 0)));
        data.add(new EntityData<>(META_GLOW_COLOR, EntityDataTypes.INT, argb != null ? argb : -1));
        send(viewer, new WrapperPlayServerEntityMetadata(entityId, data));
    }

    public void appendSpawn(PacketBatch batch, Player viewer) {
        com.github.retrooper.packetevents.protocol.world.Location pos =
                new com.github.retrooper.packetevents.protocol.world.Location(
                        origin.getX() + bakeX, origin.getY() + bakeY, origin.getZ() + bakeZ, 0f, 0f);
        batch.add(new WrapperPlayServerSpawnEntity(entityId, uuid, content.entityType(), pos, 0f, 0, null));
        batch.add(buildMetadataPacket(viewer, 0, DIRTY_ALL));
    }

    public void spawn(Player viewer) {
        com.github.retrooper.packetevents.protocol.world.Location pos =
                new com.github.retrooper.packetevents.protocol.world.Location(
                        origin.getX() + bakeX, origin.getY() + bakeY, origin.getZ() + bakeZ, 0f, 0f);
        send(viewer, new WrapperPlayServerSpawnEntity(entityId, uuid, content.entityType(), pos, 0f, 0, null));
        sendMetadata(viewer, 0);
    }

    public void sendMetadata(Player viewer, int interpTicks) {
        send(viewer, buildMetadataPacket(viewer, interpTicks, DIRTY_ALL));
    }

    public WrapperPlayServerEntityMetadata buildMetadataPacket(Player viewer, int interpTicks, int mask) {
        List<EntityData<?>> data = new ArrayList<>(12);
        boolean hasTransform = (mask & (DIRTY_TRANSLATION | DIRTY_SCALE | DIRTY_ROTATION)) != 0;
        if (hasTransform) {
            data.add(new EntityData<>(META_INTERP_DELAY, EntityDataTypes.INT, interpDelay));
            data.add(new EntityData<>(META_INTERP_DURATION, EntityDataTypes.INT, interpTicks));
        }
        if (moving && (mask & DIRTY_STYLE) != 0) {
            data.add(new EntityData<>(META_POS_ROT_INTERP, EntityDataTypes.INT, posRotInterpTicks));
        }
        if ((mask & DIRTY_TRANSLATION) != 0) {
            data.add(new EntityData<>(META_TRANSLATION, EntityDataTypes.VECTOR3F,
                    new Vector3f(transform.tx - bakeX, transform.ty - bakeY, transform.tz - bakeZ)));
        }
        if ((mask & DIRTY_SCALE) != 0) {
            data.add(new EntityData<>(META_SCALE, EntityDataTypes.VECTOR3F, transform.scaleVec()));
        }
        if ((mask & DIRTY_ROTATION) != 0) {
            data.add(new EntityData<>(META_LEFT_ROTATION, EntityDataTypes.QUATERNION, transform.leftRotation()));
        }
        if ((mask & DIRTY_STYLE) != 0) {
            data.add(new EntityData<>(META_BILLBOARD, EntityDataTypes.BYTE, billboard));
            if (brightness >= 0) {
                data.add(new EntityData<>(META_BRIGHTNESS, EntityDataTypes.INT, (brightness << 4) | (brightness << 20)));
            }
            float vr = resolvedViewRange();
            if (vr > 0f) {
                data.add(new EntityData<>(META_VIEW_RANGE, EntityDataTypes.FLOAT, vr));
            }
            data.add(new EntityData<>(META_SHADOW_RADIUS, EntityDataTypes.FLOAT, shadowRadius));
            if (shadowRadius > 0f) {
                data.add(new EntityData<>(META_SHADOW_STRENGTH, EntityDataTypes.FLOAT, shadowStrength));
            }
            data.add(new EntityData<>(META_WIDTH, EntityDataTypes.FLOAT, resolvedCullWidth()));
            data.add(new EntityData<>(META_HEIGHT, EntityDataTypes.FLOAT, resolvedCullHeight()));
        }
        if ((mask & DIRTY_CONTENT) != 0 && !isCarrier) {
            content.appendMeta(data, viewer);
        }
        return new WrapperPlayServerEntityMetadata(entityId, data);
    }

    private float resolvedViewRange() {
        if (viewRange > 0f) return viewRange;
        double rd = effectiveRenderDistance(ModelSettings.renderDistance);
        return Math.max(0.15f, Math.min(1.5f, (float) (rd / 64.0)));
    }

    private float resolvedCullWidth() {
        if (cullWidth >= 0f) return cullWidth;
        if (content.entityType() == EntityTypes.TEXT_DISPLAY) return 2.5f;
        float horiz = Math.max(Math.abs(transform.sx), Math.abs(transform.sz)) * 1.45f;
        if (carrier != null) {
            float radial = (float) Math.hypot(transform.tx, transform.tz);
            return Math.max(0.5f, (radial + horiz) * 2.0f);
        }
        return Math.max(0.25f, horiz);
    }

    private float resolvedCullHeight() {
        if (cullHeight >= 0f) return cullHeight;
        if (content.entityType() == EntityTypes.TEXT_DISPLAY) return 1.5f;
        float vert = Math.abs(transform.sy) * 1.45f;
        if (carrier != null) return Math.max(0.5f, Math.abs(transform.ty) + vert + 0.5f);
        return Math.max(0.25f, vert);
    }

    public void despawn(Player viewer) {
        send(viewer, new WrapperPlayServerDestroyEntities(entityId));
    }

    private void send(Player viewer, com.github.retrooper.packetevents.wrapper.PacketWrapper<?> wrapper) {
        try {
            PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, wrapper);
        } catch (Throwable ignored) {
        }
    }
}
