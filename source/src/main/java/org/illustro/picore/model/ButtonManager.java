package org.illustro.picore.model;

import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Physical 3D buttons on {@link ModelInstance}s: eye-raycast hover glow + click-to-press sink.
 */
public final class ButtonManager implements Listener {

    private static final double REACH = 5.5;
    private static final double NEAR = 10.0;
    private static final long PRESS_TICKS = 5;

    private final Plugin plugin;
    private final DisplayTracker tracker;
    private final Supplier<Collection<ModelInstance>> instances;
    private final Map<UUID, PacketDisplay> hover = new HashMap<>();
    /** Parts mid-press (sunk), so a second click can't take the sunk pose as the rest pose. */
    private final java.util.Set<PacketDisplay> pressing = new java.util.HashSet<>();
    private final Map<UUID, ModelInstance> hoverInstance = new HashMap<>();
    private final Map<UUID, Long> lastPress = new HashMap<>();
    private final List<ModelInstance> withButtons = new ArrayList<>();
    private BukkitTask task;

    public ButtonManager(Plugin plugin, DisplayTracker tracker, Supplier<Collection<ModelInstance>> instances) {
        this.plugin = plugin;
        this.tracker = tracker;
        this.instances = instances;
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
    }

    public void stop() {
        if (task != null) { task.cancel(); task = null; }
        HandlerList.unregisterAll(this);
        hover.clear();
        hoverInstance.clear();
        lastPress.clear();
    }

    private void tick() {
        withButtons.clear();
        for (ModelInstance inst : instances.get()) {
            if (!inst.buttons().isEmpty() && !inst.isDestroyed() && inst.anchor().isWorldLoaded()) withButtons.add(inst);
        }
        if (withButtons.isEmpty() && hover.isEmpty()) return;
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            PacketDisplay hit = null;
            ModelInstance hitInst = null;
            double best = Double.MAX_VALUE;
            Location eye = p.getEyeLocation();
            Vector dir = eye.getDirection();
            World w = eye.getWorld();
            for (ModelInstance inst : withButtons) {
                Location a = inst.anchor();
                if (a.getWorld() != w || a.distanceSquared(eye) > NEAR * NEAR) continue;
                for (PacketDisplay d : inst.buttons()) {
                    if (!d.canSee(p)) continue;
                    double t = rayBox(eye, dir, d);
                    if (t >= 0 && t < best) { best = t; hit = d; hitInst = inst; }
                }
            }
            PacketDisplay was = hover.get(p.getUniqueId());
            if (was == hit) continue;
            if (was != null) was.sendGlow(p, false);
            if (hit != null) hit.sendGlow(p, true);
            if (hit == null) {
                hover.remove(p.getUniqueId());
                hoverInstance.remove(p.getUniqueId());
            } else {
                hover.put(p.getUniqueId(), hit);
                hoverInstance.put(p.getUniqueId(), hitInst);
            }
        }
    }

    private static double rayBox(Location eye, Vector dir, PacketDisplay d) {
        MTransform t = d.transform();
        Location o = d.origin();
        float[] p = t.unrotateVec((float) (eye.getX() - o.getX() - t.tx),
                (float) (eye.getY() - o.getY() - t.ty), (float) (eye.getZ() - o.getZ() - t.tz));
        float[] v = t.unrotateVec((float) dir.getX(), (float) dir.getY(), (float) dir.getZ());
        double[] mn, mx;
        if (d.baseContent() != null && d.baseContent().centerAnchored()) {
            float[] f = d.baseContent().intrinsicFill();
            double hx = t.sx / f[0] / 2, hy = t.sy / f[1] / 2, hz = t.sz / f[2] / 2;
            mn = new double[]{-hx, -hy, -hz};
            mx = new double[]{hx, hy, hz};
        } else {
            mn = new double[]{0, 0, 0};
            mx = new double[]{t.sx, t.sy, t.sz};
        }
        double tmin = 0, tmax = REACH;
        for (int i = 0; i < 3; i++) {
            double o0 = p[i], d0 = v[i];
            if (Math.abs(d0) < 1e-8) { if (o0 < mn[i] || o0 > mx[i]) return -1; }
            else {
                double t1 = (mn[i] - o0) / d0, t2 = (mx[i] - o0) / d0;
                if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
                tmin = Math.max(tmin, t1);
                tmax = Math.min(tmax, t2);
                if (tmin > tmax) return -1;
            }
        }
        return tmin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onClick(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Action a = e.getAction();
        if (a != Action.RIGHT_CLICK_AIR && a != Action.RIGHT_CLICK_BLOCK
                && a != Action.LEFT_CLICK_AIR && a != Action.LEFT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        PacketDisplay d = hover.get(p.getUniqueId());
        ModelInstance inst = hoverInstance.get(p.getUniqueId());
        if (d == null || inst == null || d.button() == null || inst.isDestroyed()) return;
        e.setCancelled(true);

        long now = plugin.getServer().getCurrentTick();
        Long prev = lastPress.get(p.getUniqueId());
        if (prev != null && now - prev < 4) return;
        lastPress.put(p.getUniqueId(), now);

        p.playSound(d.origin().add(d.transform().tx, d.transform().ty, d.transform().tz),
                Sound.UI_BUTTON_CLICK, 0.5f, 1.2f);

        if (inst.buttonHandler() != null) {
            inst.buttonHandler().onPress(inst, p, d, d.button().action());
        }

        // static parts are pinned (locked) for speed - a press still moves them; only an animation lock stops it
        if (!pressing.contains(d) && (!d.locked() || d.pinned())) {
            pressing.add(d);
            MTransform rest = d.transform();
            double[] dir = d.button().push();
            float[] wDir = RenderedModel.yawAboutColumn(inst.facing())
                    .rotateVec((float) dir[0], (float) dir[1], (float) dir[2]);
            float depth = (float) d.button().depth();
            d.lock(true);
            d.forceTransform(rest.translated(wDir[0] * depth, wDir[1] * depth, wDir[2] * depth));
            tracker.refresh(d, 1);
            // parts that ride along (an icon or label on the cap)
            List<PacketDisplay> riders = new ArrayList<>();
            List<MTransform> riderRest = new ArrayList<>();
            if (!d.button().with().isEmpty())
                for (PacketDisplay x : inst.rendered().leaves())
                    if (x != d && x.partName() != null && d.button().with().contains(x.partName())
                            && (!x.locked() || x.pinned()) && !pressing.contains(x)) {
                        pressing.add(x);
                        MTransform r = x.transform();
                        riders.add(x); riderRest.add(r);
                        x.lock(true);
                        x.forceTransform(r.translated(wDir[0] * depth, wDir[1] * depth, wDir[2] * depth));
                        tracker.refresh(x, 1);
                    }
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                pressing.remove(d);
                pressing.removeAll(riders);
                if (!inst.isDestroyed()) {
                    d.forceTransform(rest);
                    d.lock(false);
                    tracker.refresh(d, 1);
                    for (int i = 0; i < riders.size(); i++) {
                        riders.get(i).forceTransform(riderRest.get(i));
                        riders.get(i).lock(false);
                        tracker.refresh(riders.get(i), 1);
                    }
                }
            }, PRESS_TICKS);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        hover.remove(u);
        hoverInstance.remove(u);
        lastPress.remove(u);
    }
}
