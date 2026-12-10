package org.illustro.picore.skills;

import org.bukkit.Location;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The YAML of one registered step while its kit compiles: {@code - <type>: <value>}, where value is a map
 * ({@code {state: x, ticks: 20}}) or a scalar ({@code - speed: 0}). Numbers are kit expressions, locations use the
 * kit's location syntax ({@code self}, {@code target}, {@code bone.<name>}, {@code {from: target, random: 3}} ...).
 */
public final class StepArgs {

    /** A compiled location: resolve it while the step runs. */
    @FunctionalInterface
    public interface Where {
        Location at(Ctx c, SkillSession s);
    }

    private final String type;
    private final Object raw;
    private final Map<String, Object> map;
    private final Kit.Compiler kc;

    @SuppressWarnings("unchecked")
    StepArgs(String type, Object raw, Kit.Compiler kc) {
        this.type = type;
        this.raw = raw;
        this.map = raw instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        this.kc = kc;
    }

    public String type() { return type; }

    /** The raw YAML value. */
    public Object raw() { return raw; }

    public boolean isMap() { return raw instanceof Map<?, ?>; }

    /** The value as text when it isn't a map ({@code - anim: fangs_attack}), else null. */
    public String scalar() { return isMap() || raw == null ? null : String.valueOf(raw); }

    public boolean has(String key) { return map.containsKey(key); }

    public Object get(String key) { return map.get(key); }

    public String str(String key, String def) {
        Object o = map.get(key);
        return o == null ? def : String.valueOf(o);
    }

    public boolean bool(String key, boolean def) {
        Object o = map.get(key);
        if (o == null) return def;
        if (o instanceof Boolean b) return b;
        return "true".equalsIgnoreCase(String.valueOf(o)) || "yes".equalsIgnoreCase(String.valueOf(o));
    }

    /** A number field as a kit expression ({@code 20}, {@code "var.rage * 2"}). */
    public Expr expr(String key, double def) {
        return Expr.of(map.get(key), kc, Expr.constant(def));
    }

    /** The scalar value as an expression ({@code - speed: 0.5}), or {@code key} of the map form. */
    public Expr exprOrScalar(String key, double def) {
        return isMap() ? expr(key, def) : Expr.of(raw, kc, Expr.constant(def));
    }

    /** A location field ({@code at: bone.web_box}); {@code def} when it's missing. */
    public Where loc(String key, String def) {
        Steps.Loc l = Steps.Loc.of(map.get(key), def, kc);
        return l::resolve;
    }

    /** A nested step list ({@code on-spawn: [...]}). */
    public Step[] steps(String key) {
        Object o = map.get(key);
        return Steps.compile(o instanceof List<?> l ? l : null, kc);
    }

    /** Strings of a list field, or the single value as one string. */
    public String[] strings(String key) {
        Object o = map.get(key);
        if (o == null) return new String[0];
        if (o instanceof List<?> l) {
            String[] out = new String[l.size()];
            for (int i = 0; i < out.length; i++) out[i] = String.valueOf(l.get(i));
            return out;
        }
        return new String[]{String.valueOf(o)};
    }

    /** Index of a skill of this kit (for steps that call one), or -1 with a warning. */
    public int skill(String id) {
        Integer i = kc.skillIndex.get(id);
        if (i == null) { warn("unknown skill '" + id + "'"); return -1; }
        return i;
    }

    /** Index of a declared var, or -1 with a warning. */
    public int var(String name) {
        Integer i = kc.varIndex.get(name);
        if (i == null) { warn("unknown var '" + name + "' (declare it under vars:)"); return -1; }
        return i;
    }

    /** Reports a problem in the kit (shown by {@code /picore skills check <kit>}). */
    public void warn(String msg) { kc.warn(type + ": " + msg); }

    static String key(String type) { return type.toLowerCase(Locale.ROOT); }
}
