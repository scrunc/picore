package org.illustro.picore.glipho;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.illustro.picore.PiCore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * PlaceholderAPI expansion for PiGlipho (%piglipho_...%).
 */
public final class GliphoExpansion extends PlaceholderExpansion {

    private final PiCore plugin;
    private final GliphoRenderer renderer;

    public GliphoExpansion(PiCore plugin, GliphoRenderer renderer) {
        this.plugin = plugin;
        this.renderer = renderer;
    }

    @Override public @NotNull String getIdentifier() { return "piglipho"; }
    @Override public @NotNull String getAuthor() { return "illustro"; }
    @Override public @NotNull String getVersion() { return plugin.getDescription().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        return renderer.render(player, params);
    }
}
