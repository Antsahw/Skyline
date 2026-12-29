package dev.horizonlab.platform121;

import java.util.stream.Stream;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;

/**
 * 1.21.1's registries as one lookup without a server: the built-in ones (blocks, items, data
 * component types...) and vanilla's dynamic ones (enchantments, damage types, biomes...) from the
 * code that makes them. Creative tabs and data codecs ask for this; a mod's dynamic entries (its
 * data files) are not in it until a world loads.
 */
final class Registries121 {
    private Registries121() {}

    private static HolderLookup.Provider provider;

    static HolderLookup.Provider provider() {
        // The server's, once there is one: with the mods' own registries (Moonlight's soft fluids, in a jar).
        var server = Server121.made();
        return server != null ? server : withoutServer();
    }

    private static synchronized HolderLookup.Provider withoutServer() {
        if (provider == null) provider = make();
        return provider;
    }

    /**
     * The registries the data makes, before any world: from vanilla's own code, which can't do it when a mod
     * added a registry there (Fabric's DynamicRegistries): then as a world loads them, from the packs.
     */
    static HolderLookup.Provider vanilla() {
        try {
            return VanillaRegistries.createLookup();
        } catch (IllegalStateException e) {
            var layers = net.minecraft.server.RegistryLayer.createRegistryAccess();
            try (var packs = Tags121.dataPacks()) {
                var loaded = net.minecraft.resources.RegistryDataLoader.load(packs,
                        layers.getAccessForLoading(net.minecraft.server.RegistryLayer.WORLDGEN),
                        net.minecraft.resources.RegistryDataLoader.WORLDGEN_REGISTRIES);
                return layers.replaceFrom(net.minecraft.server.RegistryLayer.WORLDGEN, loaded).compositeAccess();
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static HolderLookup.Provider make() {
        HolderLookup.Provider dynamic = vanilla();
        Stream<HolderLookup.RegistryLookup<?>> builtIn = BuiltInRegistries.REGISTRY.stream()
                .map(registry -> (HolderLookup.RegistryLookup<?>) ((Registry) registry).asLookup());
        // VanillaRegistries' lookup holds the static registries too (loot condition types...): the
        // built-in ones win, so a holder is the one the game's own code made.
        Stream<HolderLookup.RegistryLookup<?>> dynamics = dynamic.listRegistries()
                .filter(key -> !BuiltInRegistries.REGISTRY.containsKey(key.location()))
                .map(key -> (HolderLookup.RegistryLookup<?>) dynamic.lookupOrThrow((net.minecraft.resources.ResourceKey) key));
        return HolderLookup.Provider.create(Stream.concat(builtIn, dynamics));
    }
}
