package org.illustro.picore.model;

import org.bukkit.Location;
import org.illustro.picore.model.bb.KeyframeAnimator;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Named, reusable 3D model definition (transform tree + optional low-poly LOD tree). */
public final class Model {

    /**
     * What a compiled Blockbench animation is: its length in seconds, how it ends, whether it replaces lower layers
     * on the bones it animates ({@code override}) or adds to them, and its timeline events (seconds, script).
     */
    public record AnimInfo(String name, double length, KeyframeAnimator.LoopMode loop, boolean override,
                           List<AnimEvent> events) {
        public AnimInfo {
            events = events == null ? List.of() : List.copyOf(events);
        }
    }

    /** A timeline keyframe of an animation: {@code script} fires when the animation passes {@code time} seconds. */
    public record AnimEvent(double time, String script) { }

    private final String id;
    private final ModelNode root;
    private final ModelNode lodRoot;
    private final double defaultLodDistance;
    private Map<String, AnimInfo> animations = Map.of();
    private double[] hitbox;

    public Model(String id, ModelNode root) {
        this(id, root, null, 16.0);
    }

    public Model(String id, ModelNode root, ModelNode lodRoot, double defaultLodDistance) {
        this.id = id;
        this.root = root;
        this.lodRoot = lodRoot;
        this.defaultLodDistance = defaultLodDistance;
    }

    public String id() { return id; }
    public Model withId(String newId) {
        Model m = new Model(newId, root, lodRoot, defaultLodDistance);
        m.animations = animations;
        m.hitbox = hitbox;
        return m;
    }
    public boolean hasLod() { return lodRoot != null; }
    public ModelNode root() { return root; }
    public ModelNode lodRoot() { return lodRoot; }
    public double defaultLodDistance() { return defaultLodDistance; }

    /** Animation metadata by lower-case state name (empty for hand-built models). */
    public Map<String, AnimInfo> animations() { return animations; }

    public AnimInfo animation(String state) {
        return state == null ? null : animations.get(state.toLowerCase(java.util.Locale.ROOT));
    }

    public Model animations(Map<String, AnimInfo> byState) {
        this.animations = byState == null ? Map.of() : Collections.unmodifiableMap(byState);
        return this;
    }

    /** {width, height} in blocks from the model's {@code hitbox} bone, or null. */
    public double[] hitbox() { return hitbox == null ? null : hitbox.clone(); }

    public Model hitbox(double width, double height) {
        this.hitbox = new double[]{width, height};
        return this;
    }

    public RenderedModel render(Location origin) {
        return new RenderedModel(root, origin, 0);
    }

    public RenderedModel render(Location origin, float yawDeg) {
        return new RenderedModel(root, origin, yawDeg);
    }

    public RenderedModel renderLod(Location origin, float yawDeg) {
        return lodRoot != null ? new RenderedModel(lodRoot, origin, yawDeg) : null;
    }
}
