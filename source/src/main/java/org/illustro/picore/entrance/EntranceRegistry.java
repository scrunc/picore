package org.illustro.picore.entrance;

import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Holds the live set of YAML-loaded {@link EntranceStyle} definitions.
 * Updates canonical {@link EntranceStyle} instances in place on reload so cached references stay valid.
 */
final class EntranceRegistry {

    private static final EntranceRegistry INSTANCE = new EntranceRegistry();

    private final Map<String, EntranceStyle> all = new LinkedHashMap<>();
    private volatile List<EntranceStyle> active = List.of();
    private EntrancePackStore store;

    private EntranceRegistry() {
        all.put("classic", EntranceStyle.CLASSIC);
        all.put("champion", EntranceStyle.CHAMPION);
        active = List.of(EntranceStyle.CLASSIC, EntranceStyle.CHAMPION);
    }

    static EntranceRegistry get() { return INSTANCE; }

    synchronized void init(Plugin plugin) {
        this.store = new EntrancePackStore(plugin);
        reload();
    }

    synchronized int reload() {
        if (store == null) return active.size();
        List<EntranceDefinition> defs = store.loadAll();
        if (defs.isEmpty()) return active.size();

        List<EntranceStyle> next = new ArrayList<>(defs.size());
        for (EntranceDefinition def : defs) {
            EntranceStyle style = all.computeIfAbsent(def.id, k -> new EntranceStyle(def));
            style.update(def);
            next.add(style);
        }
        active = List.copyOf(next);
        return active.size();
    }

    EntranceStyle[] values() { return active.toArray(EntranceStyle[]::new); }

    EntranceStyle byId(String id) {
        if (id == null) return null;
        String key = id.trim().toLowerCase(Locale.ROOT);
        for (EntranceStyle style : active) {
            if (style.id().equals(key)) return style;
        }
        return null;
    }
}
