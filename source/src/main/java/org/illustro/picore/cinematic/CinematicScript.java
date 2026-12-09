package org.illustro.picore.cinematic;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleFunction;

/**
 * Cinematic v3 files: a film made of {@code shots}, each a procedural camera move with its own transition, title card,
 * subtitles, floating labels and effects. The film's look (letterbox, fades, sky, music, atmosphere, sway, chapter
 * bar) sits at the top level. v2 files (start + keys) still load exactly as before.
 *
 * <pre>
 * name: Grand tour
 * world: spawn
 * skippable: true
 * letterbox: true                      # cinema bars (no resource pack needed)
 * fade-in: 30                          # from black, ticks
 * fade-out: 30
 * time: {from: 12600, to: 13300}       # viewer-only sky: a sunset over the whole film (or one number)
 * weather: clear
 * music: {sound: music_disc.creator, volume: 0.6, pitch: 1.0}
 * atmosphere: {particle: CHERRY_LEAVES, count: 2, radius: 7}
 * sway: 0.04                           # handheld drift, blocks
 * hud: {title: "&amp;6&amp;lBMS Tour", color: YELLOW}   # chapter + progress boss bar
 * shots:
 *   - chapter: The Plaza
 *     type: orbit                      # orbit | flyover | dolly | crane | pan | still | keys
 *     center: [244, 82, 194]
 *     radius: [26, 16]                 # from -> to (one number = constant)
 *     height: [14, 6]                  # above the centre
 *     angle: [120, 60]                 # compass angle of the camera round the centre, start -> end
 *     look: [244, 84, 194]             # default: the centre
 *     ticks: 160
 *     ease: sine                       # linear smooth sine in_out quint expo in out in_sine out_sine out_back
 *     transition: fade                 # into this shot: cut | fade | flash | dip  (first shot: none)
 *     transition-ticks: 14
 *     load-ticks: 10                   # hold black after the cut while chunks stream in
 *     title: {title: "&amp;6The Plaza", subtitle: "&amp;7where it begins", at: 10, stay: 50}
 *     captions: [{at: 30, speaker: "&amp;dNila", text: "Welcome, {player}!", ticks: 70}]
 *     callouts: [{at: 40, pos: [254, 84.5, 185.6], text: "&amp;eRanks", sub: "&amp;7perks", ticks: 90}]
 *     highlights: [{at: 40, pos: [292, 82, 214], ticks: 60, color: "#FFD700"}]
 *     effects: [{at: 20, type: sound, sound: block.bell.use, pos: [..]}]   # any effect type, at = ticks into the shot
 * </pre>
 *
 * flyover: {@code points: [[x,y,z], ...]}, {@code look: ahead} (default) or a point, {@code ahead: 8}, {@code tilt: 6} (degrees down),
 * {@code look-to: [x,y,z]} + {@code look-blend: 0.6} to turn toward a target near the end.
 * dolly / crane: {@code from}, {@code to}, {@code look} (or {@code look-from} / {@code look-to} to pan while moving).
 * pan: {@code at}, {@code look-from}, {@code look-to}. still: {@code at: [x,y,z,yaw,pitch]} or {@code at} + {@code look}.
 */
final class CinematicScript {

    private CinematicScript() { }

    static boolean isScript(ConfigurationSection y) { return y.isList("shots"); }

