package dev.horizonlab.platform120;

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
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * The 1.20.1 mods' world generation as Horizon's generator takes it (phase 6).
 *
 * <p>A Fabric mod puts its ores and plants into vanilla's biomes in code, through Fabric API's
 * {@code BiomeModifications} (selectors are Java predicates; the features are data). A real server
 * applies those as it starts ({@code BiomeModificationImpl.finalizeWorldGen}, from Fabric's own
 * MinecraftServer mixin, which the mirror server's skipped constructor never reaches). Here they
 * are applied to the runtime's worldgen registries (vanilla's and the mods' data packs, loaded as
 * a server loads them), and each biome's feature lists are compared with what they were: what
 * the mods added and took away, step by step, is what Horizon needs, written as NeoForge's biome
 * modifiers would say it. The features themselves go with it, encoded by their own codecs, for
 * those a mod registers in code rather than in its data.
 */
public final class Worldgen120 {
    private Worldgen120() {}

    private static String changes;

    /**
     * {@code {"added": {biome: {step: [feature...]}}, "removed": {...}, "placed": {feature: json},
     * "configured": {feature: json}}}, made once (the modifications apply once to a registry).
     */
    static synchronized String biomeChanges() {
        if (changes == null) changes = compute();
        return changes;
    }

    private static String compute() {
        RegistryAccess registries = Mirror120.registries();
        Registry<Biome> biomes = registries.registryOrThrow(Registries.BIOME);
        Map<ResourceKey<Biome>, List<Set<String>>> before = snapshot(biomes);
        Map<ResourceKey<Biome>, Map<String, JsonObject>> spawnsBefore = spawns(biomes);
        try {
            Loader120.get().finalizeBiomes(registries);
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("the mods' biome modifications failed: " + e);
        }
        Map<ResourceKey<Biome>, List<Set<String>>> after = snapshot(biomes);
        // The mobs added to each biome's spawns (BiomeModifications.addSpawn).
        JsonObject spawnsAdded = new JsonObject();
        Map<ResourceKey<Biome>, Map<String, JsonObject>> spawnsAfter = spawns(biomes);
        for (var entry : new TreeMap<String, ResourceKey<Biome>>(keys(spawnsAfter)).entrySet()) {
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
        for (var entry : new TreeMap<String, ResourceKey<Biome>>(keys(after)).entrySet()) {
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
            PlacedFeature feature = placed.get(new net.minecraft.resources.ResourceLocation(id));
            if (feature == null) continue;
            try {
                placedJson.add(id, PlacedFeature.DIRECT_CODEC.encodeStart(ops, feature).getOrThrow(false, e -> {}));
            } catch (RuntimeException e) {
                Mirror120.log("feature " + id + " can't be written as data: " + e);
                continue;
            }
            Holder<ConfiguredFeature<?, ?>> inner = feature.feature();
            var innerKey = inner.unwrapKey();
            if (innerKey.isPresent()) {
                String innerId = innerKey.get().location().toString();
                try {
                    configuredJson.add(innerId, ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, inner.value()).getOrThrow(false, e -> {}));
                } catch (RuntimeException e) {
                    Mirror120.log("feature " + innerId + " can't be written as data: " + e);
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
        Registry<PlacedFeature> placed = Mirror120.registries().registryOrThrow(Registries.PLACED_FEATURE);
        return placed.keySet().stream()
                .filter(id -> !"minecraft".equals(id.getNamespace()))
                .map(Object::toString)
                .sorted()
                .toArray(String[]::new);
    }

    private static Generator120 generator;

    /** HORIZON_120_TRACE: each feature placed is said. */
    private static final boolean TRACE = System.getenv("HORIZON_120_TRACE") != null;

    /**
     * Places a mod's placed feature where vanilla's {@code ChunkGenerator.applyBiomeDecoration}
     * would: its random seeded as there (the chunk's decoration seed, then the feature's index
     * and step), then {@code PlacedFeature.placeWithBiomeCheck} on the level, whose blocks,
     * heights and biomes are the chunks Horizon is decorating.
     */
    static boolean place(net.minecraft.server.level.ServerLevel level, String id, long worldSeed,
            int chunkX, int chunkZ, int index, int step, net.minecraft.core.BlockPos origin) {
        biomeChanges();
        RegistryAccess registries = Mirror120.registries();
        PlacedFeature feature = registries.registryOrThrow(Registries.PLACED_FEATURE)
                .get(new net.minecraft.resources.ResourceLocation(id));
        if (feature == null) return false;
        if (generator == null) {
            generator = new Generator120(registries.registryOrThrow(Registries.BIOME)
                    .getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
        }
        var random = new net.minecraft.world.level.levelgen.WorldgenRandom(
                new net.minecraft.world.level.levelgen.XoroshiroRandomSource(net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed()));
        long seed = random.setDecorationSeed(worldSeed, chunkX << 4, chunkZ << 4);
        random.setFeatureSeed(seed, index, step);
        try {
            boolean placed = feature.placeWithBiomeCheck(Region120.of(level, chunkX, chunkZ), generator, random, origin);
            if (placed && TRACE) Mirror120.log("placed " + id + " in chunk " + chunkX + " " + chunkZ);
            return placed;
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("feature " + id + " failed at " + origin.toShortString() + ": " + e);
            return false;
        }
    }

    private static Map<String, ResourceKey<Biome>> keys(Map<ResourceKey<Biome>, ?> map) {
        Map<String, ResourceKey<Biome>> out = new TreeMap<>();
        for (var key : map.keySet()) out.put(key.location().toString(), key);
        return out;
    }

    /** Each biome's placed features, step by step, by id (features with no id are left out). */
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

    /** Each biome's spawners, keyed by all they are (category, type, weight, counts). */
    private static Map<ResourceKey<Biome>, Map<String, JsonObject>> spawns(Registry<Biome> biomes) {
        Map<ResourceKey<Biome>, Map<String, JsonObject>> out = new java.util.HashMap<>();
        for (var entry : biomes.entrySet()) {
            Map<String, JsonObject> spawners = new java.util.LinkedHashMap<>();
            var settings = entry.getValue().getMobSettings();
            for (var category : net.minecraft.world.entity.MobCategory.values()) {
                for (var data : settings.getMobs(category).unwrap()) {
                    JsonObject one = new JsonObject();
                    one.addProperty("type", net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(data.type).toString());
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

    /** The mods' structure starts Horizon asked for, by handle, kept for their chunks. */
    private static final Map<Long, net.minecraft.world.level.levelgen.structure.StructureStart> STARTS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static long nextStart = 1;

    private static net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates;

    /** The structure types of the mods' structures: those whose type is not vanilla's. */
    static String[] modStructureTypes() {
        var types = new java.util.TreeSet<String>();
        var structures = Mirror120.registries().registryOrThrow(Registries.STRUCTURE);
        for (var structure : structures) {
            var id = net.minecraft.core.registries.BuiltInRegistries.STRUCTURE_TYPE.getKey(structure.type());
            if (id != null && !"minecraft".equals(id.getNamespace())) types.add(id.toString());
        }
        return types.toArray(String[]::new);
    }

    /**
     * The placement types of the mods' structure sets (not vanilla's): YUNG's Better Desert
     * Temples' and Better Strongholds' own subclasses of the random spread, whose extra rules are
     * their code. Horizon's generator asks {@link #placementChunk} for those sets' chunks.
     */
    static String[] modPlacementTypes() {
        var types = new java.util.TreeSet<String>();
        for (var set : Mirror120.registries().registryOrThrow(Registries.STRUCTURE_SET)) {
            var id = net.minecraft.core.registries.BuiltInRegistries.STRUCTURE_PLACEMENT.getKey(set.placement().type());
            if (id != null && !"minecraft".equals(id.getNamespace())) types.add(id.toString());
        }
        return types.toArray(String[]::new);
    }

    /** The structure sets' state for {@link #placementChunk}, made once per world seed. */
    private static net.minecraft.world.level.chunk.ChunkGeneratorStructureState placementState;
    private static long placementSeed;

    /**
     * Whether chunk `chunkX chunkZ` is a start chunk of structure set `set`, by its placement's
     * own {@code isStructureChunk} (its spread, frequency, exclusion zone and the mod's own rules).
     * Biomes come from the runtime's generator (plains): a placement that looks for biomes
     * around the chunk sees plains there.
     */
    static synchronized boolean placementChunk(String set, long seed, int chunkX, int chunkZ) {
        RegistryAccess registries = Mirror120.registries();
        var found = registries.registryOrThrow(Registries.STRUCTURE_SET)
                .get(new net.minecraft.resources.ResourceLocation(set));
        if (found == null) return false;
        if (placementState == null || placementSeed != seed) {
            var random = net.minecraft.world.level.levelgen.RandomState.create(
                    net.minecraft.world.level.levelgen.NoiseGeneratorSettings.dummy(),
                    registries.lookupOrThrow(Registries.NOISE), seed);
            placementState = generator(registries).createState(
                    registries.lookupOrThrow(Registries.STRUCTURE_SET), random, seed);
            placementSeed = seed;
        }
        try {
            return found.placement().isStructureChunk(placementState, chunkX, chunkZ);
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("structure set " + set + "'s placement failed in chunk " + chunkX + " " + chunkZ + ": " + e);
            return false;
        }
    }

    /**
     * {@code Structure.findValidGenerationPoint} for `id` in chunk `chunkX chunkZ`, as
     * {@code ChunkGenerator.tryGenerateStructure} asks it: the large feature random of the world
     * seed and the chunk, heights from Horizon's generator through the level (Generator120).
     * Horizon checks the biome at the start itself, as it does its own structures', so every
     * biome counts as valid here. The start is kept under a handle for its chunks' placement:
     * {handle (0: none), the stub's position, each piece's box (6 ints)}.
     */
    static Object[] structureStart(net.minecraft.server.level.ServerLevel level, String id, long seed,
            int chunkX, int chunkZ) {
        RegistryAccess registries = Mirror120.registries();
        var structure = registries.registryOrThrow(Registries.STRUCTURE)
                .get(new net.minecraft.resources.ResourceLocation(id));
        if (structure == null) return new Object[] {0L, new int[0], new int[0]};
        if (templates == null) {
            templates = new net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager(
                    Mirror120.dataPacks(), Mirror120.storage(), net.minecraft.util.datafix.DataFixers.getDataFixer(),
                    registries.lookupOrThrow(Registries.BLOCK));
        }
        var gen = generator(registries);
        var random = net.minecraft.world.level.levelgen.RandomState.create(
                net.minecraft.world.level.levelgen.NoiseGeneratorSettings.dummy(),
                registries.lookupOrThrow(Registries.NOISE), seed);
        var chunk = new net.minecraft.world.level.ChunkPos(chunkX, chunkZ);
        var context = new net.minecraft.world.level.levelgen.structure.Structure.GenerationContext(
                registries, gen, gen.getBiomeSource(), random, templates, seed, chunk, level, biome -> true);
        java.util.Optional<net.minecraft.world.level.levelgen.structure.Structure.GenerationStub> stub;
        try {
            stub = structure.findValidGenerationPoint(context);
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("structure " + id + " failed in chunk " + chunkX + " " + chunkZ + ": " + e);
            return new Object[] {0L, new int[0], new int[0]};
        }
        if (stub.isEmpty()) return new Object[] {0L, new int[0], new int[0]};
        // As vanilla: where the biome isn't one of its own, its pieces are never made (a mod's arch works out its whole shape).
        if (!Mirror120.structureTakes(level, stub.get().position())) return new Object[] {0L, new int[0], new int[0]};
        var pieces = stub.get().getPiecesBuilder().build();
        if (pieces.isEmpty()) return new Object[] {0L, new int[0], new int[0]};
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

    /**
     * {@code StructureStart.placeInChunk} of a kept start in chunk `chunkX chunkZ`, as
     * {@code ChunkGenerator.applyBiomeDecoration} places a structure: the level's blocks are the
     * region's for this call, and the random is the decoration seed's at the structure's step.
     */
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
        try {
            start.placeInChunk(level, level.structureManager(), generator(Mirror120.registries()), random, box,
                    new net.minecraft.world.level.ChunkPos(chunkX, chunkZ));
            return true;
        } catch (RuntimeException | LinkageError e) {
            Mirror120.log("structure start " + handle + " failed in chunk " + chunkX + " " + chunkZ + ": " + e);
            return false;
        }
    }

    /** Horizon let go of a start (all its chunks placed, or the world closed). */
    static void structureForget(long handle) {
        STARTS.remove(handle);
    }

    /** The generator a level's chunk source gives (Moonlight makes a level of its own over it; cave filters read its bottom). */
    public static net.minecraft.world.level.chunk.ChunkGenerator generatorOf(net.minecraft.world.level.Level level) {
        return generator(level.registryAccess());
    }

    static Generator120 generator(RegistryAccess registries) {
        if (generator == null) {
            generator = new Generator120(registries.registryOrThrow(Registries.BIOME)
                    .getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
        }
        return generator;
    }
}
