package dev.horizonlab.platform121;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * The 1.21.1 mods' world generation as Horizon's generator takes it: Fabric API's
 * {@code BiomeModifications} applied to the runtime's registries, each biome's feature and spawn
 * lists compared with what they were (the same data shape as 1.20.1's Worldgen120).
 */
public final class Worldgen121 {
    private Worldgen121() {}

    private static String changes;

    static synchronized String biomeChanges() {
        if (changes == null) changes = compute();
        return changes;
    }

    private static String compute() {
        RegistryAccess registries = Server121.registries();
        Registry<Biome> biomes = registries.registryOrThrow(Registries.BIOME);
        var before = snapshot(biomes);
        var spawnsBefore = spawns(biomes);
        try {
            Class<?> impl = Class.forName("net.fabricmc.fabric.impl.biome.modification.BiomeModificationImpl");
            Object instance = impl.getField("INSTANCE").get(null);
            impl.getMethod("finalizeWorldGen", RegistryAccess.class).invoke(instance, registries);
        } catch (ClassNotFoundException e) {
            // no Fabric API biome module: nothing to apply
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.out.println("Worldgen121: " + "the mods' biome modifications failed: " + e);
        }
        var after = snapshot(biomes);
        var spawnsAfter = spawns(biomes);
        JsonObject spawnsAdded = new JsonObject();
        for (var entry : keys(spawnsAfter).entrySet()) {
            Map<String, JsonObject> was = spawnsBefore.getOrDefault(entry.getValue(), Map.of());
            JsonArray plus = new JsonArray();
            for (var spawner : spawnsAfter.get(entry.getValue()).entrySet()) {
                if (!was.containsKey(spawner.getKey())) plus.add(spawner.getValue());
            }
            if (!plus.isEmpty()) spawnsAdded.add(entry.getKey(), plus);
        }
        JsonObject added = new JsonObject();
        JsonObject removed = new JsonObject();
        Set<String> features = new LinkedHashSet<>();
        for (var entry : keys(after).entrySet()) {
            var key = entry.getValue();
            List<Set<String>> was = before.getOrDefault(key, List.of());
            List<Set<String>> now = after.get(key);
            JsonObject add = new JsonObject();
            JsonObject take = new JsonObject();
            int steps = Math.max(was.size(), now.size());
            for (int step = 0; step < steps; step++) {
                Set<String> a = step < was.size() ? was.get(step) : Set.of();
                Set<String> b = step < now.size() ? now.get(step) : Set.of();
                JsonArray plus = new JsonArray();
                for (String f : b) if (!a.contains(f)) { plus.add(f); features.add(f); }
                JsonArray minus = new JsonArray();
                for (String f : a) if (!b.contains(f)) minus.add(f);
                String name = stepName(step);
                if (name == null) continue;
                if (!plus.isEmpty()) add.add(name, plus);
                if (!minus.isEmpty()) take.add(name, minus);
            }
            if (add.size() > 0) added.add(entry.getKey(), add);
            if (take.size() > 0) removed.add(entry.getKey(), take);
        }
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        Registry<PlacedFeature> placed = registries.registryOrThrow(Registries.PLACED_FEATURE);
        JsonObject placedJson = new JsonObject();
        JsonObject configuredJson = new JsonObject();
        for (String id : features) {
            PlacedFeature feature = placed.get(ResourceLocation.parse(id));
            if (feature == null) continue;
            try {
                placedJson.add(id, PlacedFeature.DIRECT_CODEC.encodeStart(ops, feature).getOrThrow());
            } catch (RuntimeException e) {
                System.out.println("Worldgen121: " + "feature " + id + " can't be written as data: " + e);
                continue;
            }
            Holder<ConfiguredFeature<?, ?>> inner = feature.feature();
            var innerKey = inner.unwrapKey();
            if (innerKey.isPresent()) {
                String innerId = innerKey.get().location().toString();
                try {
                    configuredJson.add(innerId, ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, inner.value()).getOrThrow());
                } catch (RuntimeException e) {
                    System.out.println("Worldgen121: " + "feature " + innerId + " can't be written as data: " + e);
                }
            }
        }
        JsonObject out = new JsonObject();
        out.add("added", added);
        out.add("removed", removed);
        out.add("placed", placedJson);
        out.add("configured", configuredJson);
        out.add("spawns", spawnsAdded);
        return out.toString();
    }

    /** The mods' placed features: those of a namespace not vanilla's. */
    static String[] modFeatures() {
        Registry<PlacedFeature> placed = Server121.registries().registryOrThrow(Registries.PLACED_FEATURE);
        return placed.keySet().stream()
                .filter(id -> !"minecraft".equals(id.getNamespace()))
                .map(Object::toString)
                .sorted()
                .toArray(String[]::new);
    }

    /** The biome registry (the mirror's). */
    public static net.minecraft.core.Registry<Biome> biomes() {
        return Server121.registries().registryOrThrow(Registries.BIOME);
    }

    private static volatile boolean placing;

    /** Whether a feature is being placed for Horizon now (its biome has already said yes). */
    public static boolean placing() {
        return placing;
    }
    private static Generator121 generator;

    /** The generator features are placed with (made on first use). */
    public static synchronized net.minecraft.world.level.chunk.ChunkGenerator generator() {
        if (generator == null) {
            generator = new Generator121(Server121.registries().registryOrThrow(Registries.BIOME)
                    .getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
        }
        return generator;
    }
    private static final Set<String> FAILED_ONCE = new java.util.HashSet<>();

    /**
     * Places a mod's placed feature where vanilla's {@code ChunkGenerator.applyBiomeDecoration}
     * would: its random seeded as there (the chunk's decoration seed, then the feature's index
     * and step), then {@code PlacedFeature.placeWithBiomeCheck} on the level, whose blocks,
     * heights and biomes are the chunks Horizon is decorating.
     */
    static boolean place(net.minecraft.server.level.ServerLevel level, String id, long worldSeed,
            int chunkX, int chunkZ, int index, int step, net.minecraft.core.BlockPos origin) {
        biomeChanges();
        RegistryAccess registries = Server121.registries();
        PlacedFeature feature = registries.registryOrThrow(Registries.PLACED_FEATURE).get(ResourceLocation.parse(id));
        if (feature == null) return false;
        generator();
        var random = new net.minecraft.world.level.levelgen.WorldgenRandom(
                new net.minecraft.world.level.levelgen.XoroshiroRandomSource(
                        net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed()));
        long seed = random.setDecorationSeed(worldSeed, chunkX << 4, chunkZ << 4);
        random.setFeatureSeed(seed, index, step);
        placing = true;
        try {
            return feature.placeWithBiomeCheck(level, generator, random, origin);
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Worldgen121: feature " + id + " failed at " + origin.toShortString() + ": " + e);
            if (FAILED_ONCE.add(id.replaceAll("[a-z_]*:", "").replaceAll("_.*", ""))) {
                for (int i = 0; i < Math.min(8, e.getStackTrace().length); i++) System.out.println("    at " + e.getStackTrace()[i]);
            }
            return false;
        } finally {
            placing = false;
        }
    }

    private static Map<String, ResourceKey<Biome>> keys(Map<ResourceKey<Biome>, ?> map) {
        Map<String, ResourceKey<Biome>> out = new TreeMap<>();
        for (var key : map.keySet()) out.put(key.location().toString(), key);
        return out;
    }

    private static Map<ResourceKey<Biome>, List<Set<String>>> snapshot(Registry<Biome> biomes) {
        Map<ResourceKey<Biome>, List<Set<String>>> out = new java.util.HashMap<>();
        for (var entry : biomes.entrySet()) {
            List<Set<String>> steps = new ArrayList<>();
            for (var step : entry.getValue().getGenerationSettings().features()) {
                Set<String> ids = new LinkedHashSet<>();
                for (Holder<PlacedFeature> holder : step) {
                    holder.unwrapKey().ifPresent(k -> ids.add(k.location().toString()));
                }
                steps.add(ids);
            }
            out.put(entry.getKey(), steps);
        }
        return out;
    }

    private static Map<ResourceKey<Biome>, Map<String, JsonObject>> spawns(Registry<Biome> biomes) {
        Map<ResourceKey<Biome>, Map<String, JsonObject>> out = new java.util.HashMap<>();
        for (var entry : biomes.entrySet()) {
            Map<String, JsonObject> spawners = new java.util.LinkedHashMap<>();
            var settings = entry.getValue().getMobSettings();
            for (var category : net.minecraft.world.entity.MobCategory.values()) {
                for (var data : settings.getMobs(category).unwrap()) {
                    JsonObject one = new JsonObject();
                    one.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(data.type).toString());
                    one.addProperty("category", category.getName());
                    one.addProperty("weight", data.getWeight().asInt());
                    one.addProperty("minCount", data.minCount);
                    one.addProperty("maxCount", data.maxCount);
                    spawners.put(one.toString(), one);
                }
            }
            out.put(entry.getKey(), spawners);
        }
        return out;
    }

    private static String stepName(int step) {
        GenerationStep.Decoration[] all = GenerationStep.Decoration.values();
        return step < all.length ? all[step].name().toLowerCase(Locale.ROOT) : null;
    }

    // ---- the mods' structures ----

    /** The structure types of the mods' own structures. */
    static String[] modStructureTypes() {
        var types = new java.util.TreeSet<String>();
        for (var structure : Server121.registries().registryOrThrow(Registries.STRUCTURE)) {
            var id = net.minecraft.core.registries.BuiltInRegistries.STRUCTURE_TYPE.getKey(structure.type());
            if (id != null && !"minecraft".equals(id.getNamespace())) types.add(id.toString());
        }
        return types.toArray(String[]::new);
    }

    /** The placement types of the mods' structure sets (not vanilla's). */
    static String[] modPlacementTypes() {
        var types = new java.util.TreeSet<String>();
        for (var set : Server121.registries().registryOrThrow(Registries.STRUCTURE_SET)) {
            var id = net.minecraft.core.registries.BuiltInRegistries.STRUCTURE_PLACEMENT.getKey(set.placement().type());
            if (id != null && !"minecraft".equals(id.getNamespace())) types.add(id.toString());
        }
        return types.toArray(String[]::new);
    }

    private static net.minecraft.world.level.chunk.ChunkGeneratorStructureState placementState;
    private static long placementSeed;

    private static net.minecraft.world.level.levelgen.RandomState randomState(RegistryAccess registries, long seed) {
        return net.minecraft.world.level.levelgen.RandomState.create(
                net.minecraft.world.level.levelgen.NoiseGeneratorSettings.dummy(),
                registries.lookupOrThrow(Registries.NOISE), seed);
    }

    /** Whether a chunk is a start chunk of a structure set, by its placement's own rules. */
    static synchronized boolean placementChunk(String set, long seed, int chunkX, int chunkZ) {
        RegistryAccess registries = Server121.registries();
        var found = registries.registryOrThrow(Registries.STRUCTURE_SET).get(ResourceLocation.parse(set));
        if (found == null) return false;
        if (placementState == null || placementSeed != seed) {
            placementState = generator().createState(registries.lookupOrThrow(Registries.STRUCTURE_SET),
                    randomState(registries, seed), seed);
            placementSeed = seed;
        }
        try {
            return found.placement().isStructureChunk(placementState, chunkX, chunkZ);
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Worldgen121: structure set " + set + "'s placement failed in chunk "
                    + chunkX + " " + chunkZ + ": " + e);
            return false;
        }
    }

    private static final Map<Long, net.minecraft.world.level.levelgen.structure.StructureStart> STARTS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static long nextStart = 1;
    private static net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates;
    private static net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess storage;

    private static synchronized net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess storage() {
        if (storage == null) {
            storage = Mirror121.make(net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class);
            var access = (dev.horizonlab.platform121.mixin.LevelStorageAccessAccess) storage;
            access.horizon$setLevelDirectory(new net.minecraft.world.level.storage.LevelStorageSource.LevelDirectory(
                    java.nio.file.Path.of("horizon-mirror")));
            access.horizon$setResources(new java.util.concurrent.ConcurrentHashMap<>());
        }
        return storage;
    }

    /**
     * {@code Structure.findValidGenerationPoint} for `id` in a chunk as {@code tryGenerateStructure}
     * asks it; heights come from Horizon through the level, every biome counts as valid (Horizon
     * checks the biome at the start itself). The start is kept under a handle for its chunks'
     * placement: {handle (0: none), position, each piece's box (6 ints)}.
     */
    static Object[] structureStart(net.minecraft.server.level.ServerLevel level, String id, long seed,
            int chunkX, int chunkZ) {
        RegistryAccess registries = Server121.registries();
        var structure = registries.registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.parse(id));
        Object[] none = {0L, new int[0], new int[0]};
        if (structure == null) return none;
        synchronized (Worldgen121.class) {
            if (templates == null) {
                templates = new net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager(
                        Tags121.dataPacks(), storage(), net.minecraft.util.datafix.DataFixers.getDataFixer(),
                        registries.lookupOrThrow(Registries.BLOCK));
            }
        }
        var gen = generator();
        var chunk = new net.minecraft.world.level.ChunkPos(chunkX, chunkZ);
        var context = new net.minecraft.world.level.levelgen.structure.Structure.GenerationContext(
                registries, gen, gen.getBiomeSource(), randomState(registries, seed), templates, seed, chunk, level,
                biome -> true);
        java.util.Optional<net.minecraft.world.level.levelgen.structure.Structure.GenerationStub> stub;
        try {
            stub = structure.findValidGenerationPoint(context);
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Worldgen121: structure " + id + " failed in chunk " + chunkX + " " + chunkZ + ": " + e);
            return none;
        }
        if (stub.isEmpty()) return none;
        var pieces = stub.get().getPiecesBuilder().build();
        if (pieces.isEmpty()) return none;
        var start = new net.minecraft.world.level.levelgen.structure.StructureStart(structure, chunk, 0, pieces);
        long handle;
        synchronized (STARTS) {
            handle = nextStart++;
        }
        STARTS.put(handle, start);
        var boxes = new int[pieces.pieces().size() * 6];
        int i = 0;
        for (var piece : pieces.pieces()) {
            var b = piece.getBoundingBox();
            boxes[i++] = b.minX();
            boxes[i++] = b.minY();
            boxes[i++] = b.minZ();
            boxes[i++] = b.maxX();
            boxes[i++] = b.maxY();
            boxes[i++] = b.maxZ();
        }
        var at = stub.get().position();
        return new Object[] {handle, new int[] {at.getX(), at.getY(), at.getZ()}, boxes};
    }

    /** {@code StructureStart.placeInChunk} of a kept start in a chunk Horizon is decorating. */
    static boolean structurePlace(net.minecraft.server.level.ServerLevel level, long handle, long seed,
            int chunkX, int chunkZ, int index, int step) {
        var start = STARTS.get(handle);
        if (start == null) return false;
        var random = new net.minecraft.world.level.levelgen.WorldgenRandom(
                new net.minecraft.world.level.levelgen.XoroshiroRandomSource(
                        net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed()));
        long decoration = random.setDecorationSeed(seed, chunkX << 4, chunkZ << 4);
        random.setFeatureSeed(decoration, index, step);
        int x = chunkX << 4, z = chunkZ << 4;
        var box = new net.minecraft.world.level.levelgen.structure.BoundingBox(
                x, level.getMinBuildHeight(), z, x + 15, level.getMaxBuildHeight() - 1, z + 15);
        placing = true;
        try {
            start.placeInChunk(level, level.structureManager(), generator(), random, box,
                    new net.minecraft.world.level.ChunkPos(chunkX, chunkZ));
            return true;
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Worldgen121: structure start " + handle + " failed in chunk " + chunkX + " " + chunkZ + ": " + e);
            return false;
        } finally {
            placing = false;
        }
    }

    static void structureForget(long handle) {
        STARTS.remove(handle);
    }
}
