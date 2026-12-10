package org.illustro.picore.model.anim;

import org.bukkit.inventory.ItemStack;

import java.util.Collections;
import java.util.Map;

/**
 * Inputs an {@link AnimationFunction}, {@link ContentSwap}, or {@link FxEmitter} reads each frame.
 */
public final class DriverContext {

    public final double clock;
    public final double stateTime;
    public final double progress;
    public final String state;
    public final int tier;
    public final double fuel;
    public final double level;
    public final double tierLevel;
    public final double dt;
    public final Map<String, ItemStack> bindings;

    /**
     * Layered animation (PiCore 1.11): when set, these states play at once, lowest first, instead of the single
     * {@link #state}. An {@code override} layer replaces what lower layers did to the bones it animates.
     */
    public AnimLayer[] layers;
    /** Bone names hidden with their whole subtree (part visibility). */
    public java.util.Set<String> hidden;
    /** Head look relative to the body, degrees: applied to top-level {@code h_} bones (ModelEngine convention). */
    public float headYaw, headPitch;

    /** One playing animation state: its own clock, blend weight (lerp in/out) and override flag. */
    public record AnimLayer(String state, double time, float weight, boolean override) { }

    public DriverContext(double clock, double progress, String state, int tier, double fuel,
                         double level, double tierLevel, double dt, Map<String, ItemStack> bindings) {
        this(clock, clock, progress, state, tier, fuel, level, tierLevel, dt, bindings);
    }

    public DriverContext(double clock, double stateTime, double progress, String state, int tier, double fuel,
                         double level, double tierLevel, double dt, Map<String, ItemStack> bindings) {
        this.clock = clock;
        this.stateTime = stateTime;
        this.progress = progress;
        this.state = state == null ? "IDLE" : state;
        this.tier = tier;
        this.fuel = fuel;
        this.level = level;
        this.tierLevel = tierLevel;
        this.dt = dt;
        this.bindings = bindings == null ? Collections.emptyMap() : bindings;
    }

    public ItemStack binding(String key) {
        return key == null ? null : bindings.get(key);
    }

    public static DriverContext idle(double clock) {
        return idle(clock, 0.1);
    }

    public static DriverContext idle(double clock, double dt) {
        return new DriverContext(clock, 0.0, "IDLE", 1, 0.0, 0.0, 0.0, dt, Collections.emptyMap());
    }

    public static DriverContext of(double clock, double dt, String state, double progress, double level,
                                   int tier, double tierLevel, ItemStack inputItem, ItemStack outputItem) {
        java.util.Map<String, ItemStack> map = new java.util.HashMap<>(2);
        if (inputItem != null) map.put("input", inputItem);
        if (outputItem != null) map.put("output", outputItem);
        return new DriverContext(clock, progress, state, tier, 0.0, level, tierLevel, dt, map);
    }
}
