package org.illustro.picore.utils;

import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Logs faults raised by code that runs every tick (consumer callbacks, viewer filters, per-model updates) without
 * flooding the console: the first one per place prints its stack trace, repeats print at most once a minute.
 */
public final class FaultLog {

    private static final long REPEAT_MS = 60_000L;

    private static final class Entry {
        long lastLogged;
        int hidden;
    }

    private static final Map<String, Entry> SEEN = new ConcurrentHashMap<>();

    private FaultLog() { }

    public static void warn(Plugin plugin, String where, Throwable fault) {
        if (plugin == null) return;
        String line = line(where, fault, System.currentTimeMillis());
        if (line != null) plugin.getLogger().log(Level.WARNING, line, fault);
    }

    /** The line to print now, or null while this place is inside its quiet minute. */
    static String line(String where, Throwable fault, long now) {
        Entry e = SEEN.computeIfAbsent(where + '|' + fault.getClass().getName(), k -> new Entry());
        synchronized (e) {
            if (e.lastLogged != 0 && now - e.lastLogged < REPEAT_MS) {
                e.hidden++;
                return null;
            }
            String more = e.hidden > 0 ? " (" + e.hidden + " more like it since the last report)" : "";
            e.lastLogged = now;
            e.hidden = 0;
            return where + " failed: " + fault + more;
        }
    }
}
