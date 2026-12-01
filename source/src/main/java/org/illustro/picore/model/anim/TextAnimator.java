package org.illustro.picore.model.anim;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.illustro.picore.model.TextContent;

/**
 * PixelProfiler-style per-frame text color animations (flash, wave, neon, fire, rainbow).
 */
public final class TextAnimator {

    // MachineConstruct advances the text clock at five steps per second.
    private static final int WAVE_CYCLE_STEPS = 25;

    private TextAnimator() {}

    public static boolean isTextAnimState(String state) {
        if (state == null) return false;
        return switch (state.toLowerCase()) {
            case "flash", "wave", "neon", "fire", "rainbow" -> true;
            default -> false;
        };
    }

    public static String animate(String style, String rawSource, long step) {
        if (rawSource == null || rawSource.isEmpty()) return "";
        String plain = stripToPlain(rawSource);
        boolean bold = rawSource.contains("<bold>") || rawSource.contains("&l") || rawSource.contains("&L");
        String prefix = bold ? "<bold>" : "";
        return switch (style.toLowerCase()) {
            case "flash" -> flash(plain, prefix, step);
            case "wave" -> wave(plain, prefix, step);
            case "neon" -> neon(plain, prefix, step);
            case "fire" -> fire(plain, prefix, step);
            case "rainbow" -> rainbow(plain, prefix, step);
            default -> rawSource;
        };
    }

    private static String stripToPlain(String raw) {
        try {
            Component c = net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                    .deserialize(TextContent.toMiniMessage(raw));
            return PlainTextComponentSerializer.plainText().serialize(c);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    private static String flash(String text, String prefix, long step) {
        // Smooth pulse + crisp white flash sweep every cycle
        int cycle = (int) Math.floorMod(step, 20);
        if (cycle == 0 || cycle == 2) {
            return "<#ffffff>" + prefix + text;
        }
        double t = 0.5 + 0.5 * Math.sin(step * 0.45);
        String hex = lerpHex(0xFF4D6D, 0xFFE066, t);
        return "<" + hex + ">" + prefix + text;
    }

    private static String wave(String text, String prefix, long step) {
        StringBuilder sb = new StringBuilder(text.length() * 14);
        int len = Math.max(1, visibleLen(text));
        double pos = Math.floorMod(step, WAVE_CYCLE_STEPS) * len / (double) WAVE_CYCLE_STEPS;
        int li = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == ' ') { sb.append(c); continue; }
            double delta = Math.abs(li - pos);
            double distance = Math.min(delta, len - delta);
            String col = distance < 1
                    ? lerpHex(0xFFFFFF, 0xFFE066, distance)
                    : lerpHex(0xFFE066, 0xFF8C42, Math.min(1, distance - 1));
            sb.append('<').append(col).append('>').append(prefix).append(c);
            li++;
        }
        return sb.toString();
    }

    private static String neon(String text, String prefix, long step) {
        double t = 0.5 + 0.5 * Math.sin(step * 0.35);
        String hex = lerpHex(0x00F5D4, 0xFF3CAC, t);
        return "<" + hex + ">" + prefix + text;
    }

    private static String fire(String text, String prefix, long step) {
        StringBuilder sb = new StringBuilder(text.length() * 14);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == ' ') { sb.append(c); continue; }
            double t = 0.5 + 0.5 * Math.sin((i * 0.6) - (step * 0.55));
            String hex = lerpHex(0xFF2A2A, 0xFFD166, t);
            sb.append('<').append(hex).append('>').append(prefix).append(c);
        }
        return sb.toString();
    }

    private static String rainbow(String text, String prefix, long step) {
        StringBuilder sb = new StringBuilder(text.length() * 14);
        int li = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == ' ') { sb.append(c); continue; }
            float hue = ((li * 0.055f) - (step * 0.04f)) % 1.0f;
            if (hue < 0) hue += 1.0f;
            int rgb = java.awt.Color.HSBtoRGB(hue, 0.85f, 1.0f) & 0xFFFFFF;
            sb.append(String.format("<#%06x>", rgb)).append(prefix).append(c);
            li++;
        }
        return sb.toString();
    }

    private static int visibleLen(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\n') n++;
        }
        return n;
    }

    private static String lerpHex(int rgbA, int rgbB, double t) {
        int rA = (rgbA >> 16) & 0xFF, gA = (rgbA >> 8) & 0xFF, bA = rgbA & 0xFF;
        int rB = (rgbB >> 16) & 0xFF, gB = (rgbB >> 8) & 0xFF, bB = rgbB & 0xFF;
        int r = (int) Math.round(rA + (rB - rA) * t);
        int g = (int) Math.round(gA + (gB - gA) * t);
        int b = (int) Math.round(bA + (bB - bA) * t);
        return String.format("#%02x%02x%02x", r, g, b);
    }
}
