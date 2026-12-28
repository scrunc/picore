package org.illustro.picore.glipho;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The bundled head pack ({@code piglipho-heads.txt}): emojis, cubes, gems, flags and coloured letter fonts,
 * all Mojang-hosted textures. Values are texture hashes.
 */
final class GliphoHeads {

    /** Icon group -> icon name -> hash. */
    final Map<String, Map<String, String>> icons = new LinkedHashMap<>();
    final Map<String, String> flags = new TreeMap<>();
    /** Font -> character -> hash. */
    final Map<String, Map<Character, String>> fonts = new LinkedHashMap<>();
    /** Every glyph of every font by path: {@code red/a}, {@code gold/15}, {@code ice/up}, {@code white/leo}. */
    final Map<String, String> glyphs = new TreeMap<>();

    static GliphoHeads load() {
        GliphoHeads pack = new GliphoHeads();
        try (InputStream in = GliphoHeads.class.getResourceAsStream("/piglipho-heads.txt")) {
            if (in == null) return pack;
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = r.readLine()) != null; ) {
                int space = line.indexOf(' ');
                if (space < 0 || line.startsWith("#")) continue;
                String[] p = line.substring(space + 1).split("\\|");
                switch (line.substring(0, space)) {
                    case "icon" -> pack.icons.computeIfAbsent(p[0], g -> new LinkedHashMap<>()).put(p[1], p[2]);
                    case "flag" -> pack.flags.put(p[0], p[1]);
                    case "font" -> {
                        if (p[1].length() == 1) pack.fonts.computeIfAbsent(p[0], f -> new LinkedHashMap<>()).put(p[1].charAt(0), p[2]);
                        if (p[1].matches("\\w+")) pack.glyphs.put(p[0] + "/" + p[1].toLowerCase(Locale.ROOT), p[2]);
                    }
                    default -> { }
                }
            }
        } catch (IOException ignored) {
            // the pack is part of the jar; without it only the built-in icons remain
        }
        return pack;
    }

    /** Animations made from the pack; the values are icon names or glyph paths. */
    static final Map<String, List<String>> ANIMATIONS = Map.of(
            "candy", List.of("cane_red", "cane_orange", "cane_yellow", "cane_green", "cane_blue", "cane_purple", "cane_pink", "cane_white"),
            "pastel", List.of("pastel_pink", "pastel_orange", "pastel_yellow", "pastel_green", "pastel_blue", "pastel_purple"),
            "dice_roll", List.of("dice_3", "dice_6", "dice_1", "dice_5", "dice_2", "dice_4"),
            "lucky_spin", List.of("lucky_red", "lucky_orange", "lucky", "lucky_lime", "lucky_cyan", "lucky_blue", "lucky_purple", "lucky_pink"),
            "love_spin", List.of("love_red", "love_orange", "love_yellow", "love_lime", "love_cyan", "love_blue", "love_purple", "love_pink"),
            "laugh", List.of("slight_smile", "smile", "laughing", "joy", "rofl", "joy", "laughing", "smile"),
            "peekaboo", List.of("monkey", "see_no_evil", "see_no_evil", "monkey", "hear_no_evil", "speak_no_evil"),
            "battery", List.of("battery_empty", "battery_half", "battery_full"),
            "countdown", List.of("red/10", "red/9", "red/8", "red/7", "red/6", "orange/5", "orange/4", "yellow/3", "yellow/2", "lime/1", "lime/0"));

    static int interval(String animation) {
        return switch (animation) {
            case "countdown" -> 1000;
            case "battery" -> 600;
            case "peekaboo" -> 500;
            default -> 250;
        };
    }
}
