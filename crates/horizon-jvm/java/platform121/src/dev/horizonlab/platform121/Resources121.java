package dev.horizonlab.platform121;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.resources.ClientPackSource;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.util.Unit;
import net.minecraft.world.level.validation.DirectoryValidator;

/**
 * The headless client's resources: vanilla's client assets and the mods' own packs, as a client
 * selects them, in a resource manager the mods' client reload listeners (Fabric's
 * {@code ResourceManagerHelper.registerReloadListener}) run over, as a client's first reload runs
 * them. A mod that keeps client data in code (Tech Reborn's screen themes) has it after this.
 */
final class Resources121 {
    private Resources121() {}

    private static ReloadableResourceManager manager;

    /** Made on first use: the manager, its packs reloaded and the mods' listeners run. */
    static synchronized ReloadableResourceManager manager() {
        if (manager != null) return manager;
        // A loader whose client has loaded (NeoForge's): its resources, reloaded with its mods' listeners.
        var loaded = Loader121.get().clientResources();
        if (loaded != null) {
            ((dev.horizonlab.platform121.mixin.MinecraftAccess) Screens121.minecraft()).horizon$setResourceManager(loaded);
            manager = loaded;
            return loaded;
        }
        List<RepositorySource> sources = new ArrayList<>();
        sources.add(new ClientPackSource(java.nio.file.Path.of("assets-index-unused"), new DirectoryValidator(path -> false)));
        RepositorySource mods = Loader121.get().modPacks(PackType.CLIENT_RESOURCES);
        if (mods != null) sources.add(mods);
        PackRepository repository = new PackRepository(sources.toArray(new RepositorySource[0]));
        repository.reload();
        List<String> selected = new ArrayList<>();
        for (Pack pack : repository.getAvailablePacks()) {
            if (!pack.getId().equals("programmer_art") && !pack.getId().equals("high_contrast")) selected.add(pack.getId());
        }
        repository.setSelected(selected);
        List<PackResources> packs = repository.openAllSelected();
        var resources = new ReloadableResourceManager(PackType.CLIENT_RESOURCES);
        int listeners = 0;
        for (PreparableReloadListener listener : Loader121.get().clientReloadListeners()) {
            resources.registerReloadListener(listener);
            listeners++;
        }
        try {
            var executor = net.minecraft.Util.backgroundExecutor();
            var reload = resources.createReload(executor, executor, CompletableFuture.completedFuture(Unit.INSTANCE), packs);
            reload.done().join();
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Resources121: the mods' client resources didn't reload: " + e);
            for (StackTraceElement at : e.getStackTrace()) {
                System.out.println("    at " + at);
                if (at.getClassName().startsWith("dev.horizonlab")) break;
            }
        }
        System.out.println("Resources121: " + packs.size() + " client pack(s), " + listeners + " mod reload listener(s)");
        var client = Screens121.minecraft();
        ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setResourceManager(resources);
        manager = resources;
        return resources;
    }
}
