package org.illustro.picore.model;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.illustro.picore.model.anim.DriverContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

/**
 * A live, managed {@link RenderedModel} registered with {@link PiModels}.
 */
public final class ModelInstance {

    @FunctionalInterface
    public interface ButtonHandler {
        void onPress(ModelInstance instance, Player player, PacketDisplay button, String action);
    }

    private final UUID id = UUID.randomUUID();
    private final Plugin owner;
    private final Model model;
    private final RenderedModel rendered;
    private final RenderedModel lodRendered;
    private final List<PacketDisplay> allLeaves;
    private final List<PacketDisplay> buttons = new ArrayList<>();
    private final double phaseOffset = ThreadLocalRandom.current().nextDouble(0.0, 100.0);

    private float facing;
    private boolean moving;
    private Entity attachedEntity;
    private Vector attachOffset = new Vector(0, 0, 0);
    private boolean followYaw = false;
    private long nextAnimTick = 0L;

    private String state = "IDLE";
    private long stateStartNs = System.nanoTime();
    private double progress = 0.0;
    private double level = 0.0;
    private double fuel = 0.0;
    private int tier = 1;
    private double tierLevel = 0.0;
    private final Map<String, ItemStack> bindings = new HashMap<>();

    private ButtonHandler buttonHandler;
    private Predicate<Player> viewerFilter;
    private java.util.function.Consumer<String> customCueHandler;
    private boolean destroyed = false;

    ModelInstance(Plugin owner, Model model, Location origin, float yawDeg, boolean moving) {
        this.owner = owner;
        this.model = model;
        this.facing = yawDeg;
        this.moving = moving;
        this.rendered = model.render(origin, yawDeg);
        if (moving) this.rendered.enableCarrier();

        this.lodRendered = model.hasLod() ? model.renderLod(origin, yawDeg) : null;
        if (this.lodRendered != null) {
            if (moving) this.lodRendered.enableCarrier();
            double lodDist = model.defaultLodDistance();
            for (PacketDisplay d : rendered.leaves()) {
                d.hasLodProxy(true);
                if (d.customRenderDistance() == null) d.customRenderDistance(lodDist);
            }
            for (PacketDisplay d : lodRendered.leaves()) {
                d.lod(true);
                d.minRenderDistance(Math.max(0.0, lodDist - 1.0));
            }
        }

        if (lodRendered == null) {
            this.allLeaves = rendered.leaves();
        } else {
            List<PacketDisplay> combined = new ArrayList<>(rendered.leaves().size() + lodRendered.leaves().size());
            combined.addAll(rendered.leaves());
            combined.addAll(lodRendered.leaves());
            this.allLeaves = Collections.unmodifiableList(combined);
        }

        for (PacketDisplay d : rendered.leaves()) {
            if (moving) d.moving(true);
            if (d.button() != null) buttons.add(d);
        }
        if (lodRendered != null && moving) {
            for (PacketDisplay d : lodRendered.leaves()) d.moving(true);
        }
    }

    public UUID id() { return id; }
    public Plugin owner() { return owner; }
    public Model model() { return model; }
    public RenderedModel rendered() { return rendered; }
    public RenderedModel lodRendered() { return lodRendered; }
    List<PacketDisplay> allLeaves() { return allLeaves; }
    public List<PacketDisplay> buttons() { return Collections.unmodifiableList(buttons); }
    public Location anchor() { return rendered.origin(); }
    public float facing() { return facing; }
    public boolean isMoving() { return moving; }
    public boolean isDestroyed() { return destroyed; }

    long nextAnimTick() { return nextAnimTick; }
    void nextAnimTick(long tick) { this.nextAnimTick = tick; }

    public ModelInstance setState(String state) {
        String next = state == null ? "IDLE" : state;
        if (!next.equalsIgnoreCase(this.state)) {
            this.state = next;
            this.stateStartNs = System.nanoTime();
        }
        return this;
    }

    public ModelInstance restartState(String state) {
        this.state = state == null ? "IDLE" : state;
        this.stateStartNs = System.nanoTime();
        return this;
    }
    public String state() { return state; }
    public ModelInstance setProgress(double progress) { this.progress = progress; return this; }
    public ModelInstance setLevel(double level) { this.level = level; return this; }
    public ModelInstance setFuel(double fuel) { this.fuel = fuel; return this; }
    public ModelInstance setTier(int tier, double tierLevel) { this.tier = tier; this.tierLevel = tierLevel; return this; }

    public ModelInstance setBinding(String key, ItemStack item) {
        if (key == null) return this;
        if (item == null) bindings.remove(key.toLowerCase());
        else bindings.put(key.toLowerCase(), item);
        return this;
    }

    public ModelInstance onButtonPress(ButtonHandler handler) { this.buttonHandler = handler; return this; }
    public ButtonHandler buttonHandler() { return buttonHandler; }

    public ModelInstance onCustomCueAction(java.util.function.Consumer<String> handler) {
        this.customCueHandler = handler;
        return this;
    }
    public java.util.function.Consumer<String> customCueHandler() { return customCueHandler; }

    public ModelInstance setViewerFilter(Predicate<Player> filter) {
        this.viewerFilter = filter;
        for (PacketDisplay d : allLeaves) d.viewerFilter(filter);
        return this;
    }

    public ModelInstance setCustomRenderDistance(Double distance) {
        for (PacketDisplay d : rendered.leaves()) d.customRenderDistance(distance);
        if (lodRendered != null && distance != null) {
            for (PacketDisplay d : lodRendered.leaves()) d.minRenderDistance(Math.max(0.0, distance - 1.0));
        }
        return this;
    }

    public void moveTo(Location next) {
        rendered.moveTo(next);
        if (lodRendered != null) lodRendered.moveTo(next);
    }

    public void setYaw(float yawDeg) {
        this.facing = yawDeg;
        rendered.setYaw(yawDeg);
        if (lodRendered != null) lodRendered.setYaw(yawDeg);
    }

    public void setRootTransform(MTransform rootWorld) {
        rendered.setRootTransform(rootWorld);
        if (lodRendered != null) lodRendered.setRootTransform(rootWorld);
    }

    public ModelInstance attachTo(Entity entity, Vector offset, boolean followYaw) {
        this.attachedEntity = entity;
        this.attachOffset = offset == null ? new Vector(0, 0, 0) : offset.clone();
        this.followYaw = followYaw;
        if (!this.moving) {
            this.moving = true;
            this.rendered.enableCarrier();
            if (this.lodRendered != null) this.lodRendered.enableCarrier();
            for (PacketDisplay d : allLeaves) d.moving(true);
        }
        return this;
    }

    public Entity attachedEntity() { return attachedEntity; }

    boolean syncAttachedEntity() {
        if (attachedEntity == null) return false;
        if (!attachedEntity.isValid() || attachedEntity.isDead()) return false;
        Location loc = attachedEntity.getLocation().add(attachOffset);
        if (followYaw) setYaw(loc.getYaw());
        moveTo(loc);
        return true;
    }

    DriverContext context(double serverClockSec, double dt) {
        double stateTime = Math.max(0.0, (System.nanoTime() - stateStartNs) / 1_000_000_000.0);
        return new DriverContext(serverClockSec + phaseOffset, stateTime, progress, state, tier, fuel, level, tierLevel, dt, bindings);
    }

    void markDestroyed() {
        this.destroyed = true;
        this.attachedEntity = null;
    }
}
