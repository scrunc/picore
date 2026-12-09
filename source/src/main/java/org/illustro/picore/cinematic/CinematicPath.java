package org.illustro.picore.cinematic;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleFunction;

/**
 * Procedural camera moves for {@link Cinematic.Builder#curve}. Each returns {@code t -> pose} for t in [0, 1]; the
 * builder applies the shot's easing to t first, so every move here is "linear in t" and exact (an orbit is a true
 * circle, a flyover is a constant-speed spline).
 */
public final class CinematicPath {

    private CinematicPath() { }

    /** Where the camera looks at progress t. */
    @FunctionalInterface
    public interface Aim {
        /** Target point for camera at {@code eye} at progress {@code t}; null keeps the curve's own heading. */
        Vector at(Vector eye, double t);

        static Aim point(Vector target) { Vector v = target.clone(); return (eye, t) -> v; }

        /** Glide the target from {@code from} to {@code to} (smoothstep). */
        static Aim pan(Vector from, Vector to) {
            Vector a = from.clone(), b = to.clone();
            return (eye, t) -> lerp(a, b, t * t * (3 - 2 * t));
        }
    }

    // ================================================================ moves

    /** Fixed camera looking at {@code aim} (which may pan). */
    public static DoubleFunction<Location> still(World w, Vector eye, Aim aim, float yaw, float pitch) {
        Vector e = eye.clone();
        return t -> pose(w, e, aim == null ? null : aim.at(e, t), yaw, pitch);
    }

    /** Straight line {@code from -> to}, aimed by {@code aim}. */
    public static DoubleFunction<Location> dolly(World w, Vector from, Vector to, Aim aim) {
        Vector a = from.clone(), b = to.clone();
        Vector heading = b.clone().subtract(a);
        return t -> {
            Vector e = lerp(a, b, t);
            Vector target = aim == null ? e.clone().add(heading) : aim.at(e, t);
            return pose(w, e, target, 0, 0);
        };
    }

    /**
     * Circle round {@code center}: the camera starts at compass angle {@code fromDeg} (Minecraft yaw convention: 0 =
     * south of the centre, 90 = west) and sweeps {@code sweepDeg} (negative = the other way). Radius and height above
     * the centre glide from the first to the second value, so it can spiral in, out, up or down.
     */
    public static DoubleFunction<Location> orbit(World w, Vector center, double r0, double r1, double h0, double h1,
                                                 double fromDeg, double sweepDeg, Aim aim) {
        Vector c = center.clone();
        return t -> {
            double a = Math.toRadians(fromDeg + sweepDeg * t);
            double r = r0 + (r1 - r0) * t, h = h0 + (h1 - h0) * t;
            Vector e = new Vector(c.getX() - Math.sin(a) * r, c.getY() + h, c.getZ() + Math.cos(a) * r);
            return pose(w, e, aim == null ? c : aim.at(e, t), 0, 0);
        };
    }

    /**
     * A constant-speed centripetal Catmull-Rom spline through {@code points} (no loops or overshoot at sharp corners).
     * With {@code aim} null the camera looks {@code ahead} blocks down the path, tilted by {@code tilt} degrees.
     */
    public static DoubleFunction<Location> flyover(World w, List<Vector> points, Aim aim, double ahead, float tilt) {
        Spline s = new Spline(points);
        double look = Math.max(0.5, ahead);
        return t -> {
            Vector e = s.at(t);
            Vector target;
            if (aim != null) target = aim.at(e, t);
            else {
                // Average two look-ahead points: steadier than one through tight bends.
                Vector a = s.atDistance(t, look), b = s.atDistance(t, look * 2);
                target = a.add(b).multiply(0.5);
                if (target.distanceSquared(e) < 1e-4) target = e.clone().add(s.tangent(t));
            }
            Location l = pose(w, e, target, 0, 0);
            if (aim == null && tilt != 0) l.setPitch(clampPitch(l.getPitch() + tilt));
            return l;
        };
    }

    /** {@code look-ahead} that turns to face {@code aim} over the last part of the move ({@code blendFrom}..1). */
    public static Aim aheadThen(DoubleFunction<Location> ahead, Aim aim, double blendFrom) {
        return (eye, t) -> {
            Location l = ahead.apply(t);
            Vector own = l.getDirection();
            if (t <= blendFrom) return eye.clone().add(own.multiply(16));
            double k = (t - blendFrom) / Math.max(1e-6, 1 - blendFrom);
            k = k * k * (3 - 2 * k);
            // Turn by ANGLE, the short way round. Mixing the two target points instead swings the aim through the
            // camera itself when the target is behind it (a flyaway that looks back), which whips the yaw 180°.
            Vector want = aim.at(eye, t).clone().subtract(eye);
            if (want.lengthSquared() < 1e-6) return eye.clone().add(own.multiply(16));
            Location from = new Location(null, 0, 0, 0).setDirection(own), to = new Location(null, 0, 0, 0).setDirection(want);
            double dy = ((to.getYaw() - from.getYaw()) % 360 + 540) % 360 - 180;
            Location mixed = new Location(null, 0, 0, 0, (float) (from.getYaw() + dy * k),
                    (float) (from.getPitch() + (to.getPitch() - from.getPitch()) * k));
            return eye.clone().add(mixed.getDirection().multiply(16));
        };
    }

