package org.illustro.picore.model;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.illustro.picore.model.anim.Cue;

import java.util.Collection;
import java.util.Map;

/**
 * PiModels — shared packet-only 3D model, animation, cue, moving-entity, and button service.
 */
public interface PiModels {

    static PiModels service() {
        return Bukkit.getServicesManager().load(PiModels.class);
    }

    Model loadModel(String id, ConfigurationSection section);
    void registerModel(Model model);
    default void unloadModel(String id) {}
    default void unloadModels(Collection<String> ids) {
        if (ids != null) for (String id : ids) unloadModel(id);
    }
    Model getModel(String id);
    Collection<String> modelIds();

    ModelInstance spawn(Plugin owner, Model model, Location origin, float yawDeg, boolean moving);

    default ModelInstance spawn(Plugin owner, Model model, Location origin) {
        return spawn(owner, model, origin, 0f, false);
    }

    ModelInstance spawnAttached(Plugin owner, Model model, Entity target, Vector offset, boolean followYaw);

    void destroy(ModelInstance instance);

    void playCue(ModelInstance instance, Cue cue, Map<String, String> vars, Player actor, Runnable onEnd);

    default void setPlayerQuality(Player player, ClientQualityTier tier) {}
    default ClientQualityTier getPlayerQuality(Player player) { return ClientQualityTier.HIGH; }

    DisplayTracker tracker();
    ModelLoader loader();
}
