package org.illustro.picore.model.bb;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.illustro.picore.model.Model;
import org.illustro.picore.model.PiModels;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Reference-counted Blockbench model bundle for {@link PiModels}.
 * Keeps compiled {@link Model} definitions loaded in memory ONLY while at least one active holder
 * (e.g. an in-progress match) has acquired the bundle, unloading them cleanly when released back to zero.
 */
public final class BbPackBundle {

    private final Plugin owner;
    private final String prefix;
    private final Path compiledZip;
    private final Set<Object> holders = new HashSet<>();
    private Set<String> loadedModelIds = Collections.emptySet();

    public BbPackBundle(Plugin owner, String prefix, Path compiledZip) {
        this.owner = owner;
        this.prefix = prefix;
        this.compiledZip = compiledZip;
    }

    public synchronized boolean isLoaded() {
        return !loadedModelIds.isEmpty();
    }

    /**
     * Marks {@code holder} as actively using this bundle's models.
     * Loads the models from {@code bb_manifest.json} on the 0 -> 1 transition.
     */
    public synchronized void acquire(Object holder) {
        if (holder == null) return;
        boolean wasEmpty = holders.isEmpty();
        holders.add(holder);
        if (!wasEmpty && !loadedModelIds.isEmpty()) return;

        PiModels service = Bukkit.getServicesManager().load(PiModels.class);
        if (service == null) return;
        try {
            Map<String, Model> loaded = BbModelCompiler.loadModelsFromZip(compiledZip);
            Set<String> ids = new HashSet<>(loaded.size());
            for (var e : loaded.entrySet()) {
                String fullId = prefix + ":" + e.getKey();
                service.registerModel(e.getValue().withId(fullId));
                ids.add(fullId);
            }
            loadedModelIds = ids;
        } catch (IOException ex) {
            owner.getLogger().warning("[BbPackBundle] Failed to load models from " + compiledZip + ": " + ex.getMessage());
        }
    }

    /**
     * Releases {@code holder}. When the last active holder releases, all bundle models are
     * unloaded from {@link PiModels} to keep idle RAM near zero.
     */
    public synchronized void release(Object holder) {
        if (holder == null || !holders.remove(holder)) return;
        if (!holders.isEmpty() || loadedModelIds.isEmpty()) return;
        PiModels service = Bukkit.getServicesManager().load(PiModels.class);
        if (service != null) {
            service.unloadModels(loadedModelIds);
        }
        loadedModelIds = Collections.emptySet();
    }

    /** Unloads everything unconditionally (e.g. on plugin disable). */
    public synchronized void shutdown() {
        holders.clear();
        if (loadedModelIds.isEmpty()) return;
        PiModels service = Bukkit.getServicesManager().load(PiModels.class);
        if (service != null) {
            service.unloadModels(loadedModelIds);
        }
        loadedModelIds = Collections.emptySet();
    }
}
