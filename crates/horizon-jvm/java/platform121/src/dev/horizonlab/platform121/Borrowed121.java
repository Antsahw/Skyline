package dev.horizonlab.platform121;

import com.google.gson.JsonObject;
import java.util.Map;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The mods' blocks that wear another block's model by code: their file names a placeholder, and as models are baked the other
 * block's is put in its place (Easy Anvils' and Easy Magic's own anvils and tables, stone in their files). Such a block looks
 * as the other does; which of the two is the borrower is told by the files: its own names another picture.
 */
final class Borrowed121 {
    private Borrowed121() {}

    /** {json} `{block: {"facing=north": [other block, {its properties}]}}`, the blocks all of whose states borrow. */
    static String export() {
        // The states whose model isn't their file's, by what the model looks like.
        var borrowers = new java.util.LinkedHashMap<Block, Map<BlockState, String>>();
        var wanted = new java.util.HashSet<String>();
        var pictures = new java.util.HashSet<String>();
        for (var block : BuiltInRegistries.BLOCK) {
            if ("minecraft".equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace())) continue;
            var looks = new java.util.LinkedHashMap<BlockState, String>();
            for (var state : block.getStateDefinition().getPossibleStates()) {
                var model = Models121.model(state);
                String look = model == null || named(state, model) ? null : look(state, model);
                if (look == null) {
                    looks = null;
                    break;
                }
                looks.put(state, look);
                pictures.add(picture(model));
            }
            if (looks == null || looks.isEmpty()) continue;
            borrowers.put(block, looks);
            wanted.addAll(looks.values());
        }
        var owners = new java.util.HashMap<String, BlockState>();
        for (var block : BuiltInRegistries.BLOCK) {
            if (wanted.isEmpty() || borrowers.containsKey(block)) continue;
            for (var state : block.getStateDefinition().getPossibleStates()) {
                var model = Models121.model(state);
                if (model == null || !pictures.contains(picture(model)) || !named(state, model)) continue;
                String look = look(state, model);
                if (look != null && wanted.contains(look)) owners.putIfAbsent(look, state);
            }
        }
        var out = new JsonObject();
        borrowers.forEach((block, looks) -> {
            var states = new JsonObject();
            for (var entry : looks.entrySet()) {
                var owner = owners.get(entry.getValue());
                if (owner == null) return;
                var from = new com.google.gson.JsonArray();
                from.add(BuiltInRegistries.BLOCK.getKey(owner.getBlock()).toString());
                var properties = new JsonObject();
                each(owner, properties::addProperty);
                from.add(properties);
                var key = new java.util.StringJoiner(",");
                each(entry.getKey(), (name, value) -> key.add(name + "=" + value));
                states.add(key.toString(), from);
            }
            out.add(BuiltInRegistries.BLOCK.getKey(block).toString(), states);
        });
        System.out.println("Borrowed121: " + borrowers.size() + " block(s) wear another model than their file's, " + out.size() + " a known block's");
        return out.toString();
    }

    private static String picture(BakedModel model) {
        return model.getParticleIcon().contents().name().toString();
    }

    /** What a model draws, the same for two that look alike; null when it can't be told or draws nothing. */
    private static String look(BlockState state, BakedModel model) {
        try {
            var random = net.minecraft.util.RandomSource.create(42);
            int hash = 1, quads = 0;
            for (int side = -1; side < 6; side++) {
                var direction = side < 0 ? null : net.minecraft.core.Direction.from3DDataValue(side);
                for (var quad : model.getQuads(state, direction, random)) {
                    hash = 31 * hash + java.util.Arrays.hashCode(quad.getVertices());
                    quads++;
                }
                hash = 31 * hash + side;
            }
            return quads == 0 ? null : picture(model) + " " + quads + " " + hash;
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static void each(BlockState state, java.util.function.BiConsumer<String, String> then) {
        for (var property : state.getProperties()) then.accept(property.getName(), value(state, property));
    }

    private static <T extends Comparable<T>> String value(BlockState state, net.minecraft.world.level.block.state.properties.Property<T> property) {
        return property.getName(state.getValue(property));
    }

    /** Whether `model` is the one `state`'s file names, by the picture of its particles; true for what can't be told. */
    private static boolean named(BlockState state, BakedModel model) {
        try {
            String file = PARTICLES.computeIfAbsent(of(state), Borrowed121::particle);
            return file.isEmpty() || file.equals(model.getParticleIcon().contents().name().toString());
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    private static final Map<String, String> PARTICLES = new java.util.HashMap<>();
    private static final Map<ResourceLocation, JsonObject> FILES = new java.util.HashMap<>();
    private static final JsonObject NONE = new JsonObject();

    /** The model a state's file names, "" when it has none or a choice of them. */
    private static String of(BlockState state) {
        var file = read(BuiltInRegistries.BLOCK.getKey(state.getBlock()).withPath(p -> "blockstates/" + p + ".json"));
        if (!file.has("variants")) return "";
        var has = new java.util.HashMap<String, String>();
        each(state, has::put);
        for (var variant : file.getAsJsonObject("variants").entrySet()) {
            boolean fits = true;
            for (String part : variant.getKey().split(",")) {
                int at = part.indexOf('=');
                if (at > 0 && !part.substring(at + 1).equals(has.get(part.substring(0, at)))) fits = false;
            }
            if (!fits) continue;
            return variant.getValue() instanceof JsonObject one && one.has("model") ? one.get("model").getAsString() : "";
        }
        return "";
    }

    /** The picture of a model file's particles, through its parents; "" when it names none. */
    private static String particle(String model) {
        String texture = "#particle";
        var textures = new java.util.HashMap<String, String>();
        for (int depth = 0; depth < 12 && !model.isEmpty(); depth++) {
            var file = read(ResourceLocation.parse(model).withPath(p -> "models/" + p + ".json"));
            if (file.has("loader")) return "";
            if (file.has("textures")) {
                for (var t : file.getAsJsonObject("textures").entrySet()) {
                    if (t.getValue().isJsonPrimitive()) textures.putIfAbsent(t.getKey(), t.getValue().getAsString());
                }
            }
            model = file.has("parent") ? file.get("parent").getAsString() : "";
        }
        for (int depth = 0; depth < 12 && texture != null && texture.startsWith("#"); depth++) texture = textures.get(texture.substring(1));
        return texture == null || texture.startsWith("#") ? "" : ResourceLocation.parse(texture).toString();
    }

    private static JsonObject read(ResourceLocation file) {
        return FILES.computeIfAbsent(file, f -> {
            try (var in = Resources121.manager().openAsReader(f)) {
                return net.minecraft.util.GsonHelper.parse(in);
            } catch (java.io.IOException | RuntimeException e) {
                return NONE;
            }
        });
    }
}
