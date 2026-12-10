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

    // ---- layered animation (PiCore 1.11, ModelEngine-style) ----
    private static final class Layer {
        final String state;
        final Model.AnimInfo info;
        final int priority;
        final long order;
        long startNs;
        double speed, lerpIn, lerpOut;
        long stopNs = -1L;
        double lastTime = -1.0;
        int nextEvent = 0;

        Layer(String state, Model.AnimInfo info, int priority, long order) {
            this.state = state; this.info = info; this.priority = priority; this.order = order;
        }

        double time(long now) { return Math.max(0.0, (now - startNs) / 1e9 * speed); }
    }
    private final List<Layer> layers = new ArrayList<>(4);
    private long layerOrder = 0L;
    private final java.util.Set<String> hiddenBones = new java.util.HashSet<>();
    private float headYaw = 0f, headPitch = 0f;
    private java.util.function.Consumer<String> animEventHandler;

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

    // ------------------------------------------------------------------ layered animation

    /**
     * Plays a Blockbench animation state as a layer on top of what's playing (ModelEngine {@code state{}}).
     * Higher {@code priority} layers sit above lower ones; equal priority = newest on top. Playing a state that is
     * already playing restarts it when {@code restart}, otherwise only refreshes its speed and blend times.
     *
     * @param lerpIn  seconds to blend in (0 = snap)
     * @param lerpOut seconds to blend out when it ends or is stopped
     * @return false when the model has no such animation
     */
    public boolean playAnimation(String state, int priority, double lerpIn, double lerpOut, double speed, boolean restart) {
        if (state == null) return false;
        String key = state.toLowerCase(java.util.Locale.ROOT);
        Model.AnimInfo info = model.animation(key);
        if (info == null) return false;
        long now = System.nanoTime();
        for (Layer l : layers) {
            if (!l.state.equals(key)) continue;
            l.speed = speed <= 0 ? 1.0 : speed;
            l.lerpIn = Math.max(0, lerpIn);
            l.lerpOut = Math.max(0, lerpOut);
            if (restart || l.stopNs >= 0) {
                l.startNs = now;
                l.stopNs = -1L;
                l.lastTime = -1.0;
                l.nextEvent = 0;
            }
            return true;
        }
        Layer l = new Layer(key, info, priority, layerOrder++);
        l.startNs = now;
        l.speed = speed <= 0 ? 1.0 : speed;
        l.lerpIn = Math.max(0, lerpIn);
        l.lerpOut = Math.max(0, lerpOut);
        layers.add(l);
        layers.sort((a, b) -> a.priority != b.priority ? Integer.compare(a.priority, b.priority) : Long.compare(a.order, b.order));
        return true;
    }

    public boolean playAnimation(String state) { return playAnimation(state, 10, 0.1, 0.1, 1.0, true); }

    /** Stops a playing state: it blends out over its lerp-out (or at once when {@code instant}). */
    public void stopAnimation(String state, boolean instant) {
        if (state == null) return;
        String key = state.toLowerCase(java.util.Locale.ROOT);
        long now = System.nanoTime();
        layers.removeIf(l -> l.state.equals(key) && (instant || l.lerpOut <= 0));
        for (Layer l : layers) if (l.state.equals(key) && l.stopNs < 0) l.stopNs = now;
    }

    /** Stops every layer with priority in [min, max]. */
    public void stopAnimations(int minPriority, int maxPriority, boolean instant) {
        long now = System.nanoTime();
        layers.removeIf(l -> l.priority >= minPriority && l.priority <= maxPriority && (instant || l.lerpOut <= 0));
        for (Layer l : layers) if (l.priority >= minPriority && l.priority <= maxPriority && l.stopNs < 0) l.stopNs = now;
    }

    /** True while the state is playing and not already blending out. */
    public boolean isPlaying(String state) {
        if (state == null) return false;
        String key = state.toLowerCase(java.util.Locale.ROOT);
        for (Layer l : layers) if (l.state.equals(key) && l.stopNs < 0) return true;
        return false;
    }

    /** True when a layer at {@code minPriority} or above is playing (an action is running over the base pose). */
    public boolean isPlayingAbove(int minPriority) {
        for (Layer l : layers) if (l.priority >= minPriority && l.stopNs < 0) return true;
        return false;
    }

    public boolean hasLayers() { return !layers.isEmpty(); }

    /** Receives every timeline event ({@code "mm:skill"}, {@code "pi:skill"} ...) of playing animations. */
    public ModelInstance onAnimationEvent(java.util.function.Consumer<String> handler) {
        this.animEventHandler = handler;
        return this;
    }

    /** Head look relative to the body (degrees, PiCore space: + yaw turns left, + pitch looks up). */
    public void setHeadRotation(float yawDeg, float pitchDeg) {
        this.headYaw = yawDeg;
        this.headPitch = pitchDeg;
    }

    /** Hides or shows a bone with its whole subtree (ModelEngine {@code partvis}). */
    public void setPartVisible(String bone, boolean visible) {
        if (bone == null) return;
        String key = bone.toLowerCase(java.util.Locale.ROOT);
        if (visible) hiddenBones.remove(key); else hiddenBones.add(key);
        // the compiled bone may carry a role prefix ("h_eyes2" for "eyes2"): hide that too
        collectPrefixed(model.root(), key, visible);
    }

    private void collectPrefixed(ModelNode node, String key, boolean visible) {
        if (node == null) return;
        String n = node.name();
        if (n != null && !n.equalsIgnoreCase(key) && ModelNode.boneNameMatches(n, key)) {
            if (visible) hiddenBones.remove(n.toLowerCase(java.util.Locale.ROOT));
            else hiddenBones.add(n.toLowerCase(java.util.Locale.ROOT));
        }
        for (ModelNode c : node.children()) collectPrefixed(c, key, visible);
    }

    /**
     * Where a bone is right now (its pivot), evaluated with the current animation layers whether or not the model
     * is being rendered. Bone names match ModelEngine-style: "grab" finds "p_grab". Null when there's no such bone.
     */
    public Location boneLocation(String bone) {
        if (bone == null || model.root() == null) return null;
        DriverContext ctx = context(System.nanoTime() / 1e9, 0.05);
        MTransform w = model.root().findWorldLoose(bone, rendered.rootWorld(), ctx);
        if (w == null) return null;
        return rendered.origin().add(w.tx, w.ty, w.tz);
    }

    /**
     * Advances the layers: fires timeline events that were passed, ends ONCE animations after their length and
     * drops layers that finished blending out. Called every model tick by PiCore, watched or not.
     */
    void advanceLayers(long now) {
        if (layers.isEmpty()) return;
        for (int i = 0; i < layers.size(); i++) {
            Layer l = layers.get(i);
            double t = l.time(now);
            List<Model.AnimEvent> evs = l.info.events();
            if (!evs.isEmpty() && animEventHandler != null && l.stopNs < 0) {
                double len = l.info.length();
                if (l.info.loop() == org.illustro.picore.model.bb.KeyframeAnimator.LoopMode.LOOP && len > 1e-6) {
                    // loops: replay the events each lap
                    double lap = Math.floor(t / len), lastLap = l.lastTime < 0 ? 0 : Math.floor(l.lastTime / len);
                    if (lap > lastLap) l.nextEvent = 0;
                    t = t % len;
                }
                while (l.nextEvent < evs.size() && evs.get(l.nextEvent).time() <= t) {
                    String script = evs.get(l.nextEvent++).script();
                    try { animEventHandler.accept(script); }
                    catch (RuntimeException ex) { owner.getLogger().warning("Model event '" + script + "' failed: " + ex); }
                }
            }
            l.lastTime = l.time(now);
            if (l.stopNs < 0 && l.info.loop() == org.illustro.picore.model.bb.KeyframeAnimator.LoopMode.ONCE
                    && l.lastTime >= l.info.length()) {
                l.stopNs = now;
            }
        }
        layers.removeIf(l -> l.stopNs >= 0 && (now - l.stopNs) / 1e9 >= l.lerpOut);
    }

    DriverContext context(double serverClockSec, double dt) {
        double stateTime = Math.max(0.0, (System.nanoTime() - stateStartNs) / 1_000_000_000.0);
        DriverContext ctx = new DriverContext(serverClockSec + phaseOffset, stateTime, progress, state, tier, fuel, level, tierLevel, dt, bindings);
        if (!layers.isEmpty()) {
            long now = System.nanoTime();
            DriverContext.AnimLayer[] out = new DriverContext.AnimLayer[layers.size()];
            for (int i = 0; i < out.length; i++) {
                Layer l = layers.get(i);
                double t = l.time(now);
                float w = l.lerpIn > 0 ? (float) Math.min(1.0, t / l.speed / l.lerpIn) : 1f;
                if (l.stopNs >= 0) {
                    float fade = l.lerpOut > 0 ? (float) Math.max(0.0, 1.0 - (now - l.stopNs) / 1e9 / l.lerpOut) : 0f;
                    w = Math.min(w, fade);
                    // a finished ONCE animation holds its last frame while it fades
                    if (l.info.loop() != org.illustro.picore.model.bb.KeyframeAnimator.LoopMode.LOOP) {
                        t = Math.min(t, l.info.length());
                    }
                }
                out[i] = new DriverContext.AnimLayer(l.state, t, w, l.info.override());
            }
            ctx.layers = out;
        }
        if (!hiddenBones.isEmpty()) ctx.hidden = hiddenBones;
        ctx.headYaw = headYaw;
        ctx.headPitch = headPitch;
        return ctx;
    }

    void markDestroyed() {
        this.destroyed = true;
        this.attachedEntity = null;
    }
}
