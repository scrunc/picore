package org.illustro.picore.mob;

import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Location;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.illustro.picore.model.MTransform;
import org.illustro.picore.model.ModelInstance;
import org.illustro.picore.skills.Caster;
import org.illustro.picore.skills.SkillSession;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A live modelled mob: the hidden vanilla body ({@link #entity()}), the model it wears ({@link #body()}) and its
 * PiSkills caster ({@link #caster()}). PiCore drives it every tick; consumers read it and listen for its death.
 */
public final class ModeledMob {

    final PiMobService service;
    final Plugin owner;
    final MobDef def;
    final Mob entity;
    final ModelInstance body;
    final SkillSession session;
    final boolean ownSession;
    Caster caster;
    final BossBar bar;
    final Set<UUID> barViewers = new HashSet<>();
    final List<Consumer<ModeledMob>> deathListeners = new ArrayList<>(1);
    final List<Consumer<ModeledMob>> childSpawnListeners = new ArrayList<>(1);
    Object bundleToken;
    org.illustro.picore.model.bb.BbPackBundle bundle;

    // body state
    String idleState, walkState;
    String baseState;                  // which of idle/walk is playing at priority 0
    boolean lockYaw;
    float lockedYaw;
    float lastYaw = Float.NaN;
    double lastX, lastZ;
    int stillTicks;
    long hiddenUntil = -1;             // server tick; -1 = visible
    double speedMult = 1;
    long age;
    boolean dead;
    String tag;                        // consumer data (a dungeon room, a wave id ...)

    ModeledMob(PiMobService service, Plugin owner, MobDef def, Mob entity, ModelInstance body, SkillSession session,
               boolean ownSession, BossBar bar) {
        this.service = service;
        this.owner = owner;
        this.def = def;
        this.entity = entity;
        this.body = body;
        this.session = session;
        this.ownSession = ownSession;
        this.bar = bar;
        this.idleState = def.anims.idle();
        this.walkState = def.anims.walk();
        Location l = entity.getLocation();
        this.lastX = l.getX();
        this.lastZ = l.getZ();
    }

    public MobDef def() { return def; }
    public Mob entity() { return entity; }
    public ModelInstance body() { return body; }
    public Caster caster() { return caster; }
    public SkillSession session() { return session; }
    public Plugin owner() { return owner; }
    public boolean isAlive() { return !dead && entity.isValid() && !entity.isDead(); }
    public boolean isHidden() { return hiddenUntil >= 0; }

    /** Free-form consumer data (which room / wave spawned it ...). */
    public String tag() { return tag; }
    public ModeledMob tag(String tag) { this.tag = tag; return this; }

    /** Called once when it dies (killed - not when it's despawned). */
    public ModeledMob onDeath(Consumer<ModeledMob> listener) {
        if (listener != null) deathListeners.add(listener);
        return this;
    }

    /** Called for every mob this one summons (adds, minions) - a dungeon counts them into the room. */
    public ModeledMob onChildSpawn(Consumer<ModeledMob> listener) {
        if (listener != null) childSpawnListeners.add(listener);
        return this;
    }

    /** Removes it at once: no death animation, no death listeners. */
    public void remove() { service.remove(this, false); }

    /** Plays an animation state on the body over the idle/walk layer. */
    public boolean play(String state) { return body.playAnimation(state, 10, 0.15, 0.15, 1.0, true); }

    /** The yaw the model faces now. */
    public float modelYaw() {
        return lockYaw ? lockedYaw : entity.getBodyYaw();
    }

    // ------------------------------------------------------------------ per tick (driven by PiMobService)

    void tick(long serverTick) {
        age++;
        Location l = entity.getLocation();

        // body: follow the entity, face its body yaw (unless locked), head looks within the clamp
        float yaw = modelYaw();
        body.moveTo(new Location(l.getWorld(), l.getX(), l.getY(), l.getZ()));
        if (Float.isNaN(lastYaw) || Math.abs(yaw - lastYaw) > 0.05f) {
            float s = (float) def.modelScale;
            body.setRootTransform(MTransform.of(0f, 0f, 0f, s, s, s, 180f - yaw, 0f, 0f));
            lastYaw = yaw;
        }
        if (caster != null) caster.bodyYaw(yaw);
        float rel = wrap(l.getYaw() - yaw);
        rel = Math.max(-def.maxHeadYaw, Math.min(def.maxHeadYaw, rel));
        float pitch = Math.max(-def.maxHeadPitch, Math.min(def.maxHeadPitch, l.getPitch()));
        if (lockYaw) { rel = 0; pitch = 0; }
        body.setHeadRotation(-rel, -pitch);

        // base layer: walk while it moves, idle when it stands
        double dx = l.getX() - lastX, dz = l.getZ() - lastZ;
        lastX = l.getX();
        lastZ = l.getZ();
        boolean moving = dx * dx + dz * dz > 0.0009;
        stillTicks = moving ? 0 : stillTicks + 1;
        String want = moving || stillTicks < 3 ? (moving ? walkState : baseState) : idleState;
        if (want == null) want = idleState;
        setBase(want);

        // hidden (burrowed ...) runs out
        if (hiddenUntil >= 0 && serverTick >= hiddenUntil) service.show(this);
    }

    void setBase(String state) {
        if (state == null || state.equals(baseState)) return;
        if (baseState != null) body.stopAnimation(baseState, false);
        double lerp = def.anims.lerp();
        if (body.playAnimation(state, 0, lerp, lerp, 1.0, false)) baseState = state;
        else baseState = null;
    }

    /** Swap the idle / walk states (ModelEngine {@code defaultstate}); the base layer updates on the next tick. */
    void setDefault(String idle, String walk) {
        if (idle != null) idleState = idle;
        if (walk != null) walkState = walk;
        if (baseState != null) {                     // replay the (possibly renamed) base layer next tick
            String old = baseState;
            baseState = null;
            body.stopAnimation(old, false);
        }
    }

    void updateBar(List<Player> near) {
        if (bar == null) return;
        double max = PiMobService.maxHealth(entity);
        bar.progress((float) Math.max(0, Math.min(1, entity.getHealth() / Math.max(1, max))));
        Set<UUID> now = new HashSet<>();
        for (Player p : near) {
            now.add(p.getUniqueId());
            if (barViewers.add(p.getUniqueId())) p.showBossBar(bar);
        }
        barViewers.removeIf(id -> {
            if (now.contains(id)) return false;
            Player p = org.bukkit.Bukkit.getPlayer(id);
            if (p != null) p.hideBossBar(bar);
            return true;
        });
    }

    void hideBar() {
        if (bar == null) return;
        for (UUID id : barViewers) {
            Player p = org.bukkit.Bukkit.getPlayer(id);
            if (p != null) p.hideBossBar(bar);
        }
        barViewers.clear();
    }

    static float wrap(float deg) {
        deg %= 360f;
        if (deg >= 180f) deg -= 360f;
        if (deg < -180f) deg += 360f;
        return deg;
    }

    static boolean hittable(LivingEntity e) {
        return e instanceof Player p && p.isValid() && !p.isDead()
                && (p.getGameMode() == org.bukkit.GameMode.SURVIVAL || p.getGameMode() == org.bukkit.GameMode.ADVENTURE);
    }
}
