package org.illustro.picore.model;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.illustro.picore.model.anim.Cue;
import org.illustro.picore.model.anim.DriverContext;
import org.illustro.picore.model.anim.FxEmitter;
import org.illustro.picore.model.anim.FxRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registers {@link PiModels} as a Bukkit service and runs the shared tracker, zero-allocation
 * animation clock, cue player, and 3D button raycaster.
 */
public final class PiModelService implements PiModels, Listener {

    private final Plugin plugin;
    private final DisplayTracker tracker;
    private final ModelLoader loader;
    private final CuePlayer cuePlayer;
    private final ButtonManager buttonManager;
    private final Map<String, Model> models = new ConcurrentHashMap<>();
    private final Map<UUID, ModelInstance> instances = new ConcurrentHashMap<>();

    private final List<ModelInstance> instanceScratch = new ArrayList<>(128);
    private final List<FxRequest> fxScratch = new ArrayList<>(32);

    private BukkitTask animTask;
    private long lastTickTimeNs = System.nanoTime();

    public PiModelService(Plugin plugin) {
        this.plugin = plugin;
        ModelSettings.load(plugin);
        this.loader = new ModelLoader(plugin.getLogger());
        this.tracker = new DisplayTracker(plugin, ModelSettings.renderDistance, ModelSettings.trackerIntervalTicks);
        this.tracker.lodConfig(
                ModelSettings.lodEnabled,
                ModelSettings.fullDetailDistance,
                ModelSettings.farDistance,
                ModelSettings.reducedIntervalTicks,
                ModelSettings.distantSnapMillis);
        this.tracker.start();
        this.cuePlayer = new CuePlayer(plugin, tracker);
        this.cuePlayer.start();
        this.buttonManager = new ButtonManager(plugin, tracker, instances::values);
        this.buttonManager.start();
        this.animTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickAnimations, 2L, 2L);

        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getServicesManager().register(PiModels.class, this, plugin, ServicePriority.Normal);
        plugin.getLogger().info("[PiModels] Packet-only 3D model engine ready (PacketEvents).");
    }

    public void reloadSettings() {
        ModelSettings.load(plugin);
        tracker.lodConfig(
                ModelSettings.lodEnabled,
                ModelSettings.fullDetailDistance,
                ModelSettings.farDistance,
                ModelSettings.reducedIntervalTicks,
                ModelSettings.distantSnapMillis);
    }

    public void shutdown() {
        if (animTask != null) { animTask.cancel(); animTask = null; }
        for (ModelInstance inst : List.copyOf(instances.values())) destroy(inst);
        buttonManager.stop();
        tracker.stop();
        PacketBatch.clearAllRateLimits();
        HandlerList.unregisterAll(this);
        Bukkit.getServicesManager().unregister(PiModels.class, this);
    }

    @Override
    public void setPlayerQuality(Player player, ClientQualityTier tier) {
        if (player != null) tracker.setQualityTier(player.getUniqueId(), tier);
    }

    @Override
    public ClientQualityTier getPlayerQuality(Player player) {
        return player == null ? ModelSettings.defaultTier : tracker.qualityTier(player.getUniqueId());
    }

    @Override
    public Model loadModel(String id, ConfigurationSection section) {
        Model m = loader.load(id, section);
        registerModel(m);
        return m;
    }

    @Override
    public void registerModel(Model model) {
        if (model != null) models.put(model.id(), model);
    }

    @Override
    public void unloadModel(String id) {
        if (id != null) models.remove(id);
    }

    @Override
    public Model getModel(String id) {
        return id == null ? null : models.get(id);
    }

    @Override
    public Collection<String> modelIds() {
        return Collections.unmodifiableSet(models.keySet());
    }

    @Override
    public ModelInstance spawn(Plugin owner, Model model, Location origin, float yawDeg, boolean moving) {
        ModelInstance inst = new ModelInstance(owner, model, origin, yawDeg, moving);
        instances.put(inst.id(), inst);
        for (PacketDisplay d : inst.allLeaves()) tracker.register(d);
        return inst;
    }

    @Override
    public ModelInstance spawnAttached(Plugin owner, Model model, Entity target, Vector offset, boolean followYaw) {
        Location start = target.getLocation().add(offset == null ? new Vector(0, 0, 0) : offset);
        ModelInstance inst = spawn(owner, model, start, followYaw ? start.getYaw() : 0f, true);
        inst.attachTo(target, offset, followYaw);
        return inst;
    }

    @Override
    public void destroy(ModelInstance instance) {
        if (instance == null || instance.isDestroyed()) return;
        instance.markDestroyed();
        instances.remove(instance.id());
        tracker.unregisterAll(instance.allLeaves(), instance.rendered().carrier());
    }

    @Override
    public void playCue(ModelInstance instance, Cue cue, Map<String, String> vars, Player actor, Runnable onEnd) {
        cuePlayer.play(instance, cue, vars, actor, onEnd);
    }

    @Override public DisplayTracker tracker() { return tracker; }
    @Override public ModelLoader loader() { return loader; }

    private void tickAnimations() {
        if (instances.isEmpty()) return;
        long nowNs = System.nanoTime();
        long currentTick = plugin.getServer().getCurrentTick();
        double dt = Math.min(0.5, (nowNs - lastTickTimeNs) / 1_000_000_000.0);
        lastTickTimeNs = nowNs;
        double clockSec = nowNs / 1_000_000_000.0;

        instanceScratch.clear();
        instanceScratch.addAll(instances.values());

        for (int idx = 0, total = instanceScratch.size(); idx < total; idx++) {
            ModelInstance inst = instanceScratch.get(idx);
            if (inst.isDestroyed()) continue;
            try {
                tickInstance(inst, nowNs, currentTick, clockSec, dt);
            } catch (RuntimeException | LinkageError ex) {      // one broken model (or its event handler) can't stop the rest
                org.illustro.picore.utils.FaultLog.warn(plugin, "[PiModels] model " + inst.model().id(), ex);
            }
        }
        instanceScratch.clear();
    }

    private void tickInstance(ModelInstance inst, long nowNs, long currentTick, double clockSec, double dt) {
        if (inst.attachedEntity() != null && !inst.syncAttachedEntity()) {
            destroy(inst);
            return;
        }
        inst.advanceLayers(nowNs);                     // events + ONCE ends run even when nobody watches
        if (inst.isDestroyed()) return;              // an event handler may have removed it

        RenderedModel r = inst.rendered();
        PacketDisplay carrier = r.carrier();
        if (carrier != null && carrier.consumeOriginDirty()) {
            tracker.sendTeleportToViewers(carrier);
        }

        List<PacketDisplay> leaves = inst.allLeaves();
        boolean anyViewer = false;
        for (int i = 0, n = leaves.size(); i < n; i++) {
            if (tracker.hasViewers(leaves.get(i))) { anyViewer = true; break; }
        }
        if (!anyViewer) return;

        int stepTicks = ModelSettings.adaptiveCadence ? Math.max(2, r.recommendedIntervalTicks()) : 2;
        boolean dueForAnim = !ModelSettings.adaptiveCadence || currentTick >= inst.nextAnimTick();
        DriverContext ctx = null;

        if (r.animated() && dueForAnim) {
            ctx = inst.context(clockSec, dt);
            r.recompute(ctx);
            RenderedModel lodR = inst.lodRendered();
            if (lodR != null && lodR.animated()) lodR.recompute(ctx);
            inst.nextAnimTick(currentTick + stepTicks);
        }

        for (int i = 0, n = leaves.size(); i < n; i++) {
            PacketDisplay d = leaves.get(i);
            boolean moved = d.consumeOriginDirty();
            int mask = d.consumeDirtyMask();
            if (moved && mask != 0) tracker.refreshMask(d, stepTicks, true, mask);
            else if (moved) tracker.sendTeleportToViewers(d);
            else if (mask != 0) tracker.refreshMask(d, stepTicks, false, mask);
        }

        if (r.hasFx()) {
            if (ctx == null) ctx = inst.context(clockSec, dt);
            fxScratch.clear();
            r.collectFx(ctx, fxScratch);
            Location origin = inst.anchor();
            if (origin.getWorld() != null && !fxScratch.isEmpty()) {
                for (int i = 0, n = fxScratch.size(); i < n; i++) {
                    FxRequest req = fxScratch.get(i);
                    FxEmitter e = req.emitter;
                    Location at = origin.clone().add(
                            req.world.tx + e.offset[0],
                            req.world.ty + e.offset[1],
                            req.world.tz + e.offset[2]);
                    if (e.kind == FxEmitter.Kind.PARTICLE) {
                        origin.getWorld().spawnParticle(e.particle, at, e.count,
                                e.spread[0], e.spread[1], e.spread[2], e.speed);
                    } else if (e.kind == FxEmitter.Kind.SOUND) {
                        origin.getWorld().playSound(at, e.sound, e.volume, e.pitch);
                    }
                }
            }
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent e) {
        Plugin disabled = e.getPlugin();
        instanceScratch.clear();
        instanceScratch.addAll(instances.values());
        for (int i = 0, n = instanceScratch.size(); i < n; i++) {
            ModelInstance inst = instanceScratch.get(i);
            if (inst.owner() == disabled) destroy(inst);
        }
        instanceScratch.clear();
    }
}
