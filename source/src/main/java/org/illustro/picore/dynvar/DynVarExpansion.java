package org.illustro.picore.dynvar;

import me.clip.placeholderapi.PlaceholderAPI;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.illustro.picore.PiCore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * PlaceholderAPI expansion for PiCore Dynamic Variables and Ladders.
 *
 * Supported placeholders:
 * - %picore_s_<name>%               -> Static Global variable
 * - %picore_p_<name>%               -> Static Player variable
 * - %picore_l_<ladder>_<row>_<col>% -> Ladder column value (supports {bracket} placeholders for row/col)
 * - %picore_lf_<ladder>_<score>_<col>% -> Floor / Threshold numeric ladder lookup
 * - %picore_math:<expression>%      -> Mathematical arithmetic evaluation (supports {bracket} and %percent% placeholders)
 */
public class DynVarExpansion extends PlaceholderExpansion {

    private final PiCore plugin;
    private final DynVarManager manager;

    public DynVarExpansion(PiCore plugin, DynVarManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "picore";
    }

    @Override
    public @NotNull String getAuthor() {
        return "illustro";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer offlinePlayer, @NotNull String params) {
        if (params.isBlank()) return "";

        // Math Expression: %picore_math:<expr>%
        if (params.regionMatches(true, 0, "math:", 0, 5)) {
            String expr = params.substring(5).trim();
            expr = PlaceholderAPI.setBracketPlaceholders(offlinePlayer, expr);
            expr = PlaceholderAPI.setPlaceholders(offlinePlayer, expr);
            return MathEvaluator.eval(expr);
        }

        // PiPacks Glyph Codepoint Escape: %picore_glyph_code_<id>%
        if (params.regionMatches(true, 0, "glyph_code_", 0, 11)) {
            var pks = plugin.getPacks();
            if (pks instanceof org.illustro.picore.pack.PiPackService svc) {
                var def = svc.compiler().glyph(params.substring(11));
                return def != null ? def.unicodeEscape() : "";
            }
            return "";
        }

        // PiPacks Glyph: %picore_glyph_<id>%
        if (params.regionMatches(true, 0, "glyph_", 0, 6)) {
            var pks = plugin.getPacks();
            return pks != null ? pks.glyph(params.substring(6)) : "";
        }

        // PiPacks Space Shift: %picore_space_<px>% (e.g. %picore_space_-8%, %picore_space_12%)
        if (params.regionMatches(true, 0, "space_", 0, 6)) {
            var pks = plugin.getPacks();
            if (pks == null) return "";
            try {
                int px = Integer.parseInt(params.substring(6).trim());
                return pks.space(px);
            } catch (NumberFormatException ignored) {
                return "";
            }
        }

        // Template / Lore Block: %picore_t_<template>%
        if (params.regionMatches(true, 0, "t_", 0, 2)) {
            String name = params.substring(2).trim();
            return manager.getTemplateString(name);
        }

        // Device Prompt counts:
        // %picore_device_pc_online%, %picore_device_pc_total%
        // %picore_device_mobile_online%, %picore_device_mobile_total%
        if (params.regionMatches(true, 0, "device_", 0, 7)) {
            var dp = plugin.getDevicePrompt();
            if (dp == null) return "0";
            String key = params.substring(7).trim().toLowerCase(Locale.ROOT);
            String varName = dp.variableName();
            String pcVal = plugin.getConfig().getString("device-prompt.pc-value", "pc");
            String mobVal = plugin.getConfig().getString("device-prompt.mobile-value", "mobile");
            return switch (key) {
                case "pc_total" -> String.valueOf(manager.getPlayersWithValue(varName, pcVal).size());
                case "mobile_total" -> String.valueOf(manager.getPlayersWithValue(varName, mobVal).size());
                case "pc_online" -> {
                    int n = 0;
                    for (org.bukkit.entity.Player p : org.bukkit.Bukkit.getOnlinePlayers()) {
                        if (pcVal.equalsIgnoreCase(manager.getPlayerValue(p.getUniqueId(), varName))) n++;
                    }
                    yield String.valueOf(n);
                }
                case "mobile_online" -> {
                    int n = 0;
                    for (org.bukkit.entity.Player p : org.bukkit.Bukkit.getOnlinePlayers()) {
                        if (mobVal.equalsIgnoreCase(manager.getPlayerValue(p.getUniqueId(), varName))) n++;
                    }
                    yield String.valueOf(n);
                }
                default -> null;
            };
        }

        // Static Global: %picore_s_<name>%
        if (params.regionMatches(true, 0, "s_", 0, 2)) {
            String name = params.substring(2).trim().toLowerCase(Locale.ROOT);
            String val = manager.getStaticValue(name);
            return val != null ? val : "";
        }

        // Static Player: %picore_p_<name>%
        if (params.regionMatches(true, 0, "p_", 0, 2)) {
            if (offlinePlayer == null) return "";
            String name = params.substring(2).trim().toLowerCase(Locale.ROOT);
            return manager.getPlayerValue(offlinePlayer.getUniqueId(), name);
        }

        // Floor / Threshold Ladder Lookup: %picore_lf_<ladder>_<score>_<col>%
        if (params.regionMatches(true, 0, "lf_", 0, 3)) {
            String rest = params.substring(3).trim();
            if (rest.indexOf('{') >= 0) {
                rest = PlaceholderAPI.setBracketPlaceholders(offlinePlayer, rest);
            }
            int lastUnderscore = rest.lastIndexOf('_');
            if (lastUnderscore <= 0) return "";
            int secondLastUnderscore = rest.lastIndexOf('_', lastUnderscore - 1);
            if (secondLastUnderscore <= 0) return "";

            String ladderName = rest.substring(0, secondLastUnderscore).trim().toLowerCase(Locale.ROOT);
            String scoreStr = rest.substring(secondLastUnderscore + 1, lastUnderscore).trim();
            String colStr = rest.substring(lastUnderscore + 1).trim();

            try {
                double score = Double.parseDouble(scoreStr);
                int col = Integer.parseInt(colStr);
                Ladder ladder = manager.getLadder(ladderName);
                if (ladder == null) return "";
                Object val = ladder.getFloor(score, col);
                return val != null ? String.valueOf(val) : "";
            } catch (NumberFormatException e) {
                return "";
            }
        }

        // Ladder: %picore_l_<ladder>_<row>_<col>%
        if (params.regionMatches(true, 0, "l_", 0, 2)) {
            String rest = params.substring(2).trim();
            if (rest.indexOf('{') >= 0) {
                rest = PlaceholderAPI.setBracketPlaceholders(offlinePlayer, rest);
            }
            int lastUnderscore = rest.lastIndexOf('_');
            if (lastUnderscore <= 0) return "";
            int secondLastUnderscore = rest.lastIndexOf('_', lastUnderscore - 1);
            if (secondLastUnderscore <= 0) return "";

            String ladderName = rest.substring(0, secondLastUnderscore).trim().toLowerCase(Locale.ROOT);
            String rowStr = rest.substring(secondLastUnderscore + 1, lastUnderscore).trim();
            String colStr = rest.substring(lastUnderscore + 1).trim();

            try {
                int row = Integer.parseInt(rowStr);
                int col = Integer.parseInt(colStr);
                return manager.getLadderValue(ladderName, row, col);
            } catch (NumberFormatException e) {
                return "";
            }
        }

        return null;
    }
}
