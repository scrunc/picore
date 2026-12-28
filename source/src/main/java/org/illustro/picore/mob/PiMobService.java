package org.illustro.picore.mob;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.SoundCategory;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.illustro.picore.PiCore;
import org.illustro.picore.model.Model;
import org.illustro.picore.model.ModelInstance;
import org.illustro.picore.model.PiModels;
import org.illustro.picore.model.bb.BbPackBundle;
import org.illustro.picore.skills.Caster;
import org.illustro.picore.skills.PiSkills;
import org.illustro.picore.skills.SkillHooks;
import org.illustro.picore.skills.SkillSession;
import org.illustro.picore.skills.Step;
import org.illustro.picore.skills.StepArgs;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** The {@link PiMobs} implementation: definitions, spawning, the per-tick driver, listeners and the mob steps. */
public final class PiMobService implements PiMobs, Listener {

    static final NamespacedKey TAG = new NamespacedKey("picore", "modeled_mob");
    private static final NamespacedKey SPEED_KEY = new NamespacedKey("picore", "mob_speed");

    private record Source(Plugin owner, String namespace, File dir, BbPackBundle bundle) { }

    private record Hold(ModeledMob mob, LivingEntity target, String bone, long until, double drop) { }

    private final PiCore core;
    private final Map<String, Source> sources = new LinkedHashMap<>();
    private final Map<String, MobDef> defs = new LinkedHashMap<>();
    private final Map<UUID, ModeledMob> mobs = new LinkedHashMap<>();
    private final Map<String, SkillSession> defaultSessions = new HashMap<>();
    private final List<Hold> holds = new ArrayList<>();
    private final BukkitTask task;
    private long tick;

    public PiMobService(PiCore core) {
        this.core = core;
        Bukkit.getPluginManager().registerEvents(this, core);
        this.task = Bukkit.getScheduler().runTaskTimer(core, this::tickAll, 1L, 1L);
        registerSteps();
    }

    // ------------------------------------------------------------------ definitions

    @Override
    public synchronized void registerSource(Plugin owner, String namespace, File dir) {
        String ns = namespace.toLowerCase(Locale.ROOT);
        Source old = sources.get(ns);
        File zip = new File(dir, "models.zip");
        BbPackBundle bundle = old != null && old.bundle != null ? old.bundle
                : zip.isFile() ? new BbPackBundle(core, ns, zip.toPath()) : null;
        sources.put(ns, new Source(owner, ns, dir, bundle));
        load(ns, dir);
    }

    @Override
    public synchronized void registerModels(String namespace, File zip) {
        String ns = namespace.toLowerCase(Locale.ROOT);
        Source s = sources.get(ns);
        if (s == null || zip == null || !zip.isFile()) return;
        if (s.bundle != null) s.bundle.shutdown();
        sources.put(ns, new Source(s.owner, ns, s.dir, new BbPackBundle(core, ns, zip.toPath())));
    }

    @Override
    public synchronized void unregisterSource(String namespace) {
        String ns = namespace.toLowerCase(Locale.ROOT);
        sources.remove(ns);
        defs.values().removeIf(d -> d.namespace.equals(ns));
    }

    @Override
    public synchronized void reload() {
        defs.clear();
        for (Source s : sources.values()) load(s.namespace, s.dir);
    }

