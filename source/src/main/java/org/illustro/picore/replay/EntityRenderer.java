package org.illustro.picore.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemProfile;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.illustro.picore.utils.PiText;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

/**
 * Shows the replay's entities and the suspect's avatar to one viewer as packet-only fakes. Every
 * recorded entity gets a fresh client-side id (so nothing clashes with the real entities the viewer
 * also sees); players are skinned NPCs from the recorded profiles. Reconciles against
 * {@link ReplayModel} each tick: spawn new, despawn gone, send only what changed.
 */
final class EntityRenderer {

    private static final int ITEM_META = 8;

    private final Player viewer;
    private final UUID suspect;
    private final String suspectName;

    private static final class Shown {
        int fakeId;
        int hpId = -1;
        FakePlayer npc;          // players & replay showcase players
        String profileSig;
        String type;
    }

    private static final class PopupEnt {
        final int fakeId;
        final double x, y, z;
        int age;
        PopupEnt(int fakeId, double x, double y, double z) { this.fakeId = fakeId; this.x = x; this.y = y; this.z = z; }
    }

    private final Map<Integer, Shown> shown = new HashMap<>();
    private final List<PopupEnt> popups = new ArrayList<>();
    private final Random rnd = new Random();
    private int ringTick;
    private FakePlayer avatar;

    EntityRenderer(Player viewer, UUID suspect, String suspectName) {
        this.viewer = viewer;
        this.suspect = suspect;
        this.suspectName = suspectName;
    }

    /** The avatar's client entity id (for the first-person camera), or -1 before it spawns. */
    int avatarId() { return avatar == null ? -1 : avatar.entityId(); }

    /** Client entity id of a rendered recorded entity (e.g. a match participant), or -1 if not spawned. */
    int fakeIdOf(int recordedEid) {
        Shown s = shown.get(recordedEid);
        return s == null ? -1 : s.fakeId;
    }

    void sync(ReplayModel m) {
        ringTick++;
        // gone
        for (Iterator<Map.Entry<Integer, Shown>> it = shown.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, Shown> e = it.next();
            ReplayModel.Ent ent = m.entities.get(e.getKey());
            if (ent == null || !ent.type.equals(e.getValue().type)) { despawn(e.getValue()); it.remove(); }
        }
        // new / changed
        for (ReplayModel.Ent ent : m.entities.values()) {
            if (suspect.equals(ent.uuid)) continue;   // the suspect is drawn as the avatar below
            Shown s = shown.get(ent.eid);
            if (s == null) {
                s = spawn(m, ent);
                if (s == null) continue;
                shown.put(ent.eid, s);
                ent.equipChanged = !ent.equip.isEmpty();
                ent.flagsChanged = ent.flags >= 0;
                ent.itemChanged = ent.item != null;
                ent.healthChanged = s.npc != null && ent.health >= 0;
                ent.displayChanged = ent.display != null;
                ent.profileMetaChanged = ent.profileMeta != null;
                ent.extraMetaChanged = !ent.extraMeta.isEmpty();
            } else if (ent.moved || ent.looked) {
                move(s, ent);
            }
            ent.moved = ent.looked = false;
            if (ent.equipChanged) { equip(s, ent); ent.equipChanged = false; }
            if (ent.flagsChanged) { flags(s, ent); ent.flagsChanged = false; }
            if (ent.itemChanged) { item(s, ent); ent.itemChanged = false; }
            if (ent.healthChanged) { health(s, ent); ent.healthChanged = false; }
            if (ent.displayChanged) { display(s, ent); ent.displayChanged = false; }
            if (ent.profileMetaChanged || ent.extraMetaChanged) {
                mannequinMeta(m, s, ent);
                ent.profileMetaChanged = false;
                ent.extraMetaChanged = false;
            }
            if (ringTick % 3 == 0) blastRing(ent);
        }
        for (Object[] fx : m.effects) {
            Shown s = shown.get((Integer) fx[0]);
            if (s == null) continue;
            String kind = (String) fx[1];
            if (kind.equals("HURT")) send(new WrapperPlayServerHurtAnimation(s.fakeId, 0f));
            else if (kind.equals("FIREWORK")) send(new WrapperPlayServerEntityStatus(s.fakeId, 17));
            else try { send(new WrapperPlayServerEntityAnimation(s.fakeId, WrapperPlayServerEntityAnimation.EntityAnimationType.valueOf(kind))); } catch (IllegalArgumentException ignored) { }
        }
        m.effects.clear();
        syncPopups(m);
        syncAvatar(m);
    }

