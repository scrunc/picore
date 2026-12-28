package org.illustro.picore.model;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.illustro.picore.model.anim.Cue;
import org.illustro.picore.utils.FaultLog;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Plays {@link Cue} timelines on {@link ModelInstance}s.
 */
public final class CuePlayer {

    private final Plugin plugin;
    private final DisplayTracker tracker;
    private final List<Run> runs = new ArrayList<>();
    private final Random rng = new Random();

    public CuePlayer(Plugin plugin, DisplayTracker tracker) {
        this.plugin = plugin;
        this.tracker = tracker;
    }

    public void start() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    private final class Run {
        final ModelInstance inst;
        final Cue cue;
        final Map<String, String> vars;
        final Map<String, DisplayContent> objects;
        final Player actor;
        final Runnable onEnd;
        final MTransform root;
        final long startTick = plugin.getServer().getCurrentTick();
        final Set<Cue.Step> fired = new HashSet<>();
        final List<Tween> tweens = new ArrayList<>();
        final Set<PacketDisplay> keep = new HashSet<>();
        final Map<PacketDisplay, MTransform> rest = new java.util.LinkedHashMap<>();

        Run(ModelInstance inst, Cue cue, Map<String, String> vars, Map<String, DisplayContent> objects, Player actor, Runnable onEnd) {
            this.inst = inst;
            this.cue = cue;
            this.vars = vars == null ? Map.of() : vars;
            this.objects = objects == null ? Map.of() : objects;
            this.actor = actor;
            this.onEnd = onEnd;
            this.root = RenderedModel.yawAboutColumn(inst.facing());
        }

        double t() { return (plugin.getServer().getCurrentTick() - startTick) / 20.0; }
    }

    private static final class Tween {
        PacketDisplay d;
        MTransform from;
        double start, over;
        String ease;
        float[] moveTo;
        char axis;
        double rotBy;
        float[] axisWorld, pivot;
        double shakeAmp;
        boolean done;
    }

    public void play(ModelInstance inst, Cue cue, Map<String, String> vars, Player actor, Runnable onEnd) {
        play(inst, cue, vars, null, actor, onEnd);
    }

    public void play(ModelInstance inst, Cue cue, Map<String, String> vars,
                     Map<String, DisplayContent> objects, Player actor, Runnable onEnd) {
        if (cue == null || inst == null || inst.isDestroyed()) {
            if (onEnd != null) onEnd.run();
            return;
        }
        Run r = new Run(inst, cue, vars, objects, actor, onEnd);
        for (Cue.Step s : cue.steps()) {
            if (s.part == null) continue;
            for (PacketDisplay d : select(inst, s.part)) {
                if (!r.rest.containsKey(d)) {
                    r.rest.put(d, d.transform());
                    d.lock(true);
                }
            }
        }
        runs.add(r);
    }

    public boolean playing(ModelInstance inst) {
        for (Run r : runs) if (r.inst == inst) return true;
        return false;
    }

    private void tick() {
        if (runs.isEmpty()) return;
        for (int i = runs.size() - 1; i >= 0; i--) {
            Run r = runs.get(i);
            if (r.inst.isDestroyed()) {
                runs.remove(i);
                continue;
            }
            double t = r.t();
            for (Cue.Step s : r.cue.steps()) {
                if (t + 1e-6 >= s.at && r.fired.add(s)) {
                    try { fire(r, s); } catch (RuntimeException ex) { FaultLog.warn(plugin, "[PiModels] cue step", ex); }
                }
            }
            for (Tween tw : r.tweens) {
                if (tw.done) continue;
                try {
                    stepTween(tw, t);
                } catch (RuntimeException ex) {
                    tw.done = true;                        // a tween that can't run must not hold the cue open
                    FaultLog.warn(plugin, "[PiModels] cue tween", ex);
                }
            }
            if (t >= r.cue.length() && r.tweens.stream().allMatch(tw -> tw.done)) {
                try { end(r); } finally { runs.remove(i); }   // removed whatever happens: onEnd (often a payout) runs once
            }
        }
    }

