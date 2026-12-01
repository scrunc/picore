package org.illustro.picore.replay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Map;

/** Turns recorded events and markers into the short chat lines staff read while a replay plays. */
public final class Narration {

    private Narration() { }

    /** One event → one line, or null for events too noisy to narrate (pickups, samples, diffs). */
    public static String of(String kind, String json) {
        JsonObject f;
        try { f = JsonParser.parseString(json).getAsJsonObject(); } catch (Throwable t) { return null; }
        return switch (kind) {
            case "INV_OPEN" -> {
                String title = s(f, "title");
                yield "&e▸ opened " + (title != null && !title.isBlank() ? "&f'" + strip(title) + "'" : "&f" + s(f, "view"));
            }
            case "INV_CLOSE" -> "&8▸ closed the " + s(f, "view");
            case "INV_CLICK" -> {
                String cur = s(f, "current");
                yield "&7▸ " + s(f, "action") + " &8slot " + s(f, "slot") + (cur == null || "AIR".equals(cur) ? "" : " &7[&f" + cur + "&7]");
            }
            case "DROP" -> "&7▸ dropped &f" + s(f, "item");
            case "BLOCK_PLACE" -> "&7▸ placed &f" + s(f, "block");
            case "BLOCK_BREAK" -> "&7▸ broke &f" + s(f, "block");
            case "COMMAND" -> "&b▸ &f" + s(f, "cmd");
            case "ITEM_USE" -> "&d▸ used &f" + s(f, "item") + (s(f, "name") != null ? " &7(" + s(f, "name") + ")" : "");
            case "PURCHASE" -> "&a▸ bought &f" + s(f, "amount") + " " + s(f, "item") + " &7(&c-$" + s(f, "spent") + "&7)";
            case "INV_DIFF" -> {
                if (!f.has("player_delta") || !f.get("player_delta").isJsonObject()) yield null;
                StringBuilder sb = new StringBuilder("&f▸ inv ");
                boolean first = true;
                for (Map.Entry<String, JsonElement> e : f.getAsJsonObject("player_delta").entrySet()) {
                    if (!first) sb.append("&7, ");
                    first = false;
                    int v = e.getValue().getAsInt();
                    sb.append(v > 0 ? "&a+" : "&c").append(v).append(" &f").append(e.getKey());
                }
                if (f.has("money")) {
                    double m = f.get("money").getAsDouble();
                    sb.append(" &7(").append(m > 0 ? "&a+$" : "&c-$").append(String.format("%,.0f", Math.abs(m))).append("&7)");
                }
                yield sb.toString();
            }
            case "GAIN_AFTER_COMMAND" -> "&6▸ +" + s(f, "amount") + " " + s(f, "item") + " &7after &f" + s(f, "command");
            case "WORLD" -> "&3▸ changed world → &f" + s(f, "world");
            default -> null;   // ALERT / MONEY_ALERT are narrated through their markers
        };
    }

    public static String marker(String kind, String text, String by) {
        String body = text == null ? "" : " &f" + text;
        String who = by == null ? "" : " &8(" + by + ")";
        return switch (kind) {
            case "alert" -> "&4&l⚠ ALERT&c" + body;
            case "money-alert" -> "&4&l⚠ MONEY&c" + body;
            case "gain-after-command" -> "&6⚑" + body;
            case "note" -> "&b✎ note" + body + who;
            case "clip" -> "&d✂ clipped" + body + who;
            case "start" -> "&a● recording started" + body + who;
            case "end" -> "&8● recording ended" + body;
            case "world" -> "&3● world" + body;
            case "kill" -> "&c⚔" + body;
            case "bed" -> "&4🛏" + body;
            case "round" -> "&e★" + body;
            case "win" -> "&6🏆" + body;
            case "slowmo" -> "&d✦ Slow-Mo" + body;
            default -> "&7● " + kind + body + who;
        };
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? (o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : o.get(k).toString()) : null;
    }

    private static String strip(String s) { return org.bukkit.ChatColor.stripColor(s); }
}