    private void syncAvatar(ReplayModel m) {
        ReplayModel.Avatar a = m.avatar;
        if (!a.known) return;
        Location at = new Location(null, a.x, a.y, a.z, a.yaw, a.pitch);
        if (avatar == null) {
            avatar = new FakePlayer(suspectName, skin(m, suspect));
            avatar.spawn(viewer, at);
            avatar.setOuterSkinLayers(viewer, true);
            a.moved = false; a.poseChanged = true; a.gearChanged = true;
        }
        if (a.moved) { avatar.move(viewer, at); a.moved = false; }
        if (a.poseChanged) {
            int flags = (a.sneak ? 0x02 : 0) | ((a.poseBits & 4) != 0 ? 0x10 : 0) | ((a.poseBits & 1) != 0 ? 0x80 : 0);
            EntityPose pose = pose(a.pose);
            if (a.sneak && pose == EntityPose.STANDING) pose = EntityPose.CROUCHING;
            avatar.setState(viewer, flags, pose, (a.poseBits & 2) != 0 ? 0x04 : 0);   // riptide spin = living 0x04
            a.poseChanged = false;
        }
        if (a.gearChanged) {
            org.bukkit.inventory.ItemStack[] armor = new org.bukkit.inventory.ItemStack[4];
            for (int i = 0; i < 4 && i < a.armor.length; i++) armor[i] = bukkitItem(a.armor[i]);
            avatar.setHeldItem(viewer, bukkitItem(a.held), armor);
            a.gearChanged = false;
        }
        if (a.swing) { avatar.swing(viewer); a.swing = false; }
    }

    private Shown spawn(ReplayModel m, ReplayModel.Ent ent) {
        Shown s = new Shown();
        s.type = ent.type;
        Location at = new Location(null, ent.x, ent.y, ent.z, ent.yaw, ent.pitch);
        if ("minecraft:player".equals(ent.type)) {
            Recs.PInfo p = ent.uuid == null ? null : m.profiles.get(ent.uuid);
            String name = p != null ? p.name() : knownNameOf(ent.uuid);
            if (name == null) return null;   // skip ephemeral packet-only bots (e.g. anticheat KillAura checks)
            s.npc = new FakePlayer(name, skin(m, ent.uuid));
            s.npc.spawn(viewer, at);
            s.npc.setOuterSkinLayers(viewer, true);
            s.fakeId = s.npc.entityId();
            return s;
        }
        if ("minecraft:interaction".equals(ent.type) || "minecraft:marker".equals(ent.type)) {
            return null;
        }
        // Wait for text content on text displays so TAB / blank placeholders stay hidden
        if ("minecraft:text_display".equals(ent.type) && (ent.display == null || (ent.display.mask() & Recs.EDisplay.TEXT_DATA) == 0)) {
            return null;
        }
        if ("minecraft:mannequin".equals(ent.type)) {
            String name = mannequinName(m, ent);
            List<TextureProperty> tex = mannequinSkin(m, ent, name);
            s.npc = new FakePlayer(name, tex);
            s.npc.spawn(viewer, at);
            s.npc.setOuterSkinLayers(viewer, true);
            s.fakeId = s.npc.entityId();
            s.profileSig = mannequinSig(name, tex);
            return s;
        }
        EntityType type = EntityTypes.getByName(ent.type);
        if (type == null) return null;
        s.fakeId = SpigotReflectionUtil.generateEntityId();
        send(new WrapperPlayServerSpawnEntity(s.fakeId, Optional.of(UUID.randomUUID()), type,
                new Vector3d(ent.x, ent.y, ent.z), ent.pitch, ent.yaw, ent.head, spawnData(ent), Optional.empty()));
        return s;
    }

