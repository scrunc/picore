package org.illustro.picore.fx;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.Locale;

/**
 * Shader-drawn spell effects in the world (ADR 0132). PiCore only defines the contract; a plugin that owns the
 * shader pack (PixelUtilities, module {@code entrance}) registers the implementation with Bukkit's ServicesManager.
 * Without one, {@link #get()} returns null and callers draw particles instead (PiSkills does this for you).
 *
 * <p>Effects are short-lived and few: a client can draw at most 7 at once around it (shared with portal entrances),
 * so {@link #spawn} may return null, and a higher {@link Spec#priority()} may evict a lower one.
 */
public interface WorldFx {

    int BOLT = 0, BURST = 1, BEAM = 2, ARC = 3, NOVA = 4, PILLAR = 5, WALL = 6, DOME = 7,
            VORTEX = 8, SIGIL = 9, AURA = 10, RIFT = 11, CONE = 12, CRESCENT = 13, METEOR = 14, CLOUD = 15,
            SLASH = 16, FLARE = 17, SPEAR = 18, HALO = 19;

    /** Program names, index = program id. */
    List<String> PROGRAMS = List.of("bolt", "burst", "beam", "arc", "nova", "pillar", "wall", "dome",
            "vortex", "sigil", "aura", "rift", "cone", "crescent", "meteor", "cloud",
            "slash", "flare", "spear", "halo");

    /** Palette names, index = palette id. */
    List<String> PALETTES = List.of("fire", "frost", "arcane", "toxic", "holy", "shadow", "storm", "blood", "earth", "wind");

    /** Representative RGB per palette (particle fallbacks, UI accents). */
    int[] PALETTE_RGB = {0xFF6A1A, 0x6FC8FF, 0xB45CFF, 0x7EE02A, 0xFFE27A, 0x6B2A9A, 0x8FA8FF, 0xD11A2A, 0xC9944A, 0xB8FFF2};

    /**
     * What to draw. Which fields matter depends on the program:
     * <ul>
     *   <li>bolt, burst, dome: {@code at} = centre, {@code radius}</li>
     *   <li>beam, arc, cone, meteor: {@code at} = start, {@code to} = end, {@code radius} = thickness / mouth / head</li>
     *   <li>nova, sigil, cloud, crescent: {@code at} = centre on the ground (crescent: in the air), {@code radius}</li>
     *   <li>pillar, vortex, aura: {@code at} = bottom centre, {@code radius}, {@code height}</li>
     *   <li>wall, rift: {@code at} = bottom centre, {@code radius} = half width, {@code height}, {@code facing}</li>
     *   <li>slash: {@code at} = the swing's pivot (chest), {@code radius} = reach, {@code facing} = where it cuts,
     *       {@code height} = roll in degrees (0 = level, 180 = the other way round)</li>
     *   <li>flare: {@code at} = centre, {@code radius}; spear: {@code at} = tail, {@code to} = tip, {@code radius} =
     *       blade width; halo: {@code at} = centre on the ground, {@code radius}</li>
     * </ul>
     * {@code ticks} &lt;= 0 = until {@link Handle#remove()}. {@code follow}: the effect rides this entity (its feet =
     * {@code at}). {@code priority}: 0 ambient .. 3 ultimate.
     */
    record Spec(int program, int palette, Location at, Location to, double radius, double height, Vector facing,
                int ticks, Entity follow, int priority) {

        public static Spec of(int program, int palette, Location at, double radius, int ticks) {
            return new Spec(program, palette, at, null, radius, 0, null, ticks, null, 1);
        }

        public Spec to(Location end) { return new Spec(program, palette, at, end, radius, height, facing, ticks, follow, priority); }
        public Spec height(double h) { return new Spec(program, palette, at, to, radius, h, facing, ticks, follow, priority); }
        public Spec facing(Vector f) { return new Spec(program, palette, at, to, radius, height, f, ticks, follow, priority); }
        public Spec follow(Entity e) { return new Spec(program, palette, at, to, radius, height, facing, ticks, e, priority); }
        public Spec priority(int p) { return new Spec(program, palette, at, to, radius, height, facing, ticks, follow, p); }
    }

    /** A live effect. All methods are safe to call after it ended. Main thread only. */
    interface Handle {
        boolean alive();

        /** Moves a centred effect (bolt, burst, dome, …) or the bottom of a standing one (pillar, aura, …). */
        void move(Location at);

        /** Re-aims a two-point effect (beam, arc, cone, meteor). */
        void span(Location from, Location to);

        void remove();
    }

    /** Spawns an effect, or returns null when it can't be drawn right now (no free slot nearby). */
    Handle spawn(Spec spec);

    /** The registered implementation, or null. */
    static WorldFx get() {
        try {
            RegisteredServiceProvider<WorldFx> r = Bukkit.getServicesManager().getRegistration(WorldFx.class);
            return r == null ? null : r.getProvider();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static int program(String name) {
        return name == null ? -1 : PROGRAMS.indexOf(name.toLowerCase(Locale.ROOT));
    }

    static int palette(String name) {
        if (name == null) return -1;
        try {
            return Integer.parseInt(name);
        } catch (NumberFormatException e) {
            return PALETTES.indexOf(name.toLowerCase(Locale.ROOT));
        }
    }
}
