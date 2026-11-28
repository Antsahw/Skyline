package dev.horizonlab.platform121;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.io.Reader;
import java.util.Map;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * What the 1.21.1 mods add to loot tables in code (Fabric's {@code LootTableEvents.MODIFY}).
 * Fabric applies those as a server loads its data, so each table's pools in the runtime are its
 * file's and then the mods'; the pools a table has beyond its file's are what the mods added,
 * written as data (1.21.1's JSON) for Horizon to add when it loads the table.
 */
final class Loot121 {
    private Loot121() {}

    /** {table id: [the pools the mods added]}, for every table they grew. */
    static String added() {
        var registries = Server121.registries();
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        var holder = Server121.data().fullRegistries();
        JsonObject out = new JsonObject();
        Map<ResourceLocation, net.minecraft.server.packs.resources.Resource> files =
                Tags121.dataPacks().listResources("loot_table", rl -> rl.getPath().endsWith(".json"));
        for (var file : files.entrySet()) {
            String path = file.getKey().getPath();
            var id = ResourceLocation.fromNamespaceAndPath(file.getKey().getNamespace(),
                    path.substring("loot_table/".length(), path.length() - ".json".length()));
            try {
                LootTable loaded = holder.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
                if (loaded == LootTable.EMPTY) continue;
                JsonArray own;
                try (Reader reader = file.getValue().openAsReader()) {
                    own = pools(JsonParser.parseReader(reader));
                }
                JsonArray now = pools(LootTable.DIRECT_CODEC.encodeStart(ops, loaded).getOrThrow());
                if (now.size() <= own.size()) continue;
                JsonArray extra = new JsonArray();
                for (int i = own.size(); i < now.size(); i++) extra.add(now.get(i));
                out.add(id.toString(), extra);
            } catch (Exception e) {
                // a table that can't be read both ways has nothing to compare
            }
        }
        return out.toString();
    }

    private static JsonArray pools(JsonElement table) {
        if (table instanceof JsonObject o && o.get("pools") instanceof JsonArray pools) return pools;
        return new JsonArray();
    }
}
