package org.illustro.picore.cinematic;

import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.PrintWriter;
import java.util.List;
import java.util.Map;

/** Offline: compile a v3 cinematic with the real engine classes and dump one pose per tick. */
public final class TourDump {
    public static void main(String[] a) throws Exception {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(a[0]));
        List<Map<?, ?>> shots = y.getMapList("shots");
        Location start = CinematicScript.move(null, shots.get(0)).apply(0);
        Cinematic.Builder b = Cinematic.builder(start).name("dump").style(CinematicScript.style(y));
        CinematicScript.shots(b, null, shots);
        Cinematic c = b.build();
        try (PrintWriter out = new PrintWriter(a[1])) {
            out.println("tick,x,y,z,yaw,pitch,chapter,effects");
            for (int t = 0; t <= c.length(); t++) {
                Location l = c.poseAt(t);
                Cinematic.Chapter ch = c.chapterAt(t);
                out.printf(java.util.Locale.ROOT, "%d,%.3f,%.3f,%.3f,%.2f,%.2f,%s,%d%n", t, l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(),
                        ch == null ? "" : ch.name().replace(',', ' '), c.effectsAt(t).size());
            }
        }
        CinematicStyle s = c.style();
        System.out.printf(java.util.Locale.ROOT, "length %d ticks (%.1f s), chapters %d, lens %s, sky %d->%d, music %s%n", c.length(), c.length() / 20.0,
                c.chapters().size(), c.lens(), s.timeFrom(), s.timeTo(), s.music());
        for (Cinematic.Chapter ch : c.chapters()) System.out.printf(java.util.Locale.ROOT, "  %6.1f s  %s%n", ch.tick() / 20.0, ch.name());
    }
}
