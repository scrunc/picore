package org.illustro.picore.skills;

import org.bukkit.Location;
import org.bukkit.entity.LivingEntity;

/**
 * The state one running skill carries: who cast it, the current target and point, the loop index. Forked (copied)
 * when a branch runs on its own - a handful of fields, no collections unless a skill saves named points.
 */
public final class Ctx {

    final Caster caster;
    final Skill skill;
    LivingEntity target;
    Location point;       // where the last ray / projectile / area landed
    Location origin;      // where a shot started (damage falls off from here)
    int index;            // repeat iteration
    double amount;        // damage of the hit that triggered on-hit steps
    Location[] saved;     // named points (compiled to slots per kit), lazily created
    java.util.Set<String> hits;   // "key|uuid" of unique area hits - shared by every fork of one cast
    private long nearAt = Long.MIN_VALUE;
    private LivingEntity near;

    Ctx(Caster caster, Skill skill) {
        this.caster = caster;
        this.skill = skill;
    }

    Ctx fork() {
        Ctx c = new Ctx(caster, skill);
        c.target = target;
        c.point = point == null ? null : point.clone();
        c.origin = origin == null ? null : origin.clone();
        c.index = index;
        c.amount = amount;
        c.saved = saved == null ? null : saved.clone();
        if (hits == null) hits = new java.util.HashSet<>(4);
        c.hits = hits;
        return c;
    }

    /** True the first time {@code e} is hit under {@code key} in this cast (area {@code unique:}). */
    boolean firstHit(String key, org.bukkit.entity.Entity e) {
        if (hits == null) hits = new java.util.HashSet<>(4);
        return hits.add(key + "|" + e.getUniqueId());
    }

    public Location point() { return point == null ? null : point.clone(); }
    public void point(Location l) { this.point = l == null ? null : l.clone(); }
    public void target(LivingEntity t) { this.target = t; }
    public int index() { return index; }
    public Ctx forkCtx() { return fork(); }

    public Caster caster() { return caster; }
    public LivingEntity target() { return target; }
    public long now() { return caster.session.now(); }

    /** The nearest hittable entity within the kit's {@code near-range} (cached for the tick). */
    LivingEntity near() {
        long t = now();
        if (nearAt != t) {
            nearAt = t;
            near = caster.session.nearest(caster, caster.entity.getLocation(), caster.kit.nearRange);
        }
        return near;
    }

    void save(int slot, Location loc) {
        if (saved == null) saved = new Location[caster.kit.pointSlots()];
        if (slot < saved.length) saved[slot] = loc == null ? null : loc.clone();
    }

    Location saved(int slot) { return saved == null || slot >= saved.length ? null : saved[slot]; }
}
