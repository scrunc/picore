package org.illustro.picore.mob;

import com.destroystokyo.paper.entity.ai.Goal;
import com.destroystokyo.paper.entity.ai.GoalKey;
import com.destroystokyo.paper.entity.ai.GoalType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The AI every modelled mob gets instead of its vanilla goals (a spider is passive by day, a husk burns ...): pick the
 * nearest player the session may hit, chase it, optionally swing a plain melee hit, wander when idle. Skills come
 * from the brain (PiMobService), not from here.
 */
final class MobAi {
    private MobAi() { }

    private static final GoalKey<Mob> TARGET = GoalKey.of(Mob.class, new NamespacedKey("picore", "mob_target"));
    private static final GoalKey<Mob> CHASE = GoalKey.of(Mob.class, new NamespacedKey("picore", "mob_chase"));
    private static final GoalKey<Mob> WANDER = GoalKey.of(Mob.class, new NamespacedKey("picore", "mob_wander"));

    static void install(ModeledMob m) {
        var goals = Bukkit.getMobGoals();
        goals.removeAllGoals(m.entity);
        goals.addGoal(m.entity, 1, new Target(m));
        goals.addGoal(m.entity, 2, new Chase(m));
        if (m.def.ai.wander()) goals.addGoal(m.entity, 5, new Wander(m));
    }

    /** Keeps {@code mob.getTarget()} on the nearest hittable player in aggro range. */
    private static final class Target implements Goal<Mob> {
        private final ModeledMob m;
        private int cooldown;

        Target(ModeledMob m) { this.m = m; }

        @Override public boolean shouldActivate() { return true; }
        @Override public boolean shouldStayActive() { return true; }

        @Override
        public void tick() {
            if (--cooldown > 0) return;
            cooldown = 10;
            Mob e = m.entity;
            LivingEntity cur = e.getTarget();
            double aggro = m.def.ai.aggro();
            if (cur != null && valid(cur) && cur.getWorld() == e.getWorld()
                    && cur.getLocation().distanceSquared(e.getLocation()) <= aggro * aggro * 1.44) return;
            Player best = null;
            double bestSq = aggro * aggro;
            for (Player p : e.getWorld().getPlayers()) {
                if (!valid(p)) continue;
                double d = p.getLocation().distanceSquared(e.getLocation());
                if (d > bestSq) continue;
                if (m.def.ai.lineOfSight() && !e.hasLineOfSight(p)) continue;
                best = p;
                bestSq = d;
            }
            e.setTarget(best);
        }

        private boolean valid(LivingEntity t) {
            return m.service.canTarget(m, t);
        }

        @Override public GoalKey<Mob> getKey() { return TARGET; }
        @Override public EnumSet<GoalType> getTypes() { return EnumSet.of(GoalType.TARGET); }
    }

    /** Walks to the target (unless rooted / hidden) and hits it when the def has plain melee damage. */
    private static final class Chase implements Goal<Mob> {
        private final ModeledMob m;
        private int repath, swing;

        Chase(ModeledMob m) { this.m = m; }

        @Override public boolean shouldActivate() { return m.entity.getTarget() != null; }

        @Override public void stop() { m.entity.getPathfinder().stopPathfinding(); }

        @Override
        public void tick() {
            Mob e = m.entity;
            LivingEntity t = e.getTarget();
            if (t == null) return;
            if (!m.lockYaw) e.lookAt(t);
            if (m.speedMult <= 0.001 || m.isHidden()) {
                e.getPathfinder().stopPathfinding();
            } else if (--repath <= 0) {
                repath = 8;
                e.getPathfinder().moveTo(t, 1.0);
            }
            if (swing > 0) swing--;
            if (m.def.damage > 0 && swing <= 0 && !m.isHidden()
                    && t.getLocation().distanceSquared(e.getLocation()) <= m.def.ai.meleeReach() * m.def.ai.meleeReach()) {
                swing = m.def.ai.meleeEvery();
                e.attack(t);
            }
        }

        @Override public GoalKey<Mob> getKey() { return CHASE; }
        @Override public EnumSet<GoalType> getTypes() { return EnumSet.of(GoalType.MOVE, GoalType.LOOK); }
    }

    /** Short random strolls while it has no target. */
    private static final class Wander implements Goal<Mob> {
        private final ModeledMob m;
        private int wait = 40;

        Wander(ModeledMob m) { this.m = m; }

        @Override public boolean shouldActivate() {
            if (m.entity.getTarget() != null || m.speedMult <= 0.001 || m.isHidden()) return false;
            return --wait <= 0;
        }

        @Override public boolean shouldStayActive() {
            return m.entity.getTarget() == null && m.entity.getPathfinder().hasPath();
        }

        @Override
        public void start() {
            wait = 60 + ThreadLocalRandom.current().nextInt(100);
            Location l = m.entity.getLocation();
            ThreadLocalRandom r = ThreadLocalRandom.current();
            m.entity.getPathfinder().moveTo(l.clone().add(r.nextDouble(-6, 6), 0, r.nextDouble(-6, 6)), 0.6);
        }

        @Override public GoalKey<Mob> getKey() { return WANDER; }
        @Override public EnumSet<GoalType> getTypes() { return EnumSet.of(GoalType.MOVE); }
    }
}
