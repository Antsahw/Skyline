package dev.horizonlab.platform121;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

/**
 * The mods' recipes of their own types (not vanilla's: Horizon has those), for Horizon's recipe
 * viewers, as 1.20.1's Mirror120.modRecipes lists them: a JSON array of {id, type, inputs: [[item
 * ids of a slot]...], outputs: [{item, count}], station, time, experience, container}. The inputs
 * are the recipe's own getIngredients (tags resolved by the mod's code), the output its
 * getResultItem; what a recipe keeps in fields of its own (time, experience, a container, an
 * ingredient getIngredients leaves out) is read by the fields' names, as no interface says.
 */
final class Recipes121 {
    private Recipes121() {}

    static String list() {
        var registries = Server121.registries();
        Map<ResourceLocation, String> stations = new HashMap<>();
        JsonArray out = new JsonArray();
        int all = 0;
        for (var holder : Server121.server().getRecipeManager().getRecipes()) {
            all++;
            Recipe<?> recipe = holder.value();
            var type = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
            if (type == null || "minecraft".equals(type.getNamespace())) continue;
            try {
                JsonObject json = new JsonObject();
                json.addProperty("id", holder.id().toString());
                json.addProperty("type", type.toString());
                JsonArray inputs = new JsonArray();
                for (Ingredient ingredient : recipe.getIngredients()) inputs.add(slot(ingredient));
                json.add("inputs", inputs);
                JsonArray outputs = new JsonArray();
                ItemStack result = recipe.getResultItem(registries);
                if (result != null && !result.isEmpty()) {
                    JsonObject o = new JsonObject();
                    o.addProperty("item", BuiltInRegistries.ITEM.getKey(result.getItem()).toString());
                    o.addProperty("count", result.getCount());
                    outputs.add(o);
                }
                json.add("outputs", outputs);
                details(recipe, inputs, json);
                String station = stations.computeIfAbsent(type, Recipes121::station);
                if (!station.isEmpty()) json.addProperty("station", station);
                if (inputs.size() > 0 && outputs.size() > 0) out.add(json);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Recipes121: recipe " + holder.id() + " can't be listed: " + e);
            }
        }
        System.out.println("Recipes121: the mods' recipes of their own types: " + out.size() + " of " + all);
        return out.toString();
    }

    private static JsonArray slot(Ingredient ingredient) {
        JsonArray slot = new JsonArray();
        for (ItemStack stack : ingredient.getItems()) {
            if (!stack.isEmpty()) slot.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        }
        return slot;
    }

    private static void details(Recipe<?> recipe, JsonArray inputs, JsonObject json) {
        var listed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        listed.addAll(recipe.getIngredients());
        for (Class<?> c = recipe.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (var field : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                String name = field.getName().toLowerCase(java.util.Locale.ROOT);
                try {
                    field.setAccessible(true);
                    Object value = field.get(recipe);
                    if (field.getType() == int.class && !json.has("time")
                            && (name.contains("time") || name.contains("duration") || name.contains("ticks"))) {
                        int ticks = (Integer) value;
                        if (ticks > 0) json.addProperty("time", ticks);
                    } else if (field.getType() == float.class && !json.has("experience")
                            && (name.contains("experience") || name.equals("xp"))) {
                        float xp = (Float) value;
                        if (xp > 0) json.addProperty("experience", xp);
                    } else if (value instanceof ItemStack stack && name.contains("container") && !stack.isEmpty()) {
                        json.addProperty("container", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                    } else if (value instanceof Ingredient ingredient && !listed.contains(ingredient)
                            && !ingredient.isEmpty()) {
                        listed.add(ingredient);
                        JsonArray slot = slot(ingredient);
                        if (slot.size() > 0) inputs.add(slot);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // A field it keeps to itself.
                }
            }
        }
    }

    /**
     * The item of the block a recipe type is made in, by name, as no registry says: the type's own
     * path (`techreborn:grinder`), else an item of its mod that the path starts (`farmersdelight:
     * cooking` -> `cooking_pot`); "" when none.
     */
    private static String station(ResourceLocation type) {
        String path = type.getPath();
        String exact = null, prefixed = null;
        for (var id : BuiltInRegistries.ITEM.keySet()) {
            if (!id.getNamespace().equals(type.getNamespace())) continue;
            if (id.getPath().equals(path)) exact = id.toString();
            else if (id.getPath().startsWith(path + "_")
                    && (prefixed == null || id.toString().length() < prefixed.length())) {
                prefixed = id.toString();
            }
        }
        return exact != null ? exact : prefixed != null ? prefixed : "";
    }
}
