package org.illustro.picore.world;

import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.jetbrains.annotations.NotNull;

import java.util.Random;

/** Generates empty chunks. Existing chunks are read from the world's save as usual. */
public final class VoidChunkGenerator extends ChunkGenerator {
    public static final VoidChunkGenerator INSTANCE = new VoidChunkGenerator();

    private VoidChunkGenerator() { }

    @Override
    public int getBaseHeight(@NotNull WorldInfo world, @NotNull Random random, int x, int z,
                             @NotNull HeightMap heightMap) {
        return world.getMinHeight();
    }

    @Override
    public Location getFixedSpawnLocation(@NotNull World world, @NotNull Random random) {
        return new Location(world, 0.5, 64, 0.5);
    }
}
