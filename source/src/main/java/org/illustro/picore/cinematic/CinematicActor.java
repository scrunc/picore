package org.illustro.picore.cinematic;

import org.bukkit.Location;
import org.bukkit.Material;

import java.util.ArrayList;
import java.util.List;

/**
 * A fake player that acts in a {@link Cinematic}: a skinned Mannequin only the shot's viewers see. It appears at
 * {@code spawn}, follows its recorded {@link Step path} (position, look, sneak, arm swings — linearly between steps,
 * which are dense when recorded), says {@link Line lines} as a bubble over its head, and vanishes at {@code despawn}
 * (-1 = when the shot ends). Ticks are on the shot's timeline.
 */
public final class CinematicActor {

    /** One recorded moment. {@code sneak} holds until the next step; {@code swing} fires once at this tick. */
    public record Step(int tick, double x, double y, double z, float yaw, float pitch, boolean sneak, boolean swing, org.bukkit.entity.Pose pose) {
        public Step(int tick, double x, double y, double z, float yaw, float pitch, boolean sneak, boolean swing) {
            this(tick, x, y, z, yaw, pitch, sneak, swing, sneak ? org.bukkit.entity.Pose.SNEAKING : org.bukkit.entity.Pose.STANDING);
        }
    }

    /** A speech bubble for {@code ticks}, optional sound ({@code minecraft:} key, may be empty). */
    public record Line(int at, String text, int ticks, String sound) { }

    public final String id;
    public final String skin;                    // a player name whose skin it wears (may be empty)
    public final String name;                    // name tag (& colours), empty = none
    public final Material hand, helmet, chest, legs, boots;
    public final int spawn, despawn;
    public final List<Step> path;
    public final List<Line> lines;

    public CinematicActor(String id, String skin, String name, Material hand, Material helmet, Material chest, Material legs, Material boots,
                          int spawn, int despawn, List<Step> path, List<Line> lines) {
        this.id = id; this.skin = skin == null ? "" : skin; this.name = name == null ? "" : name;
        this.hand = hand; this.helmet = helmet; this.chest = chest; this.legs = legs; this.boots = boots;
        this.spawn = Math.max(0, spawn); this.despawn = despawn;
        List<Step> p = new ArrayList<>(path);
        p.sort((a, b) -> Integer.compare(a.tick, b.tick));
        this.path = List.copyOf(p);
        this.lines = List.copyOf(lines);
    }

    /** Last tick that matters (end of path / last line). */
    public int end() {
        int e = path.isEmpty() ? spawn : path.get(path.size() - 1).tick;
        for (Line l : lines) e = Math.max(e, l.at + l.ticks);
        return Math.max(e, despawn);
    }

    /** Index of the step at or before {@code tick} (-1 before the first). */
    int stepAt(int tick) {
        int lo = 0, hi = path.size() - 1, best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (path.get(mid).tick <= tick) { best = mid; lo = mid + 1; } else hi = mid - 1;
        }
        return best;
    }

    /** Where the actor is at {@code tick} (null without a path). */
    Location poseAt(org.bukkit.World w, int tick) {
        if (path.isEmpty()) return null;
        int i = stepAt(tick);
        if (i < 0) i = 0;
        Step a = path.get(i), b = i + 1 < path.size() ? path.get(i + 1) : a;
        double f = b.tick == a.tick ? 0 : Math.max(0, Math.min(1, (tick - a.tick) / (double) (b.tick - a.tick)));
        float dy = ((b.yaw - a.yaw) % 360 + 540) % 360 - 180;
        return new Location(w, a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, a.z + (b.z - a.z) * f,
                (float) (a.yaw + dy * f), (float) (a.pitch + (b.pitch - a.pitch) * f));
    }
}