    // ================================================================ spline

    /** Centripetal Catmull-Rom (alpha 0.5) with an arc-length table, so speed is even along the whole path. */
    static final class Spline {
        private final List<Vector> p = new ArrayList<>();
        private final double[] knots;           // centripetal parameter per point
        private final double[] lengths;         // cumulative arc length per sample
        private final double[] params;          // spline parameter per sample
        private final double total;

        Spline(List<Vector> points) {
            if (points.size() < 2) throw new IllegalArgumentException("a flyover needs at least 2 points");
            Vector first = points.get(0), second = points.get(1);
            Vector last = points.get(points.size() - 1), beforeLast = points.get(points.size() - 2);
            p.add(first.clone().multiply(2).subtract(second));                    // mirrored end points
            for (Vector v : points) p.add(v.clone());
            p.add(last.clone().multiply(2).subtract(beforeLast));
            knots = new double[p.size()];
            for (int i = 1; i < p.size(); i++) knots[i] = knots[i - 1] + Math.max(1e-4, Math.sqrt(p.get(i).distance(p.get(i - 1))));
            int samples = Math.max(64, (points.size() - 1) * 48);
            lengths = new double[samples + 1];
            params = new double[samples + 1];
            Vector prev = raw(0);
            for (int i = 1; i <= samples; i++) {
                double u = i / (double) samples;
                Vector v = raw(u);
                params[i] = u;
                lengths[i] = lengths[i - 1] + v.distance(prev);
                prev = v;
            }
            total = Math.max(1e-6, lengths[samples]);
        }

        double length() { return total; }

        /** Point at fraction t of the arc length. */
        Vector at(double t) { return raw(paramAt(Math.max(0, Math.min(1, t)) * total)); }

        /** Point {@code d} blocks further along than fraction t (extrapolated past the end). */
        Vector atDistance(double t, double d) {
            double s = Math.max(0, Math.min(1, t)) * total + d;
            if (s <= total) return raw(paramAt(s));
            return at(1).add(tangent(1).multiply(s - total));
        }

        Vector tangent(double t) {
            double s = Math.max(0, Math.min(1, t)) * total;
            Vector a = raw(paramAt(Math.max(0, s - 0.25))), b = raw(paramAt(Math.min(total, s + 0.25)));
            Vector d = b.subtract(a);
            return d.lengthSquared() < 1e-9 ? new Vector(0, 0, 1) : d.normalize();
        }

        private double paramAt(double s) {
            int lo = 0, hi = lengths.length - 1;
            while (hi - lo > 1) {
                int mid = (lo + hi) >>> 1;
                if (lengths[mid] < s) lo = mid; else hi = mid;
            }
            double span = lengths[hi] - lengths[lo];
            double f = span <= 1e-9 ? 0 : (s - lengths[lo]) / span;
            return params[lo] + (params[hi] - params[lo]) * f;
        }

        /** Global parameter u in [0,1] across the real (unmirrored) segments. */
        private Vector raw(double u) {
            int segs = p.size() - 3;
            double x = Math.max(0, Math.min(1, u)) * segs;
            int i = Math.min(segs - 1, (int) Math.floor(x));
            double local = x - i;
            Vector p0 = p.get(i), p1 = p.get(i + 1), p2 = p.get(i + 2), p3 = p.get(i + 3);
            double t0 = knots[i], t1 = knots[i + 1], t2 = knots[i + 2], t3 = knots[i + 3];
            double tt = t1 + (t2 - t1) * local;
            Vector a1 = mix(p0, p1, t0, t1, tt), a2 = mix(p1, p2, t1, t2, tt), a3 = mix(p2, p3, t2, t3, tt);
            Vector b1 = mix(a1, a2, t0, t2, tt), b2 = mix(a2, a3, t1, t3, tt);
            return mix(b1, b2, t1, t2, tt);
        }

        private static Vector mix(Vector a, Vector b, double ta, double tb, double t) {
            double d = tb - ta;
            if (Math.abs(d) < 1e-9) return a.clone();
            return a.clone().multiply((tb - t) / d).add(b.clone().multiply((t - ta) / d));
        }
    }

    // ================================================================ helpers

    static Vector lerp(Vector a, Vector b, double t) {
        return new Vector(a.getX() + (b.getX() - a.getX()) * t, a.getY() + (b.getY() - a.getY()) * t, a.getZ() + (b.getZ() - a.getZ()) * t);
    }

    private static float clampPitch(float p) { return Math.max(-89.9f, Math.min(89.9f, p)); }

    static Location pose(World w, Vector eye, Vector target, float yaw, float pitch) {
        Location l = new Location(w, eye.getX(), eye.getY(), eye.getZ(), yaw, pitch);
        if (target != null) {
            Vector dir = target.clone().subtract(eye);
            if (dir.lengthSquared() > 1e-6) l.setDirection(dir);
        }
        return l;
    }
}