    private void load(String ns, File dir) {
        defs.values().removeIf(d -> d.namespace.equals(ns));
        File[] files = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (files == null) return;
        java.util.Arrays.sort(files);
        int n = 0;
        for (File f : files) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            for (String key : y.getKeys(false)) {
                ConfigurationSection s = y.getConfigurationSection(key);
                if (s == null) continue;
                MobDef d = MobDef.parse(ns, key.toLowerCase(Locale.ROOT), s);
                defs.put(d.id, d);
                n++;
            }
        }
        core.getLogger().info("[PiMobs] " + ns + ": " + n + " mob(s) from " + dir.getName());
    }

    @Override
    public synchronized MobDef definition(String id) {
        if (id == null) return null;
        String k = id.toLowerCase(Locale.ROOT);
        MobDef d = defs.get(k);
        if (d != null || k.indexOf(':') >= 0) return d;
        MobDef found = null;
        for (MobDef x : defs.values()) {
            if (x.localId.equals(k)) {
                if (found != null) return null;   // ambiguous: say ns:id
                found = x;
            }
        }
        return found;
    }

    @Override
    public synchronized Collection<String> ids() { return Collections.unmodifiableSet(new java.util.LinkedHashSet<>(defs.keySet())); }

    // ------------------------------------------------------------------ spawning

    @Override
    public ModeledMob spawn(Plugin owner, String id, Location at, SkillSession session) {
        MobDef def = definition(id);
        if (def == null || at == null || at.getWorld() == null) return null;
        PiModels models = core.getModels();
        if (models == null) {
            core.getLogger().warning("[PiMobs] modules.models is off - can't spawn " + def.id);
            return null;
        }
        Source src;
        synchronized (this) { src = sources.get(def.namespace); }
        Object token = new Object();
        if (src != null && src.bundle != null) src.bundle.acquire(token);
        Model model = models.getModel(def.model);
        if (model == null) {
            core.getLogger().warning("[PiMobs] " + def.id + ": model '" + def.model + "' is not loaded (missing models.zip?)");
            if (src != null && src.bundle != null) src.bundle.release(token);
            return null;
        }

        Class<? extends Entity> cls = def.type.getEntityClass();
        if (cls == null || !Mob.class.isAssignableFrom(cls)) cls = org.bukkit.entity.Zombie.class;
        Location spawnAt = at.clone();
        double[] hb = model.hitbox();
        Mob e;
        try {
            e = (Mob) at.getWorld().spawn(spawnAt, cls, ent -> configure((Mob) ent, def, hb));
        } catch (RuntimeException ex) {
            core.getLogger().warning("[PiMobs] could not spawn " + def.id + ": " + ex);
            if (src != null && src.bundle != null) src.bundle.release(token);
            return null;
        }
        if (!e.isValid()) {                         // a protection plugin cancelled it
            if (src != null && src.bundle != null) src.bundle.release(token);
            return null;
        }

        ModelInstance body = models.spawn(owner, model, new Location(at.getWorld(), at.getX(), at.getY(), at.getZ()), 0f, true);
        boolean own = session == null;
        SkillSession ses = own ? defaultSession(owner) : session;
        BossBar bar = def.bossbar == null ? null : bossBar(def);
        ModeledMob m = new ModeledMob(this, owner, def, e, body, ses, own, bar);
        m.bundleToken = token;
        m.bundle = src == null ? null : src.bundle;
        synchronized (this) { mobs.put(e.getUniqueId(), m); }

        if (def.kit != null && ses != null) {
            m.caster = ses.add(e, def.kit);
            if (m.caster == null) core.getLogger().warning("[PiMobs] " + def.id + ": kit '" + def.kit + "' not found");
            else m.caster.body(body);
        }
        // health after the kit (a kit health: would override it)
        setBase(e, Attribute.MAX_HEALTH, def.health);
        e.setHealth(Math.max(1, def.health));

        body.onAnimationEvent(script -> onScript(m, script));
        List<String> variants = def.anims.variants();
        if (!variants.isEmpty()) {
            body.playAnimation(variants.get(ThreadLocalRandom.current().nextInt(variants.size())), 1, 0, 0, 1.0, true);
        }
        if (def.anims.spawn() != null) body.playAnimation(def.anims.spawn(), 50, 0, 0.2, 1.0, true);
        m.tick(Bukkit.getCurrentTick());
        MobAi.install(m);
        if (def.onSpawn != null && m.caster != null) ses.trigger(m.caster, def.onSpawn);
        return m;
    }

    private void configure(Mob e, MobDef def, double[] hitbox) {
        e.setInvisible(true);
        e.setSilent(true);
        e.setPersistent(false);
        e.setRemoveWhenFarAway(false);
        e.setCanPickupItems(false);
        e.setCustomNameVisible(false);
        e.setCollidable(def.collidable);
        e.setGravity(def.gravity);
        e.setInvulnerable(def.invulnerable);
        if (e instanceof org.bukkit.entity.Ageable a) a.setAdult();
        if (e instanceof org.bukkit.entity.Zombie z) z.setShouldBurnInDay(false);
        if (e instanceof org.bukkit.entity.AbstractSkeleton s) s.setShouldBurnInDay(false);
        if (e.getEquipment() != null) e.getEquipment().clear();
        e.getPersistentDataContainer().set(TAG, PersistentDataType.STRING, def.id);
        setBase(e, Attribute.MAX_HEALTH, def.health);
        e.setHealth(Math.max(1, def.health));
        setBase(e, Attribute.MOVEMENT_SPEED, def.speed);
        setBase(e, Attribute.FOLLOW_RANGE, Math.max(def.followRange, def.ai.aggro()));
        setBase(e, Attribute.KNOCKBACK_RESISTANCE, def.knockbackResistance);
        setBase(e, Attribute.ATTACK_DAMAGE, def.damage);
        double scale = def.scale;
        if (scale < 0) {
            scale = 1;
            if (hitbox != null && e.getWidth() > 0 && e.getHeight() > 0) {
                scale = Math.min(hitbox[0] / e.getWidth(), hitbox[1] / e.getHeight());
            }
        }
        setBase(e, Attribute.SCALE, Math.max(0.0625, Math.min(16, scale)));
    }

    static void setBase(LivingEntity e, Attribute attr, double v) {
        AttributeInstance a = e.getAttribute(attr);
        if (a != null) a.setBaseValue(v);
    }

    static double maxHealth(LivingEntity e) {
        AttributeInstance a = e.getAttribute(Attribute.MAX_HEALTH);
        return a == null ? 20 : a.getValue();
    }

    private BossBar bossBar(MobDef def) {
        MobDef.Bar b = def.bossbar;
        Component title = LegacyComponentSerializer.legacyAmpersand().deserialize(b.title());
        if (b.glyph() != null && !b.glyph().isEmpty()) {
            Component art = Component.text(b.glyph());
            if (b.font() != null) art = art.font(Key.key(b.font()));
            title = art.append(title);
        }
        BossBar.Color color;
        try { color = BossBar.Color.valueOf(b.color().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ex) { color = BossBar.Color.RED; }
        BossBar.Overlay overlay = switch (b.style().toUpperCase(Locale.ROOT)) {
            case "SEGMENTED_6", "6" -> BossBar.Overlay.NOTCHED_6;
            case "SEGMENTED_10", "10" -> BossBar.Overlay.NOTCHED_10;
            case "SEGMENTED_12", "12" -> BossBar.Overlay.NOTCHED_12;
            case "SEGMENTED_20", "20" -> BossBar.Overlay.NOTCHED_20;
            default -> BossBar.Overlay.PROGRESS;
        };
        return BossBar.bossBar(title, 1f, color, overlay);
    }

    private SkillSession defaultSession(Plugin owner) {
        PiSkills skills = core.getSkills();
        if (skills == null) return null;
        SkillSession s = defaultSessions.get(owner.getName());
        if (s != null && !s.isClosed()) return s;
        s = skills.openSession(owner, new SkillHooks() {
            @Override public boolean canHit(LivingEntity caster, LivingEntity victim) { return ModeledMob.hittable(victim); }
        });
        defaultSessions.put(owner.getName(), s);
        return s;
    }

    /** May {@code m} target / hit {@code t}? Asks its session's hooks (a dungeon only lets it hit its own party). */
    boolean canTarget(ModeledMob m, LivingEntity t) {
        if (t == null || !t.isValid() || t.isDead() || t == m.entity) return false;
        if (t instanceof Player p && (p.getGameMode() == org.bukkit.GameMode.CREATIVE || p.getGameMode() == org.bukkit.GameMode.SPECTATOR)) return false;
        return m.session == null ? ModeledMob.hittable(t) : m.session.hooks().canHit(m.entity, t);
    }

    @Override
    public synchronized ModeledMob get(Entity e) { return e == null ? null : mobs.get(e.getUniqueId()); }

    @Override
    public synchronized Collection<ModeledMob> alive() { return List.copyOf(mobs.values()); }

    @Override
    public void despawnAll(Plugin owner) {
        for (ModeledMob m : alive()) if (m.owner == owner) remove(m, false);
        SkillSession s = defaultSessions.remove(owner.getName());
        if (s != null) s.close();
    }

    @Override
    public synchronized String describe() {
        return "PiMobs: " + defs.size() + " definition(s) in " + sources.size() + " namespace(s), " + mobs.size() + " alive";
    }

    // ------------------------------------------------------------------ removal / death

    /** {@code killed}: play the death animation and tell listeners; else just vanish. */
    void remove(ModeledMob m, boolean killed) {
        synchronized (this) {
            if (mobs.remove(m.entity.getUniqueId()) == null && m.dead) return;
        }
        m.dead = true;
        m.hideBar();
        holds.removeIf(h -> h.mob == m);
        if (killed && m.caster != null && m.def.onDeath != null) m.session.trigger(m.caster, m.def.onDeath);
        if (m.caster != null && !m.session.isClosed()) m.session.remove(m.entity);
        if (m.entity.isValid() && !m.entity.isDead()) m.entity.remove();
        PiModels models = core.getModels();
        int keep = 0;
        if (killed) {
            for (MobDef.Sound s : m.def.death) sound(m, m.entity.getLocation(), s);
            String death = m.def.anims.death();
            Model.AnimInfo info = death == null ? null : m.body.model().animation(death);
            if (info != null) {
                m.body.stopAnimations(0, 1000, true);
                m.body.setHeadRotation(0, 0);
                m.body.playAnimation(death, 100, 0.05, 0, 1.0, true);
                keep = m.def.anims.deathTicks() > 0 ? m.def.anims.deathTicks() : (int) Math.min(300, Math.ceil(info.length() * 20) + 10);
            }
            for (var l : m.deathListeners) {
                try { l.accept(m); } catch (RuntimeException ex) { core.getLogger().warning("[PiMobs] death listener: " + ex); }
            }
        }
        Runnable gone = () -> {
            if (models != null) models.destroy(m.body);
            if (m.bundle != null) m.bundle.release(m.bundleToken);
        };
        if (keep > 0) Bukkit.getScheduler().runTaskLater(core, gone, keep);
        else gone.run();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent e) {
        ModeledMob m = get(e.getEntity());
        if (m == null) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        remove(m, true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        ModeledMob m = get(e.getEntity());
        if (m == null) return;
        switch (e.getCause()) {
            case SUFFOCATION, FALL, DROWNING, CRAMMING, FLY_INTO_WALL -> { e.setCancelled(true); return; }
            default -> { }
        }
        if (m.isHidden()) { e.setCancelled(true); return; }
        if (m.def.hurt != null && e.getFinalDamage() > 0) sound(m, m.entity.getLocation(), m.def.hurt);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCombust(EntityCombustEvent e) { if (get(e.getEntity()) != null) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onTransform(EntityTransformEvent e) { if (get(e.getEntity()) != null) e.setCancelled(true); }

    @EventHandler
    public void onUnload(EntitiesUnloadEvent e) {
        for (Entity en : e.getEntities()) {
            ModeledMob m = get(en);
            if (m != null) remove(m, false);
        }
    }

    /** A modelled body left over from a crash or restart has no model: take it away. */
    @EventHandler
    public void onLoad(EntitiesLoadEvent e) {
        for (Entity en : e.getEntities()) {
            if (en.getPersistentDataContainer().has(TAG, PersistentDataType.STRING) && get(en) == null) en.remove();
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent e) {
        if (e.getPlugin() != core) despawnAll(e.getPlugin());
    }

    // ------------------------------------------------------------------ tick

    private void tickAll() {
        tick++;
        if (mobs.isEmpty() && holds.isEmpty()) return;
        long serverTick = Bukkit.getCurrentTick();
        for (ModeledMob m : alive()) {
            try {
                tickMob(m, serverTick);
            } catch (RuntimeException | LinkageError ex) {       // one mob's kit or model can't stop the others
                org.illustro.picore.utils.FaultLog.warn(core, "[PiMobs] " + m.def.namespace, ex);
            }
        }
        if (!holds.isEmpty()) tickHolds(serverTick);
    }

    private void tickMob(ModeledMob m, long serverTick) {
        if (!m.entity.isValid()) {
            if (!m.entity.isDead()) remove(m, false);
            return;
        }
        m.tick(serverTick);
        MobDef d = m.def;
        if (m.caster != null && d.brain != null && !m.isHidden() && m.age % d.brain.every() == 0
                && m.entity.getTarget() != null) {
            think(m);
        }
        if (d.ambient != null && d.ambient.every() > 0 && m.age % d.ambient.every() == 0 && m.stillTicks > 3 && !m.isHidden()) {
            sound(m, m.entity.getLocation(), d.ambient);
        }
        if (d.step != null && d.step.every() > 0 && m.age % d.step.every() == 0 && m.stillTicks == 0 && !m.isHidden()) {
            sound(m, m.entity.getLocation(), d.step);
        }
        if (m.bar != null && m.age % 10 == 0 && !m.isHidden()) {   // burrowed: the bar stays off
            double r = d.bossbar.range();
            m.updateBar(new ArrayList<>(m.entity.getWorld().getNearbyPlayers(m.entity.getLocation(), r)));
        }
    }

    /** Brain: try the listed skills (shuffled, or in order) until one casts - cooldown, lock and requires gate them. */
    private void think(ModeledMob m) {
        List<String> list = m.def.brain.skills();
        if (list.isEmpty()) return;
        if (m.def.brain.single()) {
            m.session.cast(m.caster, list.get(ThreadLocalRandom.current().nextInt(list.size())));
            return;
        }
        List<String> order = new ArrayList<>(list);
        if (m.def.brain.randomOrder()) Collections.shuffle(order);
        for (String s : order) if (m.session.cast(m.caster, s)) return;
    }

    private void onScript(ModeledMob m, String script) {
        if (m.dead || m.caster == null) return;
        String s = script.trim();
        int c = s.indexOf(':');
        if (c > 0 && c < 8) s = s.substring(c + 1);        // mm:skill, pi:skill, skill:x
        int brace = s.indexOf('{');
        if (brace > 0) s = s.substring(0, brace);
        m.session.trigger(m.caster, s.trim());
    }

    private void tickHolds(long now) {
        Iterator<Hold> it = holds.iterator();
        while (it.hasNext()) {
            Hold h = it.next();
            if (now >= h.until || !h.target.isValid() || h.target.isDead() || !h.mob.isAlive()) { it.remove(); continue; }
            Location bone = h.mob.body.boneLocation(h.bone);
            if (bone == null) { it.remove(); continue; }
            Location to = bone.subtract(0, h.drop, 0);
            Location cur = h.target.getLocation();
            to.setYaw(cur.getYaw());
            to.setPitch(cur.getPitch());
            h.target.teleport(to);
            h.target.setVelocity(new Vector());
            h.target.setFallDistance(0);
        }
    }

    void sound(ModeledMob m, Location at, MobDef.Sound s) {
        if (s == null || at.getWorld() == null) return;
        Runnable play = () -> {
            for (Player p : at.getWorld().getNearbyPlayers(at, 40)) {
                if (s.key() != null) {
                    String k = s.key().indexOf(':') >= 0 ? s.key() : m.def.soundNs + ":" + s.key();
                    p.playSound(at, k, SoundCategory.HOSTILE, s.volume(), s.pitch());
                } else if (s.vanilla() != null) {
                    p.playSound(at, s.vanilla(), SoundCategory.HOSTILE, s.volume(), s.pitch());
                }
            }
        };
        if (s.delay() > 0) Bukkit.getScheduler().runTaskLater(core, play, s.delay()); else play.run();
    }

    // ------------------------------------------------------------------ hide / speed (used by steps)

    void hide(ModeledMob m, int ticks) {
        m.hiddenUntil = Bukkit.getCurrentTick() + Math.max(1, ticks);
        m.body.setPartVisible("root", false);
        m.entity.setInvulnerable(true);
        m.entity.setCollidable(false);
        m.hideBar();
    }

    void show(ModeledMob m) {
        m.hiddenUntil = -1;
        m.body.setPartVisible("root", true);
        m.entity.setInvulnerable(m.def.invulnerable);
        m.entity.setCollidable(m.def.collidable);
    }

    void speed(ModeledMob m, double mult) {
        m.speedMult = Math.max(0, mult);
        AttributeInstance a = m.entity.getAttribute(Attribute.MOVEMENT_SPEED);
        if (a == null) return;
        for (AttributeModifier mod : new ArrayList<>(a.getModifiers())) if (SPEED_KEY.equals(mod.getKey())) a.removeModifier(mod);
        if (Math.abs(m.speedMult - 1) > 1e-4) {
            a.addModifier(new AttributeModifier(SPEED_KEY, m.speedMult - 1, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        }
        if (m.speedMult <= 0.001) m.entity.getPathfinder().stopPathfinding();
    }

    // ------------------------------------------------------------------ steps for kits

    private ModeledMob mob(org.illustro.picore.skills.Ctx c) { return get(c.caster().entity()); }

    private void registerSteps() {
        PiSkills skills = core.getSkills();
        if (skills == null) return;

        // anim: fangs_attack | {state, lerp-in: ticks, lerp-out: ticks, speed, priority, restart}
        skills.registerStep("anim", a -> {
            String state = a.scalar() != null ? a.scalar() : a.str("state", null);
            if (state == null) { a.warn("needs a state"); return null; }
            var li = a.expr("lerp-in", 3);
            var lo = a.expr("lerp-out", 3);
            var sp = a.expr("speed", 1);
            var pr = a.expr("priority", 10);
            boolean restart = a.bool("restart", true);
            return (c, s) -> {
                ModelInstance b = c.caster().body();
                if (b != null) b.playAnimation(state, (int) pr.eval(c), li.eval(c) / 20.0, lo.eval(c) / 20.0, sp.eval(c), restart);
                return Step.NEXT;
            };
        });
        skills.registerStep("anim-stop", a -> {
            String state = a.scalar() != null ? a.scalar() : a.str("state", null);
            boolean instant = a.bool("instant", false);
            return (c, s) -> {
                ModelInstance b = c.caster().body();
                if (b != null) b.stopAnimation(state, instant);
                return Step.NEXT;
            };
        });
        // anim-default: {idle: not_active, walk: walk}  (ModelEngine defaultstate)
        skills.registerStep("anim-default", a -> {
            String idle = a.str("idle", null), walk = a.str("walk", null);
            return (c, s) -> {
                ModeledMob m = mob(c);
                if (m != null) m.setDefault(idle, walk);
                return Step.NEXT;
            };
        });
        // speed: 0 (rooted) .. 1 (normal) .. 1.5
        skills.registerStep("speed", a -> {
            var v = a.exprOrScalar("value", 1);
            return (c, s) -> {
                ModeledMob m = mob(c);
                if (m != null) speed(m, v.eval(c));
                return Step.NEXT;
            };
        });
        // lock-yaw: true | false  (ModelEngine lockmodel: the model stops turning)
        skills.registerStep("lock-yaw", a -> {
            boolean on = a.isMap() ? a.bool("value", true) : !"false".equalsIgnoreCase(a.scalar());
            return (c, s) -> {
                ModeledMob m = mob(c);
                if (m != null) {
                    if (on && !m.lockYaw) m.lockedYaw = m.entity.getBodyYaw();
                    m.lockYaw = on;
                }
                return Step.NEXT;
            };
        });
        // part: {bone: eyes2, visible: false}
        skills.registerStep("part", a -> {
            String bone = a.str("bone", null);
            boolean vis = a.bool("visible", true);
            return (c, s) -> {
                ModelInstance b = c.caster().body();
                if (b != null && bone != null) b.setPartVisible(bone, vis);
                return Step.NEXT;
            };
        });
        // hide: ticks (burrowed: model gone, can't be hit) / show
        skills.registerStep("hide", a -> {
            var t = a.exprOrScalar("ticks", 100);
            return (c, s) -> {
                ModeledMob m = mob(c);
                if (m != null) hide(m, (int) Math.round(t.eval(c)));
                return Step.NEXT;
            };
        });
        skills.registerStep("show", a -> (c, s) -> {
            ModeledMob m = mob(c);
            if (m != null) show(m);
            return Step.NEXT;
        });
        // hold: {bone: grab, ticks: 40, drop: 0.5}  the target hangs from a bone (ModelEngine mountmodel)
        skills.registerStep("hold", a -> {
            String bone = a.str("bone", "grab");
            var t = a.expr("ticks", 40);
            var drop = a.expr("drop", 0.6);
            return (c, s) -> {
                ModeledMob m = mob(c);
                LivingEntity target = c.target();
                if (m != null && target != null && target.isValid()) {
                    holds.removeIf(h -> h.target == target);
                    holds.add(new Hold(m, target, bone, Bukkit.getCurrentTick() + Math.max(1, (long) t.eval(c)), drop.eval(c)));
                }
                return Step.NEXT;
            };
        });
        // release  (drops everyone this mob holds)
        skills.registerStep("release", a -> (c, s) -> {
            ModeledMob m = mob(c);
            if (m != null) holds.removeIf(h -> h.mob == m);
            return Step.NEXT;
        });
        // summon: {mob: bl_earth_small_spider, at: {from: target, random: 6}, count: 1}
        skills.registerStep("summon", a -> {
            String id = a.scalar() != null ? a.scalar() : a.str("mob", null);
            StepArgs.Where at = a.loc("at", "self");
            var count = a.expr("count", 1);
            return (c, s) -> {
                ModeledMob m = mob(c);
                String full = id == null ? null : id.indexOf(':') >= 0 || m == null ? id : m.def.namespace + ":" + id;
                int n = (int) Math.round(count.eval(c));
                for (int i = 0; i < n; i++) {
                    Location l = at.at(c, s);
                    if (l == null) continue;
                    ModeledMob child = spawn(m == null ? core : m.owner, full, l, s);
                    if (child != null && m != null) {
                        child.tag(m.tag);
                        for (var dl : m.childSpawnListeners) dl.accept(child);
                    }
                }
                return Step.NEXT;
            };
        });
        // kill  (dies with its death animation) / despawn (vanishes)
        skills.registerStep("kill", a -> (c, s) -> {
            ModeledMob m = mob(c);
            if (m != null && m.isAlive()) m.entity.setHealth(0);
            return Step.NEXT;
        });
        skills.registerStep("despawn", a -> (c, s) -> {
            ModeledMob m = mob(c);
            if (m != null) Bukkit.getScheduler().runTask(core, () -> remove(m, false));
            return Step.STOP;
        });
    }

    public void shutdown() {
        task.cancel();
        for (ModeledMob m : alive()) remove(m, false);
        for (SkillSession s : defaultSessions.values()) s.close();
        defaultSessions.clear();
        for (Source s : sources.values()) if (s.bundle != null) s.bundle.shutdown();
        HandlerList.unregisterAll(this);
    }
}
