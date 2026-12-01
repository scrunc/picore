package org.illustro.picore.model;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;

/**
 * Live-configurable settings for {@link PiModels} backed by {@code config.yml} under {@code models.*}.
 */
public final class ModelSettings {

    private ModelSettings() {}

    // Tracker & LOD
    public static volatile int renderDistance = 48;
    public static volatile int trackerIntervalTicks = 10;
    public static volatile boolean lodEnabled = true;
    public static volatile double fullDetailDistance = 16.0;
    public static volatile double farDistance = 32.0;
    public static volatile int reducedIntervalTicks = 8;
    public static volatile long distantSnapMillis = 1000L;

    // Packets & Bundling
    public static volatile boolean bundleEnabled = true;
    public static volatile int maxPacketsPerPlayerPerTick = 320;
    public static volatile boolean criticalContentBypass = true;

    // Culling & Precision
    public static volatile boolean bakeOrigin = true;
    public static volatile boolean autoDistanceCulling = true;
    public static volatile float transformEpsilon = 0.0001f;

    // Animation
    public static volatile boolean adaptiveCadence = true;

    // Quality Tiers & Display Caps
    public static volatile ClientQualityTier defaultTier = ClientQualityTier.HIGH;
    public static volatile boolean enforceDisplayCaps = false;
    public static volatile boolean exemptTextDisplays = true;
    public static volatile boolean exemptMovingModels = true;
    public static volatile int highMaxDisplays = 1000;
    public static volatile int mediumMaxDisplays = 450;
    public static volatile int lowMaxDisplays = 220;
    public static volatile int minimalMaxDisplays = 100;

    public static void load(Plugin plugin) {
        FileConfiguration c = plugin.getConfig();
        renderDistance = Math.max(8, c.getInt("models.tracker.render-distance", 48));
        trackerIntervalTicks = Math.max(1, c.getInt("models.tracker.interval-ticks", 10));

        lodEnabled = c.getBoolean("models.lod.enabled", true);
        fullDetailDistance = Math.max(0.0, c.getDouble("models.lod.full-detail-distance", 16.0));
        farDistance = Math.max(fullDetailDistance, c.getDouble("models.lod.far-distance", 32.0));
        reducedIntervalTicks = Math.max(1, c.getInt("models.lod.reduced-interval-ticks", 8));
        distantSnapMillis = Math.max(0L, c.getLong("models.lod.distant-snap-millis", 1000L));

        bundleEnabled = c.getBoolean("models.packets.bundle-enabled", true);
        maxPacketsPerPlayerPerTick = Math.max(32, c.getInt("models.packets.max-per-player-per-tick", 320));
        criticalContentBypass = c.getBoolean("models.packets.critical-content-bypass", true);

        bakeOrigin = c.getBoolean("models.culling.bake-origin", true);
        autoDistanceCulling = c.getBoolean("models.culling.auto-distance-culling", true);
        transformEpsilon = (float) Math.max(1e-6, c.getDouble("models.culling.transform-epsilon", 0.0001));

        adaptiveCadence = c.getBoolean("models.animation.adaptive-cadence", true);

        defaultTier = ClientQualityTier.fromString(c.getString("models.quality.default-tier", "HIGH"));
        enforceDisplayCaps = c.getBoolean("models.quality.enforce-display-caps", false);
        exemptTextDisplays = c.getBoolean("models.quality.exempt-text-displays", true);
        exemptMovingModels = c.getBoolean("models.quality.exempt-moving-models", true);
        highMaxDisplays = Math.max(50, c.getInt("models.quality.high-max-displays", 1000));
        mediumMaxDisplays = Math.max(50, c.getInt("models.quality.medium-max-displays", 450));
        lowMaxDisplays = Math.max(20, c.getInt("models.quality.low-max-displays", 220));
        minimalMaxDisplays = Math.max(20, c.getInt("models.quality.minimal-max-displays", 100));

        PacketBatch.setMaxUpdatesPerPlayerPerTick(maxPacketsPerPlayerPerTick);
        PacketBatch.setBundleEnabled(bundleEnabled);
    }

    public static void saveAndApply(Plugin plugin, DisplayTracker tracker) {
        FileConfiguration c = plugin.getConfig();
        c.set("models.tracker.render-distance", renderDistance);
        c.set("models.tracker.interval-ticks", trackerIntervalTicks);
        c.set("models.lod.enabled", lodEnabled);
        c.set("models.lod.full-detail-distance", fullDetailDistance);
        c.set("models.lod.far-distance", farDistance);
        c.set("models.lod.reduced-interval-ticks", reducedIntervalTicks);
        c.set("models.lod.distant-snap-millis", distantSnapMillis);

        c.set("models.packets.bundle-enabled", bundleEnabled);
        c.set("models.packets.max-per-player-per-tick", maxPacketsPerPlayerPerTick);
        c.set("models.packets.critical-content-bypass", criticalContentBypass);

        c.set("models.culling.bake-origin", bakeOrigin);
        c.set("models.culling.auto-distance-culling", autoDistanceCulling);
        c.set("models.culling.transform-epsilon", (double) transformEpsilon);

        c.set("models.animation.adaptive-cadence", adaptiveCadence);

        c.set("models.quality.default-tier", defaultTier.name());
        c.set("models.quality.enforce-display-caps", enforceDisplayCaps);
        c.set("models.quality.exempt-text-displays", exemptTextDisplays);
        c.set("models.quality.exempt-moving-models", exemptMovingModels);
        c.set("models.quality.high-max-displays", highMaxDisplays);
        c.set("models.quality.medium-max-displays", mediumMaxDisplays);
        c.set("models.quality.low-max-displays", lowMaxDisplays);
        c.set("models.quality.minimal-max-displays", minimalMaxDisplays);
        plugin.saveConfig();

        PacketBatch.setMaxUpdatesPerPlayerPerTick(maxPacketsPerPlayerPerTick);
        PacketBatch.setBundleEnabled(bundleEnabled);
        if (tracker != null) {
            tracker.lodConfig(lodEnabled, fullDetailDistance, farDistance, reducedIntervalTicks, distantSnapMillis);
        }
    }
}
