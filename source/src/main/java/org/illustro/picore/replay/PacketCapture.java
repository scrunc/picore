package org.illustro.picore.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemProfile;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleDustData;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.*;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The capture tap. Inbound packets from the suspect AND from routed nearby players are turned into
 * records for every session that routes them; outbound packets are recorded only for the suspect's own
 * connection (that is exactly "what their client was shown").
 *
 * <p>Runs on netty threads at MONITOR priority and never modifies or cancels anything. Each handler does
 * one map lookup and returns for unrouted players, so everyone else costs a hash probe per packet. Any
 * decoding failure is swallowed — a recorder must never break someone's connection.
 */
final class PacketCapture extends PacketListenerAbstract {

    private final RecordingService svc;
    private final Map<Session, ConcurrentHashMap<Integer, String>> entityTypes = Collections.synchronizedMap(new WeakHashMap<>());

    PacketCapture(RecordingService svc) {
        super(PacketListenerPriority.MONITOR);
        this.svc = svc;
    }

    private static boolean isSuppressed(Session s, int eid) {
        return s.ignoredEids.contains(eid) || (s.introActive() && s.introHiddenEids.contains(eid));
    }

    private ConcurrentHashMap<Integer, String> typesOf(Session s) {
        synchronized (entityTypes) {
            return entityTypes.computeIfAbsent(s, k -> new ConcurrentHashMap<>());
        }
    }

    private static UUID uuid(com.github.retrooper.packetevents.protocol.player.User u) {
        try { return u == null ? null : u.getUUID(); } catch (Throwable t) { return null; }
    }

