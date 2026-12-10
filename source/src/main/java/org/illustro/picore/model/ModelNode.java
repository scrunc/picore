package org.illustro.picore.model;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.illustro.picore.model.anim.AnimationFunction;
import org.illustro.picore.model.anim.ContentSwap;
import org.illustro.picore.model.anim.DriverContext;
import org.illustro.picore.model.anim.FxEmitter;
import org.illustro.picore.model.anim.FxRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A node in a model's transform tree (group or leaf display).
 */
public final class ModelNode {

    private final MTransform local;
    private final DisplayContent content;
    private byte billboard = 0;
    private final List<ModelNode> children = new ArrayList<>();
    private final Map<String, List<AnimationFunction>> anims = new LinkedHashMap<>();
    private final Map<String, ContentSwap> swaps = new LinkedHashMap<>();
    private final Map<String, List<FxEmitter>> fx = new LinkedHashMap<>();
    private String bindKey = null;
    private byte bindingDisplay = 8;
    private double px = 0, py = 0, pz = 0;
    private boolean inheritScale = false;
    private String name;
    private ButtonSpec button;
    private int brightness = -1;
    private Double renderDistance = null;

    private boolean headBone = false;

    private Boolean cachedAnimated;
    private Boolean cachedHasFx;

    private static DisplayContent air;

    private ModelNode(MTransform local, DisplayContent content) {
        this.local = local;
        this.content = content;
    }

    public static ModelNode group(MTransform local) { return new ModelNode(local, null); }
    public static ModelNode leaf(DisplayContent content, MTransform local) { return new ModelNode(local, content); }

    public ModelNode name(String name) { this.name = name; return this; }
    public String name() { return name; }
    public ModelNode button(ButtonSpec b) { this.button = b; return this; }
    public ModelNode pivot(double px, double py, double pz) { this.px = px; this.py = py; this.pz = pz; return this; }
    public ModelNode inheritScale(boolean inheritScale) { this.inheritScale = inheritScale; return this; }
    public ModelNode brightness(int level) { this.brightness = level < 0 ? -1 : Math.min(15, level); return this; }
    public ModelNode renderDistance(Double dist) { this.renderDistance = dist; return this; }
    public ModelNode billboard(byte billboard) { this.billboard = billboard; return this; }
    public ModelNode add(ModelNode child) { children.add(child); invalidateFlags(); return this; }

    /** Marks this bone as a head: it turns with {@link DriverContext#headYaw}/{@link DriverContext#headPitch}. */
    public ModelNode headBone(boolean head) { this.headBone = head; invalidateFlags(); return this; }
    public boolean headBone() { return headBone; }
    public List<ModelNode> children() { return java.util.Collections.unmodifiableList(children); }

    /** ModelEngine bone-name prefixes that tag a role; a lookup for "grab" also finds "p_grab". */
    private static final String[] ROLE_PREFIXES = {"hi_", "h_", "p_", "g_", "b_", "tag_", "seg_", "l_", "r_"};

    /** True when {@code nodeName} is {@code query}, ignoring case and any ModelEngine role prefix on the node. */
    public static boolean boneNameMatches(String nodeName, String query) {
        if (nodeName == null || query == null) return false;
        if (nodeName.equalsIgnoreCase(query)) return true;
        String n = nodeName.toLowerCase(java.util.Locale.ROOT);
        for (String p : ROLE_PREFIXES) {
            if (n.startsWith(p) && n.substring(p.length()).equalsIgnoreCase(query)) return true;
        }
        return false;
    }

    /**
     * World transform (relative to the model origin) of the first bone named {@code query}, evaluated now with
     * {@code ctx} - works whether or not anyone is watching (the render loop only animates watched models).
     */
    public MTransform findWorld(String query, MTransform parentWorld, DriverContext ctx) {
        MTransform world = composeStep(parentWorld, localAt(ctx, new MTransform.Mutable()));
        if (name != null && (name.equalsIgnoreCase(query))) return world;
        for (ModelNode c : children) {
            MTransform r = c.findWorld(query, world, ctx);
            if (r != null) return r;
        }
        return null;
    }

    /** Like {@link #findWorld} but also matches ModelEngine role prefixes ({@code p_grab} for "grab"). */
    public MTransform findWorldLoose(String query, MTransform parentWorld, DriverContext ctx) {
        MTransform exact = findWorld(query, parentWorld, ctx);
        return exact != null ? exact : findLoose(query, parentWorld, ctx);
    }

