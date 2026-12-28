package org.illustro.picore.glipho;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.illustro.picore.utils.PiText;

/**
 * Public static API for PiGlipho — packless MC 1.21.9+ sprite & placeholder encaser engine.
 * Usable by any plugin depending on PiCore (PixelProfiler, PixelUtilities, MorphicGames, etc.).
 */
public final class PiGlipho {

    private static GliphoRegistry registry;
    private static GliphoRenderer renderer;

    private PiGlipho() {}

    public static void init(GliphoRegistry reg, GliphoRenderer ren) {
        registry = reg;
        renderer = ren;
    }

    public static boolean isAvailable() {
        return registry != null && renderer != null;
    }

    public static GliphoRegistry registry() { return registry; }
    public static GliphoRenderer renderer() { return renderer; }

    /** Render a PiGlipho expression (everything after {@code piglipho_}) to a MiniMessage string. */
    public static String render(OfflinePlayer player, String expr) {
        return renderer == null ? "" : renderer.render(player, expr);
    }

    /** Render a PiGlipho expression directly into an Adventure Component (ready for chat, actionbar, titles, menus). */
    public static Component component(OfflinePlayer player, String expr) {
        return PiText.component(render(player, expr));
    }

    /** Render a standalone named icon (e.g. {@code "bd"}, {@code "crown"}, {@code "coin"}). */
    public static String icon(String id) {
        return render(null, "icon:" + id);
    }

    /** A vanilla sprite such as {@code item/diamond}, {@code block/fire_0} or {@code gui/hud/heart/full}, optionally tinted. */
    public static String sprite(String path, String hexColor) {
        return render(null, "icon:" + path + (hexColor == null || hexColor.isBlank() ? "" : hexColor.startsWith("#") ? hexColor : "#" + hexColor));
    }

    /** The item or block icon of a material; empty when it has no flat texture (e.g. shulker boxes). */
    public static String item(Material material) {
        return render(null, "item:" + material.getKey().getKey());
    }

    /** Render a raw Mojang texture hash/URL/Base64 with optional {@code #RRGGBB} tint. */
    public static String head(String hashOrB64, String hexColor) {
        if (hexColor != null && !hexColor.isBlank()) {
            String c = hexColor.startsWith("#") ? hexColor : "#" + hexColor;
            return render(null, "head:" + c + ":" + hashOrB64);
        }
        return render(null, "head:" + hashOrB64);
    }

    /** Call a named encaser from {@code piglipho.yml} with optional arguments. */
    public static String encase(OfflinePlayer player, String name, String... args) {
        if (args == null || args.length == 0) return render(player, "e:" + name);
        return render(player, "e:" + name + "|" + String.join("|", args));
    }
}
