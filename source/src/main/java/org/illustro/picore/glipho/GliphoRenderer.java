package org.illustro.picore.glipho;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.illustro.picore.glipho.GliphoDefaults.SpriteAnim;
import org.illustro.picore.glipho.GliphoRegistry.EncaserDef;

import java.net.URL;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns PiGlipho expressions into MiniMessage that TAB and PiText both understand
 * ({@code <head_texture:HASH>}, {@code <sprite:ATLAS:KEY>}, colours, shadows).
 * <p>Runs on whatever thread asks for the placeholder. Colours are always closed again, so nothing
 * leaks into the text after the placeholder, and icons are drawn white unless a tint is asked for.
 */
public final class GliphoRenderer {

    private static final Pattern HEX_LIST = Pattern.compile("^#[0-9a-fA-F]{6}(?::#[0-9a-fA-F]{6})*$");
    private static final Pattern INLINE_TOKEN = Pattern.compile(":([a-zA-Z0-9_./-]+)(#[0-9a-fA-F]{6}|\\*)?:");
    private static final Pattern BRACE_PAPI = Pattern.compile("\\{([a-zA-Z0-9_.:-]+)\\}");
    private static final Pattern PIGLIPHO_WRAP = Pattern.compile("%piglipho_([^%]+)%");
    private static final Pattern UNUSED_ARG = Pattern.compile("\\{\\d\\}");
    private static final Pattern FORMATTING = Pattern.compile("(?i)[&§]#[0-9a-f]{6}|[&§][0-9a-fk-orx]|<[^<>]*>");
    private static final Pattern UNSAFE = Pattern.compile("[<>%{}§\\r\\n]");
    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");
    private static final Pattern NOT_NAME = Pattern.compile("[^A-Za-z0-9_]");

    static final Set<String> MODES = new LinkedHashSet<>(List.of("wave", "rev", "wave_rev", "pingpong", "rainbow", "glint",
            "scan", "comet", "sparkle", "flame", "pulse", "duo", "wipe", "glitch", "typewriter", "decode", "scroll"));

    private static final int MAX_LAYOUTS = 512;
    private static final int MAX_CACHED_UNITS = 1024; // frames x characters of one text, keeps the cache small
    private static final long SKIN_TTL_MS = 60_000;

    private record Skin(String tag, long until) {}
    /** A finished piece of text output: an icon tag, or a single code point. {@code tint} "*" follows the text colour. */
    private record Unit(String tag, String tint, int cp) {}
    private record Icon(String tag, boolean changing) {}
    /** A parsed text with its loop of rendered frames, filled in as they are first needed. */
    record Layout(Options options, List<Unit> units, String[] frames) {}

    private final GliphoRegistry registry;
    private final boolean hasPapi;
    private final Map<UUID, Skin> skins = new ConcurrentHashMap<>();

    public GliphoRenderer(GliphoRegistry registry) {
        this(registry, Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI"));
    }

    GliphoRenderer(GliphoRegistry registry, boolean hasPapi) {
        this.registry = registry;
        this.hasPapi = hasPapi;
    }

    public String render(OfflinePlayer player, String rawExpr) {
        return render(player, rawExpr, System.currentTimeMillis(), 0);
    }

    String render(OfflinePlayer player, String rawExpr, long now, int depth) {
        if (rawExpr == null || rawExpr.isEmpty() || depth > 5) return "";
        String expr = rawExpr.trim();
        int colon = expr.indexOf(':');
        if (colon > 0) {
            String rest = expr.substring(colon + 1).trim();
            switch (expr.substring(0, colon)) {
                case "e", "preset" -> { return encaserCall(player, rest, now, depth); }
                case "icon" -> { return iconSpec(player, resolveBraces(player, rest), now); }
                case "item" -> { return iconSpec(player, "mat/" + resolveBraces(player, rest), now); }
                case "face" -> { return white(face(player, resolveBraces(player, rest))); }
                case "head" -> { return rawHead(rest); }
                case "anim" -> {
                    SpriteAnim anim = registry.animation(rest);
                    return anim != null ? white(frame(anim, now)) : "";
                }
                case "bar" -> { return bar(player, rest, now); }
                case "meter" -> { return meter(player, rest); }
                case "hearts", "food", "armor", "air" -> { return hud(expr.substring(0, colon), resolveBraces(player, rest)); }
                case "line" -> { return line(player, resolveBraces(player, rest), now); }
                case "ping" -> { return ping(parseDouble(resolveBraces(player, rest), 0)); }
                case "cycle" -> { return cycle(player, rest, now, depth); }
                default -> { }
            }
        }

        EncaserDef direct = registry.encaser(expr);
        if (direct != null) return expandEncaser(player, direct, List.of(), now, depth);
        return textExpr(player, expr, now);
    }

    // ── Encasers ─────────────────────────────────────────────────────────────

    private String encaserCall(OfflinePlayer player, String spec, long now, int depth) {
        // name|arg|arg keeps ':' usable inside arguments (icons); name:arg:arg is the short form.
        String[] parts = spec.split(spec.indexOf('|') >= 0 ? "\\|" : ":");
        EncaserDef def = parts.length == 0 ? null : registry.encaser(parts[0].trim());
        if (def == null) return "";
        List<String> args = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) args.add(plain(resolveBraces(player, parts[i])));
        return expandEncaser(player, def, args, now, depth);
    }

