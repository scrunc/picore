package org.illustro.picore.vault;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Everything a match changes about a player, captured the instant before it does: all 41 inventory slots
 * and 27 ender chest slots (as Paper item bytes, so NBT/components round-trip exactly), held item slot,
 * return location, game mode, max health, health, absorption, hunger, XP, flight, potion effects, and
 * vehicle UUID.
 */
final class StashedState {

    static final int SLOTS = 41;
    static final int ENDER_SLOTS = 27;

    final byte[][] items = new byte[SLOTS][];
    final byte[][] enderItems = new byte[ENDER_SLOTS][];
    boolean hasEnderChest;
    String world;
    double x, y, z;
    float yaw, pitch;
    GameMode gameMode = GameMode.SURVIVAL;
    double health = 20;
    double maxHealth = -1;
    double absorption;
    int heldItemSlot = -1;
    int food = 20;
    float saturation = 5f;
    float exp;
    int level;
    boolean allowFlight, flying;
    UUID vehicleUuid;
    final List<PotionEffect> effects = new ArrayList<>();

    static StashedState capture(Player p) {
        StashedState s = new StashedState();
        ItemStack[] src = p.getInventory().getContents();
        for (int i = 0; i < SLOTS && i < src.length; i++) {
            ItemStack it = src[i];
            s.items[i] = it == null || it.isEmpty() ? null : it.serializeAsBytes();
        }
        ItemStack[] ender = p.getEnderChest().getContents();
        s.hasEnderChest = true;
        for (int i = 0; i < ENDER_SLOTS && i < ender.length; i++) {
            ItemStack it = ender[i];
            s.enderItems[i] = it == null || it.isEmpty() ? null : it.serializeAsBytes();
        }
        Location l = p.getLocation();
        s.world = l.getWorld() != null ? l.getWorld().getName() : null;
        s.x = l.getX(); s.y = l.getY(); s.z = l.getZ(); s.yaw = l.getYaw(); s.pitch = l.getPitch();
        s.gameMode = p.getGameMode();
        AttributeInstance maxHp = p.getAttribute(Attribute.MAX_HEALTH);
        s.maxHealth = maxHp != null ? maxHp.getBaseValue() : 20.0;
        s.health = p.getHealth();
        s.absorption = p.getAbsorptionAmount();
        s.heldItemSlot = p.getInventory().getHeldItemSlot();
        s.food = p.getFoodLevel();
        s.saturation = p.getSaturation();
        s.exp = p.getExp();
        s.level = p.getLevel();
        s.allowFlight = p.getAllowFlight();
        s.flying = p.isFlying();
        Entity vehicle = p.getVehicle();
        s.vehicleUuid = vehicle != null ? vehicle.getUniqueId() : null;
        s.effects.addAll(p.getActivePotionEffects());
        return s;
    }

    ItemStack[] contents() {
        ItemStack[] out = new ItemStack[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            if (items[i] == null) continue;
            try { out[i] = ItemStack.deserializeBytes(items[i]); }
            catch (RuntimeException ex) { Bukkit.getLogger().severe("PiVault: failed to deserialize stashed slot " + i + ": " + ex.getMessage()); }
        }
        return out;
    }

    ItemStack[] enderContents() {
        ItemStack[] out = new ItemStack[ENDER_SLOTS];
        for (int i = 0; i < ENDER_SLOTS; i++) {
            if (enderItems[i] == null) continue;
            try { out[i] = ItemStack.deserializeBytes(enderItems[i]); }
            catch (RuntimeException ex) { Bukkit.getLogger().severe("PiVault: failed to deserialize stashed ender slot " + i + ": " + ex.getMessage()); }
        }
        return out;
    }

    Location location() {
        World w = world == null ? null : Bukkit.getWorld(world);
        if (w == null) w = Bukkit.getWorlds().get(0);
        return new Location(w, x, y, z, yaw, pitch);
    }

    /** Apply everything except the inventory (the vault merges that itself). MAIN THREAD. */
    void applyStats(Player p) {
        p.setFireTicks(0);
        p.setFallDistance(0);
        p.setGameMode(gameMode);
        AttributeInstance maxHp = p.getAttribute(Attribute.MAX_HEALTH);
        if (maxHp != null && maxHealth > 0) maxHp.setBaseValue(maxHealth);
        double cap = maxHp != null ? maxHp.getValue() : 20.0;
        p.setHealth(Math.max(0.5, Math.min(health, cap)));
        p.setAbsorptionAmount(Math.max(0.0, absorption));
        if (heldItemSlot >= 0 && heldItemSlot < 9) p.getInventory().setHeldItemSlot(heldItemSlot);
        p.setFoodLevel(food);
        p.setSaturation(saturation);
        p.setExp(exp);
        p.setLevel(level);
        p.setAllowFlight(allowFlight);
        p.setFlying(allowFlight && flying);
        for (PotionEffect active : new ArrayList<>(p.getActivePotionEffects())) p.removePotionEffect(active.getType());
        for (PotionEffect e : effects) p.addPotionEffect(e);
    }

