package org.illustro.picore.replay;

/** Axis-aligned world region bounds for match / venue-scoped recordings. */
public record RegionBounds(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    public double centerX() { return (minX + maxX) * 0.5; }
    public double centerY() { return (minY + maxY) * 0.5; }
    public double centerZ() { return (minZ + maxZ) * 0.5; }
}
