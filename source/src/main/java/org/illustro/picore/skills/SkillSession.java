package org.illustro.picore.skills;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.illustro.picore.PiCore;
import org.illustro.picore.fx.WorldFx;
import org.illustro.picore.model.MTransform;
import org.illustro.picore.model.Model;
import org.illustro.picore.model.ModelInstance;
import org.illustro.picore.model.PiModels;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * A group of casters sharing {@link SkillHooks} - one match, one dungeon run. Owns every running step, projectile,
 * model, status and HUD of its casters and frees all of it on {@link #close()}. Driven by PiSkills' single tick task.
 */
public final class SkillSession {

    /** Item tag: {@code <kit>:<item tag>} on every item a kit hands out. */
    public static final NamespacedKey ITEM_KEY = new NamespacedKey("picore", "skill_item");

    /** A parked step list: resume {@code steps} at {@code pc}, then continue with {@code next}. */
    private static final class Frame {
        final Step[] steps;
        final int pc;
        Frame next;

        Frame(Step[] steps, int pc) { this.steps = steps; this.pc = pc; }
    }

    private record Pending(long at, Ctx ctx, Frame frame) { }

    private Frame parkedTail;   // tail of the frame chain the last PARKED result built

    private static final class Timed {
        final ModelInstance mi;
        final long until;
        final LivingEntity follow;
        final Vector offset;
        final Caster attachedTo;
        final String attachName;
        long born;
        int[] seqAt;
        String[] seqState;
        int seqIdx;

        Timed(ModelInstance mi, long until, LivingEntity follow, Vector offset, Caster attachedTo, String attachName) {
            this.mi = mi;
            this.until = until;
            this.follow = follow;
            this.offset = offset;
            this.attachedTo = attachedTo;
            this.attachName = attachName;
        }
    }

    private static final class Proj {
        final Ctx ctx;
        final Location pos, origin;
        final Vector step;
        final double maxSq, radius;
        final ModelInstance mi;
        final Particle trail;
        final Step[] onHit, onBlock, onImpact;
        WorldFx.Handle fx;          // shader effect riding the projectile (null = none / no slot)
        int fxProg = -1;
        double fxLength;
        int fxPalette;
        double gravity;             // blocks/tick^2 pulled off step.y each tick

        Proj(Ctx ctx, Location start, Vector dir, double speed, double range, double radius, ModelInstance mi, Particle trail,
             Step[] onHit, Step[] onBlock, Step[] onImpact) {
            this.ctx = ctx;
            this.pos = start.clone();
            this.origin = start.clone();
            this.step = dir.clone().normalize().multiply(speed);
            this.maxSq = range * range;
            this.radius = radius;
            this.mi = mi;
            this.trail = trail;
            this.onHit = onHit;
            this.onBlock = onBlock;
            this.onImpact = onImpact;
        }
    }

    private static final class StatusInst {
        final Caster source;
        final LivingEntity victim;
        final Kit.StatusSpec spec;
        long until, next;
        ModelInstance vfx;

        StatusInst(Caster source, LivingEntity victim, Kit.StatusSpec spec) {
            this.source = source;
            this.victim = victim;
            this.spec = spec;
        }
    }

    final PiSkillsService service;
    final Plugin owner;
    final SkillHooks hooks;
    private final Map<UUID, Caster> casters = new HashMap<>();
    private final Map<String, Integer> kitUse = new HashMap<>();
    private final PriorityQueue<Pending> pending = new PriorityQueue<>((a, b) -> Long.compare(a.at, b.at));
    private final List<Timed> timed = new ArrayList<>();
    private final List<Proj> projectiles = new ArrayList<>();
    private final List<StatusInst> statuses = new ArrayList<>();
    private final Map<UUID, BossBar> huds = new HashMap<>();
    private long tick;
    private boolean closed;

    SkillSession(PiSkillsService service, Plugin owner, SkillHooks hooks) {
        this.service = service;
        this.owner = owner;
        this.hooks = hooks;
    }

    // ------------------------------------------------------------------ public API

    /** Session clock in ticks (starts at 0 when the session opens). */
    public long now() { return tick; }

    public boolean isClosed() { return closed; }

    /** The hooks this session was opened with (who may hit whom, damage, pack checks). */
    public SkillHooks hooks() { return hooks; }

    /**
     * Gives {@code entity} kit {@code kitId} (leases it - parsed now if it wasn't loaded). Players get the kit's items
     * and HUD. Returns null when the kit doesn't exist. Calling it again for the same entity swaps the kit.
     */
    public Caster add(LivingEntity entity, String kitId) {
        if (closed) return null;
        Caster old = casters.get(entity.getUniqueId());
        if (old != null) remove(entity);
        Kit kit = service.lease(kitId);
        if (kit == null) return null;
        kitUse.merge(kit.id, 1, Integer::sum);
        Caster c = new Caster(this, entity, kit);
        casters.put(entity.getUniqueId(), c);
        if (kit.health > 0) setMaxHealth(entity, kit.health);
        if (entity instanceof Player p) {
            refresh(p);
        }
        return c;
    }

    /** Takes the kit off {@code entity}: HUD, attached models and pending steps go; items stay (the consumer clears). */
    public void remove(LivingEntity entity) {
        Caster c = casters.remove(entity.getUniqueId());
        if (c == null) return;
        if (entity instanceof Player p) hideHud(p);
        if (c.kit.health > 0) setMaxHealth(entity, 0);
        if (c.attached != null) {
            for (ModelInstance mi : c.attached.values()) destroy(mi);
            c.attached.clear();
        }
        statuses.removeIf(s -> {
            if (s.source == c || s.victim == entity) { destroy(s.vfx); return true; }
            return false;
        });
        fxDrop(c);
        releaseKit(c.kit);
    }

    public Caster caster(Entity e) { return e == null ? null : casters.get(e.getUniqueId()); }

    /** Health key for the kit's {@code health:} modifier. */
    private static final NamespacedKey HEALTH_KEY = new NamespacedKey("picore", "skill_health");

    /** {@code max > 0}: max health becomes {@code max} (fully healed); 0 = modifier removed. */
    private static void setMaxHealth(LivingEntity e, double max) {
        var attr = e.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        if (attr == null) return;
        for (var mod : new ArrayList<>(attr.getModifiers())) if (HEALTH_KEY.equals(mod.getKey())) attr.removeModifier(mod);
        if (max > 0) {
            double add = max - attr.getValue();
            if (add != 0) attr.addModifier(new org.bukkit.attribute.AttributeModifier(HEALTH_KEY, add,
                    org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER));
            e.setHealth(attr.getValue());
        } else if (e.getHealth() > attr.getValue()) {
            e.setHealth(attr.getValue());
        }
    }

    /** Whether incoming damage of this cause must be cancelled for {@code e} (dash i-frames, no fall damage). */
    boolean shielded(Entity e, org.bukkit.event.entity.EntityDamageEvent.DamageCause cause) {
        Caster c = casters.get(e.getUniqueId());
        if (c == null) return false;
        if (cause == org.bukkit.event.entity.EntityDamageEvent.DamageCause.VOID) return false;
        if (c.vars[c.kit.invulnVar] > tick) return true;
        return cause == org.bukkit.event.entity.EntityDamageEvent.DamageCause.FALL && c.vars[c.kit.nofallVar] > tick;
    }

    /** Re-gives the kit's items for this player's pack state (skinned or plain) and refreshes the HUD. */
    public void refresh(Player p) {
        Caster c = casters.get(p.getUniqueId());
        if (c == null) return;
        c.skinned = hooks.hasPack(p, c.kit);
        giveItems(c, p);
        hud(c);
    }

    /**
     * A click / F / Q from a player. Returns true when the kit used it (cancel the event). Left / right fall back
     * to the {@code cast:} of the item in hand when the kit binds nothing to them.
     */
    public boolean input(Player p, Kit.Input in) {
        Caster c = casters.get(p.getUniqueId());
        if (c == null) return false;
        int si = c.kit.bindings[in.ordinal()];
        if (si < 0 && (in == Kit.Input.SHIFT_LEFT || in == Kit.Input.SHIFT_RIGHT))
            si = c.kit.bindings[(in == Kit.Input.SHIFT_LEFT ? Kit.Input.LEFT : Kit.Input.RIGHT).ordinal()];
        String tag = itemTag(p.getInventory().getItemInMainHand());
        boolean kitItem = tag != null && tag.startsWith(c.kit.id + ":");
        if (kitItem && (in == Kit.Input.LEFT || in == Kit.Input.RIGHT || in == Kit.Input.SHIFT_LEFT || in == Kit.Input.SHIFT_RIGHT)) {
            Kit.ItemSpec spec = c.kit.itemAt(p.getInventory().getHeldItemSlot());
            if (spec != null && spec.cast() >= 0 && spec.slot() != c.kit.heldSlot) si = spec.cast();
        }
        if (si < 0) return kitItem;
        cast(c, si);
        if (c.kit.lockHotbar && p.getInventory().getHeldItemSlot() != c.kit.heldSlot) p.getInventory().setHeldItemSlot(c.kit.heldSlot);
        return true;
    }

    /**
     * A hotbar key / scroll to slot {@code to}. With {@code lock-hotbar} the held slot never changes: the item in
     * {@code to} is cast instead. Returns true to cancel the slot change.
     */
    public boolean hotbar(Player p, int to) {
        Caster c = casters.get(p.getUniqueId());
        if (c == null || !c.kit.lockHotbar || to == c.kit.heldSlot) return false;
        String held = itemTag(p.getInventory().getItem(c.kit.heldSlot));
        if (held == null || !held.startsWith(c.kit.id + ":")) return false;   // kit not laid out: leave them be
        Kit.ItemSpec spec = c.kit.itemAt(to);
        if (spec != null && spec.cast() >= 0) cast(c, spec.cast());
        if (p.getInventory().getHeldItemSlot() != c.kit.heldSlot) p.getInventory().setHeldItemSlot(c.kit.heldSlot);
        return true;
    }

    /** Casts skill {@code id} for this caster, honouring lock, cooldown and {@code requires}. */
    public boolean cast(Caster c, String id) {
        int si = c.kit.skillIndex(id);
        return si >= 0 && cast(c, si);
    }

    /** A mob caster starts each skill aimed at whatever its AI targets (players: none until a target step). */
    private static LivingEntity defaultTarget(Caster c) {
        if (c.entity instanceof org.bukkit.entity.Mob mob) {
            LivingEntity t = mob.getTarget();
            if (t != null && t.isValid() && !t.isDead() && t.getWorld() == mob.getWorld()) return t;
        }
        return null;
    }

    /**
     * Runs skill {@code id}'s steps now, skipping lock, cooldown and {@code requires} (animation timeline events,
     * spawn/death hooks). Returns false for an unknown skill.
     */
    public boolean trigger(Caster c, String id) {
        if (c == null || closed) return false;
        int si = c.kit.skillIndex(id);
        if (si < 0) return false;
        Ctx ctx = new Ctx(c, c.kit.skills[si]);
        ctx.target = defaultTarget(c);
        exec(ctx, c.kit.skills[si].steps, 0);
        return true;
    }

    /** Runs a compiled step list in this session (registered steps that carry nested steps). */
    public int run(Ctx c, Step[] steps) { return exec(c, steps, 0); }

    /** Every caster of the session. */
    public java.util.Collection<Caster> casters() { return java.util.Collections.unmodifiableCollection(casters.values()); }

    /** Hit-points of damage the last {@link SkillHooks#damage} call was asked to deal, or null outside one. */
    public Double damageInFlight() { return inFlight; }

    /** Frees everything and returns the kit leases. Idempotent. */
    public void close() {
        if (closed) return;
        for (Caster c : new ArrayList<>(casters.values())) remove(c.entity);
        for (Timed t : timed) destroy(t.mi);
        timed.clear();
        for (Proj pr : projectiles) {
            destroy(pr.mi);
            if (pr.fx != null) pr.fx.remove();
        }
        projectiles.clear();
        fxDrop(null);
        tickBlocks(true);
        for (StatusInst s : statuses) destroy(s.vfx);
        statuses.clear();
        pending.clear();
        closed = true;
        service.closed(this);
    }

    // ------------------------------------------------------------------ casting

    private boolean cast(Caster c, int si) {
        Skill sk = c.kit.skills[si];
        if (!hooks.active(c.entity)) return false;
        if (!sk.ignoreLock && c.vars[c.kit.castVar] > tick) return false;
        if (tick < c.readyAt[si]) {
            actionBar(c, sk.name + " &7ready in &f" + String.format(Locale.ROOT, "%.1fs", (c.readyAt[si] - tick) / 20.0));
            return false;
        }
        Ctx ctx = new Ctx(c, sk);
        ctx.target = defaultTarget(c);
        if (sk.requires != null && !sk.requires.test(ctx)) return false;
        long cd = (long) Math.max(0, sk.cooldown.eval(ctx));
        if (cd > 0) setCooldown(c, si, cd);
        if (sk.castFeed != null) c.feed = sk.castFeed.render(ctx);
        exec(ctx, sk.steps, 0);
        hud(c);
        return true;
    }

    /** Passive auto-cast: no lock / cooldown message, no feed change, still honours cooldown + requires. */
    private void passive(Caster c, int si) {
        Skill sk = c.kit.skills[si];
        if (tick < c.readyAt[si]) return;
        Ctx ctx = new Ctx(c, sk);
        ctx.target = defaultTarget(c);
        if (sk.requires != null && !sk.requires.test(ctx)) return;
        long cd = (long) Math.max(0, sk.cooldown.eval(ctx));
        if (cd > 0) setCooldown(c, si, cd);
        exec(ctx, sk.steps, 0);
    }

    void setCooldown(Caster c, int si, long ticks) {
        c.readyAt[si] = tick + ticks;
        c.cdLength[si] = ticks;
        if (ticks > 0 && c.entity instanceof Player p) {
            for (Kit.ItemSpec spec : c.kit.items) {
                if (spec.cast() == si && spec.slot() != c.kit.heldSlot) p.setCooldown(spec.material(), (int) ticks);
            }
        }
    }

    /**
     * Runs steps from {@code pc}. A wait parks the rest in the queue and returns {@link Step#PARKED}; a nested
     * branch that parked makes this list's remaining steps its continuation (so {@code if}/{@code switch} branches
     * with waits run in order). Returns {@link Step#STOP} when a step stopped the skill.
     */
    int exec(Ctx c, Step[] steps, int pc) {
        for (int i = pc; i < steps.length; i++) {
            int r = steps[i].run(c, this);
            if (r == Step.STOP) return Step.STOP;
            if (r == Step.PARKED) {
                if (i + 1 < steps.length && parkedTail != null) {
                    Frame rest = new Frame(steps, i + 1);
                    parkedTail.next = rest;
                    parkedTail = rest;
                }
                return Step.PARKED;
            }
            if (r > 0) {
                Frame f = new Frame(steps, i + 1);
                pending.add(new Pending(tick + r, c, f));
                parkedTail = f;
                return Step.PARKED;
            }
        }
        return Step.NEXT;
    }

    /** Runs {@code steps} on their own after {@code delay} ticks (repeat iterations). */
    void schedule(Ctx c, Step[] steps, int pc, long delay) {
        if (pc >= steps.length) return;
        pending.add(new Pending(tick + Math.max(1, delay), c, new Frame(steps, pc)));
    }

    private void resume(Ctx c, Frame f) {
        while (f != null) {
            int r = exec(c, f.steps, f.pc);
            if (r == Step.STOP) return;
            if (r == Step.PARKED) {
                if (parkedTail != null) parkedTail.next = f.next;
                return;
            }
            f = f.next;
        }
    }

    // ------------------------------------------------------------------ tick

    void tick() {
        if (closed) return;
        tick++;
        while (!pending.isEmpty() && pending.peek().at <= tick) {
            Pending p = pending.poll();
            Caster c = p.ctx.caster;
            if (casters.get(c.entity.getUniqueId()) != c || !hooks.active(c.entity)) continue;
            resume(p.ctx, p.frame);
        }
        tickProjectiles();
        if (!fxLive.isEmpty() && tick % 20 == 0) fxLive.removeIf(r -> !r.handle.alive());
        tickBlocks(false);
        tickTimed();
        tickStatuses();
        for (Caster c : new ArrayList<>(casters.values())) {
            int[] ps = c.kit.passiveSkill;
            for (int i = 0; i < ps.length; i++) {
                if (ps[i] >= 0 && tick % c.kit.passiveEvery[i] == 0 && hooks.active(c.entity)) passive(c, ps[i]);
            }
            if (c.entity instanceof Player && c.kit.hud != null && tick % c.kit.hud.every == 0) hud(c);
        }
    }

    private void tickProjectiles() {
        if (projectiles.isEmpty()) return;
        Iterator<Proj> it = projectiles.iterator();
        List<Runnable> later = null;
        while (it.hasNext()) {
            Proj pr = it.next();
            Caster c = pr.ctx.caster;
            if (!c.entity.isValid() || pr.pos.distanceSquared(pr.origin) > pr.maxSq) {
                destroy(pr.mi);
                if (pr.fx != null) pr.fx.remove();
                it.remove();
                continue;
            }
            double len = pr.step.length();
            RayTraceResult r = pr.pos.getWorld().rayTrace(pr.pos, pr.step, len, FluidCollisionMode.NEVER, true, pr.radius,
                    e -> e != c.entity && e instanceof LivingEntity le && canHit(c, le));
            if (r != null) {
                Ctx f = pr.ctx.fork();
                f.origin = pr.origin.clone();
                f.point = r.getHitPosition().toLocation(pr.pos.getWorld());
                f.target = r.getHitEntity() instanceof LivingEntity le ? le : null;
                destroy(pr.mi);
                if (pr.fx != null) pr.fx.remove();
                it.remove();
                if (later == null) later = new ArrayList<>();
                later.add(() -> {
                    if (f.target != null) exec(f, pr.onHit, 0);
                    else exec(f, pr.onBlock, 0);
                    exec(f.fork(), pr.onImpact, 0);
                });
                continue;
            }
            pr.pos.add(pr.step);
            if (pr.gravity > 0) pr.step.setY(pr.step.getY() - pr.gravity);
            if (pr.fx != null && pr.fx.alive()) {
                if (twoPoint(pr.fxProg)) pr.fx.span(pr.pos.clone().subtract(pr.step.clone().normalize().multiply(pr.fxLength)), pr.pos);
                else pr.fx.move(pr.pos);
            } else if (pr.fxProg >= 0) {
                FxFallback.trail(pr.pos, pr.fxPalette);
            }
            if (pr.mi != null && !pr.mi.isDestroyed()) pr.mi.moveTo(pr.pos);
            else if (pr.trail != null) pr.pos.getWorld().spawnParticle(pr.trail, pr.pos, 1, 0, 0, 0, 0);
        }
        if (later != null) for (Runnable r : later) r.run();   // steps may add projectiles; not while iterating
    }

    private void tickTimed() {
        if (timed.isEmpty()) return;
        Iterator<Timed> it = timed.iterator();
        while (it.hasNext()) {
            Timed t = it.next();
            if (tick >= t.until || t.mi.isDestroyed()) {
                destroy(t.mi);
                if (t.attachedTo != null && t.attachedTo.attached != null) t.attachedTo.attached.remove(t.attachName, t.mi);
                it.remove();
            } else {
                if (t.follow != null && t.follow.isValid()) t.mi.moveTo(t.follow.getLocation().add(t.offset));
                while (t.seqAt != null && t.seqIdx < t.seqAt.length && tick - t.born >= t.seqAt[t.seqIdx]) {
                    t.mi.restartState(t.seqState[t.seqIdx++]);
                }
            }
        }
    }

    private void tickStatuses() {
        if (statuses.isEmpty()) return;
        List<StatusInst> due = null;
        Iterator<StatusInst> it = statuses.iterator();
        while (it.hasNext()) {
            StatusInst s = it.next();
            if (tick >= s.until || !s.victim.isValid() || s.victim.isDead()) {
                destroy(s.vfx);
                it.remove();
                continue;
            }
            if (s.vfx != null && !s.vfx.isDestroyed()) s.vfx.moveTo(s.victim.getLocation().add(0, s.spec.offsetY(), 0));
            if (tick >= s.next) {
                s.next = tick + s.spec.every();
                if (due == null) due = new ArrayList<>();
                due.add(s);
            }
        }
        if (due == null) return;
        for (StatusInst s : due) {
            Ctx c = new Ctx(s.source, null);
            c.target = s.victim;
            if (s.spec.particle() != null) {
                try {
                    s.victim.getWorld().spawnParticle(Particle.valueOf(s.spec.particle().toUpperCase(Locale.ROOT)),
                            s.victim.getLocation().add(0, 1, 0), 4, 0.3, 0.4, 0.3, 0.01);
                } catch (IllegalArgumentException ignored) { }
            }
            double d = s.spec.damage().eval(c);
            if (d > 0 && hooks.active(s.source.entity)) damage(s.source, s.victim, d, false);   // DoT: no on-hit
            if (s.spec.onTick().length > 0) exec(c, s.spec.onTick(), 0);
        }
    }

    // ------------------------------------------------------------------ helpers used by steps

    boolean canHit(Caster c, LivingEntity victim) {
        return victim != c.entity && victim.isValid() && !victim.isDead() && hooks.canHit(c.entity, victim);
    }

    LivingEntity nearest(Caster c, Location from, double range) {
        LivingEntity best = null;
        double bestSq = range * range;
        for (Entity e : from.getWorld().getNearbyEntities(from, range, range, range)) {
            if (!(e instanceof LivingEntity le) || !canHit(c, le)) continue;
            double d = le.getLocation().distanceSquared(from);
            if (d < bestSq) { bestSq = d; best = le; }
        }
        return best;
    }

    List<LivingEntity> nearby(Caster c, Location at, double r, int limit) {
        List<LivingEntity> out = new ArrayList<>();
        double rSq = r * r;
        for (Entity e : at.getWorld().getNearbyEntities(at, r, r, r)) {
            if (e instanceof LivingEntity le && canHit(c, le) && le.getLocation().distanceSquared(at) <= rSq) {
                out.add(le);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    private Double inFlight;
    private boolean inOnHit;   // on-hit steps that deal damage don't trigger on-hit again

    void damage(Caster c, LivingEntity victim, double amount) { damage(c, victim, amount, true); }

    /**
     * {@code triggersOnHit} false for status ticks (bleed, shock ...): otherwise a DoT counts as "hits landed" and
     * feeds on-hit effects that re-apply the status - an endless shock loop that also filled meters on its own.
     */
    void damage(Caster c, LivingEntity victim, double amount, boolean triggersOnHit) {
        if (amount <= 0) return;
        c.dealt += amount;
        c.feed = SkillHud.color("&7Hit &f" + victim.getName() + " &c-" + String.format(Locale.ROOT, "%.1f", amount));
        inFlight = amount;
        try {
            hooks.damage(c.entity, victim, amount);
        } finally {
            inFlight = null;
        }
        if (triggersOnHit && c.kit.onHit.length > 0 && !inOnHit) {
            inOnHit = true;
            try {
            Ctx h = new Ctx(c, null);
            h.target = victim;
            h.amount = amount;
            h.point = victim.getLocation();
            exec(h, c.kit.onHit, 0);
            } finally {
                inOnHit = false;
            }
        }
    }

    void status(Caster src, LivingEntity victim, String id, int ticks) {
        Kit.StatusSpec spec = src.kit.statuses.get(id);
        if (spec == null || ticks <= 0) return;
        for (StatusInst s : statuses) {
            if (s.victim == victim && s.spec == spec && s.source == src) { s.until = tick + ticks; return; }
        }
        StatusInst s = new StatusInst(src, victim, spec);
        s.until = tick + ticks;
        s.next = tick + spec.every();
        if (spec.model() != null) {
            s.vfx = spawn(src, spec.model(), spec.state(), victim.getLocation().add(0, spec.offsetY(), 0), null, true, 1f);
        }
        statuses.add(s);
    }

    void sound(Caster c, Location at, String key, String vanilla, float vol, float pitch) {
        World w = at.getWorld();
        if (w == null) return;
        float jitter = 0.94f + ThreadLocalRandom.current().nextFloat() * 0.12f;
        String custom = key == null ? null : key.indexOf(':') >= 0 ? key : c.kit.soundNs + ":" + key;
        for (Player p : w.getNearbyPlayers(at, 48.0)) {
            if (custom != null && hooks.hasPack(p, c.kit)) p.playSound(at, custom, SoundCategory.PLAYERS, vol, jitter * pitch);
            else if (vanilla != null) p.playSound(at, vanilla, SoundCategory.PLAYERS, vol, pitch);
        }
    }

    void actionBar(Caster c, String text) {
        if (c.entity instanceof Player p) p.sendActionBar(SkillHud.legacy(text, net.kyori.adventure.key.Key.key("minecraft", "default")));
    }

    void line(Location a, Location b, Color c1, Color c2) {
        World w = a.getWorld();
        if (w == null || b.getWorld() != w) return;
        Vector delta = b.toVector().subtract(a.toVector());
        double len = delta.length();
        if (len < 0.1) return;
        int n = Math.min(90, (int) (len * 3));
        Vector step = delta.multiply(1.0 / Math.max(1, n));
        Location cur = a.clone();
        var opt = new Particle.DustTransition(c1, c2 == null ? c1 : c2, 0.8f);
        for (int i = 0; i <= n; i++) {
            w.spawnParticle(Particle.DUST_COLOR_TRANSITION, cur, 1, 0, 0, 0, 0, opt);
            cur.add(step);
        }
    }

    // ------------------------------------------------------------------ models

    private static PiModels models() {
        PiCore core = PiCore.getInstance();
        return core == null ? null : core.getModels();
    }

    private Model model(Caster c, String id) {
        PiModels m = models();
        if (m == null || id == null) return null;
        return m.getModel(id.indexOf(':') >= 0 ? id : c.kit.modelPrefix + ":" + id);
    }

    private ModelInstance spawn(Caster c, String modelId, String state, Location at, Vector face, boolean moving, float scale) {
        PiModels svc = models();
        Model m = model(c, modelId);
        if (svc == null || m == null) return null;
        Location loc = at.clone();
        ModelInstance mi;
        if (face != null) {
            loc.setDirection(face);
            mi = svc.spawn(owner, m, loc, 0f, true);
            mi.setRootTransform(MTransform.of(0f, 0f, 0f, scale, scale, scale, 180f - loc.getYaw(), -loc.getPitch(), 0f));
        } else {
            mi = svc.spawn(owner, m, loc, 0f, moving);
            if (scale != 1f) mi.setRootTransform(MTransform.of(0f, 0f, 0f, scale, scale, scale, 0f, 0f, 0f));
        }
        Kit kit = c.kit;
        mi.setViewerFilter(p -> hooks.hasPack(p, kit));
        if (state != null) mi.restartState(state);
        return mi;
    }

    void vfx(Caster c, String model, String state, Location at, Vector face, int ticks, LivingEntity follow, Vector offset, float scale,
             String name) {
        vfx(c, model, state, at, face, ticks, follow, offset, scale, name, null, null);
    }

    void vfx(Caster c, String model, String state, Location at, Vector face, int ticks, LivingEntity follow, Vector offset, float scale,
             String name, int[] seqAt, String[] seqState) {
        ModelInstance mi = spawn(c, model, state, at, face, follow != null, scale);
        if (mi == null) return;
        if (name != null) {                 // named: "detach: <name>" removes it early
            detach(c, name);
            c.attached().put(name, mi);
        }
        Timed t = new Timed(mi, tick + Math.max(1, ticks), follow, offset, name == null ? null : c, name);
        if (seqAt != null && seqAt.length > 0) {
            t.born = tick;
            t.seqAt = seqAt;
            t.seqState = seqState;
            while (t.seqIdx < seqAt.length && seqAt[t.seqIdx] <= 0) t.seqIdx++;   // tick-0 state was the spawn state
        }
        timed.add(t);
    }

    /** Re-skins the kit item in {@code slot} with another item model (only while the pack is loaded). */
    void swapModel(Caster c, int slot, String model) {
        if (!(c.entity instanceof Player p) || !c.skinned || model == null) return;
        ItemStack it = p.getInventory().getItem(slot);
        String tag = itemTag(it);
        if (tag == null || !tag.startsWith(c.kit.id + ":")) return;
        ItemMeta m = it.getItemMeta();
        NamespacedKey key = NamespacedKey.fromString(model.indexOf(':') >= 0 ? model : c.kit.modelPrefix + ":" + model);
        if (key == null) return;
        m.setItemModel(key);
        it.setItemMeta(m);
        p.getInventory().setItem(slot, it);
    }

    void attach(Caster c, String name, String modelId, String state, Vector offset, int ticks) {
        PiModels svc = models();
        Model m = model(c, modelId);
        if (svc == null || m == null) return;
        detach(c, name);
        ModelInstance mi = svc.spawnAttached(owner, m, c.entity, offset, false);
        Kit kit = c.kit;
        mi.setViewerFilter(p -> hooks.hasPack(p, kit));
        if (state != null) mi.setState(state);
        c.attached().put(name, mi);
        if (ticks > 0) timed.add(new Timed(mi, tick + ticks, null, null, c, name));
    }

    void detach(Caster c, String name) {
        if (c.attached == null) return;
        ModelInstance old = c.attached.remove(name);
        destroy(old);
    }

    void projectile(Ctx c, Location eye, Vector dir, double speed, double range, double radius, String model, String state,
                    double start, float scale, String trail, Step[] onHit, Step[] onBlock, Step[] onImpact,
                    int fxProg, int fxPal, double fxRadius, double fxLength) {
        projectile(c, eye, dir, speed, range, radius, model, state, start, scale, trail, onHit, onBlock, onImpact,
                fxProg, fxPal, fxRadius, fxLength, 0);
    }

    void projectile(Ctx c, Location eye, Vector dir, double speed, double range, double radius, String model, String state,
                    double start, float scale, String trail, Step[] onHit, Step[] onBlock, Step[] onImpact,
                    int fxProg, int fxPal, double fxRadius, double fxLength, double gravity) {
        ModelInstance mi = model == null ? null
                : spawn(c.caster, model, state, eye.clone().add(dir.clone().multiply(start)), dir, true, scale);
        Particle tp = null;
        if (trail != null && !trail.equalsIgnoreCase("none")) {
            try { tp = Particle.valueOf(trail.toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ignored) { }
            if (tp != null && tp.getDataType() != Void.class) tp = null;
        }
        Proj pr = new Proj(c.fork(), eye, dir, speed, range, radius, mi, tp, onHit, onBlock, onImpact);
        pr.gravity = Math.max(0, gravity);
        if (fxProg >= 0) {
            pr.fxProg = fxProg;
            pr.fxLength = fxLength;
            pr.fxPalette = fxPal;
            WorldFx svc = WorldFx.get();
            Location at = eye.clone().add(dir.clone().multiply(start));
            WorldFx.Spec spec = WorldFx.Spec.of(fxProg, fxPal, twoPoint(fxProg) ? at.clone().subtract(dir.clone().normalize().multiply(fxLength)) : at,
                    fxRadius, 0).priority(2);
            if (twoPoint(fxProg)) spec = spec.to(at);
            try {
                pr.fx = svc == null ? null : svc.spawn(spec);
            } catch (RuntimeException e) {
                pr.fx = null;
            }
        }
        projectiles.add(pr);
    }

    private static boolean twoPoint(int prog) {
        return prog == WorldFx.BEAM || prog == WorldFx.ARC || prog == WorldFx.CONE || prog == WorldFx.METEOR || prog == WorldFx.SPEAR;
    }

    // ------------------------------------------------------------------ temporary blocks (walls)

    private record TempBlock(org.bukkit.block.Block block, org.bukkit.Material mat, long until) { }

    private final List<TempBlock> tempBlocks = new ArrayList<>();

    /** A {@code width} x {@code height} wall along {@code side}, bottom centre at {@code at}; only fills air. */
    void blocks(Location at, Vector side, int width, int height, org.bukkit.Material mat, int ticks) {
        width = Math.max(1, Math.min(9, width));
        height = Math.max(1, Math.min(6, height));
        long until = tick + Math.max(10, Math.min(400, ticks));
        Location base = at.clone();
        base.setY(Math.floor(base.getY()));
        for (int i = 0; i < width; i++) {
            double off = i - (width - 1) / 2.0;
            Location col = base.clone().add(side.clone().multiply(off));
            for (int y = 0; y < height; y++) {
                org.bukkit.block.Block b = col.clone().add(0, y, 0).getBlock();
                if (!b.getType().isAir()) continue;
                boolean occupied = false;
                for (Entity e : b.getWorld().getNearbyEntities(b.getBoundingBox().expand(0.05))) {
                    if (e instanceof LivingEntity) { occupied = true; break; }
                }
                if (occupied) continue;
                b.setType(mat, false);
                tempBlocks.add(new TempBlock(b, mat, until));
            }
        }
    }

    private void tickBlocks(boolean all) {
        if (tempBlocks.isEmpty()) return;
        tempBlocks.removeIf(t -> {
            if (!all && tick < t.until) return false;
            if (t.block.getType() == t.mat) t.block.setType(org.bukkit.Material.AIR, false);
            return true;
        });
    }

    // ------------------------------------------------------------------ shader effects (ADR 0132)

    private record FxRec(Caster owner, String name, WorldFx.Handle handle) { }

    private final List<FxRec> fxLive = new ArrayList<>();

    /** Draws a shader effect (or palette particles when no WorldFx provider / slot). {@code name} = stoppable later. */
    void fx(Caster c, WorldFx.Spec spec, String name) {
        if (name != null) fxStop(c, name);
        WorldFx svc = WorldFx.get();
        WorldFx.Handle h = null;
        if (svc != null) {
            try {
                h = svc.spawn(spec);
            } catch (RuntimeException e) {
                h = null;
            }
        }
        if (h == null) {
            try { FxFallback.draw(spec); }
            catch (RuntimeException e) { owner.getLogger().fine("fx fallback: " + e); }   // never kill the session tick
            return;
        }
        if (name != null || spec.ticks() <= 0) fxLive.add(new FxRec(c, name, h));
    }

    void fxStop(Caster c, String name) {
        if (name == null) return;
        fxLive.removeIf(r -> {
            if (r.owner == c && name.equals(r.name)) { r.handle.remove(); return true; }
            return false;
        });
    }

    private void fxDrop(Caster c) {
        fxLive.removeIf(r -> {
            if (c == null || r.owner == c) { r.handle.remove(); return true; }
            return false;
        });
    }

    private static void destroy(ModelInstance mi) {
        if (mi == null || mi.isDestroyed()) return;
        PiModels svc = models();
        if (svc != null) svc.destroy(mi);
    }

    // ------------------------------------------------------------------ items & HUD

    static String itemTag(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(ITEM_KEY, PersistentDataType.STRING);
    }

    private void giveItems(Caster c, Player p) {
        var inv = p.getInventory();
        for (int i = 0; i < 9; i++) if (itemTag(inv.getItem(i)) != null) inv.setItem(i, null);
        for (Kit.ItemSpec spec : c.kit.items) inv.setItem(spec.slot(), hooks.tagItem(build(c, spec)));   // 36-40 = armour / off-hand
        inv.setHeldItemSlot(Math.max(0, Math.min(8, c.kit.heldSlot)));
    }

    private ItemStack build(Caster c, Kit.ItemSpec spec) {
        ItemStack it = new ItemStack(spec.material());
        ItemMeta m = it.getItemMeta();
        Ctx ctx = new Ctx(c, spec.cast() >= 0 ? c.kit.skills[spec.cast()] : null);
        if (spec.name() != null && !spec.name().isEmpty())
            m.displayName(SkillHud.legacy(spec.name(), net.kyori.adventure.key.Key.key("minecraft", "default"))
                    .decoration(TextDecoration.ITALIC, false));
        boolean skinned = c.skinned;
        if (skinned && spec.model() != null) {
            String id = spec.model().indexOf(':') >= 0 ? spec.model() : c.kit.modelPrefix + ":" + spec.model();
            NamespacedKey key = NamespacedKey.fromString(id);
            if (key != null) m.setItemModel(key);
        }
        Template[] rawLore = !skinned && spec.plainLore().length > 0 ? spec.plainLore() : spec.lore();
        List<String> lore = new ArrayList<>(rawLore.length);
        for (Template l : rawLore) lore.add(l.render(ctx));
        if (skinned && spec.card() >= 0 && c.kit.hud != null) {
            m.lore(c.kit.hud.tooltip(spec.card(), lore, spec.footer()));
        } else {
            List<Component> comps = new ArrayList<>(lore.size());
            for (String l : lore) comps.add(SkillHud.legacy(l, net.kyori.adventure.key.Key.key("minecraft", "default")));
            m.lore(comps);
        }
        if (spec.unbreakable()) m.setUnbreakable(true);
        for (var en : spec.enchants().entrySet()) {
            var ench = org.bukkit.Registry.ENCHANTMENT.get(NamespacedKey.minecraft(en.getKey()));
            if (ench != null) m.addEnchant(ench, en.getValue(), true);
        }
        m.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_UNBREAKABLE);
        m.getPersistentDataContainer().set(ITEM_KEY, PersistentDataType.STRING, c.kit.id + ":" + spec.tag());
        it.setItemMeta(m);
        return it;
    }

    private void hud(Caster c) {
        if (!(c.entity instanceof Player p) || c.kit.hud == null) return;
        if (!p.isOnline() || !c.skinned || !hooks.hudVisible(p)) { hideHud(p); return; }
        Component title = hooks.decorateHud(p, c.kit.hud.render(c, hooks.hudEdge(p, c.kit)));
        BossBar bar = huds.get(p.getUniqueId());
        if (bar == null) {
            bar = BossBar.bossBar(title, 0f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
            huds.put(p.getUniqueId(), bar);
            p.showBossBar(bar);
        } else {
            bar.name(title);
        }
    }

    private void hideHud(Player p) {
        BossBar bar = huds.remove(p.getUniqueId());
        if (bar != null) p.hideBossBar(bar);
    }

    /** True while this player has the kit's HUD bar showing. */
    public boolean hasHud(Player p) { return huds.containsKey(p.getUniqueId()); }

    private void releaseKit(Kit kit) {
        Integer n = kitUse.get(kit.id);
        if (n == null) return;
        if (n <= 1) kitUse.remove(kit.id);
        else kitUse.put(kit.id, n - 1);
        service.release(kit.id);
    }

    Set<String> kitsInUse() { return new HashSet<>(kitUse.keySet()); }
    int casterCount() { return casters.size(); }
    int liveEffects() { return timed.size() + projectiles.size() + statuses.size() + pending.size(); }
}
