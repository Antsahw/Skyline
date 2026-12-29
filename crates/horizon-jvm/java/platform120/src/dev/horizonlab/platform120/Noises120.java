package dev.horizonlab.platform120;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.PrimaryLevelData;

/**
 * The seed of the world Horizon has open, and what a level makes of it: its noises and where its structures may be. The
 * chunks are Horizon's, but mods ask a level for them (a river's course, a compass's nearest structure).
 */
final class Noises120 {
    private Noises120() {}

    /** The world open now has that seed. */
    static void seed(PrimaryLevelData data, long seed) {
        if (data.worldGenOptions().seed() == seed) return;
        Allocate.put(data, PrimaryLevelData.class, WorldOptions.class, new WorldOptions(seed, true, false));
    }

    /** What `level` is made with, by its dimension's own noise settings. */
    static void set(ServerLevel level, ChunkMap map) {
        try {
            var registries = level.registryAccess();
            var settings = registries.registry(Registries.NOISE_SETTINGS)
                    .map(all -> all.get(ResourceKey.create(Registries.NOISE_SETTINGS, noises(level)))).orElse(null);
            if (settings == null) System.err.println("Mirror120: no noise settings for " + level.dimension().location());
            var noises = RandomState.create(settings != null ? settings : NoiseGeneratorSettings.dummy(),
                    registries.lookupOrThrow(Registries.NOISE), level.getSeed());
            Allocate.put(map, ChunkMap.class, RandomState.class, noises);
            Allocate.put(map, ChunkMap.class, ChunkGeneratorStructureState.class, Worldgen120.generator(registries).createState(
                    registries.lookupOrThrow(Registries.STRUCTURE_SET), noises, level.getSeed()));
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror120: " + level.dimension().location() + " has no noises for the mods: " + e);
        }
    }

    private static final java.util.Map<ResourceKey<net.minecraft.world.level.Level>, net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator> TERRAIN =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** A generator of the land in `level`'s dimension, for what is asked of its shape alone; null without its settings. */
    static net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator terrain(net.minecraft.world.level.Level level) {
        var made = TERRAIN.get(level.dimension());
        if (made != null || !(level instanceof ServerLevel server)) return made;
        var registries = server.registryAccess();
        var settings = registries.registry(Registries.NOISE_SETTINGS)
                .flatMap(all -> all.getHolder(ResourceKey.create(Registries.NOISE_SETTINGS, noises(server)))).orElse(null);
        if (settings == null) return null;
        var anyBiome = registries.registryOrThrow(Registries.BIOME).getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
        made = new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(
                new net.minecraft.world.level.biome.FixedBiomeSource(anyBiome), settings);
        TERRAIN.put(level.dimension(), made);
        return made;
    }

    /** Vanilla's three have settings of their own name, but the Nether's and the End's. */
    private static ResourceLocation noises(ServerLevel level) {
        if (level.dimension() == net.minecraft.world.level.Level.NETHER) return NoiseGeneratorSettings.NETHER.location();
        if (level.dimension() == net.minecraft.world.level.Level.END) return NoiseGeneratorSettings.END.location();
        var own = level.dimension().location();
        var all = level.registryAccess().registry(Registries.NOISE_SETTINGS);
        return all.isPresent() && all.get().containsKey(own) ? own : NoiseGeneratorSettings.OVERWORLD.location();
    }
}
