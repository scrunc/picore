package org.illustro.picore.cinematic;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * One camera shot: a start pose, keyframes the camera glides through (each with its own travel time and easing),
 * and effects pinned to ticks on the timeline. Immutable once built; play it with {@link PiCinematic}.
 *
 * <pre>{@code
 * Cinematic shot = Cinematic.builder(sky)
 *         .now(CinematicEffect.title("&6&lDUEL", "", 5, 30, 10))
 *         .to(Cinematic.look(nearA, faceA), 30)          // swoop to player A
 *         .hold(20)
 *         .to(wide, 30, Cinematic.Ease.OUT)
 *         .now(CinematicEffect.shake(10, 0.15))
 *         .build();
 * }</pre>
 *
 * <p><b>Path (v2):</b> with {@link Builder#smooth(boolean) smooth} on (the default) the camera flies ONE curve through
 * every keyframe (Catmull-Rom on position, unwrapped yaw and pitch) instead of straight lines with a kink at each key;
 * holds stay perfectly still and cuts stay cuts. {@link Builder#track} follows a moving entity, and
 * {@link Builder#lookAt} keeps the camera aimed at something while it moves.
 */
public final class Cinematic {

    /** How a keyframe segment accelerates. SINE / IN_OUT / QUINT are the gentle "film" curves. */
    public enum Ease {
        LINEAR, SMOOTH, IN, OUT, SINE, IN_OUT, QUINT, EXPO, IN_SINE, OUT_SINE, OUT_BACK;

        public double apply(double t) {
            t = Math.max(0, Math.min(1, t));
            return switch (this) {
                case LINEAR -> t;
                case SMOOTH -> t * t * (3 - 2 * t);
                case IN -> t * t * t;
                case OUT -> 1 - Math.pow(1 - t, 3);
                case SINE -> -(Math.cos(Math.PI * t) - 1) / 2;
                case IN_OUT -> t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
                case QUINT -> t < 0.5 ? 16 * Math.pow(t, 5) : 1 - Math.pow(-2 * t + 2, 5) / 2;
                case EXPO -> t == 0 ? 0 : t == 1 ? 1 : t < 0.5 ? Math.pow(2, 20 * t - 10) / 2 : (2 - Math.pow(2, -20 * t + 10)) / 2;
                case IN_SINE -> 1 - Math.cos(t * Math.PI / 2);
                case OUT_SINE -> Math.sin(t * Math.PI / 2);
                case OUT_BACK -> { double c1 = 1.70158, c3 = c1 + 1; yield 1 + c3 * Math.pow(t - 1, 3) + c1 * Math.pow(t - 1, 2); }
            };
        }

        /** Lenient name lookup ("sine", "in-out", "ease_out" ...); SMOOTH when unknown. */
        public static Ease of(String name) {
            if (name == null) return SMOOTH;
            String n = name.trim().toUpperCase(java.util.Locale.ROOT).replace('-', '_').replace("EASE_", "");
            try { return valueOf(n); } catch (IllegalArgumentException e) { return SMOOTH; }
        }
    }

    /** A named part of the film (drives the chapter HUD). */
    public record Chapter(int tick, String name) { }

    /**
     * A segment: glide to {@code pose} (or follow {@code follow} + {@code offset}, or run {@code curve}) over
     * {@code ticks}. For a curve, {@code pose} is where it ends.
     */
    private record Key(Location pose, int ticks, Ease ease, Entity follow, Vector offset, java.util.function.DoubleFunction<Location> curve) {
        boolean dynamic() { return follow != null; }
        boolean procedural() { return curve != null; }
    }

    private final String name;
    private final Location start;
    private final List<Key> keys;
    private final double[] yaw;                                   // unwrapped yaw of start + every static key
    private final Map<Integer, List<CinematicEffect>> effects;
    private final TreeMap<Integer, Supplier<Location>> aims;      // from tick -> aim target (null = stop aiming)
    private final int length;
    private final boolean bodyDouble, smooth, skippable;
    private final List<CinematicActor> actors;
    private final CinematicStyle style;
    private final List<Chapter> chapters;
    private final boolean lens;

    private Cinematic(Builder b) {
        this.style = b.style;
        this.chapters = List.copyOf(b.chapters);
        this.lens = b.lens || b.style.letterbox() || b.style.fadeIn() > 0 || b.style.fadeOut() > 0;
        this.name = b.name;
        this.start = b.start.clone();
        this.keys = List.copyOf(b.keys);
        TreeMap<Integer, List<CinematicEffect>> fx = new TreeMap<>();
        b.effects.forEach((k, v) -> fx.put(k, List.copyOf(v)));
        this.effects = Collections.unmodifiableMap(fx);
        this.aims = new TreeMap<>(b.aims);
        int len = b.cursor;
        for (int t : fx.keySet()) len = Math.max(len, t);
        for (CinematicActor a : b.actors) len = Math.max(len, a.end());
        this.length = len;
        this.actors = List.copyOf(b.actors);
        this.bodyDouble = b.bodyDouble;
        this.smooth = b.smooth;
        this.skippable = b.skippable;
        yaw = new double[keys.size() + 1];
        yaw[0] = start.getYaw();
        for (int i = 0; i < keys.size(); i++) {
            Location p = keys.get(i).pose;
            float from = (float) (i == 0 ? start.getYaw() : keys.get(i - 1).pose == null ? yaw[i] : keys.get(i - 1).pose.getYaw());
            yaw[i + 1] = yaw[i] + (p == null ? 0 : shortest(from, p.getYaw()));
        }
    }

    public static Builder builder(Location start) { return new Builder(start); }

    /** A camera pose at {@code eye} looking at {@code target}. */
    public static Location look(Location eye, Location target) {
        Location l = eye.clone();
        Vector dir = target.toVector().subtract(eye.toVector());
        if (dir.lengthSquared() > 1e-6) l.setDirection(dir);
        return l;
    }

    /** Name given by the builder (saved cinematics: their id), or null. */
    public String name() { return name; }

    /** Total ticks, including effects scheduled past the last keyframe. */
    public int length() { return length; }

    public Location start() { return start.clone(); }

    /** Viewers who are not already spectators leave a skinned stand-in where they stood. */
    public boolean bodyDouble() { return bodyDouble; }

    /** Viewers may sneak to leave it early. */
    public boolean skippable() { return skippable; }

    /** Fake players acting in the shot (only its viewers see them). */
    public List<CinematicActor> actors() { return actors; }

    /** Film-wide look and feel: letterbox, fades, sky time, music, atmosphere, sway, chapter HUD. */
    public CinematicStyle style() { return style; }

    /** Named chapters in timeline order (may be empty). */
    public List<Chapter> chapters() { return chapters; }

    /** Whether playback mounts the lens (letterbox bars + fade plate) on the camera. */
    public boolean lens() { return lens; }

    /** The chapter playing at {@code tick}, or null before the first. */
    public Chapter chapterAt(int tick) {
        Chapter at = null;
        for (Chapter c : chapters) if (c.tick() <= tick) at = c;
        return at;
    }

    List<CinematicEffect> effectsAt(int tick) { return effects.getOrDefault(tick, List.of()); }

    /** Camera positions along the whole path (curves sampled) - for preloading the chunks it flies over. */
    List<Location> staticPoses() {
        List<Location> out = new ArrayList<>();
        out.add(start.clone());
        for (Key k : keys) {
            if (k.procedural()) {
                int n = Math.max(2, k.ticks / 10);
                for (int i = 1; i <= n; i++) out.add(k.curve.apply(i / (double) n).clone());
            } else if (k.pose != null) out.add(k.pose.clone());
        }
        return out;
    }

    // ================================================================= the path

    /** The camera pose at {@code tick} (clamped to the end of the path). */
    public Location poseAt(int tick) {
        Location pose = pathAt(tick);
        var aim = aims.floorEntry(tick);
        if (aim != null && aim.getValue() != null) {
            Location target = aim.getValue().get();
            if (target != null && target.getWorld() != null && target.getWorld().equals(pose.getWorld())) pose = look(pose, target);
        }
        return pose;
    }

    private Location pathAt(int tick) {
        int t = tick;
        for (int i = 0; i < keys.size(); i++) {
            Key k = keys.get(i);
            if (t <= k.ticks) {
                double f = k.ticks <= 0 ? 1 : k.ease.apply(Math.max(0, Math.min(1, t / (double) k.ticks)));
                return segment(i, f);
            }
            t -= k.ticks;
        }
        return keys.isEmpty() ? start.clone() : end(keys.size() - 1);
    }

    /** Where segment {@code i} ends (a followed entity's pose is live). */
    private Location end(int i) {
        Key k = keys.get(i);
        return k.dynamic() ? followPose(k) : k.pose.clone();
    }

    private Location from(int i) { return i == 0 ? start.clone() : end(i - 1); }

    private static Location followPose(Key k) {
        Location at = k.follow.getLocation();
        Location eye = k.follow instanceof LivingEntity le ? le.getEyeLocation() : at;
        Location cam = at.clone().add(k.offset);
        return look(cam, eye);
    }

    private Location segment(int i, double f) {
        Key k = keys.get(i);
        if (k.procedural()) return k.curve.apply(f).clone();      // exact procedural move (orbit, spline, dolly ...)
        Location a = from(i);
        if (k.dynamic()) {                                         // follow: glide in from the last pose, then stick
            Location b = followPose(k);
            return k.ticks <= 0 ? b : lerp(a, b, Math.min(1, f * 4));
        }
        Location b = k.pose;
        if (!smooth || same(a, b) || (i > 0 && keys.get(i - 1).dynamic())) return lerp(a, b, f);
        // Catmull-Rom through the neighbours; a neighbour across a cut / hold / follow is replaced by the endpoint
        Location p0 = usable(i - 1) ? from(i - 1) : a, p3 = usable(i + 1) ? keys.get(i + 1).pose : b;
        double y0 = usable(i - 1) ? yaw[i - 1] : yaw[i], y1 = yaw[i], y2 = yaw[i + 1], y3 = usable(i + 1) ? yaw[i + 2] : yaw[i + 1];
        Location l = a.clone();
        l.setX(cr(p0.getX(), a.getX(), b.getX(), p3.getX(), f));
        l.setY(cr(p0.getY(), a.getY(), b.getY(), p3.getY(), f));
        l.setZ(cr(p0.getZ(), a.getZ(), b.getZ(), p3.getZ(), f));
        l.setYaw((float) cr(y0, y1, y2, y3, f));
        l.setPitch((float) Math.max(-90, Math.min(90, cr(p0.getPitch(), a.getPitch(), b.getPitch(), p3.getPitch(), f))));
        return l;
    }

    /** May segment {@code j} lend its far point as a spline neighbour? (exists, moves, isn't a cut or a follow) */
    private boolean usable(int j) {
        if (j < 0 || j >= keys.size()) return false;
        Key k = keys.get(j);
        if (k.dynamic() || k.procedural() || k.ticks <= 0) return false;
        if (j > 0 && keys.get(j - 1).procedural()) return false;
        Location a = j == 0 ? start : keys.get(j - 1).pose;
        return a != null && !same(a, k.pose);
    }

    private static double cr(double p0, double p1, double p2, double p3, double t) {
        double t2 = t * t, t3 = t2 * t;
        return 0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
    }

    private static boolean same(Location a, Location b) {
        return a.distanceSquared(b) < 1e-6 && Math.abs(shortest(a.getYaw(), b.getYaw())) < 1e-3 && Math.abs(a.getPitch() - b.getPitch()) < 1e-3;
    }

    private static double shortest(float a, float b) { return ((b - a) % 360 + 540) % 360 - 180; }

    private static Location lerp(Location a, Location b, double f) {
        Location l = a.clone();
        l.setX(a.getX() + (b.getX() - a.getX()) * f);
        l.setY(a.getY() + (b.getY() - a.getY()) * f);
        l.setZ(a.getZ() + (b.getZ() - a.getZ()) * f);
        l.setYaw((float) (a.getYaw() + shortest(a.getYaw(), b.getYaw()) * f));
        l.setPitch((float) (a.getPitch() + (b.getPitch() - a.getPitch()) * f));
        return l;
    }

    // ================================================================= building

    public static final class Builder {
        private final Location start;
        private final List<Key> keys = new ArrayList<>();
        private final Map<Integer, List<CinematicEffect>> effects = new TreeMap<>();
        private final TreeMap<Integer, Supplier<Location>> aims = new TreeMap<>();
        private final List<CinematicActor> actors = new ArrayList<>();
        private final List<Chapter> chapters = new ArrayList<>();
        private CinematicStyle style = CinematicStyle.NONE;
        private int cursor;
        private boolean bodyDouble = true, smooth = true, skippable, lens;
        private String name;

        private Builder(Location start) { this.start = start.clone(); }

        /** Glide to {@code pose} over {@code ticks}, eased. */
        public Builder to(Location pose, int ticks, Ease ease) {
            keys.add(new Key(pose.clone(), Math.max(0, ticks), ease, null, null, null));
            cursor += Math.max(0, ticks);
            return this;
        }

        /**
         * Run a procedural move for {@code ticks}: {@code curve} maps progress 0..1 (after {@code ease}) to the camera
         * pose. See {@link CinematicPath} for orbits, constant-speed flyovers, dollies and pans.
         */
        public Builder curve(java.util.function.DoubleFunction<Location> curve, int ticks, Ease ease) {
            keys.add(new Key(curve.apply(1.0).clone(), Math.max(0, ticks), ease == null ? Ease.SINE : ease, null, null, curve));
            cursor += Math.max(0, ticks);
            return this;
        }

        /** Mark a named chapter starting at the current end of the path (shown on the chapter HUD). */
        public Builder chapter(String name) {
            chapters.add(new Chapter(cursor, name == null ? "" : name));
            return this;
        }

        /** Film-wide style: letterbox, fades, sky time, music, atmosphere, sway, chapter HUD. */
        public Builder style(CinematicStyle s) { this.style = s == null ? CinematicStyle.NONE : s; return this; }

        /** Mount the lens (letterbox bars + fade plate) even without a style that needs it. */
        public Builder lens(boolean on) { this.lens = on; return this; }

        public Builder to(Location pose, int ticks) { return to(pose, ticks, Ease.SMOOTH); }

        /** Cut straight to {@code pose}. */
        public Builder cut(Location pose) { return to(pose, 0, Ease.LINEAR); }

        /** Stay on the current pose for {@code ticks}. */
        public Builder hold(int ticks) {
            Location last = start;
            for (int i = keys.size() - 1; i >= 0; i--) if (keys.get(i).pose != null) { last = keys.get(i).pose; break; }
            return to(last, ticks, Ease.LINEAR);
        }

        /** Follow {@code entity} for {@code ticks}: camera at its feet + {@code offset}, looking at its eyes (live). */
        public Builder track(Entity entity, Vector offset, int ticks) {
            keys.add(new Key(null, Math.max(0, ticks), Ease.LINEAR, entity, offset.clone(), null));
            cursor += Math.max(0, ticks);
            return this;
        }

        /** From here on the camera keeps looking at {@code target} (re-read every tick); null stops aiming. */
        public Builder lookAt(Supplier<Location> target) { aims.put(cursor, target); return this; }

        /** Aim at a fixed point from here on. */
        public Builder lookAt(Location target) { Location t = target.clone(); return lookAt(() -> t); }

        /** Fire {@code effect} at an absolute tick. */
        public Builder at(int tick, CinematicEffect effect) {
            effects.computeIfAbsent(Math.max(0, tick), k -> new ArrayList<>()).add(effect);
            return this;
        }

        /** Fire {@code effect} at the current end of the camera path (where the next keyframe starts). */
        public Builder now(CinematicEffect effect) { return at(cursor, effect); }

        /** Ticks of camera path so far — handy for {@link #at}. */
        public int cursor() { return cursor; }

        public Builder bodyDouble(boolean on) { this.bodyDouble = on; return this; }

        /** One curve through every keyframe (default) or straight lines between them. */
        public Builder smooth(boolean on) { this.smooth = on; return this; }

        /** Viewers may sneak to leave early. */
        public Builder skippable(boolean on) { this.skippable = on; return this; }

        public Builder name(String n) { this.name = n; return this; }

        /** A fake player acting in the shot. */
        public Builder actor(CinematicActor a) { actors.add(a); return this; }

        public Cinematic build() { return new Cinematic(this); }
    }
}
