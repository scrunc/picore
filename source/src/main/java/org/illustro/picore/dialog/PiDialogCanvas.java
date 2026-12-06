package org.illustro.picore.dialog;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEventSource;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.ArrayList;
import java.util.List;

/**
 * Pixel-addressed 2D canvas rendered as an Adventure {@link Component} for Paper 1.21.6+ Dialog screens.
 * Supports layered glyph art, clickable regions, hover tooltips, outlined labels, and exact text alignment.
 */
public final class PiDialogCanvas {

    public static final int PADDING = 4;
    public static final int WRAP_SLACK = 4;
    public static final int LINE_HEIGHT = 9;
    private static final int OPAQUE = 255;
    private static final int SHADOW_DIVISOR = 4;
    private static final String ELLIPSIS = "...";
    private static final int GLYPH_H = 8;
    private static final int[][] OUTLINE = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    public record Run(String text, TextColor color, boolean bold, TextColor shadow) {
        public Run(String text, TextColor color, boolean bold) {
            this(text, color, bold, shadowOf(color));
        }
        public Run(String text, TextColor color) {
            this(text, color, false, shadowOf(color));
        }
    }

    private final PiGlyphPack pack;
    private final int width;
    private final int height;
    private final int lines;
    private final List<Component> parts = new ArrayList<>();
    private int pen = 0;

    public PiDialogCanvas(PiGlyphPack pack, int width, int height) {
        this.pack = pack;
        this.width = width;
        this.height = height;
        this.lines = (height + LINE_HEIGHT - 1) / LINE_HEIGHT;
    }

    public int width() { return width; }
    public int height() { return height; }
    public int bodyWidth() { return width + PADDING * 2 + WRAP_SLACK; }

    public void image(String texture, int x, int y) {
        image(texture, x, y, null, null, null, NamedTextColor.WHITE);
    }

    public void image(String texture, int x, int y, Integer heightOverride,
                      ClickEvent click, HoverEventSource<?> hover, TextColor color) {
        Style style = Style.style()
                .font(pack.glyphFont())
                .color(color != null ? color : NamedTextColor.WHITE)
                .shadowColor(ShadowColor.none())
                .clickEvent(click)
                .hoverEvent(hover)
                .build();
        for (PiGlyphPack.GlyphPiece piece : pack.glyphs(texture, y, heightOverride)) {
            if (!fits(x + piece.dx(), piece.advance())) continue;
            moveTo(x + piece.dx());
            parts.add(Component.text(piece.text()).style(style));
            pen = x + piece.dx() + piece.advance();
        }
    }

    public int imageWidth(String texture, Integer heightOverride) {
        return pack.width(texture, heightOverride);
    }

    public int imageHeight(String texture) {
        return pack.height(texture, null);
    }

    public void text(String value, int x, int y, TextColor color) {
        text(value, x, y, color, false, shadowOf(color), null, null, null);
    }

    public void text(String value, int x, int y, TextColor color, boolean bold) {
        text(value, x, y, color, bold, shadowOf(color), null, null, null);
    }

    public void text(String value, int x, int y, TextColor color, boolean bold, TextColor shadow,
                     ClickEvent click, HoverEventSource<?> hover, Integer maxWidth) {
        runs(List.of(new Run(value, color, bold, shadow)), x, y, click, hover, maxWidth);
    }

    public void runs(List<Run> input, int x, int y, ClickEvent click, HoverEventSource<?> hover, Integer maxWidth) {
        List<Run> printable = new ArrayList<>(input.size());
        for (Run r : input) {
            String p = pack.font().printable(r.text());
            if (!p.isEmpty()) printable.add(new Run(p, r.color(), r.bold(), r.shadow()));
        }
        List<Run> shown = maxWidth == null ? printable : fit(printable, maxWidth);
        if (shown.isEmpty()) return;
        Key font = pack.textFont(y);
        if (font == null) return;
        int advance = widthOf(shown);
        if (!fits(x, advance)) return;
        moveTo(x);
        TextComponent.Builder builder = Component.text()
                .font(font)
                .clickEvent(click)
                .hoverEvent(hover);
        for (Run r : shown) {
            ShadowColor sc = r.shadow() != null
                    ? ShadowColor.shadowColor(r.shadow(), OPAQUE)
                    : ShadowColor.none();
            builder.append(Component.text(r.text())
                    .color(r.color())
                    .decoration(TextDecoration.BOLD, r.bold())
                    .shadowColor(sc));
        }
        parts.add(builder.build());
        pen = x + advance;
    }

    public void outlined(String value, int x, int y, TextColor color, TextColor outline,
                         boolean bold, ClickEvent click) {
        for (int[] d : OUTLINE) {
            text(value, x + d[0], y + d[1], outline, bold, null, click, null, null);
        }
        text(value, x, y, color, bold, null, click, null, null);
    }

