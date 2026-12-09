package org.illustro.picore.cinematic;

import org.bukkit.entity.Player;

import java.util.Collection;

/** A running {@link Cinematic}. Every viewer is always handed back (camera, game mode, position) when it ends. */
public interface CinematicPlayback {

    /** Current tick on the shot's timeline. */
    int tick();

    boolean running();

    /** Viewers still watching. */
    Collection<Player> viewers();

    /** End now; viewers are restored and the end callback runs. */
    void stop();

    /** Add a viewer to the running shot (e.g. someone started spectating mid-intro). No body double. */
    void join(Player viewer);

    /** Hand one viewer back early (e.g. they left the game). */
    void release(Player viewer);

    // --- used by CinematicEffect factories ---

    void shake(int ticks, double strength);

    /** Body doubles vanish in a puff (before control goes back to the players). */
    void vanishDoubles();

    void vignette(Player viewer, int ticks);

    void frost(Player viewer, int ticks);

    // --- v3 (PiCore 1.9.0): defaults keep other implementations compiling ---

    /** Fade the picture to {@code alpha} (0..255) of {@code rgb} over {@code ticks} (the lens; whole shot). */
    default void fade(int alpha, int rgb, int ticks) { }

    /** Slide the cinema bars in or out over {@code ticks}. */
    default void letterbox(boolean on, int ticks) { }

    /** A subtitle on the viewer's action bar, typed out when {@code typewriter}, held for {@code ticks}. */
    default void caption(Player viewer, String speaker, String text, int ticks, boolean typewriter) { }

    /** A floating label at {@code at} that pops in, holds for {@code ticks}, then pops out (viewers only). */
    default void callout(org.bukkit.Location at, String title, String subtitle, int ticks) { }

    /** A glowing outline round the block at {@code at} for {@code ticks} (viewers only). */
    default void highlight(org.bukkit.Location at, int ticks, org.bukkit.Color color) { }
}
