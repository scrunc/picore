package org.illustro.picore.skills;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A kit's BossBar HUD (ADR 0121): two panels drawn with a custom font, positioned with negative/positive space
 * glyphs into one zero-net-width title, so the bar's centring doesn't move them. Built from {@code hud.yml}:
 * <pre>
 * font: ns:hud            line-font: ns:hud_l{n}      advances: advances.properties
 * space: [0xE000, 0xE010] edge: 236   panel-width: 176   every: 4
 * left:  - {glyph: 0xE100, adv: 177}
 *        - {x: 45, line: 0, text: "&amp;6&amp;lDOOMBLASTER", when: "left.overheat == 0", fit: 121}
 *        - {x: 86, glyph: 0xE110, index: "min(4, var.stage)", adv: 79}
 * right: - for: {each: [hellflare, deathmark], x: [11, 43]}
 *          do: [{glyph: 0xE210, index: "$i", adv: 27}, {x: 13, line: 8, text: "{cd.$s/20|%.0f}s", align: center}]
 * tooltip: {base: 0xE400, lines: 6, gap: 5}
 * </pre>
 */
public final class SkillHud {

    private record El(int x, Expr when, int glyph, Expr index, int adv, Template text, int line, int align, int fit) { }

    final Key font;
    final String lineFont;
    final int spacePos, spaceNeg;
    final int edge, panelW, every;
    final int tipBase, tipLines, tipGap;
    private final El[] left, right;
    private final Map<Integer, Integer> adv;
    private final Map<Integer, Key> lineFonts = new HashMap<>();

    private SkillHud(ConfigurationSection y, File dir, Kit.Compiler kc) {
        font = Key.key(y.getString("font", kc.id + ":hud"));
        lineFont = y.getString("line-font", kc.id + ":hud_l{n}");
        List<?> sp = y.getList("space");
        spacePos = sp != null && sp.size() > 0 ? code(sp.get(0)) : 0xE000;
        spaceNeg = sp != null && sp.size() > 1 ? code(sp.get(1)) : 0xE010;
        edge = y.getInt("edge", 236);
        panelW = y.getInt("panel-width", 176);
        every = Math.max(1, y.getInt("every", 4));
        tipBase = code(y.get("tooltip.base", 0xE400));
        tipLines = y.getInt("tooltip.lines", 6);
        tipGap = y.getInt("tooltip.gap", 5);
        adv = new HashMap<>();
        File af = new File(dir, y.getString("advances", "advances.properties"));
        if (af.isFile()) {
            Properties p = new Properties();
            try (FileReader r = new FileReader(af)) {
                p.load(r);
                for (String k : p.stringPropertyNames()) adv.put(Integer.parseInt(k, 16), Integer.parseInt(p.getProperty(k).trim()));
            } catch (IOException | NumberFormatException e) {
                kc.warn("advances: " + e.getMessage());
            }
        }
        left = elements(y.getList("left"), kc, 0, Map.of());
        right = elements(y.getList("right"), kc, 0, Map.of());
    }

    static SkillHud compile(YamlConfiguration y, File dir, Kit.Compiler kc) { return new SkillHud(y, dir, kc); }

    static int code(Object o) {
        if (o instanceof Number n) return n.intValue();
        String s = String.valueOf(o).trim();
        if (s.startsWith("0x") || s.startsWith("0X")) s = s.substring(2);
        try { return Integer.parseInt(s, 16); } catch (NumberFormatException e) { return 0; }
    }

    @SuppressWarnings("unchecked")
    private El[] elements(List<?> raw, Kit.Compiler kc, int dx, Map<String, String> subst) {
        List<El> out = new ArrayList<>();
        if (raw == null) return new El[0];
        for (Object o : raw) {
            if (!(o instanceof Map<?, ?> mm)) continue;
            Map<String, Object> m = (Map<String, Object>) mm;
            if (m.get("for") instanceof Map<?, ?> fm) {
                List<?> each = fm.get("each") instanceof List<?> l ? l : List.of();
                List<?> xs = fm.get("x") instanceof List<?> l ? l : List.of();
                List<?> body = m.get("do") instanceof List<?> l ? l : List.of();
                for (int i = 0; i < each.size(); i++) {
                    Map<String, String> sub = new HashMap<>(subst);
                    sub.put("$s", String.valueOf(each.get(i)));
                    sub.put("$i", String.valueOf(i));
                    int ox = i < xs.size() ? (int) Kit.Compiler.num(xs.get(i)) : 0;
                    for (El e : elements(body, kc, dx + ox, sub)) out.add(e);
                }
                continue;
            }
            int x = dx + (int) Kit.Compiler.num(m.getOrDefault("x", 0));
            Expr when = m.containsKey("when") ? Expr.of(sub(String.valueOf(m.get("when")), subst), kc, Expr.ONE) : null;
            if (m.containsKey("glyph")) {
                Expr idx = m.containsKey("index") ? Expr.of(sub(String.valueOf(m.get("index")), subst), kc, Expr.ZERO) : null;
                out.add(new El(x, when, code(m.get("glyph")), idx, (int) Kit.Compiler.num(m.getOrDefault("adv", 0)), null, 0, 0, 0));
            } else if (m.containsKey("text")) {
                String a = String.valueOf(m.getOrDefault("align", "left"));
                int align = a.equals("right") ? 2 : a.equals("center") ? 1 : 0;
                out.add(new El(x, when, 0, null, 0, Template.compile(sub(String.valueOf(m.get("text")), subst), kc),
                        (int) Kit.Compiler.num(m.getOrDefault("line", 0)), align, (int) Kit.Compiler.num(m.getOrDefault("fit", 0))));
            }
        }
        return out.toArray(new El[0]);
    }

