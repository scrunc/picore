package org.illustro.picore.model.bb;

import org.illustro.picore.model.MTransform;
import org.illustro.picore.model.anim.AnimationFunction;
import org.illustro.picore.model.anim.DriverContext;

import java.util.List;

/**
 * Blockbench keyframe animator for a single bone and animation state.
 * Evaluates position (in blocks), rotation (XYZ Euler degrees), and scale channels
 * against {@link DriverContext#stateTime}.
 */
public final class KeyframeAnimator implements AnimationFunction {

    public enum LoopMode { ONCE, LOOP, HOLD }
    public enum Interp { LINEAR, CATMULLROM, STEP }

    public record Keyframe(double time, float x, float y, float z, Interp interp) { }

    private final double length;
    private final LoopMode loop;
    private final Keyframe[] pos;
    private final Keyframe[] rot;
    private final Keyframe[] scale;

    public KeyframeAnimator(double length, LoopMode loop,
                            List<Keyframe> pos, List<Keyframe> rot, List<Keyframe> scale) {
        this.length = Math.max(0.0, length);
        this.loop = loop == null ? LoopMode.ONCE : loop;
        this.pos = pos == null || pos.isEmpty() ? null : pos.toArray(Keyframe[]::new);
        this.rot = rot == null || rot.isEmpty() ? null : rot.toArray(Keyframe[]::new);
        this.scale = scale == null || scale.isEmpty() ? null : scale.toArray(Keyframe[]::new);
    }

    @Override
    public int recommendedIntervalTicks() {
        return 2;
    }

    @Override
    public MTransform apply(DriverContext ctx) {
        return at(ctx.stateTime);
    }

    public double length() { return length; }
    public LoopMode loop() { return loop; }

    /** The bone delta {@code seconds} into this animation (loops wrap, once/hold clamp to the end). */
    public MTransform at(double seconds) {
        double t = Math.max(0.0, seconds);
        if (loop == LoopMode.LOOP && length > 1e-6) {
            t = t % length;
        } else if (length > 1e-6 && t > length) {
            t = length;
        }

        float tx = 0f, ty = 0f, tz = 0f;
        if (pos != null) {
            float[] v = eval(pos, t);
            tx = v[0]; ty = v[1]; tz = v[2];
        }

        float rx = 0f, ry = 0f, rz = 0f;
        if (rot != null) {
            float[] v = eval(rot, t);
            rx = v[0]; ry = v[1]; rz = v[2];
        }

        float sx = 1f, sy = 1f, sz = 1f;
        if (scale != null) {
            float[] v = eval(scale, t);
            sx = v[0]; sy = v[1]; sz = v[2];
        }

        return MTransform.ofEulerXYZ(tx, ty, tz, sx, sy, sz, rx, ry, rz);
    }

    private static float[] eval(Keyframe[] kfs, double t) {
        int n = kfs.length;
        if (n == 1 || t <= kfs[0].time) {
            return new float[]{kfs[0].x, kfs[0].y, kfs[0].z};
        }
        if (t >= kfs[n - 1].time) {
            Keyframe last = kfs[n - 1];
            return new float[]{last.x, last.y, last.z};
        }
        int i = 0;
        while (i + 1 < n && kfs[i + 1].time <= t) i++;
        Keyframe a = kfs[i];
        Keyframe b = kfs[i + 1];
        double dt = b.time - a.time;
        if (dt <= 1e-9 || a.interp == Interp.STEP) {
            return new float[]{a.x, a.y, a.z};
        }
        double u = (t - a.time) / dt;
        if (a.interp == Interp.CATMULLROM || b.interp == Interp.CATMULLROM) {
            Keyframe p0 = i > 0 ? kfs[i - 1] : a;
            Keyframe p3 = i + 2 < n ? kfs[i + 2] : b;
            return new float[]{
                    catmull(p0.x, a.x, b.x, p3.x, (float) u),
                    catmull(p0.y, a.y, b.y, p3.y, (float) u),
                    catmull(p0.z, a.z, b.z, p3.z, (float) u)
            };
        }
        float f = (float) u;
        return new float[]{
                a.x + (b.x - a.x) * f,
                a.y + (b.y - a.y) * f,
                a.z + (b.z - a.z) * f
        };
    }

    private static float catmull(float p0, float p1, float p2, float p3, float t) {
        float t2 = t * t;
        float t3 = t2 * t;
        return 0.5f * ((2f * p1)
                + (-p0 + p2) * t
                + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2
                + (-p0 + 3f * p1 - 3f * p2 + p3) * t3);
    }
}