    /** Re-seat the player in their previous vehicle if it is still valid and nearby. MAIN THREAD. */
    void remountVehicle(Player p) {
        if (vehicleUuid == null || p.isInsideVehicle()) return;
        Entity v = Bukkit.getEntity(vehicleUuid);
        if (v != null && v.isValid() && !v.isDead() && v.getWorld().equals(p.getWorld())
                && v.getLocation().distanceSquared(p.getLocation()) <= 256.0) {
            try { v.addPassenger(p); } catch (RuntimeException ignored) { }
        }
    }

    // --- binary IO ---

    void write(DataOutputStream out) throws IOException {
        out.writeUTF(world == null ? "" : world);
        out.writeDouble(x); out.writeDouble(y); out.writeDouble(z);
        out.writeFloat(yaw); out.writeFloat(pitch);
        out.writeUTF(gameMode.name());
        out.writeDouble(health);
        out.writeInt(food);
        out.writeFloat(saturation);
        out.writeFloat(exp);
        out.writeInt(level);
        out.writeBoolean(allowFlight);
        out.writeBoolean(flying);
        out.writeInt(effects.size());
        for (PotionEffect e : effects) {
            out.writeUTF(e.getType().getKey().toString());
            out.writeInt(e.getDuration());
            out.writeInt(e.getAmplifier());
            out.writeBoolean(e.isAmbient());
            out.writeBoolean(e.hasParticles());
            out.writeBoolean(e.hasIcon());
        }
        for (int i = 0; i < SLOTS; i++) {
            byte[] b = items[i];
            out.writeInt(b == null ? -1 : b.length);
            if (b != null) out.write(b);
        }
        // v2 fields
        out.writeInt(heldItemSlot);
        out.writeDouble(absorption);
        out.writeDouble(maxHealth);
        out.writeUTF(vehicleUuid == null ? "" : vehicleUuid.toString());
        out.writeBoolean(hasEnderChest);
        if (hasEnderChest) {
            for (int i = 0; i < ENDER_SLOTS; i++) {
                byte[] b = enderItems[i];
                out.writeInt(b == null ? -1 : b.length);
                if (b != null) out.write(b);
            }
        }
    }

    static StashedState read(DataInputStream in, int format) throws IOException {
        StashedState s = new StashedState();
        String w = in.readUTF();
        s.world = w.isEmpty() ? null : w;
        s.x = in.readDouble(); s.y = in.readDouble(); s.z = in.readDouble();
        s.yaw = in.readFloat(); s.pitch = in.readFloat();
        try { s.gameMode = GameMode.valueOf(in.readUTF()); } catch (IllegalArgumentException e) { s.gameMode = GameMode.SURVIVAL; }
        s.health = in.readDouble();
        s.food = in.readInt();
        s.saturation = in.readFloat();
        s.exp = in.readFloat();
        s.level = in.readInt();
        s.allowFlight = in.readBoolean();
        s.flying = in.readBoolean();
        int n = in.readInt();
        for (int i = 0; i < n; i++) {
            String key = in.readUTF();
            int dur = in.readInt(), amp = in.readInt();
            boolean ambient = in.readBoolean(), particles = in.readBoolean(), icon = in.readBoolean();
            NamespacedKey nk = NamespacedKey.fromString(key);
            PotionEffectType type = nk == null ? null : Registry.EFFECT.get(nk);
            if (type != null) s.effects.add(new PotionEffect(type, dur, amp, ambient, particles, icon));
        }
        for (int i = 0; i < SLOTS; i++) {
            int len = in.readInt();
            if (len < 0) continue;
            byte[] b = new byte[len];
            in.readFully(b);
            s.items[i] = b;
        }
        if (format >= 2) {
            s.heldItemSlot = in.readInt();
            s.absorption = in.readDouble();
            s.maxHealth = in.readDouble();
            String vu = in.readUTF();
            if (!vu.isEmpty()) {
                try { s.vehicleUuid = UUID.fromString(vu); } catch (IllegalArgumentException ignored) { }
            }
            s.hasEnderChest = in.readBoolean();
            if (s.hasEnderChest) {
                for (int i = 0; i < ENDER_SLOTS; i++) {
                    int len = in.readInt();
                    if (len < 0) continue;
                    byte[] b = new byte[len];
                    in.readFully(b);
                    s.enderItems[i] = b;
                }
            }
        }
        return s;
    }
}