    static CinematicStyle style(ConfigurationSection y) {
        long tFrom = -1, tTo = -1;
        if (y.isConfigurationSection("time")) {
            tFrom = y.getLong("time.from", -1);
            tTo = y.getLong("time.to", -1);
        } else if (y.isInt("time") || y.isLong("time")) tFrom = y.getLong("time");
        String music = "";
        float mv = 1f, mp = 1f;
        if (y.isConfigurationSection("music")) {
            music = y.getString("music.sound", "");
            mv = (float) y.getDouble("music.volume", 0.7);
            mp = (float) y.getDouble("music.pitch", 1.0);
        } else if (y.isString("music")) music = y.getString("music", "");
        Particle atmo = null;
        int ac = 0;
        double ar = 6;
        if (y.isConfigurationSection("atmosphere")) {
            atmo = particle(y.getString("atmosphere.particle", ""), null);
            ac = y.getInt("atmosphere.count", 2);
            ar = y.getDouble("atmosphere.radius", 6);
        }
        boolean hud = y.isConfigurationSection("hud") || y.getBoolean("hud", false);
        return new CinematicStyle(y.getBoolean("letterbox", false), Math.max(0, y.getInt("fade-in", 0)), Math.max(0, y.getInt("fade-out", 0)),
                tFrom, tTo, y.getString("weather", ""), music == null ? "" : music, mv, mp, atmo, Math.max(0, ac), ar,
                Math.max(0, y.getDouble("sway", 0)), hud, y.getString("hud.title", y.getString("name", "")), y.getString("hud.color", "YELLOW"));
    }

    /** Compile {@code shots:} into {@code b} (already holding the first shot's start). */
    static void shots(Cinematic.Builder b, World w, List<Map<?, ?>> shots) {
        int index = 0;
        for (Map<?, ?> m : shots) {
            String where = "shot " + (index + 1);
            DoubleFunction<Location> move;
            try { move = move(w, m); }
            catch (RuntimeException ex) { throw new IllegalArgumentException(where + ": " + ex.getMessage()); }
            int ticks = Math.max(1, num(m, "ticks", 100));
            Cinematic.Ease ease = Cinematic.Ease.of(str(m, "ease", "sine"));
            String transition = index == 0 ? "none" : str(m, "transition", "fade").toLowerCase(Locale.ROOT);
            int tt = Math.max(1, num(m, "transition-ticks", 14));
            switch (transition) {
                case "fade", "dip" -> {
                    int load = num(m, "load-ticks", transition.equals("dip") ? 0 : 10);
                    b.at(Math.max(0, b.cursor() - tt), CinematicEffect.fade(255, 0x000000, tt));
                    b.cut(move.apply(0));
                    if (load > 0) b.curve(t -> move.apply(0), load, Cinematic.Ease.LINEAR);
                    b.now(CinematicEffect.fade(0, 0x000000, tt + 4));
                }
                case "flash" -> {
                    b.at(Math.max(0, b.cursor() - 3), CinematicEffect.fade(255, 0xFFFFFF, 3));
                    b.cut(move.apply(0));
                    int load = num(m, "load-ticks", 0);
                    if (load > 0) b.curve(t -> move.apply(0), load, Cinematic.Ease.LINEAR);
                    b.now(CinematicEffect.fade(0, 0xFFFFFF, tt));
                }
                case "cut" -> b.cut(move.apply(0));
                default -> { }                                                    // first shot: starts where the film starts
            }
            String chapter = str(m, "chapter", "");
            if (!chapter.isBlank()) b.chapter(chapter);
            int start = b.cursor();
            b.curve(move, ticks, ease);
            shotEffects(b, w, m, start, where);
            index++;
        }
    }