    /**
     * The spawn packet's data field, as recorded. The client VALIDATES it for some types — a painting with
     * a non-horizontal facing (e.g. 0) throws and disconnects the viewer with "Network Protocol Error".
     * For projectiles/bobbers it is the shooter's entity id, which means nothing for a fake → 0 (no owner).
     */
    private static int spawnData(ReplayModel.Ent e) {
        String t = e.type;
        if (t.endsWith("arrow") || t.endsWith("trident") || t.endsWith("fishing_bobber") || t.endsWith("fireball")
                || t.endsWith("wither_skull") || t.endsWith("llama_spit") || t.endsWith("shulker_bullet")
                || t.endsWith("wind_charge") || t.endsWith("firework_rocket")) return 0;
        if (t.equals("minecraft:painting") && (e.data < 2 || e.data > 5)) return 2;   // never send an invalid facing
        return e.data;
    }

    private void move(Shown s, ReplayModel.Ent e) {
        if (s.npc != null) { s.npc.move(viewer, new Location(null, e.x, e.y, e.z, e.yaw, e.pitch), e.head); return; }
        send(new WrapperPlayServerEntityTeleport(s.fakeId, new Vector3d(e.x, e.y, e.z), e.yaw, e.pitch, false));
        send(new WrapperPlayServerEntityHeadLook(s.fakeId, e.head));
    }

    private void equip(Shown s, ReplayModel.Ent e) {
        List<Equipment> eq = new ArrayList<>();
        for (Map.Entry<String, String> q : e.equip.entrySet()) {
            try {
                EquipmentSlot slot = EquipmentSlot.valueOf(q.getKey());
                org.bukkit.inventory.ItemStack b = bukkitItem(q.getValue());
                eq.add(new Equipment(slot, b == null ? com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY : SpigotConversionUtil.fromBukkitItemStack(b)));
            } catch (Throwable ignored) { }
        }
        if (!eq.isEmpty()) send(new WrapperPlayServerEntityEquipment(s.fakeId, eq));
    }