    public void centered(String value, int centre, int y, TextColor color, boolean bold,
                         ClickEvent click, HoverEventSource<?> hover, Integer maxWidth) {
        List<Run> rs = List.of(new Run(value, color, bold, shadowOf(color)));
        List<Run> shown = maxWidth == null ? rs : fit(rs, maxWidth);
        runs(shown, centre - visible(shown) / 2, y, click, hover, null);
    }

    public void outlinedCentered(String value, int centre, int y, TextColor color, TextColor outline,
                                 boolean bold, ClickEvent click) {
        int vis = visible(List.of(new Run(value, color, bold, null)));
        outlined(value, centre - vis / 2, y, color, outline, bold, click);
    }

    public void right(String value, int rightX, int y, TextColor color, boolean bold, ClickEvent click) {
        List<Run> rs = List.of(new Run(value, color, bold, shadowOf(color)));
        runs(rs, rightX - visible(rs), y, click, null, null);
    }

    public void button(String texture, int x, int y, String label, TextColor baseColor,
                       ClickEvent click, HoverEventSource<?> hover) {
        image(texture, x, y, null, click, hover, NamedTextColor.WHITE);
        if (label == null || label.isEmpty()) return;
        int w = imageWidth(texture, null);
        int h = imageHeight(texture);
        int vis = visible(List.of(new Run(label, NamedTextColor.WHITE, true, null)));
        int tx = x + Math.max(2, (w - vis) / 2);
        int ty = y + Math.max(0, (h - GLYPH_H) / 2);
        outlined(label, tx, ty, NamedTextColor.WHITE, scale(baseColor, 0.35), true, click);
    }

    public Component build() {
        if (pen != width) {
            parts.add(offset(width - pen));
            pen = width;
        }
        if (lines > 1) {
            StringBuilder sb = new StringBuilder(lines * 2);
            sb.append('\n');
            for (int i = 0; i < lines - 1; i++) {
                if (i > 0) sb.append('\n');
                sb.append(' ');
            }
            parts.add(Component.text(sb.toString()));
        }
        return Component.empty().children(parts);
    }

    public int widthOf(List<Run> runs) {
        int sum = 0;
        for (Run r : runs) sum += pack.font().width(r.text(), r.bold());
        return sum;
    }

    public int visible(List<Run> runs) {
        if (runs.isEmpty()) return 0;
        boolean hasShadow = false;
        for (Run r : runs) if (r.shadow() != null) { hasShadow = true; break; }
        return widthOf(runs) - 1 + (hasShadow ? 1 : 0);
    }

    private List<Run> fit(List<Run> runs, int maxWidth) {
        if (visible(runs) <= maxWidth) return runs;
        List<Run> kept = new ArrayList<>(runs);
        while (!kept.isEmpty()) {
            Run last = kept.remove(kept.size() - 1);
            String cut = last.text();
            while (!cut.isEmpty()) {
                List<Run> attempt = new ArrayList<>(kept);
                attempt.add(new Run(cut.trim() + ELLIPSIS, last.color(), last.bold(), last.shadow()));
                if (visible(attempt) <= maxWidth) return attempt;
                cut = cut.substring(0, cut.length() - 1);
            }
        }
        return List.of();
    }

    private boolean fits(int x, int advance) {
        return x >= 0 && x + advance <= width + 1;
    }

    private void moveTo(int x) {
        if (x != pen) parts.add(offset(x - pen));
    }

    private Component offset(int pixels) {
        StringBuilder sb = new StringBuilder();
        int remaining = Math.abs(pixels);
        int base = pixels < 0 ? PiGlyphPack.NEGATIVE_OFFSET : PiGlyphPack.POSITIVE_OFFSET;
        for (int i = 0; i < PiGlyphPack.OFFSETS.length; i++) {
            int mag = PiGlyphPack.OFFSETS[i];
            while (remaining >= mag) {
                sb.appendCodePoint(base + i);
                remaining -= mag;
            }
        }
        return Component.text(sb.toString()).font(pack.offsetFont());
    }

    public static TextColor shadowOf(TextColor color) {
        if (color == null) return null;
        return TextColor.color(
                color.red() / SHADOW_DIVISOR,
                color.green() / SHADOW_DIVISOR,
                color.blue() / SHADOW_DIVISOR
        );
    }

    public static TextColor scale(TextColor color, double factor) {
        if (color == null) return NamedTextColor.BLACK;
        return TextColor.color(
                (int) Math.max(0, Math.min(255, Math.round(color.red() * factor))),
                (int) Math.max(0, Math.min(255, Math.round(color.green() * factor))),
                (int) Math.max(0, Math.min(255, Math.round(color.blue() * factor)))
        );
    }
}
