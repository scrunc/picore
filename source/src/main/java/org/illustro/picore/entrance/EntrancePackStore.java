package org.illustro.picore.entrance;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * File-backed store for entrance packs in {@code plugins/PiCore/entrances/} and its {@code packs/} subdirectory.
 * Copies missing bundled packs out of the jar on load/reload without overwriting edited files.
 */
final class EntrancePackStore {

    private static final String[] BUNDLED = {
            "classic", "crown", "shadow", "statue", "meteor", "arcade", "mirror", "champion",
            "rift", "dragon", "storm", "celestial", "forge", "phantom", "eclipse",
            "solar", "leviathan", "chrono", "abyssal", "valkyrie", "supernova"
    };

    private final Plugin plugin;
    private final File dir;

    EntrancePackStore(Plugin plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "entrances");
    }

    List<EntranceDefinition> loadAll() {
        if (!dir.exists()) dir.mkdirs();
        copyBundled();
        Map<String, EntranceDefinition> definitions = new LinkedHashMap<>();
        loadDirectory(dir, definitions);
        loadDirectory(new File(dir, "packs"), definitions);
        List<EntranceDefinition> out = new ArrayList<>(definitions.values());
        out.sort(Comparator.comparingInt((EntranceDefinition d) -> d.order)
                .thenComparing(d -> d.id, Comparator.naturalOrder()));
        return out;
    }

    private void loadDirectory(File folder, Map<String, EntranceDefinition> definitions) {
        File[] files = folder.listFiles(f -> f.isFile() && (f.getName().endsWith(".yml") || f.getName().endsWith(".yaml")));
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            try {
                YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
                String fileId = f.getName().replaceAll("\\.(yml|yaml)$", "");
                EntranceDefinition def = EntranceDefinition.from(fileId, y, plugin.getLogger());
                if (def != null && definitions.putIfAbsent(def.id, def) != null) {
                    plugin.getLogger().warning("[PiEntrances] Duplicate entrance ID '" + def.id + "' in " + f);
                }
            } catch (Exception ex) {
                plugin.getLogger().warning("[PiEntrances] Failed to load entrance pack " + f.getName() + ": " + ex.getMessage());
            }
        }
    }

    private void copyBundled() {
        for (String id : BUNDLED) {
            if (new File(dir, id + ".yml").exists()) continue;
            try { plugin.saveResource("entrances/" + id + ".yml", false); }
            catch (IllegalArgumentException ignored) { }
        }
    }
}