    /** Entity flags + pose + index-8 byte (riptide/hand state), whichever were recorded. */
    private void flags(Shown s, ReplayModel.Ent e) {
        List<EntityData<?>> d = new ArrayList<>();
        int f = e.flags;
        if (f >= 0 && "minecraft:mannequin".equals(e.type)) f &= ~0x20;   // keep showcase NPCs visible
        if (f >= 0) d.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) f));
        if (e.pose != null) d.add(new EntityData<>(6, EntityDataTypes.ENTITY_POSE, pose(e.pose)));
        else if (s.npc != null && f >= 0) d.add(new EntityData<>(6, EntityDataTypes.ENTITY_POSE, (f & 0x02) != 0 ? EntityPose.CROUCHING : EntityPose.STANDING));
        if (e.byte8 >= 0 && (s.npc != null || "minecraft:mannequin".equals(e.type) || e.type.endsWith("arrow") || "minecraft:trident".equals(e.type))) {
            d.add(new EntityData<>(8, EntityDataTypes.BYTE, (byte) e.byte8));
        }
        if (!d.isEmpty()) send(new WrapperPlayServerEntityMetadata(s.fakeId, d));
    }

    /** Bukkit / packetevents pose name → packetevents pose (SNEAKING is CROUCHING there). */
    static EntityPose pose(String name) {
        if (name == null) return EntityPose.STANDING;
        if (name.equals("SNEAKING")) return EntityPose.CROUCHING;
        try { return EntityPose.valueOf(name); } catch (IllegalArgumentException e) { return EntityPose.STANDING; }
    }

    /** Best-effort name for a player entity whose profile wasn't recorded (server cache, else null for fake bots). */
    private static String knownNameOf(UUID id) {
        if (id == null) return null;
        try {
            Player online = org.bukkit.Bukkit.getPlayer(id);
            if (online != null) return online.getName();
            return org.bukkit.Bukkit.getOfflinePlayer(id).getName();
        } catch (Throwable t) { return null; }
    }

    private void item(Shown s, ReplayModel.Ent e) {
        if (!"minecraft:item".equals(e.type) && !"minecraft:ender_pearl".equals(e.type) && !"minecraft:snowball".equals(e.type)
                && !"minecraft:egg".equals(e.type) && !"minecraft:experience_bottle".equals(e.type)
                && !"minecraft:potion".equals(e.type) && !"minecraft:splash_potion".equals(e.type)
                && !"minecraft:lingering_potion".equals(e.type) && !"minecraft:ender_eye".equals(e.type)
                && !"minecraft:firework_rocket".equals(e.type) && !"minecraft:ominous_item_spawner".equals(e.type)) {
            return;
        }
        org.bukkit.inventory.ItemStack b = bukkitItem(e.item);
        if (b == null) return;
        b.setAmount(Math.max(1, Math.min(99, e.itemAmount)));
        try {
            List<EntityData<?>> d = new ArrayList<>();
            d.add(new EntityData<>(ITEM_META, EntityDataTypes.ITEMSTACK, SpigotConversionUtil.fromBukkitItemStack(b)));
            send(new WrapperPlayServerEntityMetadata(s.fakeId, d));
        } catch (Throwable ignored) { }
    }

    private void health(Shown s, ReplayModel.Ent e) {
        if (s.npc == null || e.health < 0) return;
        if (s.hpId < 0) {
            s.hpId = SpigotReflectionUtil.generateEntityId();
            send(new WrapperPlayServerSpawnEntity(s.hpId, Optional.of(UUID.randomUUID()), EntityTypes.TEXT_DISPLAY,
                    new Vector3d(e.x, e.y + 2.2, e.z), 0, 0, 0, 0, Optional.empty()));
            send(new WrapperPlayServerSetPassengers(s.fakeId, new int[]{s.hpId}));
            List<EntityData<?>> init = new ArrayList<>();
            init.add(new EntityData<>(11, EntityDataTypes.VECTOR3F, new Vector3f(0f, 0.52f, 0f)));
            init.add(new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3));
            init.add(new EntityData<>(17, EntityDataTypes.FLOAT, 1.0f));
            init.add(new EntityData<>(25, EntityDataTypes.INT, 0x60000000));
            init.add(new EntityData<>(27, EntityDataTypes.BYTE, (byte) 1));
            send(new WrapperPlayServerEntityMetadata(s.hpId, init));
        }
        float hp = Math.max(0f, e.health);
        float max = Math.max(1f, e.maxHealth);
        float abs = Math.max(0f, e.absorption);
        double pct = Math.min(1.0, hp / max);
        int filled = Math.max(0, Math.min(10, (int) Math.round(pct * 10.0)));
        String col = pct > 0.6 ? "&a" : pct > 0.3 ? "&e" : "&c";
        StringBuilder bar = new StringBuilder(col);
        for (int i = 0; i < filled; i++) bar.append('|');
        bar.append("&8");
        for (int i = filled; i < 10; i++) bar.append('|');
        String txt = bar + " &f" + fmtNum(hp) + "&c❤" + (abs >= 0.5f ? " &6+" + fmtNum(abs) : "");
        send(new WrapperPlayServerEntityMetadata(s.hpId, List.of(
                new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, PiText.component(txt)))));
    }

    private static boolean isDisplayType(String type) {
        return "minecraft:block_display".equals(type) || "minecraft:item_display".equals(type) || "minecraft:text_display".equals(type);
    }

    private void display(Shown s, ReplayModel.Ent e) {
        Recs.EDisplay ed = e.display;
        if (ed == null || !isDisplayType(e.type)) return;
        int m = ed.mask();
        List<EntityData<?>> d = new ArrayList<>();
        if ((m & Recs.EDisplay.INTERP) != 0) {
            d.add(new EntityData<>(8, EntityDataTypes.INT, ed.interpDelay()));
            d.add(new EntityData<>(9, EntityDataTypes.INT, ed.interpDur()));
            d.add(new EntityData<>(10, EntityDataTypes.INT, ed.posRotDur()));
        }
        if ((m & Recs.EDisplay.TRANS) != 0) d.add(new EntityData<>(11, EntityDataTypes.VECTOR3F, new Vector3f(ed.tx(), ed.ty(), ed.tz())));
        if ((m & Recs.EDisplay.SCALE) != 0) d.add(new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(ed.sx(), ed.sy(), ed.sz())));
        if ((m & Recs.EDisplay.LROT) != 0) d.add(new EntityData<>(13, EntityDataTypes.QUATERNION, new Quaternion4f(ed.lrx(), ed.lry(), ed.lrz(), ed.lrw())));
        if ((m & Recs.EDisplay.RROT) != 0) d.add(new EntityData<>(14, EntityDataTypes.QUATERNION, new Quaternion4f(ed.rrx(), ed.rry(), ed.rrz(), ed.rrw())));
        if ((m & Recs.EDisplay.STYLE) != 0) {
            d.add(new EntityData<>(15, EntityDataTypes.BYTE, ed.billboard()));
            if (ed.brightness() >= 0) d.add(new EntityData<>(16, EntityDataTypes.INT, ed.brightness()));
            d.add(new EntityData<>(17, EntityDataTypes.FLOAT, ed.viewRange()));
        }
        if ("minecraft:block_display".equals(e.type) && (m & Recs.EDisplay.BLOCK_DATA) != 0 && ed.blockData() != null) {
            try {
                int gid = SpigotConversionUtil.fromBukkitBlockData(Bukkit.createBlockData(ed.blockData())).getGlobalId();
                d.add(new EntityData<>(23, EntityDataTypes.BLOCK_STATE, gid));
            } catch (Throwable ignored) { }
        }
        if ("minecraft:item_display".equals(e.type) && (m & Recs.EDisplay.ITEM_DATA) != 0) {
            org.bukkit.inventory.ItemStack b = bukkitItem(ed.itemMat());
            if (b != null) {
                try { d.add(new EntityData<>(23, EntityDataTypes.ITEMSTACK, SpigotConversionUtil.fromBukkitItemStack(b))); } catch (Throwable ignored) { }
            }
            d.add(new EntityData<>(24, EntityDataTypes.BYTE, ed.itemDisplayType()));
        }
        if ("minecraft:text_display".equals(e.type) && (m & Recs.EDisplay.TEXT_DATA) != 0 && ed.textJson() != null) {
            try { d.add(new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, GsonComponentSerializer.gson().deserialize(ed.textJson()))); } catch (Throwable ignored) { }
            d.add(new EntityData<>(24, EntityDataTypes.INT, ed.lineWidth()));
            d.add(new EntityData<>(25, EntityDataTypes.INT, ed.bgColor()));
            d.add(new EntityData<>(26, EntityDataTypes.BYTE, ed.textOpacity()));
            d.add(new EntityData<>(27, EntityDataTypes.BYTE, ed.textFlags()));
        }
        if (!d.isEmpty()) send(new WrapperPlayServerEntityMetadata(s.fakeId, d));
    }

    private void mannequinMeta(ReplayModel m, Shown s, ReplayModel.Ent e) {
        if ("minecraft:mannequin".equals(e.type) && s.npc != null && e.profileMetaChanged && e.profileMeta != null) {
            String name = mannequinName(m, e);
            List<TextureProperty> tex = mannequinSkin(m, e, name);
            String sig = mannequinSig(name, tex);
            if (!sig.equals(s.profileSig)) {
                s.npc.despawn(viewer);
                s.npc = new FakePlayer(name, tex);
                s.npc.spawn(viewer, new Location(null, e.x, e.y, e.z, e.yaw, e.pitch));
                s.npc.setOuterSkinLayers(viewer, true);
                s.fakeId = s.npc.entityId();
                s.profileSig = sig;
                equip(s, e);
                flags(s, e);
                move(s, e);
                return;
            }
        }
        boolean isMan = "minecraft:mannequin".equals(e.type) && s.npc == null;
        List<EntityData<?>> d = new ArrayList<>();
        if (isMan && e.profileMeta != null) {
            Recs.EProfileMeta pm = e.profileMeta;
            List<ItemProfile.Property> props = new ArrayList<>();
            if (pm.skinVal() != null) {
                props.add(new ItemProfile.Property("textures", pm.skinVal(), pm.skinSig()));
            } else {
                List<TextureProperty> fb = skin(m, pm.uuid());
                if (fb.isEmpty() && pm.name() != null) {
                    Player online = Bukkit.getPlayerExact(pm.name());
                    if (online != null) {
                        String[] tex = RecordingService.resolveSkin(online);
                        if (tex != null) fb.add(new TextureProperty("textures", tex[0], tex[1]));
                    }
                }
                for (TextureProperty tp : fb) props.add(new ItemProfile.Property(tp.getName(), tp.getValue(), tp.getSignature()));
            }
            d.add(new EntityData<>(pm.idx(), EntityDataTypes.RESOLVABLE_PROFILE, new ItemProfile(pm.name(), pm.uuid(), props)));
        }
        for (Recs.EExtraMeta em : e.extraMeta.values()) {
            if (em.idx() >= 15 && !isMan) continue;
            if (em.kind() == 0) {
                Optional<net.kyori.adventure.text.Component> opt = Optional.empty();
                if (em.strVal() != null) {
                    try { opt = Optional.of(GsonComponentSerializer.gson().deserialize(em.strVal())); } catch (Throwable ignored) { }
                }
                d.add(new EntityData<>(em.idx(), EntityDataTypes.OPTIONAL_ADV_COMPONENT, opt));
            } else if (em.kind() == 1) {
                d.add(new EntityData<>(em.idx(), EntityDataTypes.BOOLEAN, em.numVal() != 0));
            } else if (em.kind() == 2) {
                d.add(new EntityData<>(em.idx(), EntityDataTypes.BYTE, (byte) em.numVal()));
            }
        }
        if (!d.isEmpty()) send(new WrapperPlayServerEntityMetadata(s.fakeId, d));
    }

    private static String mannequinName(ReplayModel m, ReplayModel.Ent ent) {
        if (ent.profileMeta != null && ent.profileMeta.name() != null && !ent.profileMeta.name().isBlank()) {
            return ent.profileMeta.name();
        }
        UUID pid = ent.profileMeta != null && ent.profileMeta.uuid() != null ? ent.profileMeta.uuid() : ent.uuid;
        if (pid != null && m.profiles.containsKey(pid)) {
            String pn = m.profiles.get(pid).name();
            if (pn != null && !pn.isBlank()) return pn;
        }
        String known = knownNameOf(pid);
        if (known != null && !known.isBlank()) return known;
        Recs.EExtraMeta cn = ent.extraMeta.get(2);
        if (cn != null && cn.strVal() != null && !cn.strVal().isBlank()) {
            try {
                String plain = PlainTextComponentSerializer.plainText().serialize(GsonComponentSerializer.gson().deserialize(cn.strVal())).trim();
                if (!plain.isEmpty()) return plain;
            } catch (Throwable ignored) { }
        }
        return "Player";
    }

    private static List<TextureProperty> mannequinSkin(ReplayModel m, ReplayModel.Ent ent, String name) {
        List<TextureProperty> tex = new ArrayList<>();
        if (ent.profileMeta != null && ent.profileMeta.skinVal() != null) {
            tex.add(new TextureProperty("textures", ent.profileMeta.skinVal(), ent.profileMeta.skinSig()));
            return tex;
        }
        UUID pid = ent.profileMeta != null && ent.profileMeta.uuid() != null ? ent.profileMeta.uuid() : ent.uuid;
        tex = skin(m, pid);
        if (tex.isEmpty() && name != null && !"Player".equals(name)) {
            Player online = Bukkit.getPlayerExact(name);
            if (online != null) {
                String[] raw = RecordingService.resolveSkin(online);
                if (raw != null) tex.add(new TextureProperty("textures", raw[0], raw[1]));
            }
        }
        return tex;
    }

    private static String mannequinSig(String name, List<TextureProperty> tex) {
        String val = tex != null && !tex.isEmpty() && tex.get(0).getValue() != null ? tex.get(0).getValue() : "";
        return (name == null ? "" : name) + "|" + val.hashCode();
    }

    private void syncPopups(ReplayModel m) {
        if (!m.popups.isEmpty()) {
            for (ReplayModel.Popup p : m.popups) {
                while (popups.size() >= 48) {
                    PopupEnt old = popups.remove(0);
                    send(new WrapperPlayServerDestroyEntities(old.fakeId));
                }
                int id = SpigotReflectionUtil.generateEntityId();
                double px = p.x() + (rnd.nextDouble() - 0.5) * 0.65;
                double py = p.y() + rnd.nextDouble() * 0.25;
                double pz = p.z() + (rnd.nextDouble() - 0.5) * 0.65;
                send(new WrapperPlayServerSpawnEntity(id, Optional.of(UUID.randomUUID()), EntityTypes.TEXT_DISPLAY,
                        new Vector3d(px, py, pz), 0, 0, 0, 0, Optional.empty()));
                List<EntityData<?>> d = new ArrayList<>();
                d.add(new EntityData<>(9, EntityDataTypes.INT, 1));
                d.add(new EntityData<>(10, EntityDataTypes.INT, 1));
                d.add(new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3));
                d.add(new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, PiText.component(p.text())));
                d.add(new EntityData<>(25, EntityDataTypes.INT, 0));
                d.add(new EntityData<>(27, EntityDataTypes.BYTE, (byte) 1));
                send(new WrapperPlayServerEntityMetadata(id, d));
                popups.add(new PopupEnt(id, px, py, pz));
            }
            m.popups.clear();
        }
        for (Iterator<PopupEnt> it = popups.iterator(); it.hasNext(); ) {
            PopupEnt pe = it.next();
            if (++pe.age >= 18) {
                send(new WrapperPlayServerDestroyEntities(pe.fakeId));
                it.remove();
            } else {
                send(new WrapperPlayServerEntityTeleport(pe.fakeId, new Vector3d(pe.x, pe.y + pe.age * 0.045, pe.z), 0, 0, false));
            }
        }
    }

    private void blastRing(ReplayModel.Ent e) {
        double radius;
        Color color;
        int pts;
        if ("minecraft:end_crystal".equals(e.type)) {
            radius = 6.0;
            color = Color.fromRGB(220, 70, 255);
            pts = 24;
        } else if ("minecraft:tnt".equals(e.type)) {
            radius = 4.0;
            color = Color.fromRGB(255, 95, 50);
            pts = 18;
        } else {
            return;
        }
        World w = viewer.getWorld();
        Location vl = viewer.getLocation();
        double dx = e.x - vl.getX(), dy = e.y - vl.getY(), dz = e.z - vl.getZ();
        if (dx * dx + dy * dy + dz * dz > 96 * 96) return;
        Particle.DustOptions dust = new Particle.DustOptions(color, 0.7f);
        double step = (Math.PI * 2.0) / pts;
        double phase = (ringTick % 12) * 0.05;
        for (int i = 0; i < pts; i++) {
            double a = i * step + phase;
            viewer.spawnParticle(Particle.DUST, e.x + Math.cos(a) * radius, e.y + 0.08, e.z + Math.sin(a) * radius,
                    1, 0, 0, 0, 0, dust);
        }
    }

    private static String fmtNum(float v) {
        return Math.abs(v - Math.round(v)) < 0.05f ? Integer.toString(Math.round(v)) : String.format(Locale.US, "%.1f", v);
    }

    private void despawn(Shown s) {
        if (s.hpId >= 0) send(new WrapperPlayServerDestroyEntities(s.hpId));
        if (s.npc != null) s.npc.despawn(viewer);
        else send(new WrapperPlayServerDestroyEntities(s.fakeId));
    }

    /** Despawn every fake (seek reset / stop). */
    void clearAll() {
        for (Shown s : shown.values()) despawn(s);
        shown.clear();
        for (PopupEnt pe : popups) send(new WrapperPlayServerDestroyEntities(pe.fakeId));
        popups.clear();
        if (avatar != null) { avatar.despawn(viewer); avatar = null; }
    }

    private static List<TextureProperty> skin(ReplayModel m, UUID id) {
        List<TextureProperty> out = new ArrayList<>();
        Recs.PInfo p = id == null ? null : m.profiles.get(id);
        if (p != null && p.skinValue() != null) { out.add(new TextureProperty("textures", p.skinValue(), p.skinSig())); return out; }
        // not in the recording (older sessions): borrow the live skin if they're online now
        Player live = id == null ? null : org.bukkit.Bukkit.getPlayer(id);
        if (live != null) {
            String[] tex = RecordingService.resolveSkin(live);
            if (tex != null) out.add(new TextureProperty("textures", tex[0], tex[1]));
        }
        return out;
    }

    static org.bukkit.inventory.ItemStack bukkitItem(String id) {
        if (id == null || id.isEmpty()) return null;
        Material mat = Material.matchMaterial(id);
        return mat == null || mat.isAir() ? null : new org.bukkit.inventory.ItemStack(mat);
    }

    private void send(PacketWrapper<?> w) {
        if (!viewer.isOnline()) return;
        try { PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, w); } catch (Throwable ignored) { }
    }
}
