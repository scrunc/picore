package org.illustro.picore.skills;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.illustro.picore.model.ModelInstance;

import java.util.HashMap;
import java.util.Map;

/**
 * One entity using a kit in a session. Deliberately small: declared vars are a {@code double[]} and cooldowns a
 * {@code long[]}, both indexed by what the kit compiled - no per-player maps for the hot state.
 */
public final class Caster {

    final SkillSession session;
    final LivingEntity entity;
    final Kit kit;
    final double[] vars;
    final long[] readyAt;
    final long[] cdLength;
    String feed;
    double dealt;
    boolean skinned;
    Map<String, ModelInstance> attached;   // named attached models (lazily created)
    ModelInstance body;                     // the caster's own body model (modelled mobs) - bone.<name> locations
    float bodyYaw = Float.NaN;              // facing of that body (NaN = use the entity's)

    Caster(SkillSession session, LivingEntity entity, Kit kit) {
        this.session = session;
        this.entity = entity;
        this.kit = kit;
        this.vars = kit.varDefaults.clone();
        this.readyAt = new long[kit.skills.length];
        this.cdLength = new long[kit.skills.length];
        this.feed = kit.idleFeed;
    }

    public LivingEntity entity() { return entity; }

    /** The model that IS this caster (a modelled mob's body); {@code bone.<name>} locations read its bones. */
    public ModelInstance body() { return body; }
    public void body(ModelInstance model) { this.body = model; }

    /** The yaw the body model faces (a mob whose model turns on its own); NaN = the entity's own yaw. */
    public void bodyYaw(float yaw) { this.bodyYaw = yaw; }

    /** Where a bone of the body model is now, or the entity's location when there is no such bone / no body. */
    public org.bukkit.Location boneLocation(String bone) {
        if (body != null && !body.isDestroyed()) {
            org.bukkit.Location l = body.boneLocation(bone);
            if (l != null) return l;
        }
        return entity.getLocation();
    }

    /** Horizontal-ish direction the caster faces: its body model when it has one, else its look. */
    public org.bukkit.util.Vector facing() {
        if (!Float.isNaN(bodyYaw)) {
            double r = Math.toRadians(bodyYaw);
            return new org.bukkit.util.Vector(-Math.sin(r), 0, Math.cos(r));
        }
        return entity.getLocation().getDirection();
    }
    public Player player() { return entity instanceof Player p ? p : null; }
    public Kit kit() { return kit; }
    public double dealt() { return dealt; }

    /** Length of {@code skill}'s last cooldown in ticks (0 = never used / none). */
    public long cooldownLength(String skill) {
        int i = kit.skillIndex(skill);
        return i < 0 ? 0 : cdLength[i];
    }
    public String feed() { return feed; }
    public void feed(String text) { this.feed = text; }

    /** A declared var by name (0 for an unknown one). */
    public double var(String name) {
        int i = kit.varIndex(name);
        return i < 0 ? 0 : vars[i];
    }

    public void var(String name, double value) {
        int i = kit.varIndex(name);
        if (i >= 0) vars[i] = value;
    }

    /** Ticks until skill {@code id} is ready (0 = ready, -1 = unknown skill). */
    public long cooldownLeft(String id) {
        int i = kit.skillIndex(id);
        return i < 0 ? -1 : Math.max(0, readyAt[i] - session.now());
    }

    Map<String, ModelInstance> attached() {
        if (attached == null) attached = new HashMap<>(4);
        return attached;
    }
}
