package org.illustro.picore.world;

import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * PiWorlds (PiCore 1.11, ADR 0140) - the world handling Morphic Games had to itself, shared: game plugins load or
 * create their worlds here (no Multiverse needed), get arena rules applied, and carve a world into an
 * {@link InstanceGrid} so every party / match plays its own copy of a map side by side in ONE world.
 *
 * <pre>
 * World w = PiWorlds.get().ensure("pi_trials", PiWorlds.Type.VOID, 18000);
 * InstanceGrid grid = PiWorlds.get().grid(plugin, "pi_trials", 1024, 16, 64);
 * InstanceGrid.Slot slot = grid.acquire("spider_den/ch1", "v3", 160, 160);   // reuses a placed copy when one is free
 * </pre>
 */
public final class PiWorlds {

    public enum Type { VOID, NORMAL, LOAD }

    private static PiWorlds instance;

    private final Plugin core;
    private final Set<String> managed = new LinkedHashSet<>();
    private final Map<String, InstanceGrid> grids = new LinkedHashMap<>();

    public PiWorlds(Plugin core) {
        this.core = core;
        instance = this;
    }

    /** The shared instance (null before PiCore enabled). */
    public static PiWorlds get() { return instance; }

    /**
     * Loads {@code name}, creating it when it doesn't exist ({@link Type#LOAD} never creates). Arena rules: no mob /
     * patrol / trader spawning, no fire spread, no mob griefing, no weather, no random ticks; {@code time} >= 0
     * fixes the time of day. A new void world gets a 5x5 platform at 0,64,0.
     */
    public World ensure(String name, Type type, long time) {
        World w = Bukkit.getWorld(name);
        boolean fresh = false;
        if (w == null) {
            boolean exists = exists(name);
            if (type == Type.LOAD && !exists) {
                core.getLogger().warning("[PiWorlds] " + name + " (load) doesn't exist - skipped.");
                return null;
            }
            WorldCreator wc = new WorldCreator(name).environment(World.Environment.NORMAL);
            if (type == Type.VOID) wc.generator(VoidChunkGenerator.INSTANCE).generateStructures(false);
            fresh = !exists;
            w = wc.createWorld();
        }
        if (w == null) {
            core.getLogger().warning("[PiWorlds] " + name + " could not be loaded.");
            return null;
        }
        arenaRules(w, time);
        if (fresh && type == Type.VOID) platform(w);
        if (managed.add(w.getName())) {
            core.getLogger().info("[PiWorlds] " + name + " ready (" + type.name().toLowerCase(Locale.ROOT) + (fresh ? ", created" : "") + ").");
        }
        return w;
    }

    /** Is {@code w} a world some plugin manages through PiWorlds (an arena / instance world)? */
    public boolean isManaged(World w) { return w != null && managed.contains(w.getName()); }

    public Set<String> managed() { return Collections.unmodifiableSet(managed); }

    /**
     * The slot grid of {@code world} for {@code owner} (created once; later calls return the same grid). Slot
     * centres are {@code spacing} blocks apart along {@code columns} columns; at most {@code maxSlots} copies.
     * Its state (what's placed where) persists in {@code plugins/<owner>/instances/<world>.yml}.
     */
    public synchronized InstanceGrid grid(Plugin owner, String world, int spacing, int columns, int maxSlots) {
        String key = owner.getName() + "|" + world;
        InstanceGrid g = grids.get(key);
        if (g == null) {
            g = new InstanceGrid(owner, world, Math.max(64, spacing), Math.max(1, columns), Math.max(1, maxSlots));
            grids.put(key, g);
        }
        return g;
    }

    /** 26.2+ keeps extra worlds under {@code <main>/dimensions/minecraft/<name>}, older servers beside the main world. */
    public static boolean exists(String name) {
        String main = Bukkit.getWorlds().isEmpty() ? "world" : Bukkit.getWorlds().get(0).getName();
        return new File(Bukkit.getWorldContainer(), name).isDirectory()
                || new File(Bukkit.getWorldContainer(), main + "/dimensions/minecraft/" + name + "/region").isDirectory();
    }

    @SuppressWarnings("removal")
    public void arenaRules(World w, long time) {
        rule(w, () -> GameRule.DO_MOB_SPAWNING, false);
        rule(w, () -> GameRule.DO_PATROL_SPAWNING, false);
        rule(w, () -> GameRule.DO_TRADER_SPAWNING, false);
        rule(w, () -> GameRule.DO_INSOMNIA, false);
        rule(w, () -> GameRule.DO_FIRE_TICK, false);
        rule(w, () -> GameRule.MOB_GRIEFING, false);
        rule(w, () -> GameRule.DO_WEATHER_CYCLE, false);
        rule(w, () -> GameRule.ANNOUNCE_ADVANCEMENTS, false);
        rule(w, () -> GameRule.RANDOM_TICK_SPEED, 0);
        if (time >= 0) {
            rule(w, () -> GameRule.DO_DAYLIGHT_CYCLE, false);
            w.setTime(time);
        }
        w.setStorm(false);
        w.setThundering(false);
        try { w.setDifficulty(Difficulty.NORMAL); } catch (RuntimeException ignored) { }
    }

    /** Game rules were renamed between versions: the constant is read inside the try, so a missing one is skipped. */
    @SuppressWarnings("removal")
    private <T> void rule(World w, java.util.function.Supplier<GameRule<T>> r, T value) {
        try { w.setGameRule(r.get(), value); }
        catch (Throwable t) { core.getLogger().fine("[PiWorlds] a game rule was not applied in " + w.getName() + ": " + t); }
    }

    private static void platform(World w) {
        for (int x = -2; x <= 2; x++)
            for (int z = -2; z <= 2; z++)
                w.getBlockAt(x, 64, z).setType(Material.SMOOTH_STONE, false);
        w.setSpawnLocation(0, 65, 0);
    }

    public void shutdown() {
        for (InstanceGrid g : grids.values()) g.shutdown();
        grids.clear();
        if (instance == this) instance = null;
    }
}
