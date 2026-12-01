package org.illustro.picore.replay;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the {@code at <time>} of {@code /spy view <player> at …} into epoch millis (server-local time):
 * <ul>
 *   <li>relative: {@code -30s}, {@code -10m}, {@code -2h}, {@code -1h30m}</li>
 *   <li>clock: {@code 13:05}, {@code 13:05:20} — today, or yesterday if that's still in the future</li>
 *   <li>date: {@code 10-19 13:05}, {@code 2026-10-19 13:05[:20]}</li>
 * </ul>
 * Also parses playback positions ({@code 1:30}, {@code 1:02:03}, {@code 90}) for {@code /spy pb seek}.
 */
public final class TimeArg {

    private TimeArg() { }

    private static final Pattern REL = Pattern.compile("-((\\d+)h)?((\\d+)m)?((\\d+)s)?");

    public static long wall(String text) {
        String s = text.trim();
        Matcher m = REL.matcher(s);
        if (s.startsWith("-") && m.matches() && s.length() > 1) {
            long ms = 0;
            if (m.group(2) != null) ms += Long.parseLong(m.group(2)) * 3_600_000L;
            if (m.group(4) != null) ms += Long.parseLong(m.group(4)) * 60_000L;
            if (m.group(6) != null) ms += Long.parseLong(m.group(6)) * 1000L;
            return System.currentTimeMillis() - ms;
        }
        ZoneId zone = ZoneId.systemDefault();
        String[] parts = s.split("\\s+");
        if (parts.length == 1) {
            LocalTime time = LocalTime.parse(pad(parts[0]));
            LocalDateTime dt = LocalDate.now(zone).atTime(time);
            if (dt.atZone(zone).toInstant().toEpochMilli() > System.currentTimeMillis()) dt = dt.minusDays(1);
            return dt.atZone(zone).toInstant().toEpochMilli();
        }
        String date = parts[0];
        if (date.length() <= 5) date = LocalDate.now(zone).getYear() + "-" + date;   // MM-dd
        LocalDateTime dt = LocalDate.parse(date).atTime(LocalTime.parse(pad(parts[1])));
        return dt.atZone(zone).toInstant().toEpochMilli();
    }

    /** "H:mm" → "HH:mm" so LocalTime accepts single-digit hours. */
    private static String pad(String t) { return t.indexOf(':') == 1 ? "0" + t : t; }

    /** A playback position: "90" (s), "1:30", "1:02:03" → milliseconds. */
    public static long position(String text) {
        String[] p = text.trim().split(":");
        long s = 0;
        for (String part : p) s = s * 60 + Long.parseLong(part);
        return s * 1000L;
    }
}
