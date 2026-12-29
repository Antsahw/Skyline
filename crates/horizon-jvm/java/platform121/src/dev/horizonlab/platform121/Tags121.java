package dev.horizonlab.platform121;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.validation.DirectoryValidator;

/**
 * The block and item tags as a 1.21.1 server's data makes them, without a server or a world: the
 * data packs a server opens (vanilla's, and every Fabric mod's own data through Fabric API's pack
 * source), read with vanilla's TagLoader, which resolves tags that name tags. Experimental
 * feature packs stay out, as in a new world.
 */
final class Tags121 {
    private Tags121() {}

    record Loaded(Map<ResourceLocation, Collection<ResourceLocation>> blocks, Map<ResourceLocation, Collection<ResourceLocation>> items) {}

    static Loaded load() {
        try (MultiPackResourceManager resources = dataPacks()) {
            return new Loaded(
                    load(resources, BuiltInRegistries.BLOCK, Registries.tagsDirPath(Registries.BLOCK)),
                    load(resources, BuiltInRegistries.ITEM, Registries.tagsDirPath(Registries.ITEM)));
        }
    }

    /** Vanilla's and the mods' data packs, as a new world selects them. */
    static MultiPackResourceManager dataPacks() {
        List<RepositorySource> sources = new ArrayList<>();
        // 1.21 checks the packs' folders with a DirectoryValidator: nothing is held back here.
        sources.add(new ServerPacksSource(new DirectoryValidator(path -> false)));
        RepositorySource mods = Loader121.get().modPacks(PackType.SERVER_DATA);
        if (mods != null) sources.add(mods);
        if (mods != null) sources.addAll(AddedPacks121.server());
        AddedPacks121.fill(new PackRepository(sources.toArray(new RepositorySource[0])));
        PackRepository repository = new PackRepository(sources.toArray(new RepositorySource[0]));
        repository.reload();
        List<String> selected = new ArrayList<>();
        for (Pack pack : repository.getAvailablePacks()) {
            // As a new world starts: one a mod only offers is off until someone picks it.
            if (pack.getRequestedFeatures().isSubsetOf(net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS)
                    && Loader121.get().startsOn(pack)) selected.add(pack.getId());
        }
        // They are listed by name: vanilla's goes under the others, or it hides what they change of it.
        if (selected.remove("vanilla")) selected.add(0, "vanilla");
        repository.setSelected(selected);
        List<PackResources> packs = repository.openAllSelected();
        return new MultiPackResourceManager(PackType.SERVER_DATA, packs);
    }

    private static <T> Map<ResourceLocation, Collection<ResourceLocation>> load(MultiPackResourceManager resources, Registry<T> registry, String dir) {
        TagLoader<ResourceLocation> loader = new TagLoader<>(id -> registry.containsKey(id) ? Optional.of(id) : Optional.empty(), dir);
        return loader.loadAndBuild(resources);
    }

}
