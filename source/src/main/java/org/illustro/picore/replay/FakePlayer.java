package org.illustro.picore.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.npc.NPC;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A packet-only <em>player</em> avatar shown to one replay viewer — the suspect, reconstructed. Built on
 * PacketEvents' {@link NPC} helper, which sends the player-info + spawn sequence in the correct order (a
 * hand-rolled spawn leaves the entity info-less and the client renders nothing). On top of the NPC we
 * layer per-frame drive: teleport + head/body rotation, sneak pose, held item / armour and arm-swing.
 * Invisible to everyone but the viewer; exists nowhere on the server.
 */
public final class FakePlayer {

    private static final byte FLAG_CROUCHING = 0x02;

    private final UUID uuid;
    private final NPC npc;
    private final int entityId = SpigotReflectionUtil.generateEntityId();
    private boolean spawned = false;

    public FakePlayer(String name, List<TextureProperty> skin) {
        String n = (name == null ? "Suspect" : (name.length() > 16 ? name.substring(0, 16) : name));
        this.uuid = UUID.randomUUID();
        UserProfile profile = new UserProfile(this.uuid, n);
        if (skin != null && !skin.isEmpty()) profile.setTextureProperties(new ArrayList<>(skin));
        this.npc = new NPC(profile, entityId, Component.text(n));
    }

    public void spawn(Player viewer, Location at) {
        try {
            npc.setLocation(new com.github.retrooper.packetevents.protocol.world.Location(
                    new Vector3d(at.getX(), at.getY(), at.getZ()), at.getYaw(), at.getPitch()));
            npc.spawn(channel(viewer));
            spawned = true;
        } catch (Throwable ignored) {}
    }

    public void move(Player viewer, Location to) {
        move(viewer, to, to.getYaw());
    }

    public void move(Player viewer, Location to, float headYaw) {
        send(viewer, new WrapperPlayServerEntityTeleport(entityId,
                new Vector3d(to.getX(), to.getY(), to.getZ()), to.getYaw(), to.getPitch(), false));
        send(viewer, new WrapperPlayServerEntityRotation(entityId, to.getYaw(), to.getPitch(), false));
        send(viewer, new WrapperPlayServerEntityHeadLook(entityId, headYaw));
    }

    public void setSneaking(Player viewer, boolean sneaking) {
        try {
            List<EntityData<?>> data = new ArrayList<>();
            data.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) (sneaking ? FLAG_CROUCHING : 0)));
            data.add(new EntityData<>(6, EntityDataTypes.ENTITY_POSE, sneaking ? EntityPose.CROUCHING : EntityPose.STANDING));
            send(viewer, new WrapperPlayServerEntityMetadata(entityId, data));
        } catch (Throwable ignored) {}
    }

    /**
     * Full body state: entity flags (0x02 sneaking, 0x10 swimming, 0x80 elytra gliding), pose, and the
     * living-entity byte (0x04 = trident riptide spin) — what makes gliding/riptide/swimming render.
     */
    public void setState(Player viewer, int flags, EntityPose pose, int living) {
        try {
            List<EntityData<?>> data = new ArrayList<>();
            data.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) flags));
            data.add(new EntityData<>(6, EntityDataTypes.ENTITY_POSE, pose == null ? EntityPose.STANDING : pose));
            data.add(new EntityData<>(8, EntityDataTypes.BYTE, (byte) living));
            send(viewer, new WrapperPlayServerEntityMetadata(entityId, data));
        } catch (Throwable ignored) {}
    }

    public void setHeldItem(Player viewer, ItemStack main, ItemStack[] armor) {
        setEquipment(viewer, main, null, armor);
    }

    public void setOuterSkinLayers(Player viewer, boolean enabled) {
        var serverVersion = PacketEvents.getAPI().getServerManager().getVersion();
        int index = serverVersion.isNewerThanOrEquals(ServerVersion.V_1_21_2) ? 16 : 17;
        send(viewer, new WrapperPlayServerEntityMetadata(entityId, List.of(
                new EntityData<>(index, EntityDataTypes.BYTE, (byte) (enabled ? 0x7F : 0)))));
    }

    public void setEquipment(Player viewer, ItemStack main, ItemStack offHand, ItemStack[] armor) {
        try {
            List<Equipment> eq = new ArrayList<>();
            if (main != null) eq.add(new Equipment(EquipmentSlot.MAIN_HAND, SpigotConversionUtil.fromBukkitItemStack(main)));
            if (offHand != null) eq.add(new Equipment(EquipmentSlot.OFF_HAND, SpigotConversionUtil.fromBukkitItemStack(offHand)));
            if (armor != null && armor.length == 4) {
                EquipmentSlot[] slots = { EquipmentSlot.BOOTS, EquipmentSlot.LEGGINGS, EquipmentSlot.CHEST_PLATE, EquipmentSlot.HELMET };
                for (int i = 0; i < 4; i++) if (armor[i] != null) eq.add(new Equipment(slots[i], SpigotConversionUtil.fromBukkitItemStack(armor[i])));
            }
            if (!eq.isEmpty()) send(viewer, new WrapperPlayServerEntityEquipment(entityId, eq));
        } catch (Throwable ignored) {}
    }

    public void swing(Player viewer) {
        send(viewer, new WrapperPlayServerEntityAnimation(entityId,
                WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM));
    }

    public void despawn(Player viewer) {
        if (!spawned) return;
        try { npc.despawn(channel(viewer)); } catch (Throwable ignored) {}
        send(viewer, new WrapperPlayServerDestroyEntities(entityId));
        send(viewer, new WrapperPlayServerPlayerInfoRemove(uuid));
        spawned = false;
    }

    public boolean spawned() { return spawned; }

    /** The client-side entity id (for camera packets). */
    public int entityId() { return entityId; }

    private static Object channel(Player viewer) {
        return PacketEvents.getAPI().getPlayerManager().getChannel(viewer);
    }

    private static void send(Player viewer, PacketWrapper<?> wrapper) {
        if (viewer == null || !viewer.isOnline()) return;
        try { PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, wrapper); }
        catch (Throwable ignored) {}
    }
}
