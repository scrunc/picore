package org.illustro.picore.model;

import org.bukkit.Location;
import org.illustro.picore.model.anim.DriverContext;
import org.illustro.picore.model.anim.FxRequest;
import org.illustro.picore.model.anim.TextAnimator;

import java.util.ArrayList;
import java.util.List;

/**
 * A live, placed (or moving) instance of a {@link Model} at an origin.
 */
public final class RenderedModel {

    private final ModelNode root;
    private final List<PacketDisplay> leaves = new ArrayList<>();
    private final MTransform[] worldScratch;
    private final DisplayContent[] contentScratch;
    private final MTransform.Mutable animScratch = new MTransform.Mutable();
    private final boolean animated;
    private final boolean hasFx;
    private final int recommendedIntervalTicks;
    private final Location origin;
    private MTransform rootWorld;
    private PacketDisplay carrier;

    public RenderedModel(ModelNode root, Location origin) { this(root, origin, 0f); }

    public RenderedModel(ModelNode root, Location origin, float yawDeg) {
        this.root = root;
        this.origin = origin.clone();
        this.rootWorld = yawAboutColumn(yawDeg);
        root.instantiate(rootWorld, DriverContext.idle(0.0), origin.clone(), leaves);
        int n = leaves.size();
        this.worldScratch = new MTransform[n];
        this.contentScratch = new DisplayContent[n];
        this.animated = root.animated();
        this.hasFx = root.hasFx();
        this.recommendedIntervalTicks = root.recommendedUpdateIntervalTicks();
    }

    public List<PacketDisplay> leaves() { return leaves; }
    public boolean animated() { return animated; }
    public boolean hasFx() { return hasFx; }
    public int recommendedIntervalTicks() { return recommendedIntervalTicks; }
    public Location origin() { return origin.clone(); }
    public MTransform rootWorld() { return rootWorld; }
    public PacketDisplay carrier() { return carrier; }

    void enableCarrier() {
        if (carrier != null || leaves.isEmpty()) return;
        float maxRadius = 0.5f;
        float maxHeight = 0.5f;
        for (PacketDisplay d : leaves) {
            MTransform t = d.transform();
            float ext = d.boundingExtent();
            maxRadius = Math.max(maxRadius, (float) Math.hypot(t.tx, t.tz) + ext);
            maxHeight = Math.max(maxHeight, Math.abs(t.ty) + ext + 0.5f);
        }
        this.carrier = PacketDisplay.createCarrier(origin, maxRadius * 2.0f, maxHeight);
        for (PacketDisplay d : leaves) d.attachCarrier(carrier);
    }

    public void moveTo(Location next) {
        if (next == null || next.getWorld() == null) return;
        origin.setWorld(next.getWorld());
        origin.setX(next.getX());
        origin.setY(next.getY());
        origin.setZ(next.getZ());
        if (carrier != null) {
            carrier.setOrigin(next, true);
            for (int i = 0, n = leaves.size(); i < n; i++) leaves.get(i).setOrigin(next, false);
        } else {
            for (int i = 0, n = leaves.size(); i < n; i++) leaves.get(i).setOrigin(next, true);
        }
    }

    public void setYaw(float yawDeg) { this.rootWorld = yawAboutColumn(yawDeg); }
    public void setRootTransform(MTransform rootWorld) { this.rootWorld = rootWorld == null ? MTransform.identity() : rootWorld; }

    public static MTransform yawAboutColumn(float yawDeg) {
        if (Math.abs(yawDeg % 360f) < 1e-4f) return MTransform.identity();
        double[] one = {1, 1, 1};
        MTransform toCentre = MTransform.of(new double[]{0.5, 0, 0.5}, one, new double[]{0, 0, 0});
        MTransform turn = MTransform.of(new double[]{0, 0, 0}, one, new double[]{yawDeg, 0, 0});
        MTransform back = MTransform.of(new double[]{-0.5, 0, -0.5}, one, new double[]{0, 0, 0});
        return toCentre.composeNoScale(turn).composeNoScale(back);
    }

    public void collectFx(DriverContext ctx, List<FxRequest> out) {
        root.collectFx(rootWorld, ctx, out);
    }

    public void recompute(DriverContext ctx) {
        root.composeInto(rootWorld, ctx, animScratch, worldScratch, contentScratch, 0, false);
        boolean textAnimation = TextAnimator.isTextAnimState(ctx.state);
        for (int i = 0, n = leaves.size(); i < n; i++) {
            PacketDisplay d = leaves.get(i);
            if (d.pinned()) continue;
            MTransform w = worldScratch[i];
            if (w != null) d.setTransform(w);
            DisplayContent next = contentScratch[i];
            // A panel's color frame is updated on a separate cadence from transforms.
            if (next != null || !textAnimation || !(d.baseContent() instanceof TextContent)) {
                d.setContent(next);
            }
        }
    }
}
