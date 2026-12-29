package dev.horizonlab.platform121;

import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;

/**
 * What the mods make in code rather than ship in their jars: the packs they hand the game as it runs (ARRP's, and Moonlight's,
 * which Every Compat, Supplementaries and Amendments fill with blocks for the other mods there are).
 */
final class Made121 {
    private Made121() {}

    private static final String[] ASSETS = {"blockstates", "models", "textures", "items", "lang", "particles"};
    private static final String[] DATA = {"recipe", "recipes", "loot_table", "loot_tables", "advancement", "advancements", "tags"};

    /**
     * Written into `dir` as `<owner>/assets/<ns>/...` and `<owner>/data/<ns>/...`: {json} `{owner: files}`. The owner is the
     * namespace, or for what goes among vanilla's (tags) the namespace the pack names itself by. A pack that is vanilla's, a
     * loader's or a mod's own files is the jar's, and left out.
     */
    static String write(String dir) {
        var out = new com.google.gson.JsonObject();
        var root = Path.of(dir);
        try {
            Resources121.manager().listPacks().toList().forEach(pack -> of(pack, PackType.CLIENT_RESOURCES, ASSETS, root, out));
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Made121: " + "the mods' made assets can't be read: " + e);
        }
        try (var resources = Tags121.dataPacks()) {
            // (They are filled as a world's data loads.)
            Server121.data();
            resources.listPacks().toList().forEach(pack -> of(pack, PackType.SERVER_DATA, DATA, root, out));
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Made121: " + "the mods' made data can't be read: " + e);
        }
        return out.toString();
    }

    private static void of(PackResources pack, PackType type, String[] folders, Path root, com.google.gson.JsonObject out) {
        String kind = pack.getClass().getName();
        if (System.getenv("HORIZON_SCREEN_DUMP") != null) System.out.println("Made121: " + type + " " + pack.packId() + " " + kind);
        for (String files : new String[] {"net.minecraft.", "net.fabricmc.", "net.neoforged.", "net.minecraftforge."}) {
            if (kind.startsWith(files)) return;
        }
        String name = pack.packId();
        String own = name.contains(":") ? name.substring(0, name.indexOf(':')) : name;
        for (String ns : pack.getNamespaces(type)) {
            // (Shared by all mods, as vanilla's: the conventional tags.)
            boolean vanilla = java.util.Set.of("minecraft", "c", "forge", "neoforge", "fabric").contains(ns);
            if (vanilla && type == PackType.CLIENT_RESOURCES) continue;
            String owner = vanilla ? own : ns;
            if (!owner.matches("[a-z0-9_][a-z0-9_.-]*")) continue;
            int[] written = {0};
            for (String folder : folders) {
                if (vanilla && !"tags".equals(folder)) continue;
                try {
                    pack.listResources(type, ns, folder, (location, supplier) -> {
                        var to = root.resolve(owner).resolve(type.getDirectory()).resolve(location.getNamespace()).resolve(location.getPath());
                        if (!to.normalize().startsWith(root) || Files.exists(to)) return;
                        try (var in = supplier.get()) {
                            Files.createDirectories(to.getParent());
                            Files.write(to, in.readAllBytes());
                            written[0]++;
                        } catch (java.io.IOException | RuntimeException e) {
                            System.out.println("Made121: " + "a made pack's " + location + " can't be read: " + e);
                        }
                    });
                } catch (RuntimeException | LinkageError e) {
                    System.out.println("Made121: " + "the made pack " + name + " can't list its " + folder + ": " + e);
                }
            }
            if (written[0] > 0) out.addProperty(owner, (out.has(owner) ? out.get(owner).getAsInt() : 0) + written[0]);
        }
    }
}
