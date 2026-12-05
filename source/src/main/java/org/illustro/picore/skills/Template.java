package org.illustro.picore.skills;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A text line with placeholders, compiled once: {@code {expr}} or {@code {expr|%.1f}} for numbers (default format
 * = integer), {@code {$name}} {@code {$target}} {@code {$near}} {@code {$feed}} {@code {$skill}}
 * {@code {$skill.<id>.name}} {@code {$hook.<key>}} for strings. Text without braces costs one string.
 */
public final class Template {

    private interface Part { void append(StringBuilder sb, Ctx c); }

    private final Part[] parts;
    private final String constant;

    private Template(Part[] parts, String constant) {
        this.parts = parts;
        this.constant = constant;
    }

    public static Template compile(String raw, Kit.Compiler kc) {
        if (raw == null) raw = "";
        if (raw.indexOf('{') < 0) return new Template(null, raw);
        List<Part> out = new ArrayList<>();
        int i = 0;
        while (i < raw.length()) {
            int open = raw.indexOf('{', i);
            if (open < 0) { String lit = raw.substring(i); out.add((sb, c) -> sb.append(lit)); break; }
            if (open > i) { String lit = raw.substring(i, open); out.add((sb, c) -> sb.append(lit)); }
            int close = raw.indexOf('}', open);
            if (close < 0) { String lit = raw.substring(open); out.add((sb, c) -> sb.append(lit)); break; }
            out.add(placeholder(raw.substring(open + 1, close).trim(), kc));
            i = close + 1;
        }
        return new Template(out.toArray(new Part[0]), null);
    }

    private static Part placeholder(String body, Kit.Compiler kc) {
        if (body.startsWith("$")) {
            String key = body.substring(1);
            return switch (key) {
                case "name" -> (sb, c) -> sb.append(c.caster.entity.getName());
                case "target" -> (sb, c) -> sb.append(c.target == null ? "" : c.target.getName());
                case "near" -> (sb, c) -> { var n = c.near(); sb.append(n == null ? "" : n.getName()); };
                case "feed" -> (sb, c) -> sb.append(c.caster.feed == null ? "" : c.caster.feed);
                case "skill" -> (sb, c) -> sb.append(c.skill == null ? "" : c.skill.name);
                default -> {
                    if (key.startsWith("hook.")) {
                        String hk = key.substring(5);
                        yield (sb, c) -> {
                            String v = c.caster.session.hooks.text(c.caster.entity, hk);
                            if (v != null) sb.append(v);
                        };
                    }
                    if (key.startsWith("skill.") && key.endsWith(".name")) {
                        String id = key.substring(6, key.length() - 5);
                        yield (sb, c) -> {
                            int si = c.caster.kit.skillIndex(id);
                            if (si >= 0) sb.append(c.caster.kit.skills[si].name);
                        };
                    }
                    kc.warn("unknown text placeholder {$" + key + "}");
                    yield (sb, c) -> { };
                }
            };
        }
        String fmt = null;
        int bar = body.lastIndexOf('|');
        if (bar > 0) { fmt = body.substring(bar + 1).trim(); body = body.substring(0, bar); }
        Expr e;
        try {
            e = Expr.of(body, kc, Expr.ZERO);
        } catch (IllegalArgumentException ex) {
            kc.warn("bad placeholder {" + body + "}: " + ex.getMessage());
            e = Expr.ZERO;
        }
        Expr ex = e;
        String f = fmt;
        if (f == null) return (sb, c) -> sb.append((long) Math.floor(ex.eval(c) + 1e-9));
        return (sb, c) -> sb.append(String.format(Locale.ROOT, f, f.endsWith("d") ? (Object) Math.round(ex.eval(c)) : (Object) ex.eval(c)));
    }

    public String render(Ctx c) {
        if (parts == null) return constant;
        StringBuilder sb = new StringBuilder(32);
        for (Part p : parts) p.append(sb, c);
        return sb.toString();
    }

    public boolean isConstant() { return parts == null; }
}