    private void fire(Run r, Cue.Step s) {
        if (s.sound != null) {
            Location at = r.inst.anchor().add(0.5, 0.8, 0.5);
            if (at.isWorldLoaded()) {
                at.getWorld().playSound(at, s.sound, s.volume, (float) num(sub(s.pitch, r.vars), 1));
            }
        }
        if (s.particle != null) {
            Particle pt = matchParticle(s.particle);
            if (pt != null) {
                double[] o = s.pOffset == null ? new double[]{0, 0.8, 0} : s.pOffset;
                float[] wo = r.root.rotateVec((float) o[0], (float) o[1], (float) o[2]);
                double[] sp = s.pSpread == null ? new double[]{0.2, 0.2, 0.2} : s.pSpread;
                Location at = r.inst.anchor().add(0.5 + wo[0], wo[1], 0.5 + wo[2]);
                if (at.isWorldLoaded()) at.getWorld().spawnParticle(pt, at, s.count, sp[0], sp[1], sp[2], s.pSpeed);
            }
        }
        if (s.message != null && r.actor != null && r.actor.isOnline()) {
            r.actor.sendMessage(MiniMessage.miniMessage().deserialize(sub(s.message, r.vars)));
        }
        if (s.customAction != null && r.inst.customCueHandler() != null) {
            r.inst.customCueHandler().accept(s.customAction);
        }
        if (s.part == null) return;

        for (PacketDisplay d : select(r.inst, s.part)) {
            if (s.keep) r.keep.add(d);
            if (Boolean.FALSE.equals(s.show)) {
                d.forceTransform(d.transform().at(0, -64, 0));
                tracker.refresh(d, 0);
            } else if (Boolean.TRUE.equals(s.show) && s.content == null) {
                d.forceTransform(r.rest.get(d));
                tracker.refresh(d, 0);
            }
            if (s.content != null) {
                DisplayContent c = resolveContent(s.content, r.vars, r.objects, d);
                if (c != null) {
                    d.forceContent(c);
                    tracker.refresh(d, 0);
                }
            }
            if (s.glow != null) {
                Integer argb = s.glow.isEmpty() || s.glow.equalsIgnoreCase("off") ? null : parseRgb(sub(s.glow, r.vars));
                tracker.forEachViewer(d, p -> d.sendGlowArgb(p, argb));
            }
            if (s.moveFrom != null || s.moveTo != null || s.moveBy != null) {
                if (s.moveFrom != null) {
                    float[] wf = r.root.rotateVec((float) s.moveFrom[0], (float) s.moveFrom[1], (float) s.moveFrom[2]);
                    d.forceTransform(d.transform().at(wf[0], wf[1], wf[2]));
                    tracker.refresh(d, 0);
                }
                MTransform from = d.transform();
                float[] to;
                if (s.moveTo != null) {
                    to = r.root.rotateVec((float) s.moveTo[0], (float) s.moveTo[1], (float) s.moveTo[2]);
                } else {
                    float[] wb = r.root.rotateVec((float) s.moveBy[0], (float) s.moveBy[1], (float) s.moveBy[2]);
                    to = new float[]{from.tx + wb[0], from.ty + wb[1], from.tz + wb[2]};
                }
                if (s.moveOver <= 0) {
                    d.forceTransform(from.at(to[0], to[1], to[2]));
                    tracker.refresh(d, 0);
                } else {
                    Tween tw = new Tween();
                    tw.d = d; tw.from = from; tw.start = r.t(); tw.over = s.moveOver;
                    tw.ease = s.ease; tw.moveTo = to;
                    r.tweens.add(tw);
                }
            }
            if (s.rotAxis != null) {
                Tween tw = new Tween();
                tw.d = d; tw.from = d.transform(); tw.start = r.t(); tw.over = s.rotOver; tw.ease = s.ease;
                tw.axis = Character.toLowerCase(s.rotAxis.charAt(0)); tw.rotBy = s.rotBy;
                if (s.rotPivot != null) {
                    tw.axisWorld = r.root.rotateVec(tw.axis == 'x' ? 1 : 0, tw.axis == 'y' ? 1 : 0, tw.axis == 'z' ? 1 : 0);
                    float[] wp = r.root.rotateVec((float) s.rotPivot[0], (float) s.rotPivot[1], (float) s.rotPivot[2]);
                    tw.pivot = new float[]{wp[0] + 0.5f, wp[1], wp[2] + 0.5f};
                }
                r.tweens.add(tw);
            }
            if (s.shakeOver > 0) {
                Tween tw = new Tween();
                tw.d = d; tw.from = d.transform(); tw.start = r.t(); tw.over = s.shakeOver;
                tw.shakeAmp = s.shakeAmp;
                r.tweens.add(tw);
            }
        }
    }