    private MTransform findLoose(String query, MTransform parentWorld, DriverContext ctx) {
        MTransform world = composeStep(parentWorld, localAt(ctx, new MTransform.Mutable()));
        if (boneNameMatches(name, query)) return world;
        for (ModelNode c : children) {
            MTransform r = c.findLoose(query, world, ctx);
            if (r != null) return r;
        }
        return null;
    }

    private boolean hiddenIn(DriverContext ctx) {
        return ctx.hidden != null && name != null && !ctx.hidden.isEmpty()
                && ctx.hidden.contains(name.toLowerCase(java.util.Locale.ROOT));
    }

    public ModelNode anim(String trigger, AnimationFunction fn) {
        anims.computeIfAbsent(trigger.toLowerCase(), k -> new ArrayList<>()).add(fn);
        invalidateFlags();
        return this;
    }

    public ModelNode anim(AnimationFunction fn) { return anim("always", fn); }

    public ModelNode swap(String trigger, ContentSwap swap) {
        swaps.put(trigger.toLowerCase(), swap);
        invalidateFlags();
        return this;
    }

    public ModelNode fx(String trigger, FxEmitter emitter) {
        fx.computeIfAbsent(trigger.toLowerCase(), k -> new ArrayList<>()).add(emitter);
        invalidateFlags();
        return this;
    }

    public ModelNode bind(String key, byte displayContext) {
        this.bindKey = (key == null || key.isBlank()) ? null : key.toLowerCase();
        this.bindingDisplay = displayContext;
        invalidateFlags();
        return this;
    }

    private void invalidateFlags() {
        cachedAnimated = null;
        cachedHasFx = null;
    }

    public boolean animated() {
        if (cachedAnimated != null) return cachedAnimated;
        if (!anims.isEmpty() || !swaps.isEmpty() || !fx.isEmpty() || bindKey != null || headBone) {
            return cachedAnimated = true;
        }
        for (ModelNode c : children) {
            if (c.animated()) return cachedAnimated = true;
        }
        return cachedAnimated = false;
    }

    public boolean hasFx() {
        if (cachedHasFx != null) return cachedHasFx;
        if (!fx.isEmpty()) return cachedHasFx = true;
        for (ModelNode c : children) {
            if (c.hasFx()) return cachedHasFx = true;
        }
        return cachedHasFx = false;
    }

    public int recommendedUpdateIntervalTicks() {
        int best = Integer.MAX_VALUE;
        if (!swaps.isEmpty() || bindKey != null) best = 2;
        for (List<AnimationFunction> list : anims.values()) {
            for (AnimationFunction fn : list) {
                best = Math.min(best, Math.max(2, fn.recommendedIntervalTicks()));
            }
        }
        for (ModelNode c : children) {
            if (c.animated()) best = Math.min(best, c.recommendedUpdateIntervalTicks());
        }
        return best == Integer.MAX_VALUE ? 2 : best;
    }

    private DisplayContent contentAt(DriverContext ctx) {
        if (bindKey != null) return boundItem(ctx.binding(bindKey));
        if (swaps.isEmpty()) return null;
        ContentSwap s = swaps.get(ctx.state.toLowerCase());
        if (s == null) s = swaps.get("always");
        return (s == null) ? null : s.pick(ctx);
    }

