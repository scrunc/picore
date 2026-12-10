package org.illustro.picore.world;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;

/**
 * Copies of maps side by side in ONE world (the slot grid Morphic Games' VenueManager used for instanced templates,
 * made generic). Slot {@code i} is centred on ({@code (i % columns) * spacing}, {@code (i / columns) * spacing}).
 *
 * <p>A slot remembers which template (+ version) is placed in it, so a finished copy can stay in the world and be
 * reused by the next party that plays the same map: {@link #acquire} hands out such a copy first (the consumer
 * then only resets what changed), else an empty slot (the consumer pastes the map). {@link #release} with
 * {@code keepPlaced} leaves the copy for reuse. Busy slots keep their chunks loaded with a plugin chunk ticket.
 */
public final class InstanceGrid {

    /** One cell of the grid. {@link #placed} = a copy of {@link #template} at {@link #version} stands there. */
    public static final class Slot {
        private final InstanceGrid grid;
        private final int index;
        private String template;
        private String version;
        private boolean placed;
        private boolean busy;
        private boolean reused;
        private int sizeX, sizeZ;

        Slot(InstanceGrid grid, int index) {
            this.grid = grid;
            this.index = index;
        }

        public int index() { return index; }
        public String template() { return template; }
        public String version() { return version; }
        public boolean placed() { return placed; }
        public boolean busy() { return busy; }
        /** This acquire got an already placed copy of the same template + version (reset it, don't paste). */
        public boolean reused() { return reused; }
        public World world() { return Bukkit.getWorld(grid.world); }

        /** Centre of the slot at {@code y}. */
        public Location centre(double y) {
            return new Location(world(), grid.centreX(index) + 0.5, y, grid.centreZ(index) + 0.5);
        }

        /** The block offset to add to template coordinates (template box centred on the slot). */
        public int dx(int templateMinX, int templateSizeX) { return grid.centreX(index) - (templateMinX + templateSizeX / 2); }
        public int dz(int templateMinZ, int templateSizeZ) { return grid.centreZ(index) - (templateMinZ + templateSizeZ / 2); }

        /** The consumer pasted the template here (call after the paste finished). */
        public void markPlaced() {
            placed = true;
            grid.save();
        }
    }

    final Plugin owner;
    final String world;
    final int spacing, columns, maxSlots;
    private final TreeMap<Integer, Slot> slots = new TreeMap<>();
    private final File file;

    InstanceGrid(Plugin owner, String world, int spacing, int columns, int maxSlots) {
        this.owner = owner;
        this.world = world;
        this.spacing = spacing;
        this.columns = columns;
        this.maxSlots = maxSlots;
        this.file = new File(owner.getDataFolder(), "instances/" + world + ".yml");
        load();
    }

    int centreX(int i) { return (i % columns) * spacing; }
    int centreZ(int i) { return (i / columns) * spacing; }

    public String world() { return world; }
    public int spacing() { return spacing; }

    public synchronized Collection<Slot> slots() { return Collections.unmodifiableCollection(new ArrayList<>(slots.values())); }

    /**
     * A slot for a {@code sizeX} x {@code sizeZ} copy of {@code template}: a free slot already holding that template
     * at {@code version} ({@link Slot#reused()} true), else the first free slot (an empty one before one holding
     * another map). Null when the map is wider than a slot or the grid is full. Slot 0 (the world's spawn) is never
     * used.
     */
    public synchronized Slot acquire(String template, String version, int sizeX, int sizeZ) {
        if (Math.max(sizeX, sizeZ) > spacing - 32) {
            owner.getLogger().warning("[PiWorlds] " + template + " (" + sizeX + "x" + sizeZ + ") is wider than the slot spacing "
                    + spacing + " of " + world + ".");
            return null;
        }
        Slot pick = null;
        for (Slot s : slots.values()) {
            if (!s.busy && s.placed && template.equals(s.template) && java.util.Objects.equals(version, s.version)) { pick = s; break; }
        }
        boolean reuse = pick != null;
        if (pick == null) {
            for (int i = 1; i <= maxSlots; i++) {
                Slot s = slots.get(i);
                if (s == null) { pick = new Slot(this, i); slots.put(i, pick); break; }
            }
        }
        if (pick == null) {   // every slot holds something: take a free one holding another map (it gets pasted over)
            for (Slot s : slots.values()) if (!s.busy) { pick = s; break; }
        }
        if (pick == null) return null;
        pick.busy = true;
        pick.reused = reuse;
        if (!reuse) {
            pick.placed = false;
            pick.template = template;
            pick.version = version;
        }
        pick.sizeX = sizeX;
        pick.sizeZ = sizeZ;
        ticket(pick, true);
        save();
        return pick;
    }

    /** Gives the slot back. {@code keepPlaced}: its copy stays for the next acquire of the same template. */
    public synchronized void release(Slot s, boolean keepPlaced) {
        if (s == null || !s.busy) return;
        ticket(s, false);
        s.busy = false;
        s.reused = false;
        if (!keepPlaced) s.placed = false;
        save();
    }

    /** Busy slots get a plugin chunk ticket on every chunk of their footprint (mobs in far rooms keep ticking). */
    private void ticket(Slot s, boolean add) {
        World w = s.world();
        if (w == null || s.sizeX <= 0) return;
        int cx0 = (centreX(s.index) - s.sizeX / 2 - 8) >> 4, cx1 = (centreX(s.index) + s.sizeX / 2 + 8) >> 4;
        int cz0 = (centreZ(s.index) - s.sizeZ / 2 - 8) >> 4, cz1 = (centreZ(s.index) + s.sizeZ / 2 + 8) >> 4;
        for (int x = cx0; x <= cx1; x++) {
            for (int z = cz0; z <= cz1; z++) {
                if (add) {
                    Chunk c = w.getChunkAt(x, z);
                    c.addPluginChunkTicket(owner);
                } else if (w.isChunkLoaded(x, z)) {
                    w.getChunkAt(x, z).removePluginChunkTicket(owner);
                }
            }
        }
    }

    private void load() {
        if (!file.isFile()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sec = y.getConfigurationSection("slots");
        if (sec == null) return;
        for (String k : sec.getKeys(false)) {
            try {
                int i = Integer.parseInt(k);
                Slot s = new Slot(this, i);
                s.template = sec.getString(k + ".template");
                s.version = sec.getString(k + ".version");
                s.placed = sec.getBoolean(k + ".placed");
                s.busy = false;                 // nothing is busy after a restart (runs don't survive one)
                slots.put(i, s);
            } catch (NumberFormatException ignored) { }
        }
    }

    synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Slot s : slots.values()) {
            String p = "slots." + s.index;
            y.set(p + ".template", s.template);
            y.set(p + ".version", s.version);
            y.set(p + ".placed", s.placed);
        }
        try {
            file.getParentFile().mkdirs();
            File tmp = new File(file.getPath() + ".tmp");
            y.save(tmp);
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            owner.getLogger().warning("[PiWorlds] could not save " + file + ": " + e);
        }
    }

    /** Busy slots of a crashed run are free again; their copies stay placed (dirty) - consumers reset on reuse. */
    void shutdown() {
        List<Slot> busy = new ArrayList<>();
        synchronized (this) { for (Slot s : slots.values()) if (s.busy) busy.add(s); }
        for (Slot s : busy) release(s, true);
    }
}
