package org.illustro.picore.dialog;

import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * PiDialogs — Custom pixel-addressed Dialog UI engine + GUI width detection ({@code PiScaler})
 * delivered directly via {@code PiPacks} (no Nexo required).
 */
public interface PiDialogs {

    Key CLICK_KEY = Key.key("picore", "dialog");

    static PiDialogs service() {
        return Bukkit.getServicesManager().load(PiDialogs.class);
    }

    /** Creates a fresh click-token registry for one rendered view. */
    PiDialogActions actions();

    /** Shows a rendered custom dialog view to {@code player}, with optional 1s live refresh callback. */
    void show(Player player, PiDialogView view, Consumer<Player> refresh);

    default void show(Player player, PiDialogView view) {
        show(player, view, null);
    }

    /** Closes any open dialog for {@code player} and drops their session. */
    void close(Player player);

    /** True when the player is on a Java 1.21.6+ client (protocol >= 771) that supports Paper Dialogs. */
    boolean supports(Player player);

    /**
     * Seals and publishes a {@link PiGlyphPack} as a zip through {@code PiPacks} (PiCore's built-in HTTP host).
     * Returns true when registered and ready to push.
     */
    boolean registerPack(Plugin owner, String packId, PiGlyphPack pack, String description);

    /**
     * Ensures {@code player} has the registered dialog pack loaded (cached by SHA-1; immediate if already loaded).
     */
    CompletableFuture<Boolean> ensurePack(Player player, Plugin owner, String packId);

    /** True when {@code player} currently has the dialog pack loaded. */
    boolean isPackLoaded(Player player, Plugin owner, String packId);

    /**
     * True when {@code player}'s client GUI width is narrow (or manually toggled to Compact mode).
     * Used by adaptive dialogs to switch shape between Wide and Compact layouts.
     */
    boolean isNarrow(Player player);

    /** Returns the player's layout mode label ("WIDE" or "COMPACT", plus "(auto)" or "(manual)"). */
    String layoutLabel(Player player);

    /** Manually overrides Wide/Compact layout (persisted in player PDC); pass null to clear override. */
    void setNarrowOverride(Player player, Boolean narrow);

    /**
     * Triggers an async GUI-width verification probe (kScaler-style shader + ping timing).
     * Calls {@code onChange} on the player's region/main thread only if the detected width changed.
     */
    void probeWidth(Player player, String namespace, int thresholdPx, Consumer<Player> onChange);

    /** Attaches the kScaler-compatible GUI-width probe shader (preserving MorphicGames mg_anchor) to a pack. */
    void attachScalerShader(PiGlyphPack pack);
}
