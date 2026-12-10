package org.illustro.picore.vault;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything a match changes about a player, captured the instant before it does: all 41 inventory slots
 * (as Paper item bytes, so NBT/components round-trip exactly), the return location, game mode, health,
 * hunger, XP, flight and potion effects. The ENDER CHEST is deliberately absent — it is never touched, only
 * locked, which is what closes ArcadeGames' restore-rollback dupe (docs/arcadegames-inventory-safety-analysis.md H2).
 */
final class StashedState {

    static final int SLOTS = 41;

    final byte[][] items = new byte[SLOTS][];
    String world;
    double x, y, z;
    float yaw, pitch;
    GameMode gameMode = GameMode.SURVIVAL;
    double health = 20;
    int food = 20;
    float saturation = 5f;
    float exp;
    int level;
    boolean allowFlight, flying;
    final List<PotionEffect> effects = new ArrayList<>();

    static StashedState capture(Player p) {
        StashedState s = new StashedState();
        ItemStack[] src = p.getInventory().getContents();
        for (int i = 0; i < SLOTS && i < src.length; i++) {
            ItemStack it = src[i];
            s.items[i] = it == null || it.isEmpty() ? null : it.serializeAsBytes();
        }
        Location l = p.getLocation();
        s.world = l.getWorld() != null ? l.getWorld().getName() : null;
        s.x = l.getX(); s.y = l.getY(); s.z = l.getZ(); s.yaw = l.getYaw(); s.pitch = l.getPitch();
        s.gameMode = p.getGameMode();
        s.health = p.getHealth();
        s.food = p.getFoodLevel();
        s.saturation = p.getSaturation();
        s.exp = p.getExp();
        s.level = p.getLevel();
        s.allowFlight = p.getAllowFlight();
        s.flying = p.isFlying();
        s.effects.addAll(p.getActivePotionEffects());
        return s;
    }

    ItemStack[] contents() {
        ItemStack[] out = new ItemStack[SLOTS];
        for (int i = 0; i < SLOTS; i++) out[i] = items[i] == null ? null : ItemStack.deserializeBytes(items[i]);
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
        double cap = maxHp != null ? maxHp.getValue() : 20.0;
        p.setHealth(Math.max(0.5, Math.min(health, cap)));
        p.setFoodLevel(food);
        p.setSaturation(saturation);
        p.setExp(exp);
        p.setLevel(level);
        p.setAllowFlight(allowFlight);
        p.setFlying(allowFlight && flying);
        for (PotionEffect active : new ArrayList<>(p.getActivePotionEffects())) p.removePotionEffect(active.getType());
        for (PotionEffect e : effects) p.addPotionEffect(e);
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
    }

    static StashedState read(DataInputStream in) throws IOException {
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
        return s;
    }
}
