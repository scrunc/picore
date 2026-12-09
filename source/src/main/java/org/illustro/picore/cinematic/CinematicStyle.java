package org.illustro.picore.cinematic;

import org.bukkit.Particle;

/**
 * The look and feel of a whole film, applied per viewer for the length of the shot and undone afterwards.
 *
 * @param letterbox    black cinema bars slide in at the start (the lens: client-only displays riding the camera)
 * @param fadeIn       ticks to fade up from black once the viewers are attached (0 = no fade)
 * @param fadeOut      ticks to fade to black before the end (0 = none)
 * @param timeFrom     viewer-only sky time at the start (-1 = leave the sky alone)
 * @param timeTo       sky time at the end; it glides across the film (a sunset, a sunrise). -1 = hold timeFrom
 * @param weather      viewer-only weather: "clear", "rain" or "" to leave it
 * @param music        sound key played to each viewer at the start and stopped at the end ("" = none)
 * @param musicVolume  music volume
 * @param musicPitch   music pitch
 * @param atmosphere   particles drifting round the lens (petals, ash, snow ...), null = none
 * @param atmosphereCount particles per tick
 * @param atmosphereRadius how far round the camera they appear
 * @param sway         handheld drift in blocks on every shot (0 = locked off)
 * @param hud          a boss bar showing the film title, the current chapter and progress
 * @param hudTitle     the film title on that bar (& colours)
 * @param hudColor     boss bar colour (YELLOW, PURPLE, BLUE ...)
 */
public record CinematicStyle(boolean letterbox, int fadeIn, int fadeOut, long timeFrom, long timeTo, String weather,
                             String music, float musicVolume, float musicPitch, Particle atmosphere, int atmosphereCount,
                             double atmosphereRadius, double sway, boolean hud, String hudTitle, String hudColor) {

    /** No styling at all: plays exactly like a v2 cinematic. */
    public static final CinematicStyle NONE = new CinematicStyle(false, 0, 0, -1, -1, "", "", 1f, 1f, null, 0, 0, 0, false, "", "YELLOW");

    public boolean changesSky() { return timeFrom >= 0; }

    public boolean hasMusic() { return music != null && !music.isBlank(); }

    /** Sky time at progress {@code f} (0..1), wrapping across midnight the short way forward. */
    public long timeAt(double f) {
        if (timeFrom < 0) return -1;
        if (timeTo < 0) return timeFrom;
        long span = Math.floorMod(timeTo - timeFrom, 24000L);
        return Math.floorMod(timeFrom + Math.round(span * Math.max(0, Math.min(1, f))), 24000L);
    }
}