    private DisplayContent boundItem(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            if (air == null) air = new ItemContent(new ItemStack(Material.AIR), (byte) 8);
            return air;
        }
        return new ItemContent(item, bindingDisplay);
    }

    private MTransform localAt(DriverContext ctx, MTransform.Mutable scratch) {
        boolean center = content != null && content.centerAnchored();
        boolean head = headBone && (ctx.headYaw != 0f || ctx.headPitch != 0f);
        if (anims.isEmpty() && !head && px == 0 && py == 0 && pz == 0 && !center) return local;

        scratch.reset();
        List<AnimationFunction> always = anims.get("always");
        if (always != null) {
            for (int i = 0, n = always.size(); i < n; i++) scratch.blendIn(always.get(i).apply(ctx));
        }
        DriverContext.AnimLayer[] layers = ctx.layers;
        if (layers != null) {
            // Layered (ModelEngine-style): lowest first; an override layer replaces what lower layers did to this bone
            for (DriverContext.AnimLayer layer : layers) {
                if (layer == null) continue;
                List<AnimationFunction> list = anims.get(layer.state());
                if (list == null) continue;
                for (int i = 0, n = list.size(); i < n; i++) {
                    AnimationFunction fn = list.get(i);
                    MTransform d = fn instanceof org.illustro.picore.model.bb.KeyframeAnimator ka
                            ? ka.at(layer.time()) : fn.apply(ctx);
                    if (layer.override() && i == 0) scratch.lerpToward(d, layer.weight());
                    else scratch.blendWeighted(d, layer.weight());
                }
            }
        } else {
            List<AnimationFunction> byState = anims.get(ctx.state.toLowerCase());
            if (byState != null) {
                for (int i = 0, n = byState.size(); i < n; i++) scratch.blendIn(byState.get(i).apply(ctx));
            }
        }
        if (head) scratch.rotateYawPitch(ctx.headYaw, ctx.headPitch);

        if (center) {
            MTransform t = scratch.applyTo(local, 0, 0, 0);
            float[] f = content.intrinsicFill();
            return new MTransform(
                    t.tx + t.sx / 2f, t.ty + t.sy / 2f, t.tz + t.sz / 2f,
                    t.sx * f[0], t.sy * f[1], t.sz * f[2],
                    t.qx, t.qy, t.qz, t.qw);
        }
        return scratch.applyTo(local, px, py, pz);
    }

    private MTransform composeStep(MTransform parentWorld, MTransform local) {
        return inheritScale ? parentWorld.compose(local) : parentWorld.composeNoScale(local);
    }

    public void instantiate(MTransform parentWorld, DriverContext ctx, Location origin, List<PacketDisplay> out) {
        instantiate(parentWorld, ctx, origin, out, false);
    }

    void instantiate(MTransform parentWorld, DriverContext ctx, Location origin,
                     List<PacketDisplay> out, boolean parentAnimated) {
        boolean subtreeAnimated = parentAnimated || animated();
        MTransform world = composeStep(parentWorld, localAt(ctx, new MTransform.Mutable()));
        if (content != null) {
            PacketDisplay d = new PacketDisplay(origin, content, world)
                    .billboard(billboard)
                    .brightness(brightness)
                    .partName(name)
                    .button(button);
            if (renderDistance != null) d.customRenderDistance(renderDistance);
            d.bakeOrigin();
            if (!subtreeAnimated) d.pin();
            out.add(d);
        }
        for (ModelNode child : children) {
            child.instantiate(world, ctx, origin, out, subtreeAnimated);
        }
    }

    public void compose(MTransform parentWorld, DriverContext ctx,
                        List<MTransform> outWorld, List<DisplayContent> outContent) {
        MTransform world = composeStep(parentWorld, localAt(ctx, new MTransform.Mutable()));
        if (content != null) {
            outWorld.add(world);
            outContent.add(contentAt(ctx));
        }
        for (ModelNode child : children) child.compose(world, ctx, outWorld, outContent);
    }

    int composeInto(MTransform parentWorld, DriverContext ctx, MTransform.Mutable scratch,
                    MTransform[] outWorld, DisplayContent[] outContent, int idx, boolean parentAnimated) {
        boolean subtreeAnimated = parentAnimated || animated();
        MTransform world = composeStep(parentWorld, localAt(ctx, scratch));
        if (hiddenIn(ctx)) world = world.scaled(0f, 0f, 0f);      // part visibility: the subtree collapses
        if (content != null) {
            if (subtreeAnimated) {
                outWorld[idx] = world;
                outContent[idx] = contentAt(ctx);
            }
            idx++;
        }
        for (int i = 0, n = children.size(); i < n; i++) {
            idx = children.get(i).composeInto(world, ctx, scratch, outWorld, outContent, idx, subtreeAnimated);
        }
        return idx;
    }

    public void collectFx(MTransform parentWorld, DriverContext ctx, List<FxRequest> out) {
        if (!hasFx()) return;
        MTransform world = composeStep(parentWorld, localAt(ctx, new MTransform.Mutable()));
        if (!fx.isEmpty()) {
            List<FxEmitter> active = fx.get("always");
            List<FxEmitter> byState = fx.get(ctx.state.toLowerCase());
            if (active != null) for (FxEmitter e : active) if (e.fires(ctx)) out.add(new FxRequest(world, e));
            if (byState != null) for (FxEmitter e : byState) if (e.fires(ctx)) out.add(new FxRequest(world, e));
        }
        for (ModelNode child : children) child.collectFx(world, ctx, out);
    }
}
