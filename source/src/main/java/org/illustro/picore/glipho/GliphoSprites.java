package org.illustro.picore.glipho;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Vanilla atlas sprites as inline text glyphs ({@code item/diamond}, {@code block/fire_0}, {@code gui/hud/heart/full},
 * {@code effect/speed}, {@code particle/glow}, {@code map/red_x}). Sprites come from textures the client already has,
 * so there is nothing to download, and atlas-animated ones (fire, lava, portal) move without any packets.
 */
public final class GliphoSprites {

    private static final Pattern CUSTOM = Pattern.compile("sprite:([a-z0-9_.-]+(?::[a-z0-9_./-]+)?):([a-z0-9_./-]+)");
    private static final String[] VARIANTS = {"", "_00", "_standby", "_front", "_side", "_top", "_0", "_stage0", "_bottom", "_side1", "_still"};
    private static final String[] SHAPES = {"_stairs", "_slab", "_wall", "_fence_gate", "_fence", "_button", "_pressure_plate", "_carpet"};
    private static final String[] BASES = {"", "s", "_planks", "_block", "_wool"};

    /** Items whose texture has another name (their models are 3D, or reuse a different block). */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("enchanted_golden_apple", "item/golden_apple"), Map.entry("tipped_arrow", "item/arrow"),
            Map.entry("snow_block", "block/snow"), Map.entry("magma_block", "block/magma"),
            Map.entry("dried_kelp_block", "block/dried_kelp_side"), Map.entry("sticky_piston", "block/piston_top_sticky"),
            Map.entry("smooth_quartz", "block/quartz_block_bottom"), Map.entry("smooth_sandstone", "block/sandstone_top"),
            Map.entry("smooth_red_sandstone", "block/red_sandstone_top"), Map.entry("petrified_oak_slab", "block/oak_planks"),
            Map.entry("light_weighted_pressure_plate", "block/gold_block"), Map.entry("heavy_weighted_pressure_plate", "block/iron_block"),
            Map.entry("debug_stick", "item/stick"));

    private static volatile Set<String> known = Set.of();
    private static volatile boolean itemAtlas = true;

    private GliphoSprites() {}

    /** Loads the sprite index for a server version such as {@code 1.21.11} or {@code 26.2}. */
    public static void load(String version) {
        String[] v = version.split("[^0-9]+");
        int major = num(v, 0), minor = num(v, 1), patch = num(v, 2);
        boolean modern = major >= 26;
        // Items left the blocks atlas for their own one in 1.21.11.
        itemAtlas = modern || minor > 21 || (minor == 21 && patch >= 11);
        Set<String> names = new TreeSet<>();
        try (InputStream in = GliphoSprites.class.getResourceAsStream("/piglipho-sprites.txt")) {
            if (in != null) {
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String line; (line = r.readLine()) != null; ) {
                    if (line.isBlank()) continue;
                    char mark = line.charAt(0); // '+' = only in 26.x, '-' = only before it
                    if (mark == '+' ? modern : mark != '-' || !modern) {
                        names.add(mark == '+' || mark == '-' ? line.substring(1) : line);
                    }
                }
            }
        } catch (IOException ignored) {
            // an empty index only means no sprite resolves
        }
        known = Collections.unmodifiableSet(names);
    }

    private static int num(String[] v, int i) {
        try { return i < v.length ? Integer.parseInt(v[i]) : 0; } catch (NumberFormatException e) { return 0; }
    }

    public static int count() { return known.size(); }

    public static boolean exists(String path) { return known.contains(path); }

    /**
     * MiniMessage tag for a sprite path, or null when this Minecraft version has no such sprite.
     * {@code sprite:<atlas>:<key>} skips the check, for sprites that come from your own resource pack.
     */
    public static String tag(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        var custom = CUSTOM.matcher(p);
        if (custom.matches()) return "<sprite:'" + custom.group(1) + "':'" + custom.group(2) + "'>";
        if (!known.contains(p)) return null;
        int slash = p.indexOf('/');
        String key = p.substring(slash + 1);
        return switch (p.substring(0, slash)) {
            case "item" -> "<sprite:" + (itemAtlas ? "items" : "blocks") + ":" + p + ">";
            case "block" -> "<sprite:blocks:" + p + ">";
            case "gui" -> "<sprite:gui:" + key + ">";
            case "effect" -> "<sprite:gui:mob_effect/" + key + ">";
            case "particle" -> "<sprite:particles:" + key + ">";
            case "map" -> "<sprite:map_decorations:" + key + ">";
            default -> null;
        };
    }

    /** Best flat sprite path for an item or block id such as {@code diamond_sword} or {@code oak_stairs}; null if none. */
    public static String forMaterial(String id) {
        String m = id.toLowerCase(Locale.ROOT);
        String hit = ALIASES.getOrDefault(m, m.endsWith("_banner") ? "map/" + m : "");
        if (known.contains(hit)) return hit;
        hit = variant(m);
        if (hit != null) return hit;
        if (m.endsWith("_bed")) return variant(m.substring(0, m.length() - 4) + "_wool");
        if (m.startsWith("waxed_")) return forMaterial(m.substring(6));
        if (m.startsWith("infested_")) return forMaterial(m.substring(9));
        if (m.endsWith("_wood")) return variant(m.substring(0, m.length() - 5) + "_log");
        if (m.endsWith("_hyphae")) return variant(m.substring(0, m.length() - 7) + "_stem");
        for (String shape : SHAPES) {
            if (!m.endsWith(shape)) continue;
            String base = m.substring(0, m.length() - shape.length());
            if (known.contains(ALIASES.getOrDefault(base, ""))) return ALIASES.get(base);
            for (String b : BASES) {
                hit = variant(base + b);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static String variant(String name) {
        for (String v : VARIANTS) {
            if (known.contains("item/" + name + v)) return "item/" + name + v;
            if (known.contains("block/" + name + v)) return "block/" + name + v;
        }
        return null;
    }

    /** Sprite paths containing every word of the query. */
    public static List<String> search(String query) {
        String[] words = query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<String> out = new ArrayList<>();
        next:
        for (String s : known) {
            for (String w : words) if (!s.contains(w)) continue next;
            out.add(s);
        }
        return out;
    }
}