    private String expandEncaser(OfflinePlayer player, EncaserDef def, List<String> args, long now, int depth) {
        String tpl = def.template();
        if (def.isGroupBased()) {
            String hit = def.byGroup().get(detectPrimaryGroup(player).toLowerCase(Locale.ROOT));
            if (hit == null) hit = def.byGroup().get("default");
            if (hit != null) tpl = hit;
        }
        if (tpl == null || tpl.isEmpty()) return "";
        for (int i = 0; i < args.size(); i++) tpl = tpl.replace("{" + i + "}", args.get(i));
        tpl = UNUSED_ARG.matcher(tpl).replaceAll("");

        Matcher m = PIGLIPHO_WRAP.matcher(tpl);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(render(player, m.group(1), now, depth + 1)));
        String out = m.appendTail(sb).toString();
        return hasPapi && out.indexOf('%') >= 0 ? PlaceholderAPI.setPlaceholders(player, out) : out;
    }

    /** {@code cycle:<ms>:<expr>|<expr>|...} shows one expression after the other. */
    private String cycle(OfflinePlayer player, String spec, long now, int depth) {
        int colon = spec.indexOf(':');
        if (colon <= 0) return "";
        String[] pages = spec.substring(colon + 1).split("\\|");
        long ms = Math.max(250, (long) parseDouble(spec.substring(0, colon), 3000));
        return render(player, pages[(int) (now / ms % pages.length)], now, depth + 1);
    }

    // ── Icons, heads, bars ───────────────────────────────────────────────────

    private static String white(String tag) {
        return tag.isEmpty() ? "" : "<white>" + tag + "</white>";
    }

    private static String tinted(String hex, String tag) {
        return "<" + hex + ">" + tag + "</" + hex + ">";
    }

    /** An icon name or sprite path, with an optional {@code #RRGGBB} tint behind it. */
    private String iconSpec(OfflinePlayer player, String spec, long now) {
        String name = spec.trim();
        int hash = name.indexOf('#');
        String hex = hash > 0 && HEX_LIST.matcher(name.substring(hash)).matches() ? name.substring(hash) : null;
        Icon icon = icon(player, hex != null ? name.substring(0, hash) : name, now);
        if (icon == null) return "";
        return hex != null ? tinted(hex.toUpperCase(Locale.ROOT), icon.tag()) : white(icon.tag());
    }

    private Icon icon(OfflinePlayer player, String id, long now) {
        String key = id.toLowerCase(Locale.ROOT);
        switch (key) {
            case "me", "face" -> { return new Icon(face(player, "me"), true); }
            case "flag" -> {
                String tag = registry.icon(playerFlag(player));
                if (tag == null) tag = registry.icon(registry.defaultFlag());
                return tag != null ? new Icon(tag, true) : null;
            }
            case "hand" -> {
                Player online = player != null ? player.getPlayer() : null;
                Material held = online != null ? online.getInventory().getItemInMainHand().getType() : Material.AIR;
                String path = held == Material.AIR ? null : GliphoSprites.forMaterial(held.getKey().getKey());
                return path != null ? new Icon(GliphoSprites.tag(path), true) : new Icon("", true);
            }
            default -> { }
        }
        SpriteAnim anim = registry.animation(key);
        if (anim != null) return new Icon(frame(anim, now), true);
        String tag = registry.icon(key);
        if (tag == null && key.startsWith("mat/")) {
            String path = GliphoSprites.forMaterial(key.substring(4).replace("minecraft:", "").replace(' ', '_'));
            tag = path != null ? GliphoSprites.tag(path) : null;
        } else if (tag == null && key.indexOf('/') > 0) {
            tag = registry.glyph(key);
            if (tag == null) tag = GliphoSprites.tag(key);
        }
        return tag != null ? new Icon(tag, false) : null;
    }

    /**
     * A player's head. Online players use the skin they are wearing right now, which also works with SkinsRestorer,
     * offline-mode servers and Bedrock players, and saves every viewer a name lookup.
     */
    private String face(OfflinePlayer viewer, String who) {
        boolean self = who.isBlank() || who.equalsIgnoreCase("me");
        Player online = self ? (viewer != null ? viewer.getPlayer() : null) : Bukkit.getPlayerExact(who.trim());
        if (online != null) {
            Skin skin = skins.get(online.getUniqueId());
            long now = System.currentTimeMillis();
            if (skin == null || skin.until() < now) {
                if (skins.size() > 2000) skins.clear();
                URL url = online.getPlayerProfile().getTextures().getSkin();
                skin = new Skin(url != null ? GliphoRegistry.toTag(url.toString()) : null, now + SKIN_TTL_MS);
                skins.put(online.getUniqueId(), skin);
            }
            if (skin.tag() != null) return skin.tag();
        }
        String name = self ? (viewer != null ? viewer.getName() : null) : who;
        name = name == null ? "" : NOT_NAME.matcher(name).replaceAll("");
        return "<head:" + (name.isEmpty() || name.length() > 16 ? "Steve" : name) + ">";
    }

    private String rawHead(String spec) {
        boolean hasTint = spec.length() > 8 && spec.charAt(7) == ':' && HEX_LIST.matcher(spec.substring(0, 7)).matches();
        String tag = GliphoRegistry.toTag(hasTint ? spec.substring(8) : spec);
        if (tag == null) return "";
        return hasTint ? tinted(spec.substring(0, 7).toUpperCase(Locale.ROOT), tag) : white(tag);
    }

    private static String frame(SpriteAnim anim, long now) {
        return anim.frames().get((int) (now / Math.max(50, anim.intervalMs()) % anim.frames().size()));
    }

    /** {@code bar:<value>:<max>:<filledIcon>:<emptyIcon>:<length>[:<halfIcon>]} */
    private String bar(OfflinePlayer player, String spec, long now) {
        String[] p = resolveBraces(player, spec).split(":");
        if (p.length < 5) return "";
        int len = clamp((int) parseDouble(p[4], 10), 1, 30);
        return icons(ratio(p[0], p[1]) * len, len, iconSpec(player, p[2], now),
                p.length > 5 ? iconSpec(player, p[5], now) : null, iconSpec(player, p[3], now));
    }

    private static String icons(double filled, int len, String full, String half, String empty) {
        // Same rounding as the vanilla HUD: anything left over still shows as a half icon.
        int halves = half != null ? (int) Math.ceil(filled * 2 - 1e-6) : (int) Math.round(filled) * 2;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) sb.append(halves >= i * 2 + 2 ? full : halves == i * 2 + 1 ? half : empty);
        return sb.toString();
    }

    /**
     * {@code line:<count>:<icon>,<icon>,...[:<ms>]}: a divider that repeats icons. With a time, the pattern runs along the line
     * (negative runs the other way).
     */
    private String line(OfflinePlayer player, String spec, long now) {
        String[] p = spec.split(":");
        if (p.length < 2) return "";
        String[] names = p[1].split(",");
        List<String> tags = new ArrayList<>();
        for (String name : names) {
            String tag = iconSpec(player, name, now);
            if (!tag.isEmpty()) tags.add(tag);
        }
        if (tags.isEmpty()) return "";
        long ms = p.length > 2 ? (long) parseDouble(p[2], 0) : 0;
        long shift = ms == 0 ? 0 : now / Math.max(50, Math.abs(ms)) * Long.signum(ms);
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = clamp((int) parseDouble(p[0], 10), 1, 40); i < n; i++) {
            sb.append(tags.get((int) Math.floorMod(i - shift, (long) tags.size())));
        }
        return sb.toString();
    }

    /** Vanilla HUD rows: {@code hearts:<hp>:<max>[:style]}, {@code food:<0-20>}, {@code armor:<0-20>}, {@code air:<value>:<max>}. */
    private String hud(String kind, String spec) {
        String[] p = spec.split(":");
        double value = parseDouble(p[0], 0);
        double max = Math.max(1, parseDouble(p.length > 1 ? p[1] : "", kind.equals("air") ? 300 : 20));
        int len = kind.equals("hearts") && max <= 40 ? (int) Math.ceil(max / 2) : 10;
        String full, half, empty;
        if (kind.equals("hearts")) {
            String style = p.length > 2 ? p[2].trim().toLowerCase(Locale.ROOT) + "_" : "";
            if (style.equals("gold_")) style = "absorbing_";
            full = GliphoSprites.tag("gui/hud/heart/" + style + "full");
            half = GliphoSprites.tag("gui/hud/heart/" + style + "half");
            empty = GliphoSprites.tag("gui/hud/heart/container");
        } else if (kind.equals("air")) {
            full = GliphoSprites.tag("gui/hud/air");
            half = GliphoSprites.tag("gui/hud/air_bursting");
            empty = GliphoSprites.tag("gui/hud/air_empty");
        } else {
            full = GliphoSprites.tag("gui/hud/" + kind + "_full");
            half = GliphoSprites.tag("gui/hud/" + kind + "_half");
            empty = GliphoSprites.tag("gui/hud/" + kind + "_empty");
        }
        if (full == null || half == null || empty == null) return "";
        return white(icons(clamp01(value / max) * len, len, full, half, empty));
    }

    private static String ping(double ms) {
        String tag = GliphoSprites.tag("gui/icon/ping_" + (ms < 0 ? "unknown" : ms < 150 ? "5" : ms < 300 ? "4" : ms < 600 ? "3" : ms < 1000 ? "2" : "1"));
        return tag != null ? white(tag) : "";
    }

    /**
     * {@code meter:<value>:<max>:<length>[:<palette or #hex,#hex>][:level]}: a seamless bar of tinted blocks.
     * The last block fades, so it moves smoothly. {@code level} colours the whole bar by how full it is.
     */
    private String meter(OfflinePlayer player, String spec) {
        String[] p = resolveBraces(player, spec).split(":");
        String block = GliphoSprites.tag("block/snow");
        if (p.length < 3 || block == null) return "";
        double ratio = ratio(p[0], p[1]);
        int len = clamp((int) parseDouble(p[2], 10), 1, 40);
        List<String> colors = null;
        if (p.length > 3) {
            String c = p[3].trim();
            colors = c.startsWith("#") && HEX_LIST.matcher(c.replace(',', ':')).matches() ? List.of(c.split(",")) : registry.palette(c.replace("$", ""));
        }
        if (colors == null) colors = registry.palette("hp");
        boolean level = p.length > 4 && p[4].trim().equalsIgnoreCase("level");
        Writer out = new Writer(false);
        for (int i = 0; i < len; i++) {
            String on = samplePalette(colors, level ? ratio : (double) i / Math.max(1, len - 1), false);
            out.color(lerpColor("#1E293B", on, clamp01(ratio * len - i))).append(block);
        }
        return out.finish();
    }

    // ── Text ─────────────────────────────────────────────────────────────────

    /** Everything in front of the text: {@code [~mode[:ms]_][@font_][#hex:#hex|$palette_][+mod_]...} in any order. */
    private static final class Options {
        String mode;
        int ms;
        String font;
        List<String> colors;
        int window = 12;
        boolean gap, smallCaps, brackets, chevrons, glow, noShadow, bold, compact;
        String text;
    }

    private Options parse(String expr) {
        Options o = new Options();
        o.ms = registry.defaultAnimInterval();
        o.font = registry.defaultFont();
        String rest = expr;
        for (int us; (us = rest.indexOf('_')) > 0; rest = rest.substring(us + 1)) {
            if (rest.startsWith("~wave_rev") && (us = rest.indexOf('_', 6)) < 0) break;
            if (!option(o, rest.substring(0, us))) break;
        }
        o.text = rest;
        return o;
    }

    private boolean option(Options o, String tok) {
        switch (tok.charAt(0)) {
            case '~' -> {
                String[] spec = tok.substring(1).toLowerCase(Locale.ROOT).split(":", 2);
                if (!MODES.contains(spec[0])) return false;
                o.mode = spec[0];
                if (spec.length > 1) o.ms = Math.max(50, (int) parseDouble(spec[1], o.ms));
                return true;
            }
            case '@' -> {
                o.font = tok.substring(1);
                return true;
            }
            case '$' -> {
                List<String> pal = registry.palette(tok.substring(1));
                if (pal != null) o.colors = pal;
                return pal != null;
            }
            case '#' -> {
                if (!HEX_LIST.matcher(tok).matches()) return false;
                o.colors = List.of(tok.toUpperCase(Locale.ROOT).split(":"));
                return true;
            }
            case '+' -> {
                String mod = tok.substring(1).toLowerCase(Locale.ROOT);
                switch (mod) {
                    case "gap" -> o.gap = true;
                    case "sc", "smallcaps" -> o.smallCaps = true;
                    case "brackets" -> o.brackets = true;
                    case "chevrons" -> o.chevrons = true;
                    case "glow" -> o.glow = true;
                    case "noshadow" -> o.noShadow = true;
                    case "b", "bold" -> o.bold = true;
                    case "k", "compact" -> o.compact = true;
                    default -> {
                        if (!mod.matches("w\\d{1,2}")) return false;
                        o.window = Math.max(1, Integer.parseInt(mod.substring(1)));
                    }
                }
                return true;
            }
            default -> { return false; }
        }
    }

    private String textExpr(OfflinePlayer player, String expr, long now) {
        Options o = parse(expr);
        String text = resolveBraces(player, o.text);
        if (o.compact) text = NUMBER.matcher(text).replaceAll(r -> Matcher.quoteReplacement(compact(r.group())));

        // The same text is asked for by every viewer and loops through the same frames, so both are kept until a reload.
        Map<String, Layout> cache = registry.data().layouts();
        String key = expr.substring(0, expr.length() - o.text.length()) + '\n' + text;
        Layout layout = cache.get(key);
        if (layout == null) {
            List<Unit> units = new ArrayList<>();
            boolean changing = tokenize(player, text, now, units);
            int cycle = cycleLength(o.mode, units.size());
            layout = new Layout(o, units, new String[cycle]);
            if (!changing && cycle * units.size() <= MAX_CACHED_UNITS) {
                if (cache.size() >= MAX_LAYOUTS) cache.clear();
                cache.put(key, layout);
            }
        }
        if (layout.units().isEmpty()) return "";
        int step = o.mode == null ? 0 : (int) (now / o.ms % layout.frames().length);
        String out = layout.frames()[step];
        if (out == null) layout.frames()[step] = out = write(layout.options(), layout.units(), step, layout.frames().length);
        return out;
    }

    /** Number of steps in one loop of a mode. */
    private static int cycleLength(String mode, int units) {
        if (mode == null) return 1;
        return switch (mode) {
            case "typewriter" -> units + 5;
            case "decode" -> units + 16;
            case "scroll" -> units + 3;
            case "sparkle", "glitch" -> 32;
            default -> Math.max(8, units * 2);
        };
    }

    private String write(Options o, List<Unit> units, int step, int cycle) {
        Map<Character, String> font = registry.font(o.font);
        List<String> colors = o.colors != null ? o.colors : List.of("#FFFFFF");
        // Untinted text keeps the colour around the placeholder; every effect that works through colour needs one.
        boolean tint = o.colors != null || o.glow || (o.mode != null && !List.of("typewriter", "decode", "scroll").contains(o.mode));

        int colorable = 0;
        for (Unit u : units) if (u.tag() == null ? u.cp() != ' ' : "*".equals(u.tint())) colorable++;
        int n = Math.max(1, colorable);
        double prog = (double) step / cycle;

        int from = 0, count = units.size();
        if ("typewriter".equals(o.mode)) count = Math.min(count, step + 1);
        boolean scrolling = "scroll".equals(o.mode) && units.size() > o.window;
        if (scrolling) {
            from = step;
            count = o.window;
        }
        int[] colorIndex = new int[units.size()];
        for (int i = 0, c = 0; i < units.size(); i++) {
            colorIndex[i] = c;
            Unit u = units.get(i);
            if (u.tag() == null ? u.cp() != ' ' : "*".equals(u.tint())) c++;
        }

        Writer out = new Writer(o.glow);
        if (o.brackets) out.color("#4B6580").append("[");
        if (o.chevrons) out.color("#4B6580").append("« ");
        for (int k = 0; k < count; k++) {
            int idx = scrolling ? (from + k) % (units.size() + 3) : k;
            if (idx >= units.size()) { // the gap between two laps of a scrolling text
                out.append(" ");
                continue;
            }
            Unit u = units.get(idx);
            String hex = tint ? computeColor(o.mode, colors, colorIndex[idx], n, step, prog) : null;
            if (u.tag() != null) {
                String own = u.tint() == null ? "white" : u.tint().equals("*") ? hex : u.tint();
                out.color(own).append(u.tag());
            } else if (u.cp() == ' ') {
                out.append(" ");
                continue;
            } else {
                int cp = u.cp();
                if ("decode".equals(o.mode) && idx >= step && Character.isLetterOrDigit(cp)) {
                    cp = 'A' + Math.floorMod(scatter(idx, step), 26);
                    hex = "#64748B";
                }
                out.color(hex);
                String glyph = o.smallCaps || cp > 0xFFFF ? null : font.get(Character.toUpperCase((char) cp));
                if (glyph != null) {
                    out.append(glyph);
                } else {
                    String s = Character.toString(cp);
                    if (o.smallCaps) s = GliphoDefaults.toSmallCaps(s);
                    if (cp == '<' || cp == '\\') s = "\\" + s;
                    out.append(o.bold ? "<b>" + s + "</b>" : s);
                    if (o.smallCaps || font.isEmpty()) continue;
                }
            }
            if (o.gap && k + 1 < count) out.append(" ");
        }
        if (o.brackets) out.color("#4B6580").append("]");
        if (o.chevrons) out.color("#4B6580").append(" »");
        String s = out.finish();
        return o.noShadow ? "<!shadow>" + s + "</!shadow>" : s;
    }

    /** Appends text, opening a colour once per run of equal colours and always closing it. */
    private static final class Writer {
        private final StringBuilder sb = new StringBuilder();
        private final boolean glow;
        private String open;

        Writer(boolean glow) { this.glow = glow; }

        Writer color(String name) {
            if (Objects.equals(name, open)) return this;
            close();
            open = name;
            if (name != null) {
                sb.append('<').append(name).append('>');
                if (glow) sb.append("<shadow:").append(lerpColor(name.startsWith("#") ? name : "#FFFFFF", "#000000", 0.35)).append("FF>");
            }
            return this;
        }

        Writer append(String s) { sb.append(s); return this; }

        private void close() {
            if (open == null) return;
            if (glow) sb.append("</shadow>");
            sb.append("</").append(open).append('>');
            open = null;
        }

        String finish() { close(); return sb.toString(); }
    }

    /** Splits text into icons and characters; returns true when an icon can change without the text changing. */
    private boolean tokenize(OfflinePlayer player, String text, long now, List<Unit> units) {
        boolean changing = false;
        Matcher m = INLINE_TOKEN.matcher(text);
        int cursor = 0;
        while (m.find(cursor)) {
            Icon icon = icon(player, m.group(1), now);
            // An unknown name leaves its closing ':' for the next token, so "12:30:crown:" still finds the crown.
            int end = icon != null ? m.end() : m.end() - 1;
            chars(text.substring(cursor, icon != null ? m.start() : end), units);
            if (icon != null) {
                changing |= icon.changing();
                String tint = m.group(2);
                if (!icon.tag().isEmpty()) units.add(new Unit(icon.tag(), tint == null ? null : tint.toUpperCase(Locale.ROOT), 0));
            }
            cursor = end;
        }
        chars(text.substring(cursor), units);
        return changing;
    }

    private static void chars(String s, List<Unit> units) {
        s.codePoints().forEach(cp -> units.add(new Unit(null, null, cp)));
    }

    private static int scatter(int i, int frame) {
        int h = i * 0x9E3779B1 ^ frame * 0x85EBCA77;
        h = (h ^ (h >>> 15)) * 0xC2B2AE3D;
        return h ^ (h >>> 13);
    }

    static String compact(String number) {
        double v = parseDouble(number.replace(",", ""), 0);
        String[] units = {"", "K", "M", "B", "T", "Q"};
        int i = 0;
        for (; v >= 1000 && i < units.length - 1; i++) v /= 1000;
        if (i == 0) return number;
        double cut = Math.floor(v * 10) / 10; // round down: a balance never looks bigger than it is
        return (cut == Math.floor(cut) ? String.valueOf((long) cut) : String.valueOf(cut)) + units[i];
    }

    // ── Colours ──────────────────────────────────────────────────────────────

    private static String computeColor(String mode, List<String> palette, int i, int n, int frame, double prog) {
        double u = (double) i / Math.max(1, n);
        if (mode == null) {
            return palette.size() == 1 ? palette.get(0) : samplePalette(palette, (double) i / Math.max(1, n - 1), false);
        }
        return switch (mode) {
            case "wave" -> samplePalette(palette, u - prog, true);
            case "rev", "wave_rev" -> samplePalette(palette, u + prog, true);
            case "pingpong" -> {
                double pp = prog < 0.5 ? prog * 2.0 : (1.0 - prog) * 2.0;
                yield samplePalette(palette, u * 0.7 + pp * 0.6, true);
            }
            case "rainbow" -> hslToHex((u * 360.0) - (prog * 360.0), 0.9, 0.62);
            case "glint" -> {
                String base = samplePalette(palette, (double) i / Math.max(1, n - 1), false);
                double pos = prog * (n + 3.0) - 1.5;
                double dist = Math.abs(i - pos);
                double gleam = Math.max(0.0, 1.0 - dist / 1.6);
                yield lerpColor(base, "#FFFFFF", gleam * 0.92);
            }
            case "pulse" -> {
                String base = samplePalette(palette, (double) i / Math.max(1, n - 1), false);
                double wave = (Math.sin(prog * Math.PI * 2.0) + 1.0) / 2.0;
                yield lerpColor(lerpColor(base, "#111827", 0.45), lerpColor(base, "#FFFFFF", 0.35), wave);
            }
            case "scan" -> {
                String base = samplePalette(palette, (double) i / Math.max(1, n - 1), false);
                double pos = (prog < 0.5 ? prog * 2.0 : (1.0 - prog) * 2.0) * (n - 1);
                yield lerpColor(lerpColor(base, "#0B1020", 0.45), "#FFFFFF", Math.max(0.0, 1.0 - Math.abs(i - pos) / 2.0) * 0.9);
            }
            case "comet" -> {
                String base = samplePalette(palette, (double) i / Math.max(1, n - 1), false);
                double behind = prog * (n + 6.0) - i;
                String dim = lerpColor(base, "#0B1020", 0.4);
                if (behind < 0 || behind > 5) yield dim;
                yield behind < 1 ? lerpColor(base, "#FFFFFF", 0.85) : lerpColor(base, dim, behind / 5.0);
            }
            case "sparkle" -> {
                String base = samplePalette(palette, (double) i / Math.max(1, n - 1), false);
                int roll = Math.floorMod(scatter(i, frame), 9);
                yield roll == 0 ? "#FFFFFF" : roll == 1 ? lerpColor(base, "#FFFFFF", 0.5) : base;
            }
            case "flame" -> {
                double a = prog * Math.PI * 2.0;
                yield samplePalette(palette, 0.5 + 0.27 * Math.sin(i * 1.7 + a) + 0.23 * Math.sin(i * 2.9 - a * 2.0), false);
            }
            case "duo" -> {
                String a = palette.get(0);
                String b = palette.size() > 1 ? palette.get(1) : "#FFFFFF";
                yield ((i + frame) % 2 == 0) ? a : b;
            }
            case "wipe" -> {
                String a = palette.get(0);
                String b = palette.size() > 1 ? palette.get(1) : "#FFFFFF";
                yield (i < prog * n) ? b : a;
            }
            case "glitch" -> {
                String base = samplePalette(palette, (double) i / Math.max(1, n - 1), false);
                if (((i * 7 + frame * 13) % 11) == 0) yield "#FFFFFF";
                if (((i * 3 + frame * 5) % 9) == 0) yield palette.get((frame + i) % palette.size());
                yield base;
            }
            default -> samplePalette(palette, (double) i / Math.max(1, n - 1), false);
        };
    }

    // ── Placeholders ─────────────────────────────────────────────────────────

    /** Resolves {@code {placeholder}} tokens. Values are reduced to plain text, so a nickname can't inject tags or placeholders. */
    private String resolveBraces(OfflinePlayer player, String input) {
        if (input == null || input.indexOf('{') < 0) return input;
        Matcher m = BRACE_PAPI.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String val = null;
            if (key.equalsIgnoreCase("player_name") || key.equalsIgnoreCase("player")) {
                val = player != null && player.getName() != null ? player.getName() : "";
            } else if (hasPapi) {
                String p = "%" + key + "%";
                String out = PlaceholderAPI.setPlaceholders(player, p);
                if (!p.equals(out)) val = plain(out);
            }
            if (val == null) val = playerStat(player, key);
            m.appendReplacement(sb, Matcher.quoteReplacement(val != null ? val : m.group(0)));
        }
        return m.appendTail(sb).toString();
    }

    /** The stats HUD bars need, for servers without PlaceholderAPI or its Player expansion. */
    private static String playerStat(OfflinePlayer player, String key) {
        Player p = player != null ? player.getPlayer() : null;
        if (p == null) return null;
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "player_health" -> String.valueOf(p.getHealth());
            case "player_max_health" -> attribute(p, Attribute.MAX_HEALTH);
            case "player_armor" -> attribute(p, Attribute.ARMOR);
            case "player_food_level" -> String.valueOf(p.getFoodLevel());
            case "player_remaining_air" -> String.valueOf(p.getRemainingAir());
            case "player_level" -> String.valueOf(p.getLevel());
            case "player_ping" -> String.valueOf(p.getPing());
            default -> null;
        };
    }

    private static String attribute(Player p, Attribute attribute) {
        AttributeInstance a = p.getAttribute(attribute);
        return a != null ? String.valueOf(a.getValue()) : null;
    }

    static String plain(String value) {
        return UNSAFE.matcher(FORMATTING.matcher(value).replaceAll("")).replaceAll("");
    }

    private String playerFlag(OfflinePlayer player) {
        if (player == null) return registry.defaultFlag();
        String saved = registry.getPlayerFlag(player.getUniqueId());
        if (saved != null && registry.flagCodes().contains(saved)) return saved;
        Player online = player.getPlayer();
        if (online != null) {
            for (String code : registry.flagCodes()) {
                if (online.hasPermission("piglipho.flag." + code)) return code;
            }
        }
        return registry.defaultFlag();
    }

    private String detectPrimaryGroup(OfflinePlayer player) {
        if (player == null) return "default";
        if (hasPapi) {
            String g = PlaceholderAPI.setPlaceholders(player, "%luckperms_primary_group_name%");
            if (g != null && !g.isBlank() && !g.startsWith("%")) return g;
            String vg = PlaceholderAPI.setPlaceholders(player, "%vault_rank%");
            if (vg != null && !vg.isBlank() && !vg.startsWith("%")) return vg;
        }
        return "default";
    }

    private static String samplePalette(List<String> palette, double t, boolean cyclic) {
        if (palette.isEmpty()) return "#FFFFFF";
        if (palette.size() == 1) return palette.get(0);
        t = cyclic ? (((t % 1.0) + 1.0) % 1.0) : Math.max(0.0, Math.min(1.0, t));
        int count = cyclic ? palette.size() + 1 : palette.size();
        double scaled = t * (count - 1);
        int idx = (int) Math.floor(scaled);
        double frac = scaled - idx;
        if (!cyclic && idx >= palette.size() - 1) return palette.get(palette.size() - 1);
        String c1 = palette.get(idx % palette.size());
        String c2 = palette.get((idx + 1) % palette.size());
        return lerpColor(c1, c2, frac);
    }

    private static String lerpColor(String c1, String c2, double t) {
        int[] a = hexToRgb(c1), b = hexToRgb(c2);
        return rgbToHex(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t);
    }

    private static int[] hexToRgb(String hex) {
        String h = hex.startsWith("#") ? hex.substring(1) : hex;
        if (h.length() != 6) return new int[]{255, 255, 255};
        return new int[]{
                Integer.parseInt(h.substring(0, 2), 16),
                Integer.parseInt(h.substring(2, 4), 16),
                Integer.parseInt(h.substring(4, 6), 16)
        };
    }

    private static String rgbToHex(double r, double g, double b) {
        int ir = Math.max(0, Math.min(255, (int) Math.round(r)));
        int ig = Math.max(0, Math.min(255, (int) Math.round(g)));
        int ib = Math.max(0, Math.min(255, (int) Math.round(b)));
        char[] out = new char[7];
        out[0] = '#';
        int rgb = ir << 16 | ig << 8 | ib;
        for (int i = 6; i > 0; i--, rgb >>= 4) out[i] = "0123456789ABCDEF".charAt(rgb & 15);
        return new String(out);
    }

    private static String hslToHex(double h, double s, double l) {
        h = ((h % 360.0) + 360.0) % 360.0;
        double c = (1.0 - Math.abs(2.0 * l - 1.0)) * s;
        double x = c * (1.0 - Math.abs((h / 60.0) % 2.0 - 1.0));
        double m = l - c / 2.0;
        double r = 0, g = 0, b = 0;
        if (h < 60) { r = c; g = x; }
        else if (h < 120) { r = x; g = c; }
        else if (h < 180) { g = c; b = x; }
        else if (h < 240) { g = x; b = c; }
        else if (h < 300) { r = x; b = c; }
        else { r = c; b = x; }
        return rgbToHex((r + m) * 255.0, (g + m) * 255.0, (b + m) * 255.0);
    }

    private static double parseDouble(String s, double def) {
        try { return Double.parseDouble(s.trim().replace(",", "")); } catch (Exception e) { return def; }
    }

    private static double ratio(String value, String max) {
        return clamp01(parseDouble(value, 0) / Math.max(0.0001, parseDouble(max, 20)));
    }

    private static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