    private static void shotEffects(Cinematic.Builder b, World w, Map<?, ?> m, int start, String where) {
        if (m.get("title") instanceof Map<?, ?> t) {
            b.at(start + num(t, "at", 6), CinematicEffect.title(str(t, "title", ""), str(t, "subtitle", ""),
                    num(t, "fade-in", 12), num(t, "stay", 60), num(t, "fade-out", 18)));
        }
        if (m.get("captions") instanceof List<?> cl) for (Object o : cl) if (o instanceof Map<?, ?> c) {
            b.at(start + num(c, "at", 0), CinematicEffect.caption(str(c, "speaker", ""), str(c, "text", ""), num(c, "ticks", 80),
                    !"false".equalsIgnoreCase(str(c, "typewriter", "true"))));
            String sound = str(c, "sound", "");
            if (!sound.isBlank()) b.at(start + num(c, "at", 0), CinematicEffect.sound(sound, null, (float) dbl(c, "volume", 0.8), (float) dbl(c, "pitch", 1)));
        }
        if (m.get("callouts") instanceof List<?> ol) for (Object o : ol) if (o instanceof Map<?, ?> c) {
            Location at = point(w, c.get("pos"));
            if (at == null) throw new IllegalArgumentException(where + ": a callout needs pos: [x, y, z]");
            b.at(start + num(c, "at", 0), CinematicEffect.callout(at, str(c, "text", ""), str(c, "sub", ""), num(c, "ticks", 80)));
        }
        if (m.get("highlights") instanceof List<?> hl) for (Object o : hl) if (o instanceof Map<?, ?> c) {
            Location at = point(w, c.get("pos"));
            if (at == null) throw new IllegalArgumentException(where + ": a highlight needs pos: [x, y, z]");
            b.at(start + num(c, "at", 0), CinematicEffect.highlight(at, num(c, "ticks", 60), color(str(c, "color", "#FFD54A"))));
        }
        if (m.get("effects") instanceof List<?> el) for (Object o : el) if (o instanceof Map<?, ?> e) {
            CinematicEffect fx = CinematicLibrary.effect(w, e);
            if (fx != null) b.at(start + num(e, "at", 0), fx);
        }
    }

    // ================================================================ moves

    static DoubleFunction<Location> move(World w, Map<?, ?> m) {
        String type = str(m, "type", "still").toLowerCase(Locale.ROOT);
        return switch (type) {
            case "orbit" -> {
                Vector c = vec(m.get("center"), "center");
                double[] r = range(m.get("radius"), 20), h = range(m.get("height"), 10), a = range(m.get("angle"), 0);
                if (m.get("degrees") instanceof Number d) a = new double[]{a[0], a[0] + d.doubleValue()};
                CinematicPath.Aim aim = m.get("look") == null ? null : CinematicPath.Aim.point(vec(m.get("look"), "look"));
                yield CinematicPath.orbit(w, c, r[0], r[1], h[0], h[1], a[0], a[1] - a[0], aim);
            }
            case "flyover", "path", "fly" -> {
                List<Vector> pts = new ArrayList<>();
                if (m.get("points") instanceof List<?> l) for (Object o : l) pts.add(vec(o, "points"));
                if (pts.size() < 2) throw new IllegalArgumentException("a flyover needs at least 2 points");
                double ahead = dbl(m, "ahead", 8);
                float tilt = (float) dbl(m, "tilt", 0);
                Object look = m.get("look");
                CinematicPath.Aim aim = look instanceof List<?> ? CinematicPath.Aim.point(vec(look, "look")) : null;
                DoubleFunction<Location> own = CinematicPath.flyover(w, pts, aim, ahead, tilt);
                if (aim == null && m.get("look-to") != null) {
                    CinematicPath.Aim to = CinematicPath.Aim.point(vec(m.get("look-to"), "look-to"));
                    DoubleFunction<Location> ahead0 = own;
                    yield CinematicPath.flyover(w, pts, CinematicPath.aheadThen(ahead0, to, dbl(m, "look-blend", 0.6)), ahead, 0);
                }
                yield own;
            }
            case "dolly", "crane", "push", "pull", "track" -> {
                Vector from = vec(m.get("from"), "from"), to = vec(m.get("to"), "to");
                yield CinematicPath.dolly(w, from, to, aim(m));
            }
            case "pan" -> {
                Vector at = vec(m.get("at"), "at");
                yield CinematicPath.still(w, at, aim(m), 0, 0);
            }
            case "still", "hold", "static" -> {
                List<?> at = m.get("at") instanceof List<?> l ? l : null;
                if (at == null) throw new IllegalArgumentException("still needs at: [x, y, z(, yaw, pitch)]");
                Vector eye = vec(at, "at");
                CinematicPath.Aim aim = aim(m);
                float yaw = at.size() > 3 && at.get(3) instanceof Number n ? n.floatValue() : 0;
                float pitch = at.size() > 4 && at.get(4) instanceof Number n ? n.floatValue() : 0;
                yield CinematicPath.still(w, eye, aim, yaw, pitch);
            }
            case "keys" -> {
                // a little v2 path inside a v3 film: [x, y, z, yaw, pitch] poses, evenly timed, splined
                List<Location> poses = new ArrayList<>();
                if (m.get("poses") instanceof List<?> l) for (Object o : l) if (o instanceof List<?> p) poses.add(pose(w, p));
                if (poses.size() < 2) throw new IllegalArgumentException("keys needs poses: [[x,y,z,yaw,pitch], ...] (2+)");
                Cinematic.Builder inner = Cinematic.builder(poses.get(0));
                for (int i = 1; i < poses.size(); i++) inner.to(poses.get(i), 100, Cinematic.Ease.LINEAR);
                Cinematic c = inner.build();
                int len = Math.max(1, c.length());
                yield t -> c.poseAt((int) Math.round(t * len));
            }
            default -> throw new IllegalArgumentException("unknown shot type '" + type + "'");
        };
    }

