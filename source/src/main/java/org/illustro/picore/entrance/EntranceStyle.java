package org.illustro.picore.entrance;

import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.entity.Pose;

import java.util.List;

/**
 * Data-driven entrance style loaded from {@code plugins/PiCore/entrances/*.yml}.
 * Retains static {@link #values()}, {@link #byId(String)}, {@link #CLASSIC}, and {@link #CHAMPION}
 * accessors for source compatibility across plugins.
 */
public final class EntranceStyle {

    public static final EntranceStyle CLASSIC = new EntranceStyle(new EntranceDefinition(
            "classic", 0, "Classic", Material.IRON_SWORD, "Use the standard versus shot.",
            Color.WHITE, 0, false, false, false, 1, true,
            new EntranceDefinition.FighterSpec(0.0, EntranceDefinition.Vec3.ZERO, true, Pose.STANDING, -1, true, false, null, null),
            List.of(), List.of(), List.of(), List.of()));

    public static final EntranceStyle CHAMPION = new EntranceStyle(new EntranceDefinition(
            "champion", 70, "Champion's Entrance", Material.GOLDEN_CHESTPLATE,
            "Walk out beside a trophy you earned in a tournament.",
            Color.fromRGB(255, 216, 86), 0, false, false, true, 1, false,
            new EntranceDefinition.FighterSpec(0.25, new EntranceDefinition.Vec3(0, 0, -0.85), true, Pose.STANDING, -1, true, true,
                    new EntranceDefinition.MoveSpec(0.25, 0.75, 0, true), null),
            List.of(), List.of(), List.of(), List.of()));

    private volatile EntranceDefinition def;

    EntranceStyle(EntranceDefinition def) {
        this.def = def;
    }

    void update(EntranceDefinition def) {
        this.def = def;
    }

    EntranceDefinition definition() { return def; }

    public String id() { return def.id; }
    public String title() { return def.title; }
    public Material icon() { return def.icon; }
    public String description() { return def.description; }
    public Color color() { return def.color; }
    public int closeUpTicks() { return def.closeUpTicks; }
    public int duration() { return def.duration(); }
    public boolean legendary() { return def.legendary; }
    public boolean travelCosmetic() { return def.travelCosmetic; }
    public int order() { return def.order; }

    /** Compatibility alias for enum callers. */
    public String name() { return def.id; }

    public static EntranceStyle[] values() { return EntranceRegistry.get().values(); }

    public static EntranceStyle byId(String id) { return EntranceRegistry.get().byId(id); }

    @Override
    public String toString() { return def.id; }
}
