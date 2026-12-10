package org.illustro.picore.skills;

import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.illustro.picore.fx.WorldFx;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Compiles a YAML step list into {@code Step[]}. Each list entry is a one-key map: {@code - wait: 5},
 * {@code - sound: {key: gun_shoot, vanilla: entity.blaze.shoot}}, {@code - repeat: {times: 6, every: 2, steps: [...]}}.
 * See {@code plugins/PiCore/skills/README.md} for the full list.
 */
final class Steps {
    private Steps() { }

    static final Step[] NONE = new Step[0];

    /** Step types plugins added ({@link PiSkills#registerStep}); looked up after the built-in ones. */
    private static final Map<String, StepFactory> EXTRA = new java.util.concurrent.ConcurrentHashMap<>();

    static void register(String type, StepFactory f) {
        if (type == null || f == null) return;
        EXTRA.put(StepArgs.key(type), f);
    }

    static void unregister(String type) { if (type != null) EXTRA.remove(StepArgs.key(type)); }

    static Step[] compile(List<?> raw, Kit.Compiler kc) {
        if (raw == null || raw.isEmpty()) return NONE;
        List<Step> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (!(o instanceof Map<?, ?> m) || m.isEmpty()) {
                String word = String.valueOf(o).trim().toLowerCase(Locale.ROOT);
                if ("stop".equals(word)) { out.add((c, s) -> Step.STOP); continue; }
                StepFactory f = o instanceof String ? EXTRA.get(word) : null;     // "- release", "- show", "- kill"
                if (f == null) { kc.warn("step is not a map: " + o); continue; }
                try {
                    Step st = f.create(new StepArgs(word, null, kc));
                    if (st != null) out.add(st);
                } catch (RuntimeException ex) {
                    kc.warn("step '" + word + "': " + ex.getMessage());
                }
                continue;
            }
            var e = m.entrySet().iterator().next();
            String type = String.valueOf(e.getKey()).toLowerCase(Locale.ROOT);
            try {
                Step st = one(type, e.getValue(), kc);
                if (st != null) out.add(st);
            } catch (RuntimeException ex) {
                kc.warn("step '" + type + "': " + ex.getMessage());
            }
        }
        return out.toArray(NONE);
    }

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object v) {
        return v instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static Expr ex(Map<String, Object> m, String key, Kit.Compiler kc, double def) {
        return Expr.of(m.get(key), kc, Expr.constant(def));
    }

    private static String str(Map<String, Object> m, String key, String def) {
        Object o = m.get(key);
        return o == null ? def : String.valueOf(o);
    }

    private static List<?> list(Map<String, Object> m, String key) {
        Object o = m.get(key);
        return o instanceof List<?> l ? l : null;
    }

    private static String[] strings(Object o) {
        if (o == null) return new String[0];
        if (o instanceof List<?> l) {
            String[] out = new String[l.size()];
            for (int i = 0; i < out.length; i++) out[i] = String.valueOf(l.get(i));
            return out;
        }
        return new String[]{String.valueOf(o)};
    }

    static Color color(String hex, Color def) {
        if (hex == null) return def;
        try { return Color.fromRGB(Integer.parseInt(hex.replace("#", ""), 16)); }
        catch (NumberFormatException e) { return def; }
    }

    // ------------------------------------------------------------------ the steps

    private static Step one(String type, Object v, Kit.Compiler kc) {
        Map<String, Object> m = map(v);
        switch (type) {
            case "wait": {
                Expr t = Expr.of(v, kc, Expr.ZERO);
                return (c, s) -> Math.max(0, (int) Math.round(t.eval(c)));
            }
            case "stop":
                return (c, s) -> Step.STOP;
            case "sound": {
                String key = str(m, "key", null), vanilla = str(m, "vanilla", null);
                Expr vol = ex(m, "volume", kc, 1), pitch = ex(m, "pitch", kc, 1);
                Loc at = Loc.of(m.get("at"), "self", kc);
                return (c, s) -> {
                    Location l = at.resolve(c, s);
                    if (l != null) s.sound(c.caster, l, key, vanilla, (float) vol.eval(c), (float) pitch.eval(c));
                    return Step.NEXT;
                };
            }
            case "vfx": {
                String model = str(m, "model", null);
                String[] rawStates = strings(m.get("state"));
                Template[] states = new Template[rawStates.length];
                for (int k = 0; k < states.length; k++) states[k] = Template.compile(rawStates[k], kc);
                Loc at = Loc.of(m.get("at"), "eye", kc);
                String faceMode = str(m, "face", "none").toLowerCase(Locale.ROOT);
                boolean face = faceMode.equals("look") || faceMode.equals("yaw");
                boolean yawOnly = faceMode.equals("yaw");
                String follow = str(m, "follow", "none").toLowerCase(Locale.ROOT);
                Vector off = vec(m.get("offset"));
                Expr ticks = ex(m, "ticks", kc, 20), scale = ex(m, "scale", kc, 1);
                String vname = str(m, "name", null);
                // states: {0: spawn, 34: idle, 84: end} - the model switches state at those ticks after it appears
                Map<String, Object> seq = map(m.get("states"));
                int[] seqAt = new int[seq.size()];
                String[] seqState = new String[seq.size()];
                {
                    int k = 0;
                    for (var e2 : new java.util.TreeMap<>(seq.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                            e3 -> (int) Kit.Compiler.num(e3.getKey()), e3 -> String.valueOf(e3.getValue()), (a, b) -> b))).entrySet()) {
                        seqAt[k] = e2.getKey();
                        seqState[k++] = e2.getValue();
                    }
                }
                return (c, s) -> {
                    Location l = at.resolve(c, s);
                    if (l == null) return Step.NEXT;
                    String st = states.length == 0 ? (seqState.length > 0 && seqAt[0] <= 0 ? seqState[0] : null)
                            : states[states.length == 1 ? 0 : ThreadLocalRandom.current().nextInt(states.length)].render(c);
                    LivingEntity f = switch (follow) { case "target" -> c.target; case "self" -> c.caster.entity; default -> null; };
                    if (f != null) l = f.getLocation().add(off);
                    Vector dir = switch (faceMode) {
                        case "look", "yaw" -> c.caster.entity.getEyeLocation().getDirection();
                        case "body" -> c.caster.facing();        // the caster's body / model facing (mobs)
                        default -> null;
                    };
                    if (dir != null && (yawOnly || faceMode.equals("body"))) {
                        dir.setY(0); if (dir.lengthSquared() < 1e-6) dir = null; else dir.normalize();
                    }
                    s.vfx(c.caster, model, st, l, dir, (int) Math.round(ticks.eval(c)), f, off, (float) scale.eval(c), vname,
                            seqAt, seqState);
                    return Step.NEXT;
                };
            }
            case "attach": {
                String model = str(m, "model", null), state = str(m, "state", null), name = str(m, "name", model);
                Vector off = vec(m.get("offset"));
                Expr ticks = ex(m, "ticks", kc, 0);
                return (c, s) -> { s.attach(c.caster, name, model, state, off, (int) Math.round(ticks.eval(c))); return Step.NEXT; };
            }
            case "detach": {
                String name = v instanceof Map ? str(m, "name", "") : String.valueOf(v);
                return (c, s) -> { s.detach(c.caster, name); return Step.NEXT; };
            }
            case "lunge": {
                Expr fw = ex(m, "forward", kc, 0), up = ex(m, "up", kc, 0);
                boolean onTarget = "target".equalsIgnoreCase(str(m, "on", "self"));
                return (c, s) -> {
                    LivingEntity e = onTarget ? c.target : c.caster.entity;
                    if (e == null) return Step.NEXT;
                    Vector dir = (onTarget ? c.caster.entity : e).getLocation().getDirection().setY(0);
                    if (dir.lengthSquared() < 1e-4) return Step.NEXT;
                    dir.normalize().multiply(fw.eval(c)).setY(up.eval(c));
                    e.setVelocity(e.getVelocity().add(dir));
                    return Step.NEXT;
                };
            }
            case "potion": {
                PotionEffectType pt = Registry.EFFECT.get(NamespacedKey.minecraft(str(m, "effect", "slowness").toLowerCase(Locale.ROOT)));
                if (pt == null) throw new IllegalArgumentException("unknown effect " + m.get("effect"));
                Expr ticks = ex(m, "ticks", kc, 20), amp = ex(m, "amp", kc, 0);
                boolean onTarget = "target".equalsIgnoreCase(str(m, "on", "self"));
                return (c, s) -> {
                    LivingEntity e = onTarget ? c.target : c.caster.entity;
                    if (e != null) e.addPotionEffect(new PotionEffect(pt, (int) ticks.eval(c), (int) amp.eval(c), false, false, false));
                    return Step.NEXT;
                };
            }
            case "set": {
                List<int[]> idx = new ArrayList<>();
                List<Expr> vals = new ArrayList<>();
                if (m.containsKey("var")) {
                    int i = varOrWarn(kc, str(m, "var", ""));
                    if (i >= 0) { idx.add(new int[]{i}); vals.add(ex(m, "value", kc, 0)); }
                } else for (var en : ((Map<?, ?>) v).entrySet()) {
                    int i = varOrWarn(kc, String.valueOf(en.getKey()));
                    if (i >= 0) { idx.add(new int[]{i}); vals.add(Expr.of(en.getValue(), kc, Expr.ZERO)); }
                }
                int[] is = idx.stream().mapToInt(a -> a[0]).toArray();
                Expr[] es = vals.toArray(new Expr[0]);
                return (c, s) -> {
                    double[] tmp = new double[es.length];
                    for (int k = 0; k < es.length; k++) tmp[k] = es[k].eval(c);       // all read before any write
                    for (int k = 0; k < es.length; k++) c.caster.vars[is[k]] = tmp[k];
                    return Step.NEXT;
                };
            }
            case "heal": {
                Expr amount = v instanceof Map ? ex(m, "amount", kc, 0) : Expr.of(v, kc, Expr.ZERO);
                boolean onTarget = "target".equalsIgnoreCase(str(m, "on", "self"));
                return (c, s) -> {
                    LivingEntity e = onTarget ? c.target : c.caster.entity;
                    if (e == null || !e.isValid()) return Step.NEXT;
                    var a = e.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                    double max = a == null ? 20 : a.getValue();
                    e.setHealth(Math.min(max, e.getHealth() + Math.max(0, amount.eval(c))));
                    return Step.NEXT;
                };
            }
            case "invuln": case "nofall": {
                Expr t = Expr.of(v, kc, Expr.ZERO);
                boolean inv = type.equals("invuln");
                return (c, s) -> {
                    int vi = inv ? c.caster.kit.invulnVar : c.caster.kit.nofallVar;
                    c.caster.vars[vi] = Math.max(c.caster.vars[vi], c.now() + t.eval(c));
                    return Step.NEXT;
                };
            }
            case "teleport": {
                Loc to = Loc.of(m.containsKey("to") ? m.get("to") : v instanceof String ? v : null, "point", kc);
                String face = str(m, "face", "keep").toLowerCase(Locale.ROOT);
                return (c, s) -> {
                    Location l = to.resolve(c, s);
                    LivingEntity me = c.caster.entity;
                    if (l == null || l.getWorld() != me.getWorld()) return Step.NEXT;
                    Location dst = l.clone();
                    if (face.equals("target") && c.target != null) {
                        Vector d = c.target.getLocation().toVector().subtract(dst.toVector());
                        if (d.lengthSquared() > 1e-4) dst.setDirection(d);
                    } else {
                        dst.setYaw(me.getLocation().getYaw());
                        dst.setPitch(me.getLocation().getPitch());
                    }
                    if (!dst.getBlock().isPassable() || !dst.clone().add(0, 1, 0).getBlock().isPassable()) dst.add(0, 1, 0);
                    if (!dst.getBlock().isPassable() || !dst.clone().add(0, 1, 0).getBlock().isPassable()) return Step.NEXT;   // no blinking into walls
                    me.teleport(dst);
                    return Step.NEXT;
                };
            }
            case "save-pos": {
                String var = str(m, "var", null);
                Loc at = Loc.of(m.get("at"), "self", kc);
                int[] xyz = var == null ? null : posVars(kc, var);
                if (xyz == null) throw new IllegalArgumentException("save-pos needs vars " + var + "_x/_y/_z");
                return (c, s) -> {
                    Location l = at.resolve(c, s);
                    if (l == null) return Step.NEXT;
                    c.caster.vars[xyz[0]] = l.getX();
                    c.caster.vars[xyz[1]] = l.getY();
                    c.caster.vars[xyz[2]] = l.getZ();
                    return Step.NEXT;
                };
            }
            case "model-swap": {
                int slot = (int) Kit.Compiler.num(m.getOrDefault("slot", 0));
                String model = str(m, "model", null);
                return (c, s) -> { s.swapModel(c.caster, slot, model); return Step.NEXT; };
            }
            case "lock": {
                Expr t = Expr.of(v, kc, Expr.ZERO);
                return (c, s) -> { c.caster.vars[c.caster.kit.castVar] = c.now() + t.eval(c); return Step.NEXT; };
            }
            case "cooldown": {
                String skill = str(m, "skill", null);
                Expr t = ex(m, "ticks", kc, 0);
                return (c, s) -> {
                    int si = skill == null ? (c.skill == null ? -1 : c.skill.index) : c.caster.kit.skillIndex(skill);
                    if (si >= 0) s.setCooldown(c.caster, si, (long) t.eval(c));
                    return Step.NEXT;
                };
            }
            case "message": case "feed": {
                Template t = Template.compile(String.valueOf(v instanceof Map ? str(m, "text", "") : v), kc);
                boolean feed = type.equals("feed");
                return (c, s) -> {
                    String txt = t.render(c);
                    if (feed) c.caster.feed = txt;
                    else s.actionBar(c.caster, txt);
                    return Step.NEXT;
                };
            }
            case "repeat": {
                Expr times = ex(m, "times", kc, 1), every = ex(m, "every", kc, 0);
                Step[] body = compile(list(m, "steps"), kc);
                return (c, s) -> {
                    int n = (int) times.eval(c), gap = (int) Math.round(every.eval(c));
                    for (int k = 0; k < n; k++) {
                        Ctx f = c.fork();
                        f.index = k;
                        if (gap <= 0 || k == 0) s.exec(f, body, 0);
                        else s.schedule(f, body, 0, (long) k * gap);
                    }
                    return Step.NEXT;
                };
            }
            case "if": {
                Expr cond = Expr.of(m.get("cond"), kc, Expr.ONE);
                Step[] then = compile(list(m, "then"), kc), els = compile(list(m, "else"), kc);
                return (c, s) -> s.exec(c, cond.test(c) ? then : els, 0);
            }
            case "switch": {
                Expr val = ex(m, "value", kc, 0);
                Map<?, ?> cases = m.get("cases") instanceof Map<?, ?> cm ? cm : Map.of();
                Map<Integer, Step[]> byVal = new java.util.HashMap<>();
                for (var en : cases.entrySet()) {
                    String key = String.valueOf(en.getKey()).trim();
                    try { byVal.put((int) Double.parseDouble(key), compile(en.getValue() instanceof List<?> l ? l : null, kc)); }
                    catch (NumberFormatException ex) { kc.warn("switch case '" + key + "' is not a number"); }
                }
                Step[] def = compile(list(m, "default"), kc);
                return (c, s) -> s.exec(c, byVal.getOrDefault((int) Math.round(val.eval(c)), def), 0);
            }
            case "target": {
                Expr range = ex(m, "nearest", kc, 30);
                Loc from = Loc.of(m.get("from"), "self", kc);
                Step[] none = compile(list(m, "else"), kc);
                boolean optional = Boolean.TRUE.equals(m.get("optional"));
                return (c, s) -> {
                    Location l = from.resolve(c, s);
                    LivingEntity t = l == null ? null : s.nearest(c.caster, l, range.eval(c));
                    if (t != null) { c.target = t; return Step.NEXT; }
                    c.target = null;
                    if (optional) return Step.NEXT;
                    s.exec(c, none, 0);
                    return Step.STOP;
                };
            }
            case "call": {
                String id = v instanceof Map ? str(m, "skill", "") : String.valueOf(v);
                Integer idx = kc.skillIndex.get(id);
                if (idx == null) throw new IllegalArgumentException("call: unknown skill '" + id + "'");
                int si = idx;
                return (c, s) -> s.exec(c, c.caster.kit.skills[si].steps, 0);
            }
            case "point": {
                Loc at = Loc.of(v instanceof Map ? m.get("at") != null ? m.get("at") : m : v, "eye", kc);
                String save = str(m, "save", null);
                int slot = save == null ? -1 : kc.pointSlot(save);
                return (c, s) -> {
                    Location l = at.resolve(c, s);
                    if (l != null) { c.point = l; if (slot >= 0) c.save(slot, l); }
                    return Step.NEXT;
                };
            }
            case "ray": {
                Expr range = ex(m, "range", kc, 30), radius = ex(m, "radius", kc, 0.8), start = ex(m, "start", kc, 0.7);
                double[] yaws = doubles(m.get("yaw"));
                Color c1 = color(firstOf(m.get("line"), 0), null), c2 = color(firstOf(m.get("line"), 1), c1);
                Step[] onHit = compile(list(m, "on-hit"), kc), onEnd = compile(list(m, "on-end"), kc);
                return (c, s) -> {
                    Location eye = c.caster.entity.getEyeLocation();
                    Vector look = eye.getDirection();
                    double r = range.eval(c), rad = radius.eval(c), st = start.eval(c);
                    for (double deg : yaws.length == 0 ? new double[]{0} : yaws) {
                        Vector dir = rotateY(look, Math.toRadians(deg));
                        RayTraceResult hit = eye.getWorld().rayTrace(eye, dir, r, FluidCollisionMode.NEVER, true, rad,
                                e -> e != c.caster.entity && e instanceof LivingEntity le && s.canHit(c.caster, le));
                        Location end = hit == null ? eye.clone().add(dir.clone().multiply(r)) : hit.getHitPosition().toLocation(eye.getWorld());
                        if (c1 != null) s.line(eye.clone().add(dir.clone().multiply(st)), end, c1, c2);
                        Ctx f = c.fork();
                        f.origin = eye.clone();
                        f.point = end;
                        f.target = hit != null && hit.getHitEntity() instanceof LivingEntity le ? le : null;
                        if (f.target != null) s.exec(f, onHit, 0);
                        s.exec(f.fork(), onEnd, 0);
                    }
                    return Step.NEXT;
                };
            }
            case "projectile": {
                Expr speed = ex(m, "speed", kc, 2), range = ex(m, "range", kc, 50), radius = ex(m, "radius", kc, 0.7);
                Expr start = ex(m, "start", kc, 0.8), scale = ex(m, "scale", kc, 1);
                String model = str(m, "model", null), state = str(m, "state", null), trail = str(m, "trail", "flame");
                Step[] onHit = compile(list(m, "on-hit"), kc), onBlock = compile(list(m, "on-block"), kc),
                        onImpact = compile(list(m, "on-impact"), kc);
                double[] yaws = doubles(m.get("yaw"));
                Loc from = Loc.of(m.get("from"), "eye", kc);
                // fx: {type: bolt|meteor|crescent|..., radius, length, palette}: a shader effect rides the projectile
                Map<String, Object> fxm = map(m.get("fx"));
                int fxProg = fxm.isEmpty() ? -1 : WorldFx.program(str(fxm, "type", "bolt"));
                if (!fxm.isEmpty() && fxProg < 0) kc.warn("projectile fx: unknown type '" + fxm.get("type") + "'");
                String fxPalName = str(fxm, "palette", null);
                int fxPal = fxPalName == null ? -1 : WorldFx.palette(fxPalName);
                Expr fxRadius = ex(fxm, "radius", kc, 0.8), fxLength = ex(fxm, "length", kc, 3);
                // gravity: blocks/tick^2 pulled off the flight each tick (lobbed webs); aim: target = thrown at the
                // target (a lob is aimed so it lands on them) instead of along the caster's look
                Expr gravity = ex(m, "gravity", kc, 0);
                boolean aimTarget = "target".equalsIgnoreCase(str(m, "aim", "look"));
                return (c, s) -> {
                    Location eye = from.resolve(c, s);
                    if (eye == null) return Step.NEXT;
                    double sp = speed.eval(c), g = gravity.eval(c);
                    Vector look = c.caster.entity.getEyeLocation().getDirection();
                    if (aimTarget && c.target != null && c.target.getWorld() == eye.getWorld()) {
                        Location te = c.target.getLocation().add(0, c.target.getHeight() * 0.5, 0);
                        Vector d = te.toVector().subtract(eye.toVector());
                        if (g > 0 && sp > 0) {
                            double flat = Math.hypot(d.getX(), d.getZ());
                            double ticks = Math.max(1, flat / sp);
                            // vy so it comes down on them: dy = vy*t - g*t(t-1)/2
                            double vy = (d.getY() + g * ticks * (ticks - 1) / 2) / ticks;
                            Vector h = new Vector(d.getX(), 0, d.getZ());
                            if (h.lengthSquared() > 1e-6) h.normalize().multiply(sp);
                            look = h.setY(vy);
                        } else if (d.lengthSquared() > 1e-6) {
                            look = d.normalize();
                        }
                    }
                    for (double deg : yaws.length == 0 ? new double[]{0} : yaws) {
                        Vector dir = rotateY(look, Math.toRadians(deg));
                        double vel = g > 0 && aimTarget ? dir.length() : sp;
                        s.projectile(c, eye, dir, vel, range.eval(c), radius.eval(c), model, state, start.eval(c),
                                (float) scale.eval(c), trail, onHit, onBlock, onImpact,
                                fxProg, fxPal >= 0 ? fxPal : c.caster.kit.fxPalette, fxRadius.eval(c), fxLength.eval(c), g);
                    }
                    return Step.NEXT;
                };
            }
            case "area": {
                Loc at = Loc.of(m.get("at"), "point", kc);
                Expr radius = ex(m, "radius", kc, 3), limit = ex(m, "limit", kc, 8);
                Step[] body = compile(list(m, "steps"), kc);
                boolean skipTarget = Boolean.TRUE.equals(m.get("skip-target"));   // chains: don't re-hit the current target
                boolean fromCentre = "centre".equalsIgnoreCase(str(m, "push-from", "caster"))
                        || "center".equalsIgnoreCase(str(m, "push-from", "caster"));   // knockback relative to the area
                // cone: only victims within <deg> of where the caster faces (MythicMobs @LivingInCone)
                double cone = m.get("cone") == null ? 360 : Kit.Compiler.num(m.get("cone"));
                // unique: each victim is hit at most once per cast for this key (a lingering hazard ticking every tick)
                Object uq = m.get("unique");
                String uniqueKey = uq == null || Boolean.FALSE.equals(uq) ? null : Boolean.TRUE.equals(uq) ? "area" : String.valueOf(uq);
                return (c, s) -> {
                    Location l = at.resolve(c, s);
                    if (l == null) return Step.NEXT;
                    LivingEntity skip = skipTarget ? c.target : null;
                    Vector facing = null;
                    if (cone < 359.9) {
                        facing = c.caster.facing();
                        facing.setY(0);
                        if (facing.lengthSquared() > 1e-6) facing.normalize(); else facing = null;
                    }
                    double cosHalf = Math.cos(Math.toRadians(cone / 2));
                    for (LivingEntity t : s.nearby(c.caster, l, radius.eval(c), (int) limit.eval(c) + (skip != null ? 1 : 0))) {
                        if (t == skip) continue;
                        if (facing != null) {
                            Vector to = t.getLocation().toVector().subtract(c.caster.entity.getLocation().toVector()).setY(0);
                            if (to.lengthSquared() > 0.04 && to.normalize().dot(facing) < cosHalf) continue;
                        }
                        if (uniqueKey != null && !c.firstHit(uniqueKey, t)) continue;
                        Ctx f = c.fork();
                        f.target = t;
                        f.point = l.clone();
                        if (fromCentre) f.origin = l.clone();
                        s.exec(f, body, 0);
                    }
                    return Step.NEXT;
                };
            }
            case "damage": {
                Expr amount = v instanceof Map ? ex(m, "amount", kc, 0) : Expr.of(v, kc, Expr.ZERO);
                boolean scaled = Boolean.TRUE.equals(m.get("scaled"));
                Expr kb = ex(m, "knockback", kc, 0), lift = ex(m, "lift", kc, 0.25);
                return (c, s) -> {
                    if (c.target == null || !c.target.isValid()) return Step.NEXT;
                    double a = amount.eval(c);
                    if (scaled) {
                        Location from = c.origin != null ? c.origin : c.caster.entity.getLocation();
                        if (from.getWorld() == c.target.getWorld()) a *= c.caster.kit.scale(from.distance(c.target.getLocation()));
                    }
                    s.damage(c.caster, c.target, a);
                    double k = kb.eval(c);
                    if (k != 0) {
                        Vector d = c.target.getLocation().toVector().subtract((c.origin != null ? c.origin : c.caster.entity.getLocation()).toVector());
                        d.setY(0);
                        if (d.lengthSquared() > 1e-4) {
                            d.normalize().setY(lift.eval(c)).normalize().multiply(k);
                            c.target.setVelocity(c.target.getVelocity().add(d));
                        }
                    }
                    return Step.NEXT;
                };
            }
            case "status": {
                String id = str(m, "id", null);
                Expr ticks = ex(m, "ticks", kc, 60);
                boolean onSelf = "self".equalsIgnoreCase(str(m, "on", "target"));
                return (c, s) -> {
                    LivingEntity e = onSelf ? c.caster.entity : c.target;
                    if (e != null && id != null) s.status(c.caster, e, id, (int) ticks.eval(c));
                    return Step.NEXT;
                };
            }
            case "particle": {
                Particle p;
                try { p = Particle.valueOf(str(m, "type", "CRIT").toUpperCase(Locale.ROOT)); }
                catch (IllegalArgumentException ex) { throw new IllegalArgumentException("unknown particle " + m.get("type")); }
                Loc at = Loc.of(m.get("at"), "point", kc);
                Expr count = ex(m, "count", kc, 1), spread = ex(m, "spread", kc, 0), speed = ex(m, "speed", kc, 0);
                Particle pp = p;
                return (c, s) -> {
                    Location l = at.resolve(c, s);
                    if (l != null && pp.getDataType() == Void.class) {
                        double sp = spread.eval(c);
                        l.getWorld().spawnParticle(pp, l, (int) count.eval(c), sp, sp, sp, speed.eval(c));
                    }
                    return Step.NEXT;
                };
            }
            case "line": {
                Loc from = Loc.of(m.get("from"), "eye", kc), to = Loc.of(m.get("to"), "target", kc);
                Color c1 = color(firstOf(m.get("colors"), 0), Color.WHITE), c2 = color(firstOf(m.get("colors"), 1), c1);
                return (c, s) -> {
                    Location a = from.resolve(c, s), b = to.resolve(c, s);
                    if (a != null && b != null) s.line(a, b, c1, c2);
                    return Step.NEXT;
                };
            }
            case "fx": {
                // shader spell effect (ADR 0132): - fx: {type: burst, at: point, radius: 3, ticks: 28, palette: fire}
                int prog = WorldFx.program(str(m, "type", null));
                if (prog < 0) throw new IllegalArgumentException("unknown fx type '" + m.get("type") + "' (" + WorldFx.PROGRAMS + ")");
                String palName = str(m, "palette", null);
                int pal = palName == null ? -1 : WorldFx.palette(palName);
                if (palName != null && pal < 0) throw new IllegalArgumentException("unknown palette '" + palName + "' (" + WorldFx.PALETTES + ")");
                boolean twoPoint = prog == WorldFx.BEAM || prog == WorldFx.ARC || prog == WorldFx.CONE || prog == WorldFx.METEOR
                        || prog == WorldFx.SPEAR;
                Loc at = Loc.of(m.get("at"), twoPoint ? "eye" : "point", kc);
                Loc to = twoPoint ? Loc.of(m.get("to"), "point", kc) : null;
                Expr radius = ex(m, "radius", kc, 1), height = ex(m, "height", kc, 2), ticks = ex(m, "ticks", kc, 20);
                String face = str(m, "face", "look").toLowerCase(Locale.ROOT);
                String follow = str(m, "follow", "none").toLowerCase(Locale.ROOT);
                int prio = (int) Math.round(Kit.Compiler.num(m.getOrDefault("priority", 1)));
                String name = str(m, "name", null);
                return (c, s) -> {
                    LivingEntity f = switch (follow) { case "target" -> c.target; case "self" -> c.caster.entity; default -> null; };
                    Location l = f != null ? f.getLocation() : at.resolve(c, s);
                    if (l == null) return Step.NEXT;
                    Location end = to == null ? null : to.resolve(c, s);
                    if (twoPoint && end == null) return Step.NEXT;
                    Vector facing = null;
                    if (prog == WorldFx.SLASH) {
                        facing = c.caster.entity.getEyeLocation().getDirection();   // the cut faces where you look
                        if (face.equals("flat")) facing.setY(0);
                    } else if (prog == WorldFx.WALL || prog == WorldFx.RIFT) {
                        facing = face.equals("target") && c.target != null
                                ? c.target.getLocation().toVector().subtract(l.toVector())
                                : c.caster.entity.getEyeLocation().getDirection();
                        facing.setY(0);
                        if (facing.lengthSquared() < 1e-6) facing = new Vector(0, 0, 1);
                    }
                    int p = pal >= 0 ? pal : c.caster.kit.fxPalette;
                    s.fx(c.caster, new WorldFx.Spec(prog, p, l, end, radius.eval(c), height.eval(c), facing,
                            (int) Math.round(ticks.eval(c)), f, prio), name);
                    return Step.NEXT;
                };
            }
            case "blocks": {
                // temporary wall: - blocks: {at: {from: self, forward: 3, flat: true}, width: 5, height: 3, material: PACKED_ICE, ticks: 80}
                Loc at = Loc.of(m.get("at"), "point", kc);
                Expr width = ex(m, "width", kc, 5), height = ex(m, "height", kc, 3), ticks = ex(m, "ticks", kc, 80);
                org.bukkit.Material mat = org.bukkit.Material.matchMaterial(str(m, "material", "PACKED_ICE"));
                if (mat == null || !mat.isBlock()) throw new IllegalArgumentException("unknown block material " + m.get("material"));
                return (c, s) -> {
                    Location l = at.resolve(c, s);
                    if (l == null) return Step.NEXT;
                    Vector f = c.caster.entity.getEyeLocation().getDirection().setY(0);
                    if (f.lengthSquared() < 1e-6) f = new Vector(0, 0, 1);
                    f.normalize();
                    s.blocks(l, new Vector(-f.getZ(), 0, f.getX()), (int) Math.round(width.eval(c)), (int) Math.round(height.eval(c)),
                            mat, (int) Math.round(ticks.eval(c)));
                    return Step.NEXT;
                };
            }
            case "pull": {
                // pulls the target toward the caster (or a location): {strength: 1.2, to: self, up: 0.2}
                Expr strength = v instanceof Map ? ex(m, "strength", kc, 1) : Expr.of(v, kc, Expr.ONE);
                Expr up = ex(m, "up", kc, 0.15);
                Loc to = Loc.of(m.get("to"), "self", kc);
                return (c, s) -> {
                    if (c.target == null || !c.target.isValid()) return Step.NEXT;
                    Location dest = to.resolve(c, s);
                    if (dest == null || dest.getWorld() != c.target.getWorld()) return Step.NEXT;
                    Vector d = dest.toVector().subtract(c.target.getLocation().toVector());
                    if (d.lengthSquared() < 0.01) return Step.NEXT;
                    d.normalize().multiply(strength.eval(c));
                    d.setY(d.getY() + up.eval(c));
                    c.target.setVelocity(d);
                    return Step.NEXT;
                };
            }
            case "stun": {
                // can't move or jump for N ticks (MythicMobs stun)
                Expr ticks = v instanceof Map ? ex(m, "ticks", kc, 40) : Expr.of(v, kc, Expr.constant(40));
                boolean onSelf = "self".equalsIgnoreCase(str(m, "on", "target"));
                return (c, s) -> {
                    LivingEntity e = onSelf ? c.caster.entity : c.target;
                    if (e == null || !e.isValid()) return Step.NEXT;
                    int t = Math.max(1, (int) Math.round(ticks.eval(c)));
                    e.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.SLOWNESS, t, 9, false, false, true));
                    e.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.JUMP_BOOST, t, 250, false, false, false));
                    e.setVelocity(new Vector(0, Math.min(0, e.getVelocity().getY()), 0));
                    return Step.NEXT;
                };
            }
            case "shield-break": {
                // a blocking target drops the shield and can't raise it for N ticks
                Expr ticks = v instanceof Map ? ex(m, "ticks", kc, 60) : Expr.of(v, kc, Expr.constant(60));
                return (c, s) -> {
                    if (!(c.target instanceof org.bukkit.entity.Player p)) return Step.NEXT;
                    int t = Math.max(1, (int) Math.round(ticks.eval(c)));
                    if (p.isBlocking()) {
                        p.clearActiveItem();
                        p.getWorld().playSound(p.getLocation(), org.bukkit.Sound.ITEM_SHIELD_BREAK, 1f, 1f);
                    }
                    p.setCooldown(org.bukkit.Material.SHIELD, t);
                    return Step.NEXT;
                };
            }
            case "fx-stop": {
                String name = v instanceof Map ? str(m, "name", null) : String.valueOf(v);
                return (c, s) -> {
                    s.fxStop(c.caster, name);
                    return Step.NEXT;
                };
            }
            default: {
                StepFactory f = EXTRA.get(type);
                if (f == null) throw new IllegalArgumentException("unknown step type");
                Step st = f.create(new StepArgs(type, v, kc));
                if (st == null) throw new IllegalArgumentException("could not be built");
                return st;
            }
        }
    }

    /** Indexes of {@code <name>_x/_y/_z} (declared vars), or null. */
    static int[] posVars(Kit.Compiler kc, String name) {
        Integer x = kc.varIndex.get(name + "_x"), y = kc.varIndex.get(name + "_y"), z = kc.varIndex.get(name + "_z");
        return x == null || y == null || z == null ? null : new int[]{x, y, z};
    }

    private static int varOrWarn(Kit.Compiler kc, String name) {
        Integer i = kc.varIndex.get(name);
        if (i == null) { kc.warn("unknown var '" + name + "' (declare it under vars:)"); return -1; }
        return i;
    }

    private static String firstOf(Object o, int i) {
        String[] a = strings(o);
        return i < a.length ? a[i] : null;
    }

    private static double[] doubles(Object o) {
        if (!(o instanceof List<?> l)) return o == null ? new double[0] : new double[]{Kit.Compiler.num(o)};
        double[] out = new double[l.size()];
        for (int i = 0; i < out.length; i++) out[i] = Kit.Compiler.num(l.get(i));
        return out;
    }

    static Vector vec(Object o) {
        if (o instanceof List<?> l && l.size() >= 3)
            return new Vector(Kit.Compiler.num(l.get(0)), Kit.Compiler.num(l.get(1)), Kit.Compiler.num(l.get(2)));
        return new Vector();
    }

    static Vector rotateY(Vector v, double rad) {
        double co = Math.cos(rad), si = Math.sin(rad);
        return new Vector(v.getX() * co - v.getZ() * si, v.getY(), v.getX() * si + v.getZ() * co);
    }

    // ------------------------------------------------------------------ locations

    /**
     * Where something happens: {@code self | eye | target | point | aim | saved.<name>} plus optional
     * {@code forward up side random flat range snap} offsets. A plain string = just the base.
     */
    static final class Loc {
        private final String base;
        private final int slot;
        private final Expr forward, up, side, random, range;
        private final boolean flat, snap;

        private int[] posVars;   // base "var.<name>" -> <name>_x/_y/_z

        private Loc(String base, int slot, Expr forward, Expr up, Expr side, Expr random, Expr range, boolean flat, boolean snap) {
            this.base = base;
            this.slot = slot;
            this.forward = forward;
            this.up = up;
            this.side = side;
            this.random = random;
            this.range = range;
            this.flat = flat;
            this.snap = snap;
        }

        static Loc of(Object raw, String def, Kit.Compiler kc) {
            Loc l;
            if (raw == null || raw instanceof String) {
                String b = raw == null ? def : ((String) raw).trim().toLowerCase(Locale.ROOT);
                l = new Loc(b, slotOf(b, kc), Expr.ZERO, Expr.ZERO, Expr.ZERO, Expr.ZERO, Expr.constant(20), false, false);
            } else {
                Map<String, Object> m = map(raw);
                String b = str(m, "from", def).trim().toLowerCase(Locale.ROOT);
                l = new Loc(b, slotOf(b, kc), ex(m, "forward", kc, 0), ex(m, "up", kc, 0), ex(m, "side", kc, 0),
                        ex(m, "random", kc, 0), ex(m, "range", kc, 20),
                        Boolean.TRUE.equals(m.get("flat")), Boolean.TRUE.equals(m.get("snap")));
            }
            if (l.base.startsWith("var.")) {
                l.posVars = posVars(kc, l.base.substring(4));
                if (l.posVars == null) kc.warn("location " + l.base + " needs vars " + l.base.substring(4) + "_x/_y/_z");
            }
            return l;
        }

        private static int slotOf(String b, Kit.Compiler kc) {
            return b.startsWith("saved.") ? kc.pointSlot(b.substring(6)) : -1;
        }

        Location resolve(Ctx c, SkillSession s) {
            LivingEntity me = c.caster.entity;
            Location l = base.startsWith("bone.") ? c.caster.boneLocation(base.substring(5)) : switch (base) {
                case "self" -> me.getLocation();
                case "eye" -> me.getEyeLocation();
                case "target" -> c.target == null ? null : c.target.getLocation();
                case "target_eye" -> c.target == null ? null : c.target.getEyeLocation();
                case "point" -> c.point == null ? null : c.point.clone();
                case "aim" -> aim(c);
                case "behind_target" -> {
                    if (c.target == null) yield null;
                    Vector away = c.target.getLocation().toVector().subtract(me.getLocation().toVector()).setY(0);
                    if (away.lengthSquared() < 1e-4) away = c.target.getLocation().getDirection().setY(0).multiply(-1);
                    yield c.target.getLocation().add(away.normalize().multiply(1.6));
                }
                default -> posVars != null
                        ? new Location(me.getWorld(), c.caster.vars[posVars[0]], c.caster.vars[posVars[1]], c.caster.vars[posVars[2]])
                        : slot >= 0 ? (c.saved(slot) == null ? null : c.saved(slot).clone()) : me.getLocation();
            };
            if (l == null) return null;
            double f = forward.eval(c), u = up.eval(c), sd = side.eval(c), r = random.eval(c);
            if (f != 0 || sd != 0) {
                Vector dir = me.getEyeLocation().getDirection();
                if (flat) dir.setY(0);
                if (dir.lengthSquared() > 1e-6) dir.normalize();
                l.add(dir.clone().multiply(f));
                if (sd != 0) l.add(new Vector(-dir.getZ(), 0, dir.getX()).normalize().multiply(sd));
            }
            if (u != 0) l.add(0, u, 0);
            if (r > 0) {
                ThreadLocalRandom rnd = ThreadLocalRandom.current();
                l.add(rnd.nextDouble(-r, r), 0, rnd.nextDouble(-r, r));
            }
            if (snap) {
                while (l.getBlock().getType().isAir() && l.getY() > l.getWorld().getMinHeight() + 1) l.subtract(0, 1, 0);
                l.add(0, 1, 0);
            }
            return l;
        }

        /** The block the caster looks at within {@code range}, else {@code range/2} ahead on the flat. */
        private Location aim(Ctx c) {
            Location eye = c.caster.entity.getEyeLocation();
            double r = range.eval(c);
            RayTraceResult hit = eye.getWorld().rayTraceBlocks(eye, eye.getDirection(), r, FluidCollisionMode.NEVER, true);
            if (hit != null && hit.getHitBlock() != null) return hit.getHitPosition().toLocation(eye.getWorld());
            Vector flatDir = eye.getDirection().setY(0);
            if (flatDir.lengthSquared() < 1e-6) return eye;
            return eye.clone().add(flatDir.normalize().multiply(r / 2));
        }
    }
}