    private void stepTween(Tween tw, double now) {
        double raw = tw.over <= 0 ? 1 : Math.min(1, (now - tw.start) / tw.over);
        double u = ease(raw, tw.ease);
        MTransform cur = tw.from;
        if (tw.moveTo != null) {
            cur = cur.at((float) (tw.from.tx + (tw.moveTo[0] - tw.from.tx) * u),
                    (float) (tw.from.ty + (tw.moveTo[1] - tw.from.ty) * u),
                    (float) (tw.from.tz + (tw.moveTo[2] - tw.from.tz) * u));
        }
        if (tw.rotBy != 0) {
            cur = tw.pivot != null
                    ? cur.rotatedAbout(tw.axisWorld[0], tw.axisWorld[1], tw.axisWorld[2], tw.rotBy * u, tw.pivot[0], tw.pivot[1], tw.pivot[2])
                    : cur.rotatedLocal(tw.axis, tw.rotBy * u);
        }
        if (tw.shakeAmp > 0) {
            double a = raw >= 1 ? 0 : tw.shakeAmp * (1 - raw);
            cur = cur.translated((float) ((rng.nextDouble() * 2 - 1) * a),
                    (float) ((rng.nextDouble() * 2 - 1) * a),
                    (float) ((rng.nextDouble() * 2 - 1) * a));
        }
        tw.d.forceTransform(cur);
        tracker.refresh(tw.d, 1);
        if (raw >= 1) tw.done = true;
    }

    private void end(Run r) {
        for (Map.Entry<PacketDisplay, MTransform> e : r.rest.entrySet()) {
            PacketDisplay d = e.getKey();
            try {
                if (!r.keep.contains(d)) {
                    d.forceTransform(e.getValue());
                    d.forceContent(null);
                }
                tracker.forEachViewer(d, p -> d.sendGlowArgb(p, null));
                d.lock(false);
                tracker.refresh(d, 2);
            } catch (RuntimeException ex) {
                d.lock(false);
                FaultLog.warn(plugin, "[PiModels] cue reset", ex);
            }
        }
        if (r.onEnd != null) {
            try { r.onEnd.run(); } catch (RuntimeException | LinkageError ex) { FaultLog.warn(plugin, "[PiModels] cue onEnd", ex); }
        }
    }

    private static List<PacketDisplay> select(ModelInstance inst, String spec) {
        List<PacketDisplay> out = new ArrayList<>();
        String[] alts = spec.split("\\|");
        for (PacketDisplay d : inst.rendered().leaves()) {
            String n = d.partName();
            if (n == null) continue;
            for (String a : alts) {
                a = a.trim();
                boolean hit = a.endsWith("*") ? n.startsWith(a.substring(0, a.length() - 1)) : n.equals(a);
                if (hit) { out.add(d); break; }
            }
        }
        return out;
    }

    private static DisplayContent resolveContent(String spec, Map<String, String> vars,
                                                 Map<String, DisplayContent> objects, PacketDisplay target) {
        String trimmed = spec.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            DisplayContent obj = objects.get(trimmed.substring(1, trimmed.length() - 1));
            if (obj != null) return obj;
        }
        String v = sub(spec, vars).trim();
        if (v.isEmpty()) return null;
        if (ModelLoader.isHeadTexture(v)) return new ItemContent(Heads.create(v), ItemContent.context("fixed"));
        Material mat = Material.matchMaterial(v.toUpperCase().replace("MINECRAFT:", ""));
        if (mat != null && mat.isBlock()) return new BlockContent(mat.createBlockData());
        if (target.baseContent() instanceof TextContent tc) return tc.withText(v);
        return null;
    }

    private static String sub(String s, Map<String, String> vars) {
        if (s == null || vars.isEmpty()) return s;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            s = s.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
        }
        return s;
    }

    private static double ease(double t, String name) {
        if (name == null) return t;
        return switch (name.toLowerCase()) {
            case "in" -> t * t * t;
            case "out" -> 1 - Math.pow(1 - t, 3);
            case "inout" -> t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
            default -> t;
        };
    }

    private static Integer parseRgb(String hex) {
        try {
            String h = hex.startsWith("#") ? hex.substring(1) : hex;
            if (h.length() == 6) return 0xFF000000 | Integer.parseInt(h, 16);
            if (h.length() == 8) return (int) Long.parseLong(h, 16);
        } catch (NumberFormatException ignored) { }
        return null;
    }

    private static double num(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    private static Particle matchParticle(String name) {
        if (name == null) return null;
        try { return Particle.valueOf(name.toUpperCase().replace("MINECRAFT:", "").replace(':', '_')); }
        catch (IllegalArgumentException e) { return null; }
    }
}
