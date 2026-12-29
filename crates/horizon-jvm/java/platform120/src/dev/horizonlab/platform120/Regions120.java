package dev.horizonlab.platform120;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.SurfaceRules;

/**
 * The biomes mods lay out among vanilla's with TerraBlender (Biomes O' Plenty, Biomes We've Gone, Regions Unexplored), as
 * data for Horizon's own generator, which has weighted regions of its own: each region's biomes by climate and its weight,
 * and what each mod's biomes are covered with (its surface rules). By TerraBlender's own API, looked up by name: it may
 * not be there.
 */
final class Regions120 {
    private Regions120() {}

    /** `{regions: [{dimension, id, weight, points: [[biome, 12 bounds, offset]]}], rules: {dimension: [{biomes, rule}]}, noises: {id: noise}}`. */
    static String all(RegistryAccess registries) {
        var out = new JsonObject();
        var regions = new JsonArray();
        var rules = new JsonObject();
        out.add("regions", regions);
        out.add("rules", rules);
        ClassLoader loader = Regions120.class.getClassLoader();
        try {
            Class.forName("terrablender.api.Regions", true, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return out.toString();
        }
        Registry<Biome> biomes = registries.registryOrThrow(Registries.BIOME);
        for (String name : List.of("OVERWORLD", "NETHER")) {
            String dimension = name.equals("NETHER") ? "minecraft:nether" : "minecraft:overworld";
            try {
                regions(loader, name, dimension, biomes, regions);
                rules.add(dimension, rules(loader, name, registries, biomes));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                System.err.println("Worldgen120: the mods' regions of " + dimension + " were not read: " + e
                        + (e.getCause() == null ? "" : ": " + e.getCause()));
            }
        }
        var noises = new JsonObject();
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        for (var entry : registries.registryOrThrow(Registries.NOISE).entrySet()) {
            var id = entry.getKey().location();
            if (id.getNamespace().equals("minecraft")) continue;
            net.minecraft.world.level.levelgen.synth.NormalNoise.NoiseParameters.DIRECT_CODEC.encodeStart(ops, entry.getValue())
                    .result().ifPresent(json -> noises.add(id.toString(), json));
        }
        out.add("noises", noises);
        return out.toString();
    }

    private static Object constant(ClassLoader loader, String type, String name) throws ReflectiveOperationException {
        return Class.forName(type, true, loader).getField(name).get(null);
    }

    private static void regions(ClassLoader loader, String name, String dimension, Registry<Biome> biomes, JsonArray out)
            throws ReflectiveOperationException {
        Object type = constant(loader, "terrablender.api.RegionType", name);
        Class<?> region = Class.forName("terrablender.api.Region", true, loader);
        var all = (List<?>) Class.forName("terrablender.api.Regions", true, loader).getMethod("get", type.getClass()).invoke(null, type);
        for (Object one : all) {
            String id = String.valueOf(region.getMethod("getName").invoke(one));
            int weight = (Integer) region.getMethod("getWeight").invoke(one);
            // Vanilla's own is Horizon's first region.
            if (id.startsWith("minecraft:") || weight <= 0) continue;
            var points = new JsonArray();
            Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> add = pair -> {
                if (!biomes.containsKey(pair.getSecond())) return;
                var at = pair.getFirst();
                var point = new JsonArray();
                point.add(pair.getSecond().location().toString());
                for (var p : List.of(at.temperature(), at.humidity(), at.continentalness(), at.erosion(), at.depth(), at.weirdness())) {
                    point.add(Climate.unquantizeCoord(p.min()));
                    point.add(Climate.unquantizeCoord(p.max()));
                }
                point.add(Climate.unquantizeCoord(at.offset()));
                points.add(point);
            };
            try {
                region.getMethod("addBiomes", Registry.class, Consumer.class).invoke(one, biomes, add);
            } catch (java.lang.reflect.InvocationTargetException e) {
                System.err.println("Worldgen120: the region " + id + " was not read: " + e.getCause());
                continue;
            }
            if (points.isEmpty()) continue;
            var json = new JsonObject();
            json.addProperty("dimension", dimension);
            json.addProperty("id", id);
            json.addProperty("weight", weight);
            json.add("points", points);
            out.add(json);
        }
    }

    /** What each mod covers its own biomes with, which TerraBlender asks before vanilla's rule. */
    @SuppressWarnings("unchecked")
    private static JsonArray rules(ClassLoader loader, String name, RegistryAccess registries, Registry<Biome> biomes)
            throws ReflectiveOperationException {
        var out = new JsonArray();
        Object category = constant(loader, "terrablender.api.SurfaceRuleManager$RuleCategory", name);
        SurfaceRules.RuleSource nothing = SurfaceRules.sequence(SurfaceRules.state(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()));
        Object named = Class.forName("terrablender.api.SurfaceRuleManager", true, loader)
                .getMethod("getNamespacedRules", category.getClass(), SurfaceRules.RuleSource.class).invoke(null, category, nothing);
        var sources = (Map<String, SurfaceRules.RuleSource>) named.getClass().getMethod("sources").invoke(named);
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        for (var source : sources.entrySet()) {
            if (source.getKey().equals("minecraft")) continue;
            var its = new JsonArray();
            for (var key : biomes.registryKeySet()) {
                if (key.location().getNamespace().equals(source.getKey())) its.add(key.location().toString());
            }
            if (its.isEmpty()) continue;
            var encoded = SurfaceRules.RuleSource.CODEC.encodeStart(ops, source.getValue());
            JsonElement rule = encoded.result().orElse(null);
            if (rule == null) {
                System.err.println("Worldgen120: the surface of " + source.getKey() + "'s biomes was not read: " + encoded.error());
                continue;
            }
            var json = new JsonObject();
            json.add("biomes", its);
            json.add("rule", rule);
            out.add(json);
        }
        return out;
    }
}