    private static String sub(String s, Map<String, String> subst) {
        for (var e : subst.entrySet()) s = s.replace(e.getKey(), e.getValue());
        return s;
    }

    // ------------------------------------------------------------------ render

    Component render(Caster caster, int edgePx) {
        Ctx c = new Ctx(caster, null);
        Builder b = new Builder();
        draw(b, c, left, -edgePx);
        draw(b, c, right, edgePx - panelW - 2);
        b.at(0);
        return b.out;
    }

    private void draw(Builder b, Ctx c, El[] els, int ox) {
        for (El e : els) {
            if (e.when != null && !e.when.test(c)) continue;
            if (e.text == null) {
                int ch = e.glyph + (e.index == null ? 0 : (int) Math.round(e.index.eval(c)));
                b.at(ox + e.x);
                b.glyph(ch, adv.getOrDefault(ch, e.adv));
            } else {
                String t = ascii(e.text.render(c));
                if (e.fit > 0) t = fit(t, e.fit);
                if (strip(t).isEmpty()) continue;
                int w = width(t);
                b.at(ox + e.x - (e.align == 2 ? w : e.align == 1 ? w / 2 : 0));
                b.text(t, e.line, w);
            }
        }
    }

    /** Tooltip lore: the card glyph on the left, up to {@code tooltip.lines} lines of text beside it. */
    List<Component> tooltip(int card, List<String> beside, String footer) {
        List<Component> lines = new ArrayList<>();
        int ch = tipBase + Math.max(0, card);
        int tipAdv = adv.getOrDefault(ch, 53);
        for (int i = 0; i < tipLines; i++) {
            Component line = i == 0 ? glyphText(String.valueOf((char) ch) + space(tipGap)) : glyphText(space(tipAdv + tipGap));
            if (i < beside.size()) line = line.append(legacy(beside.get(i), Key.key("minecraft", "default")));
            lines.add(line);
        }
        if (footer != null && !footer.isBlank()) lines.add(legacy(footer, Key.key("minecraft", "default")));
        return lines;
    }

    private Key lineFont(int n) {
        return lineFonts.computeIfAbsent(n, k -> Key.key(lineFont.replace("{n}", String.valueOf(k))));
    }

    private String space(int px) {
        StringBuilder sb = new StringBuilder();
        int n = Math.abs(px);
        int base = px < 0 ? spaceNeg : spacePos;
        for (int i = 9; i >= 0; i--) while (n >= (1 << i)) { sb.append((char) (base + i)); n -= 1 << i; }
        return sb.toString();
    }

    private Component glyphText(String chars) {
        return Component.text(chars).font(font).color(NamedTextColor.WHITE).shadowColor(ShadowColor.none())
                .decoration(TextDecoration.ITALIC, false);
    }

    static Component legacy(String s, Key font) {
        return LegacyComponentSerializer.legacySection().deserialize(color(s)).font(font).decoration(TextDecoration.ITALIC, false);
    }

    private static final Pattern HEX = Pattern.compile("&#([0-9a-fA-F]{6})");

    static String color(String s) {
        if (s == null) return "";
        Matcher m = HEX.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            StringBuilder rep = new StringBuilder("§x");
            for (char ch : m.group(1).toCharArray()) rep.append('§').append(ch);
            m.appendReplacement(sb, Matcher.quoteReplacement(rep.toString()));
        }
        m.appendTail(sb);
        return ChatColor.translateAlternateColorCodes('&', sb.toString());
    }

    private final class Builder {
        Component out = Component.empty();
        int cursor;

        void at(int x) {
            int px = x - cursor;
            if (px == 0) return;
            out = out.append(glyphText(space(px)));
            cursor = x;
        }

        void glyph(int ch, int advance) {
            out = out.append(glyphText(String.valueOf((char) ch)));
            cursor += advance;
        }

        void text(String t, int line, int w) {
            out = out.append(legacy(t, lineFont(line)));
            cursor += w;
        }
    }

    // ------------------------------------------------------------------ default-font metrics (ascii only)

    static String strip(String s) { return s.replaceAll("[&§][0-9a-fk-orA-FK-OR]", "").replaceAll("&#[0-9a-fA-F]{6}", ""); }

    static String ascii(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            if (c == '§') sb.append('&');
            else if (c == '·') sb.append('-');
            else if (c == '▶') sb.append('>');
            else if (c == '♥') sb.append('+');
            else sb.append(c >= 32 && c < 127 ? c : '?');
        }
        return sb.toString();
    }

    static int width(String legacyText) {
        String s = strip(legacyText);
        boolean bold = legacyText.contains("&l");
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            w += switch (s.charAt(i)) {
                case ' ' -> 4;
                case '!', '\'', ',', '.', ':', ';', 'i', '|' -> 2;
                case '`', 'l' -> 3;
                case '"', '(', ')', '*', 'I', '[', ']', 't', '{', '}' -> 4;
                case '<', '>', 'f', 'k' -> 5;
                case '@', '~' -> 7;
                default -> 6;
            };
            if (bold && s.charAt(i) != ' ') w++;
        }
        return w;
    }

    static String fit(String t, int px) {
        if (width(t) <= px) return t;
        while (t.length() > 1 && width(t + "..") > px) {
            t = t.substring(0, t.length() - 1);
            if (t.endsWith("&")) t = t.substring(0, t.length() - 1);
        }
        return t + "..";
    }
}
