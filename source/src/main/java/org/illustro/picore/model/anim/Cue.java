package org.illustro.picore.model.anim;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One-shot, time-based animation script over named model parts.
 */
public final class Cue {

    public static final class Step {
        public double at;
        public String part;
        public Boolean show;
        public String content;
        public boolean keep;
        public double[] moveFrom, moveTo, moveBy;
        public double moveOver;
        public String ease = "linear";
        public String rotAxis;
        public double rotBy, rotOver;
        public double[] rotPivot;
        public double shakeAmp, shakeOver;
        public String glow;
        public String sound;
        public float volume = 1f;
        public String pitch = "1";
        public String particle;
        public int count;
        public double[] pOffset, pSpread;
        public double pSpeed;
        public String message;
        public String customAction; // generic hook (e.g. lid: open|close in MachineConstruct)
        public List<String> reelSymbols;
        public String reelStop, reelBlur, reelAxis;
        public double reelOver, reelTease, reelDecel, reelJitter;
        public int reelSpins;
        public String reelLand;
        public double reelLandPitch = 1;

        public boolean isReel() { return reelSymbols != null && !reelSymbols.isEmpty(); }

        public double end() {
            return at + Math.max(reelOver, Math.max(moveOver, Math.max(rotOver, shakeOver)));
        }
    }

    private final String name;
    private final List<Step> steps;
    private final double length;

    public Cue(String name, List<Step> steps) {
        this.name = name;
        this.steps = Collections.unmodifiableList(steps);
        double l = 0;
        for (Step s : steps) l = Math.max(l, s.end());
        this.length = l;
    }

    public String name() { return name; }
    public List<Step> steps() { return steps; }
    public double length() { return length; }

    public static Map<String, Cue> parseAll(ConfigurationSection sec) {
        Map<String, Cue> out = new LinkedHashMap<>();
        if (sec == null) return out;
        for (String k : sec.getKeys(false)) {
            List<Step> steps = new ArrayList<>();
            for (Map<?, ?> m : sec.getMapList(k)) steps.add(parseStep(m));
            steps.sort((a, b) -> Double.compare(a.at, b.at));
            out.put(k, new Cue(k, steps));
        }
        return out;
    }

    private static Step parseStep(Map<?, ?> m) {
        Step s = new Step();
        s.at = num(m.get("at"), 0);
        s.part = str(m.get("part"));
        if (m.get("show") instanceof Boolean b) s.show = b;
        s.content = str(m.get("content"));
        s.keep = Boolean.TRUE.equals(m.get("keep"));
        if (m.get("move") instanceof Map<?, ?> mv) {
            s.moveFrom = vec(mv.get("from"));
            s.moveTo = vec(mv.get("to"));
            s.moveBy = vec(mv.get("by"));
            s.moveOver = num(mv.get("over"), 0);
            s.ease = str(mv.get("ease")) == null ? "linear" : str(mv.get("ease"));
        }
        Map<?, ?> rot = m.get("rotate") instanceof Map<?, ?> r ? r : m.get("spin") instanceof Map<?, ?> r2 ? r2 : null;
        if (rot != null) {
            s.rotAxis = str(rot.get("axis")) == null ? "y" : str(rot.get("axis"));
            s.rotBy = rot.containsKey("turns") ? num(rot.get("turns"), 1) * 360.0 : num(rot.get("by"), 90);
            s.rotOver = num(rot.get("over"), 0.5);
            s.rotPivot = vec(rot.get("pivot"));
            if (rot.get("ease") != null) s.ease = str(rot.get("ease"));
        }
        if (m.get("shake") instanceof Map<?, ?> sh) {
            s.shakeAmp = num(sh.get("amplitude"), 0.03);
            s.shakeOver = num(sh.get("over"), 0.5);
        }
        if (m.get("reel") instanceof Map<?, ?> re) {
            List<String> syms = new ArrayList<>();
            if (re.get("symbols") instanceof List<?> l) for (Object o : l) syms.add(String.valueOf(o));
            s.reelSymbols = syms;
            s.reelStop = str(re.get("stop"));
            s.reelBlur = str(re.get("blur"));
            s.reelOver = num(re.get("over"), 2.0);
            s.reelTease = num(re.get("tease"), 0);
            s.reelSpins = (int) num(re.get("spins"), 0);
            s.reelDecel = num(re.get("decel"), 0);
            s.reelJitter = num(re.get("jitter"), 0);
            s.reelLand = str(re.get("land"));
            s.reelLandPitch = num(re.get("land_pitch"), 1);
            s.reelAxis = str(re.get("axis")) == null ? "x" : str(re.get("axis"));
        }
        if (m.containsKey("glow")) s.glow = m.get("glow") == null ? "" : String.valueOf(m.get("glow"));
        if (m.containsKey("lit")) s.glow = m.get("lit") == null ? "" : String.valueOf(m.get("lit"));
        if (m.get("sound") instanceof Map<?, ?> so) {
            s.sound = str(so.get("type"));
            s.volume = (float) num(so.get("volume"), 1);
            s.pitch = so.get("pitch") == null ? "1" : String.valueOf(so.get("pitch"));
        } else if (m.get("sound") instanceof String ss) s.sound = ss;
        if (m.get("particle") instanceof Map<?, ?> pa) {
            s.particle = str(pa.get("type"));
            s.count = (int) num(pa.get("count"), 8);
            s.pOffset = vec(pa.get("offset"));
            s.pSpread = vec(pa.get("spread"));
            s.pSpeed = num(pa.get("speed"), 0.02);
        }
        s.message = str(m.get("message"));
        if (m.containsKey("lid")) {
            Object lv = m.get("lid");
            String l = lv instanceof Boolean b ? (b ? "open" : "close") : String.valueOf(lv).trim().toLowerCase();
            s.customAction = "lid:" + (l.equals("closed") || l.equals("shut") ? "close" : l);
        } else if (m.get("action") != null) {
            s.customAction = str(m.get("action"));
        }
        return s;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static double num(Object o, double def) {
        if (o instanceof Number n) return n.doubleValue();
        if (o == null) return def;
        try { return Double.parseDouble(String.valueOf(o).trim()); } catch (NumberFormatException e) { return def; }
    }
    private static double[] vec(Object o) {
        if (!(o instanceof List<?> l) || l.size() < 3) return null;
        return new double[]{ num(l.get(0), 0), num(l.get(1), 0), num(l.get(2), 0) };
    }
}