    private static CinematicPath.Aim aim(Map<?, ?> m) {
        if (m.get("look-from") != null && m.get("look-to") != null)
            return CinematicPath.Aim.pan(vec(m.get("look-from"), "look-from"), vec(m.get("look-to"), "look-to"));
        if (m.get("look") instanceof List<?>) return CinematicPath.Aim.point(vec(m.get("look"), "look"));
        return null;
    }

    // ================================================================ parsing helpers

    static Vector vec(Object o, String what) {
        if (!(o instanceof List<?> l) || l.size() < 3) throw new IllegalArgumentException(what + " must be [x, y, z]");
        double[] v = new double[3];
        for (int i = 0; i < 3; i++) {
            if (!(l.get(i) instanceof Number n)) throw new IllegalArgumentException(what + " must be numbers");
            v[i] = n.doubleValue();
        }
        return new Vector(v[0], v[1], v[2]);
    }

    private static Location point(World w, Object o) {
        if (!(o instanceof List<?> l) || l.size() < 3) return null;
        Vector v = vec(l, "pos");
        return new Location(w, v.getX(), v.getY(), v.getZ());
    }

    private static Location pose(World w, List<?> l) {
        double[] v = new double[5];
        for (int i = 0; i < 5 && i < l.size(); i++) v[i] = l.get(i) instanceof Number n ? n.doubleValue() : 0;
        return new Location(w, v[0], v[1], v[2], (float) v[3], (float) v[4]);
    }

    /** {@code 12} or {@code [from, to]}. */
    private static double[] range(Object o, double def) {
        if (o instanceof Number n) return new double[]{n.doubleValue(), n.doubleValue()};
        if (o instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Number a) {
            double b = l.size() > 1 && l.get(1) instanceof Number n ? n.doubleValue() : a.doubleValue();
            return new double[]{a.doubleValue(), b};
        }
        return new double[]{def, def};
    }

    static Particle particle(String name, Particle def) {
        if (name == null || name.isBlank()) return def;
        try { return Particle.valueOf(name.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return def; }
    }

    static Color color(String hex) {
        try { return Color.fromRGB(Integer.parseInt(hex.replace("#", "").trim(), 16)); } catch (RuntimeException e) { return Color.YELLOW; }
    }

    static String str(Map<?, ?> m, String k, String def) { Object o = m.get(k); return o == null ? def : String.valueOf(o); }

    static int num(Map<?, ?> m, String k, int def) { return m.get(k) instanceof Number n ? n.intValue() : def; }

    static double dbl(Map<?, ?> m, String k, double def) { return m.get(k) instanceof Number n ? n.doubleValue() : def; }
}
