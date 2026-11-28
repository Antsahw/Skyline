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

    static synchronized HolderLookup.Provider provider() {
        if (provider == null) provider = make();
        return provider;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static HolderLookup.Provider make() {
        HolderLookup.Provider dynamic = VanillaRegistries.createLookup();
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
