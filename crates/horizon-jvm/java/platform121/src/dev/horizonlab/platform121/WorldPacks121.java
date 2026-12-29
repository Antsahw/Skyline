package dev.horizonlab.platform121;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * The recipes of the open world's own data packs, for the mods' machines (a pack's recipes for Create's crushing wheels):
 * the packs as they are, for they were written for this version. Horizon reads the same packs for its own part.
 */
final class WorldPacks121 {
    private WorldPacks121() {}

    /** The recipes without any world's. */
    private static List<RecipeHolder<?>> own;

    /** The packs at `paths` (a line each, the lowest first) are the open world's; how many recipes they have. */
    static int open(String paths) {
        var manager = Server121.data().getRecipeManager();
        if (own == null) {
            if (paths.isEmpty()) return 0;
            own = List.copyOf(manager.getRecipes());
        }
        var all = new LinkedHashMap<ResourceLocation, RecipeHolder<?>>();
        for (var holder : own) all.put(holder.id(), holder);
        int read = 0;
        for (String path : paths.split("\n")) {
            if (path.isEmpty()) continue;
            var at = Path.of(path);
            try {
                if (Files.isDirectory(at)) {
                    read += read(at, all);
                } else {
                    try (FileSystem zip = FileSystems.newFileSystem(at)) {
                        read += read(zip.getPath("/"), all);
                    }
                }
            } catch (IOException | RuntimeException e) {
                System.out.println("WorldPacks121: " + at.getFileName() + " can't be read: " + e);
            }
        }
        manager.replaceRecipes(new ArrayList<>(all.values()));
        return read;
    }

    private static int read(Path pack, LinkedHashMap<ResourceLocation, RecipeHolder<?>> all) throws IOException {
        var data = pack.resolve("data");
        if (!Files.isDirectory(data)) return 0;
        var ops = Server121.registries().createSerializationContext(JsonOps.INSTANCE);
        int read = 0;
        List<Path> namespaces;
        try (var list = Files.list(data)) {
            namespaces = list.sorted().toList();
        }
        for (var namespace : namespaces) {
            var folder = namespace.resolve("recipe");
            if (!Files.isDirectory(folder)) continue;
            List<Path> files;
            try (var walk = Files.walk(folder)) {
                files = walk.filter(f -> f.toString().endsWith(".json")).sorted().toList();
            }
            for (var file : files) {
                String name = folder.relativize(file).toString().replace('\\', '/');
                var id = ResourceLocation.tryBuild(namespace.getFileName().toString().replace("/", ""), name.substring(0, name.length() - 5));
                if (id == null) continue;
                try {
                    var recipe = Recipe.CODEC.parse(ops, JsonParser.parseString(Files.readString(file))).getOrThrow();
                    all.put(id, new RecipeHolder<>(id, recipe));
                    read++;
                } catch (IOException | RuntimeException e) {
                    System.out.println("WorldPacks121: recipe " + id + " can't be read: " + e.getMessage());
                }
            }
        }
        return read;
    }
}