    // ── client → server ──────────────────────────────────────────────────────────────────────────────
    @Override
    public void onPacketReceive(PacketReceiveEvent e) {
        UUID id = uuid(e.getUser());
        if (id == null) return;
        RecordingService.Route[] routes = svc.inRoutes().get(id);
        if (routes == null) return;
        try {
            PacketTypeCommon type = e.getPacketType();
            if (type == PacketType.Play.Client.PLAYER_FLYING || type == PacketType.Play.Client.PLAYER_POSITION
                    || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION || type == PacketType.Play.Client.PLAYER_ROTATION) {
                WrapperPlayClientPlayerFlying w = new WrapperPlayClientPlayerFlying(e);
                Location l = w.getLocation();
                boolean pos = w.hasPositionChanged(), rot = w.hasRotationChanged();
                boolean hc = false;
                try { hc = w.isHorizontalCollision(); } catch (Throwable ignored) { }
                for (RecordingService.Route r : routes)
                    r.session().add(new Recs.Move(r.session().t(), r.actor(), pos, rot, w.isOnGround(), hc,
                            l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch()));
            } else if (type == PacketType.Play.Client.INTERACT_ENTITY) {
                WrapperPlayClientInteractEntity w = new WrapperPlayClientInteractEntity(e);
                int sneak = w.isSneaking().map(b -> b ? 1 : 0).orElse(2);
                Vector3f tgt = w.getTarget().orElse(null);
                for (RecordingService.Route r : routes)
                    r.session().add(new Recs.Interact(r.session().t(), r.actor(), w.getEntityId(), w.getAction().name(),
                            w.getHand().name(), sneak, tgt != null, tgt == null ? 0 : tgt.x, tgt == null ? 0 : tgt.y, tgt == null ? 0 : tgt.z));
            } else if (type == PacketType.Play.Client.PLAYER_DIGGING) {
                WrapperPlayClientPlayerDigging w = new WrapperPlayClientPlayerDigging(e);
                Vector3i p = w.getBlockPosition();
                for (RecordingService.Route r : routes)
                    r.session().add(new Recs.Dig(r.session().t(), r.actor(), w.getAction().name(), p.x, p.y, p.z, w.getBlockFace().name()));
            } else if (type == PacketType.Play.Client.ANIMATION) {
                WrapperPlayClientAnimation w = new WrapperPlayClientAnimation(e);
                String hand = w.getHand().name();
                String anim = "OFF_HAND".equals(hand) ? "SWING_OFF_HAND" : "SWING_MAIN_ARM";
                for (RecordingService.Route r : routes) {
                    Session s = r.session();
                    long t = s.t();
                    s.add(new Recs.Swing(t, r.actor(), hand));
                    if (s.isRegion() && r.actor() == s.observerActor() && s.observerEntityId() >= 0) {
                        s.add(new Recs.EAnim(t, s.observerEntityId(), anim));
                    }
                }
            } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
                WrapperPlayClientHeldItemChange w = new WrapperPlayClientHeldItemChange(e);
                for (RecordingService.Route r : routes) r.session().add(new Recs.Slot(r.session().t(), r.actor(), w.getSlot()));
            } else if (type == PacketType.Play.Client.PLAYER_INPUT) {
                WrapperPlayClientPlayerInput w = new WrapperPlayClientPlayerInput(e);
                int bits = (w.isForward() ? 1 : 0) | (w.isBackward() ? 2 : 0) | (w.isLeft() ? 4 : 0) | (w.isRight() ? 8 : 0)
                        | (w.isJump() ? 16 : 0) | (w.isShift() ? 32 : 0) | (w.isSprint() ? 64 : 0);
                for (RecordingService.Route r : routes) r.session().add(new Recs.Input(r.session().t(), r.actor(), bits));
            } else if (type == PacketType.Play.Client.ENTITY_ACTION) {
                WrapperPlayClientEntityAction w = new WrapperPlayClientEntityAction(e);
                for (RecordingService.Route r : routes) r.session().add(new Recs.Action(r.session().t(), r.actor(), w.getAction().name()));
            } else if (type == PacketType.Play.Client.USE_ITEM) {
                WrapperPlayClientUseItem w = new WrapperPlayClientUseItem(e);
                float yaw = 0, pitch = 0;
                try { yaw = w.getYaw(); pitch = w.getPitch(); } catch (Throwable ignored) { }
                for (RecordingService.Route r : routes) r.session().add(new Recs.Use(r.session().t(), r.actor(), w.getHand().name(), yaw, pitch));
            } else if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
                WrapperPlayClientPlayerBlockPlacement w = new WrapperPlayClientPlayerBlockPlacement(e);
                Vector3i p = w.getBlockPosition();
                for (RecordingService.Route r : routes)
                    r.session().add(new Recs.Place(r.session().t(), r.actor(), w.getHand().name(), p.x, p.y, p.z, w.getFace().name()));
            } else if (type == PacketType.Play.Client.CLICK_WINDOW) {
                WrapperPlayClientClickWindow w = new WrapperPlayClientClickWindow(e);
                for (RecordingService.Route r : routes)
                    r.session().add(new Recs.ClickWindow(r.session().t(), r.actor(), w.getWindowId(), w.getSlot(), w.getButton(), w.getWindowClickType().name()));
            } else if (type == PacketType.Play.Client.CLOSE_WINDOW) {
                for (RecordingService.Route r : routes) r.session().add(new Recs.CloseWindow(r.session().t(), r.actor()));
            }
        } catch (Throwable ignored) {
            // malformed/unsupported packet for this client version — skip it, never disturb the connection
        }
    }

    // ── server → suspect ─────────────────────────────────────────────────────────────────────────────
    @Override
    public void onPacketSend(PacketSendEvent e) {
        if (e.isCancelled()) return;   // the client never saw it
        UUID id = uuid(e.getUser());
        if (id == null) return;
        Session s = svc.outRoutes().get(id);
        if (s == null) return;
        try {
            PacketTypeCommon type = e.getPacketType();
            long t = s.t();
            if (type == PacketType.Play.Server.BLOCK_CHANGE) {
                WrapperPlayServerBlockChange w = new WrapperPlayServerBlockChange(e);
                Vector3i p = w.getBlockPosition();
                if (s.keyedChunks.contains(RecordingService.chunkKey(p.x >> 4, p.z >> 4)))
                    s.add(new Recs.Block(t, p.x, p.y, p.z, w.getBlockState()));
            } else if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
                WrapperPlayServerMultiBlockChange w = new WrapperPlayServerMultiBlockChange(e);
                Vector3i c = w.getChunkPosition();
                if (!s.keyedChunks.contains(RecordingService.chunkKey(c.x, c.z))) return;
                ClientVersion ver = PacketEvents.getAPI().getServerManager().getVersion().toClientVersion();
                for (WrapperPlayServerMultiBlockChange.EncodedBlock b : w.getBlocks())
                    s.add(new Recs.Block(t, b.getX(), b.getY(), b.getZ(), b.getBlockState(ver)));
            } else if (type == PacketType.Play.Server.SPAWN_ENTITY) {
                WrapperPlayServerSpawnEntity w = new WrapperPlayServerSpawnEntity(e);
                Vector3d p = w.getPosition();
                String et = w.getEntityType().getName().toString();
                UUID euuid = w.getUUID().orElse(null);
                if (euuid != null && s.ignoredUuids.contains(euuid)) {
                    s.ignoredEids.add(w.getEntityId());
                    return;
                }
                if (s.introActive() && "minecraft:player".equals(et)) {
                    s.introHiddenEids.add(w.getEntityId());
                    return;
                }
                s.ignoredEids.remove(w.getEntityId());
                s.introHiddenEids.remove(w.getEntityId());
                typesOf(s).put(w.getEntityId(), et);
                s.add(new Recs.ESpawn(t, w.getEntityId(), euuid, et,
                        p.x, p.y, p.z, w.getYaw(), w.getPitch(), w.getHeadYaw(), w.getData()));
            } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
                WrapperPlayServerEntityRelativeMove w = new WrapperPlayServerEntityRelativeMove(e);
                if (isSuppressed(s, w.getEntityId())) return;
                s.add(new Recs.EMove(t, w.getEntityId(), w.getDeltaX(), w.getDeltaY(), w.getDeltaZ(), false, 0, 0, w.isOnGround()));
            } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
                WrapperPlayServerEntityRelativeMoveAndRotation w = new WrapperPlayServerEntityRelativeMoveAndRotation(e);
                if (isSuppressed(s, w.getEntityId())) return;
                s.add(new Recs.EMove(t, w.getEntityId(), w.getDeltaX(), w.getDeltaY(), w.getDeltaZ(), true, w.getYaw(), w.getPitch(), w.isOnGround()));
            } else if (type == PacketType.Play.Server.ENTITY_ROTATION) {
                WrapperPlayServerEntityRotation w = new WrapperPlayServerEntityRotation(e);
                if (isSuppressed(s, w.getEntityId())) return;
                s.add(new Recs.ERotate(t, w.getEntityId(), w.getYaw(), w.getPitch()));
            } else if (type == PacketType.Play.Server.ENTITY_HEAD_LOOK) {
                WrapperPlayServerEntityHeadLook w = new WrapperPlayServerEntityHeadLook(e);
                if (isSuppressed(s, w.getEntityId())) return;
                s.add(new Recs.EHead(t, w.getEntityId(), w.getHeadYaw()));
            } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
                WrapperPlayServerEntityTeleport w = new WrapperPlayServerEntityTeleport(e);
                if (isSuppressed(s, w.getEntityId())) return;
                Vector3d p = w.getPosition();
                s.add(new Recs.ETeleport(t, w.getEntityId(), p.x, p.y, p.z, w.getYaw(), w.getPitch(), w.isOnGround()));
            } else if (type == PacketType.Play.Server.ENTITY_POSITION_SYNC) {
                WrapperPlayServerEntityPositionSync w = new WrapperPlayServerEntityPositionSync(e);
                if (isSuppressed(s, w.getId())) return;
                Vector3d p = w.getValues().getPosition();
                s.add(new Recs.ETeleport(t, w.getId(), p.x, p.y, p.z, w.getValues().getYaw(), w.getValues().getPitch(), w.isOnGround()));
            } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
                WrapperPlayServerDestroyEntities w = new WrapperPlayServerDestroyEntities(e);
                int[] raw = w.getEntityIds();
                ConcurrentHashMap<Integer, String> tm = typesOf(s);
                int[] kept = new int[raw.length];
                int n = 0;
                for (int eid : raw) {
                    tm.remove(eid);
                    if (s.ignoredEids.remove(eid) | (s.introActive() && s.introHiddenEids.remove(eid))) continue;
                    kept[n++] = eid;
                }
                if (n > 0) {
                    s.add(new Recs.ERemove(t, n == kept.length ? kept : java.util.Arrays.copyOf(kept, n)));
                }
            } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
                WrapperPlayServerEntityEquipment w = new WrapperPlayServerEntityEquipment(e);
                if (isSuppressed(s, w.getEntityId())) return;
                List<String> slots = new ArrayList<>(), items = new ArrayList<>();
                List<Integer> amounts = new ArrayList<>();
                for (Equipment eq : w.getEquipment()) {
                    ItemStack it = eq.getItem();
                    boolean empty = it == null || it.isEmpty();
                    slots.add(eq.getSlot().name());
                    items.add(empty ? "" : it.getType().getName().toString());
                    amounts.add(empty ? 0 : it.getAmount());
                }
                s.add(new Recs.EEquip(t, w.getEntityId(), slots, items, amounts));
            } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
                WrapperPlayServerEntityMetadata w = new WrapperPlayServerEntityMetadata(e);
                if (isSuppressed(s, w.getEntityId())) return;
                String et = typesOf(s).get(w.getEntityId());
                boolean isDisplay = "minecraft:block_display".equals(et) || "minecraft:item_display".equals(et) || "minecraft:text_display".equals(et);
                boolean isMannequin = "minecraft:mannequin".equals(et);
                int dispMask = 0;
                int idel = 0, idur = 0, prdur = 0;
                float tx = 0, ty = 0, tz = 0, sx = 1, sy = 1, sz = 1;
                float lrx = 0, lry = 0, lrz = 0, lrw = 1, rrx = 0, rry = 0, rrz = 0, rrw = 1;
                byte bill = 0; int bright = -1; float vr = 1f;
                String bd = null, im = null, txt = null;
                byte idt = 8, op = -1, tf = 0;
                int lw = 200, bg = 0x40000000;

                for (EntityData<?> d : w.getEntityMetadata()) {
                    int idx = d.getIndex();
                    Object val = d.getValue();
                    if (idx == 0 && val instanceof Byte b) s.add(new Recs.EFlags(t, w.getEntityId(), b & 0xFF));
                    else if (idx == 8 && val instanceof ItemStack it && !it.isEmpty() && !isDisplay && !isMannequin && !"minecraft:player".equals(et))
                        s.add(new Recs.EItem(t, w.getEntityId(), it.getType().getName().toString(), it.getAmount()));
                    else if (idx == 8 && val instanceof Byte b8 && !isDisplay)
                        s.add(new Recs.EByte8(t, w.getEntityId(), b8 & 0xFF));
                    else if (idx == 6 && val instanceof com.github.retrooper.packetevents.protocol.entity.pose.EntityPose pose)
                        s.add(new Recs.EPose(t, w.getEntityId(), pose.name()));
                    else if (isDisplay && idx == 8 && val instanceof Integer i8) { idel = i8; dispMask |= Recs.EDisplay.INTERP; }
                    else if (isDisplay && idx == 9 && val instanceof Integer i9) { idur = i9; dispMask |= Recs.EDisplay.INTERP; }
                    else if (isDisplay && idx == 10 && val instanceof Integer i10) { prdur = i10; dispMask |= Recs.EDisplay.INTERP; }
                    else if (isDisplay && idx == 11 && val instanceof Vector3f v11) { tx = v11.x; ty = v11.y; tz = v11.z; dispMask |= Recs.EDisplay.TRANS; }
                    else if (isDisplay && idx == 12 && val instanceof Vector3f v12) { sx = v12.x; sy = v12.y; sz = v12.z; dispMask |= Recs.EDisplay.SCALE; }
                    else if (isDisplay && idx == 13 && val instanceof Quaternion4f q13) { lrx = q13.getX(); lry = q13.getY(); lrz = q13.getZ(); lrw = q13.getW(); dispMask |= Recs.EDisplay.LROT; }
                    else if (isDisplay && idx == 14 && val instanceof Quaternion4f q14) { rrx = q14.getX(); rry = q14.getY(); rrz = q14.getZ(); rrw = q14.getW(); dispMask |= Recs.EDisplay.RROT; }
                    else if (isDisplay && idx == 15 && val instanceof Byte b15) { bill = b15; dispMask |= Recs.EDisplay.STYLE; }
                    else if (isDisplay && idx == 16 && val instanceof Integer i16) { bright = i16; dispMask |= Recs.EDisplay.STYLE; }
                    else if (isDisplay && idx == 17 && val instanceof Float f17) { vr = f17; dispMask |= Recs.EDisplay.STYLE; }
                    else if ("minecraft:block_display".equals(et) && idx == 23 && val instanceof Integer i23) {
                        try {
                            bd = SpigotConversionUtil.toBukkitBlockData(WrappedBlockState.getByGlobalId(i23)).getAsString();
                            dispMask |= Recs.EDisplay.BLOCK_DATA;
                        } catch (Throwable ignored) { }
                    } else if ("minecraft:item_display".equals(et) && idx == 23 && val instanceof ItemStack it23 && !it23.isEmpty()) {
                        im = it23.getType().getName().toString();
                        dispMask |= Recs.EDisplay.ITEM_DATA;
                    } else if ("minecraft:item_display".equals(et) && idx == 24 && val instanceof Byte b24) {
                        idt = b24;
                        dispMask |= Recs.EDisplay.ITEM_DATA;
                    } else if ("minecraft:text_display".equals(et) && idx == 23 && val instanceof Component c23) {
                        txt = GsonComponentSerializer.gson().serialize(c23);
                        dispMask |= Recs.EDisplay.TEXT_DATA;
                    } else if ("minecraft:text_display".equals(et) && idx == 24 && val instanceof Integer i24) { lw = i24; dispMask |= Recs.EDisplay.TEXT_DATA; }
                    else if ("minecraft:text_display".equals(et) && idx == 25 && val instanceof Integer i25) { bg = i25; dispMask |= Recs.EDisplay.TEXT_DATA; }
                    else if ("minecraft:text_display".equals(et) && idx == 26 && val instanceof Byte b26) { op = b26; dispMask |= Recs.EDisplay.TEXT_DATA; }
                    else if ("minecraft:text_display".equals(et) && idx == 27 && val instanceof Byte b27) { tf = b27; dispMask |= Recs.EDisplay.TEXT_DATA; }
                    else if (isMannequin && val instanceof ItemProfile prof) {
                        String sv = null, ss = null;
                        for (ItemProfile.Property tp : prof.getProperties()) {
                            if ("textures".equals(tp.getName())) { sv = tp.getValue(); ss = tp.getSignature(); break; }
                        }
                        s.add(new Recs.EProfileMeta(t, w.getEntityId(), idx, prof.getName(), prof.getId(), sv, ss));
                    } else if (d.getType() == EntityDataTypes.OPTIONAL_ADV_COMPONENT && (idx == 2 || (isMannequin && idx >= 15))) {
                        String json = (val instanceof Optional<?> o && o.isPresent() && o.get() instanceof Component c)
                                ? GsonComponentSerializer.gson().serialize(c) : null;
                        s.add(new Recs.EExtraMeta(t, w.getEntityId(), idx, 0, json, 0));
                    } else if (val instanceof Boolean bVal && (idx == 3 || (isMannequin && idx >= 15))) {
                        s.add(new Recs.EExtraMeta(t, w.getEntityId(), idx, 1, null, bVal ? 1 : 0));
                    } else if (isMannequin && idx == 16 && val instanceof Byte b16) {
                        s.add(new Recs.EExtraMeta(t, w.getEntityId(), idx, 2, null, b16 & 0xFF));
                    }
                }
                if (dispMask != 0) {
                    s.add(new Recs.EDisplay(t, w.getEntityId(), dispMask, idel, idur, prdur,
                            tx, ty, tz, sx, sy, sz, lrx, lry, lrz, lrw, rrx, rry, rrz, rrw,
                            bill, bright, vr, bd, im, idt, txt, lw, bg, op, tf));
                }
            } else if (type == PacketType.Play.Server.SOUND_EFFECT) {
                WrapperPlayServerSoundEffect w = new WrapperPlayServerSoundEffect(e);
                if (w.getSound() != null) {
                    Vector3i pos = w.getEffectPosition();
                    s.add(new Recs.SoundFx(t, w.getSound().getSoundId().toString(), w.getSoundCategory().name(),
                            pos.x / 8.0, pos.y / 8.0, pos.z / 8.0, w.getVolume(), w.getPitch()));
                }
            } else if (type == PacketType.Play.Server.PARTICLE) {
                WrapperPlayServerParticle w = new WrapperPlayServerParticle(e);
                Vector3d p = w.getPosition();
                Vector3f o = w.getOffset();
                int rgb = -1;
                if (w.getParticle().getData() instanceof ParticleDustData dust) {
                    int r = Math.max(0, Math.min(255, Math.round(dust.getRed() * 255f)));
                    int g = Math.max(0, Math.min(255, Math.round(dust.getGreen() * 255f)));
                    int b = Math.max(0, Math.min(255, Math.round(dust.getBlue() * 255f)));
                    rgb = (r << 16) | (g << 8) | b;
                }
                s.add(new Recs.ParticleFx(t, w.getParticle().getType().getName().toString(),
                        p.x, p.y, p.z, o.x, o.y, o.z, w.getMaxSpeed(), w.getParticleCount(), rgb));
            } else if (type == PacketType.Play.Server.ENTITY_STATUS) {
                WrapperPlayServerEntityStatus w = new WrapperPlayServerEntityStatus(e);
                if (!isSuppressed(s, w.getEntityId()) && (w.getStatus() == 35 || w.getStatus() == 17)) s.add(new Recs.EStatus(t, w.getEntityId(), w.getStatus()));
            } else if (type == PacketType.Play.Server.CAMERA && s.isRegion()) {
                WrapperPlayServerCamera w = new WrapperPlayServerCamera(e);
                int cid = w.getCameraId();
                s.add(new Recs.CamTarget(t, (cid <= 0 || cid == s.observerEntityId) ? -1 : cid));
            } else if (type == PacketType.Play.Server.SET_TITLE_TEXT && s.isRegion()) {
                WrapperPlayServerSetTitleText w = new WrapperPlayServerSetTitleText(e);
                Component comp = w.getTitle();
                String json = comp != null ? GsonComponentSerializer.gson().serialize(comp) : w.getTitleJson();
                if (json != null) s.add(new Recs.TitleFx(t, 0, json, 0, 0, 0));
            } else if (type == PacketType.Play.Server.SET_TITLE_SUBTITLE && s.isRegion()) {
                WrapperPlayServerSetTitleSubtitle w = new WrapperPlayServerSetTitleSubtitle(e);
                Component comp = w.getSubtitle();
                String json = comp != null ? GsonComponentSerializer.gson().serialize(comp) : w.getSubtitleJson();
                if (json != null) s.add(new Recs.TitleFx(t, 1, json, 0, 0, 0));
            } else if (type == PacketType.Play.Server.SET_TITLE_TIMES && s.isRegion()) {
                WrapperPlayServerSetTitleTimes w = new WrapperPlayServerSetTitleTimes(e);
                s.add(new Recs.TitleFx(t, 2, null, w.getFadeInTicks(), w.getStayTicks(), w.getFadeOutTicks()));
            } else if (type == PacketType.Play.Server.CLEAR_TITLES && s.isRegion()) {
                s.add(new Recs.TitleFx(t, 3, null, 0, 0, 0));
            } else if (type == PacketType.Play.Server.ENTITY_VELOCITY) {
                WrapperPlayServerEntityVelocity w = new WrapperPlayServerEntityVelocity(e);
                if (isSuppressed(s, w.getEntityId())) return;
                Vector3d v = w.getVelocity();
                s.add(new Recs.EVelocity(t, w.getEntityId(), v.x, v.y, v.z));
            } else if (type == PacketType.Play.Server.ENTITY_ANIMATION) {
                WrapperPlayServerEntityAnimation w = new WrapperPlayServerEntityAnimation(e);
                if (isSuppressed(s, w.getEntityId())) return;
                s.add(new Recs.EAnim(t, w.getEntityId(), w.getType().name()));
            } else if (type == PacketType.Play.Server.HURT_ANIMATION) {
                WrapperPlayServerHurtAnimation w = new WrapperPlayServerHurtAnimation(e);
                if (isSuppressed(s, w.getEntityId())) return;
                s.add(new Recs.EHurt(t, w.getEntityId()));
            } else if (type == PacketType.Play.Server.PLAYER_INFO_UPDATE) {
                WrapperPlayServerPlayerInfoUpdate w = new WrapperPlayServerPlayerInfoUpdate(e);
                if (!w.getActions().contains(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER)) return;
                for (WrapperPlayServerPlayerInfoUpdate.PlayerInfo pi : w.getEntries()) {
                    var prof = pi.getGameProfile();
                    if (prof == null || prof.getUUID() == null || s.ignoredUuids.contains(prof.getUUID())) continue;
                    String val = null, sig = null;
                    for (TextureProperty tp : prof.getTextureProperties()) {
                        if ("textures".equals(tp.getName())) { val = tp.getValue(); sig = tp.getSignature(); }
                    }
                    s.add(new Recs.PInfo(t, prof.getUUID(), prof.getName(), val, sig));
                }
            } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
                WrapperPlayServerPlayerPositionAndLook w = new WrapperPlayServerPlayerPositionAndLook(e);
                s.add(new Recs.SelfTeleport(t, w.getX(), w.getY(), w.getZ(), w.getYaw(), w.getPitch(), w.getRelativeMask()));
            } else if (type == PacketType.Play.Server.CHUNK_DATA) {
                // Peek the chunk x/z (two ints at the start of the body) without decoding the whole column.
                // A resend of a chunk we already keyed = the area changed wholesale (MorphCore arenas, KOTH/
                // Morphic Games/BuildBridge pastes) → have the main thread snapshot it again.
                Object buf = e.getByteBuf();
                byte[] b = new byte[8];
                com.github.retrooper.packetevents.netty.buffer.ByteBufHelper.getBytes(buf, com.github.retrooper.packetevents.netty.buffer.ByteBufHelper.readerIndex(buf), b);
                int cx = ((b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16) | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
                int cz = ((b[4] & 0xFF) << 24) | ((b[5] & 0xFF) << 16) | ((b[6] & 0xFF) << 8) | (b[7] & 0xFF);
                long key = RecordingService.chunkKey(cx, cz);
                if (s.keyedChunks.contains(key)) s.resnap.add(key);
            } else if (type == PacketType.Play.Server.RESPAWN || type == PacketType.Play.Server.JOIN_GAME) {
                if (!s.isRegion()) s.add(new Recs.EntityClear(t));   // the client drops every entity on respawn / dimension change
            }
        } catch (Throwable ignored) {
            // never let a decode problem reach the suspect's connection
        }
    }
}
