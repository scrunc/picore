package org.illustro.picore.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A packet-only entity shown to exactly one replay viewer — the {@link dev.servereer.pixelutilities.packet.FakeMob}
 * pattern, extended to carry a dropped-{@code ITEM} entity's item stack (the thing that actually matters
 * when replaying a dupe: watching stacks flow through a contraption). No AI, no collision, no hitbox,
 * invisible to everyone but the viewer.
 */
public final class FakeReplayEntity {

    /** ITEM entity metadata slot for the carried stack (1.20.5+ index 8). */
    private static final int ITEM_METADATA_INDEX = 8;

    private final int entityId = SpigotReflectionUtil.generateEntityId();
    private final UUID uuid = UUID.randomUUID();
    private final EntityType type;
    private final boolean item;

    private FakeReplayEntity(EntityType type, boolean item) {
        this.type = type;
        this.item = item;
    }

    /** Build from a recorded Bukkit entity type name (e.g. "ITEM", "ZOMBIE"). */
    public static FakeReplayEntity of(String bukkitTypeName) {
        boolean isItem = bukkitTypeName.equalsIgnoreCase("ITEM") || bukkitTypeName.equalsIgnoreCase("DROPPED_ITEM");
        EntityType t;
        try {
            org.bukkit.entity.EntityType bt = org.bukkit.entity.EntityType.valueOf(bukkitTypeName.toUpperCase());
            t = SpigotConversionUtil.fromBukkitEntityType(bt);
        } catch (Throwable ex) {
            t = isItem ? EntityTypes.ITEM : EntityTypes.ARMOR_STAND;
        }
        return new FakeReplayEntity(t, isItem);
    }

    public void spawn(Player viewer, Location at, ItemStack carried) {
        send(viewer, new WrapperPlayServerSpawnEntity(entityId, Optional.of(uuid), type,
                new Vector3d(at.getX(), at.getY(), at.getZ()),
                at.getPitch(), at.getYaw(), at.getYaw(), 0, Optional.empty()));
        if (item && carried != null && carried.getType() != Material.AIR) setItem(viewer, carried);
    }

    public void setItem(Player viewer, ItemStack stack) {
        try {
            List<EntityData<?>> data = new ArrayList<>();
            data.add(new EntityData<>(ITEM_METADATA_INDEX, EntityDataTypes.ITEMSTACK,
                    SpigotConversionUtil.fromBukkitItemStack(stack)));
            send(viewer, new WrapperPlayServerEntityMetadata(entityId, data));
        } catch (Throwable ignored) {
            // item metadata slot drifts between versions — worst case the entity shows as a default item
        }
    }

    public void moveTo(Player viewer, Location to) {
        send(viewer, new WrapperPlayServerEntityTeleport(entityId,
                new Vector3d(to.getX(), to.getY(), to.getZ()), to.getYaw(), to.getPitch(), false));
    }

    public void setEquipment(Player viewer, ItemStack main, ItemStack[] armor) {
        try {
            List<Equipment> eq = new ArrayList<>();
            if (main != null) eq.add(new Equipment(EquipmentSlot.MAIN_HAND, SpigotConversionUtil.fromBukkitItemStack(main)));
            if (armor != null && armor.length == 4) {
                EquipmentSlot[] slots = { EquipmentSlot.BOOTS, EquipmentSlot.LEGGINGS, EquipmentSlot.CHEST_PLATE, EquipmentSlot.HELMET };
                for (int i = 0; i < 4; i++) if (armor[i] != null) eq.add(new Equipment(slots[i], SpigotConversionUtil.fromBukkitItemStack(armor[i])));
            }
            if (!eq.isEmpty()) send(viewer, new WrapperPlayServerEntityEquipment(entityId, eq));
        } catch (Throwable ignored) {}
    }

    public void despawn(Player viewer) {
        send(viewer, new WrapperPlayServerDestroyEntities(entityId));
    }

    private static void send(Player viewer, PacketWrapper<?> wrapper) {
        if (viewer == null || !viewer.isOnline()) return;
        try {
            PacketEvents.getAPI().getPlayerManager().sendPacket(viewer, wrapper);
        } catch (Throwable ignored) {}
    }

    public static ItemStack parseItem(String desc) {
        // "DIAMOND x16" -> ItemStack
        if (desc == null || desc.isEmpty()) return null;
        try {
            int x = desc.lastIndexOf(" x");
            String mat = x >= 0 ? desc.substring(0, x) : desc;
            int amt = x >= 0 ? Integer.parseInt(desc.substring(x + 2)) : 1;
            Material m = Material.matchMaterial(mat);
            if (m == null) return null;
            return new ItemStack(m, Math.max(1, amt));
        } catch (Throwable ex) {
            return null;
        }
    }

    public static ItemStack parseItemSafe(String desc) {
        ItemStack s = parseItem(desc);
        return s != null ? s : new ItemStack(Material.STONE);
    }

    UUID uuid() { return uuid; }

    // parse helper kept static so the session doesn't need Bukkit context
    static Location loc(org.bukkit.World w, double x, double y, double z, float yaw, float pitch) {
        return new Location(w, x, y, z, yaw, pitch);
    }

    static org.bukkit.World world(String name) { return Bukkit.getWorld(name); }
}
