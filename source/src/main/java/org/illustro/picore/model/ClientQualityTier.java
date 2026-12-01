package org.illustro.picore.model;

/**
 * Per-player client rendering quality tier for controlling GPU/CPU display load.
 */
public enum ClientQualityTier {

    HIGH(1.00, 0.00f, 1, 1000),
    MEDIUM(0.75, 0.10f, 2, 450),
    LOW(0.55, 0.22f, 3, 220),
    MINIMAL(0.35, 0.40f, 0, 100);

    private final double distanceMultiplier;
    private final float minPartSize;
    private final int animCadenceMultiplier;
    private final int defaultMaxDisplays;

    ClientQualityTier(double distanceMultiplier, float minPartSize,
                      int animCadenceMultiplier, int defaultMaxDisplays) {
        this.distanceMultiplier = distanceMultiplier;
        this.minPartSize = minPartSize;
        this.animCadenceMultiplier = animCadenceMultiplier;
        this.defaultMaxDisplays = defaultMaxDisplays;
    }

    public double distanceMultiplier() { return distanceMultiplier; }
    public float minPartSize() { return minPartSize; }
    public int animCadenceMultiplier() { return animCadenceMultiplier; }

    public int maxVisibleDisplays() {
        return switch (this) {
            case HIGH -> ModelSettings.highMaxDisplays;
            case MEDIUM -> ModelSettings.mediumMaxDisplays;
            case LOW -> ModelSettings.lowMaxDisplays;
            case MINIMAL -> ModelSettings.minimalMaxDisplays;
        };
    }

    public int defaultMaxDisplays() { return defaultMaxDisplays; }

    public static ClientQualityTier fromString(String s) {
        if (s == null) return HIGH;
        try { return valueOf(s.trim().toUpperCase()); }
        catch (IllegalArgumentException e) { return HIGH; }
    }
}
