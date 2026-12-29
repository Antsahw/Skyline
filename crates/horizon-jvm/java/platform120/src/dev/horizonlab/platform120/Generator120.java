package dev.horizonlab.platform120;

import com.mojang.serialization.Codec;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * The chunk generator a mod's feature is placed with (Worldgen120.place). Horizon generates the
 * terrain; what a feature's placement asks of a generator is the overworld's shape (its bottom,
 * depth and sea level, for height providers and {@code WorldGenerationContext}) and each biome's
 * generation settings (the biome filter: vanilla's default, the biome's own, which Fabric's
 * biome modifications changed). Heights come from Horizon through the level.
 */
final class Generator120 extends ChunkGenerator {
    /** The thread Horizon's calls run on. */
    private static final String HORIZONS = "Horizon conversation";

    Generator120(Holder<Biome> anyBiome) {
        super(new FixedBiomeSource(anyBiome));
    }

    @Override
    protected Codec<? extends ChunkGenerator> codec() {
        throw new UnsupportedOperationException("Horizon's generator is not saved");
    }

    @Override
    public void applyCarvers(WorldGenRegion region, long seed, RandomState random, BiomeManager biomes,
            StructureManager structures, ChunkAccess chunk, GenerationStep.Carving step) {}

    @Override
    public void buildSurface(WorldGenRegion region, StructureManager structures, RandomState random, ChunkAccess chunk) {}

    @Override
    public void spawnOriginalMobs(WorldGenRegion region) {}

    @Override
    public int getGenDepth() {
        return 384;
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Executor executor, Blender blender, RandomState random,
            StructureManager structures, ChunkAccess chunk) {
        return CompletableFuture.completedFuture(chunk);
    }

    @Override
    public int getSeaLevel() {
        return 63;
    }

    @Override
    public int getMinY() {
        return -64;
    }

    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
        if (!(level instanceof net.minecraft.world.level.Level l)) return getSeaLevel();
        // Mods sample land on threads of their own, as vanilla's generator lets them (a river's course): Horizon is only
        // asked on its own, so there it is worked out here, from the same seed and noises.
        if (!Thread.currentThread().getName().equals(HORIZONS)) {
            // Horizon's generator does it faster, when it can be asked just now.
            var told = Mirror120.aside.apply("baseHeight", new Object[] {Mirror120.dimension(l), type.getSerializationKey(), x, z});
            if (told != null && told.length > 0 && told[0] instanceof Integer height) return height;
            var terrain = Noises120.terrain(l);
            return terrain == null ? getSeaLevel() : Density120.sharing(() -> terrain.getBaseHeight(x, z, type, level, random));
        }
        return Mirror120.height(l, type, x, z);
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level, RandomState random) {
        var terrain = level instanceof net.minecraft.world.level.Level l ? Noises120.terrain(l) : null;
        return terrain == null ? new NoiseColumn(getMinY(), new BlockState[0]) : Density120.sharing(() -> terrain.getBaseColumn(x, z, level, random));
    }

    @Override
    public void addDebugScreenInfo(List<String> lines, RandomState random, BlockPos pos) {}
}
