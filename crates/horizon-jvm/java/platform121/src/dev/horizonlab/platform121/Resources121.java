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
        Gl121.here();
        // A loader whose client has loaded (NeoForge's): its resources, reloaded with its mods' listeners.
        var loaded = Loader121.get().clientResources();
        if (loaded != null) {
            ((dev.horizonlab.platform121.mixin.MinecraftAccess) Screens121.minecraft()).horizon$setResourceManager(loaded);
            manager = loaded;
            return loaded;
        }
        var starting = Screens121.minecraft();
        // What a mod's listener asks the client for as it reloads (FrozenLib's capes register their textures).
        if (starting.getTextureManager() == null) {
            ((dev.horizonlab.platform121.mixin.MinecraftAccess) starting)
                    .horizon$setTextureManager(Mirror121.make(net.minecraft.client.renderer.texture.TextureManager.class));
        }
        Constructed121.clientBegins(starting);
        List<RepositorySource> sources = new ArrayList<>();
        sources.add(new ClientPackSource(java.nio.file.Path.of("assets-index-unused"), new DirectoryValidator(path -> false)));
        RepositorySource mods = Loader121.get().modPacks(PackType.CLIENT_RESOURCES);
        if (mods != null) sources.add(mods);
        sources.addAll(AddedPacks121.client());
        PackRepository repository = new PackRepository(sources.toArray(new RepositorySource[0]));
        repository.reload();
        List<String> selected = new ArrayList<>();
        for (Pack pack : repository.getAvailablePacks()) {
            // As a client starts out: a pack a mod only offers (Reborn Core's dark screens) is not on.
            if (Loader121.get().startsOn(pack)) selected.add(pack.getId());
        }
        // They are listed by name: vanilla's goes under the others, or it hides what they change of it.
        if (selected.remove("vanilla")) selected.add(0, "vanilla");
        repository.setSelected(selected);
        List<PackResources> packs = repository.openAllSelected();
        var resources = new ReloadableResourceManager(PackType.CLIENT_RESOURCES);
        int listeners = 0;
        for (PreparableReloadListener listener : Loader121.get().clientReloadListeners()) {
            resources.registerReloadListener(new Alone(listener));
            listeners++;
        }
        try {
            // All of it here, and known to who asks from within: a mod's listener on another thread may ask for a sprite,
            // whose maker may be what waits here.
            manager = resources;
            java.util.concurrent.Executor executor = Runnable::run;
            var reload = resources.createReload(executor, executor, CompletableFuture.completedFuture(Unit.INSTANCE), packs);
            reload.done().join();
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Resources121: the mods' client resources didn't reload: " + e);
            for (StackTraceElement at : e.getStackTrace()) {
                System.out.println("    at " + at);
                if (at.getClassName().startsWith("dev.horizonlab")) break;
            }
        }
        // The mods' names, which their screens measure before they place them.
        try {
            net.minecraft.locale.Language.inject(net.minecraft.client.resources.language.ClientLanguage.loadFrom(resources, List.of("en_us"), false));
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Resources121: the mods' translations didn't load: " + e);
        }
        System.out.println("Resources121: " + packs.size() + " client pack(s), " + listeners + " mod reload listener(s)");
        var client = Screens121.minecraft();
        ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setResourceManager(resources);
        manager = resources;
        ParticleEngine121.make(client, resources);
        return resources;
    }

    /**
     * A mod's listener whose failure is its own: vanilla gives the whole reload up for one, and every other mod was without
     * what it reads there (Adorn's palettes, for a mod that wants the client's textures).
     */
    private record Alone(PreparableReloadListener mods) implements PreparableReloadListener {
        @Override
        public CompletableFuture<Void> reload(PreparationBarrier barrier, net.minecraft.server.packs.resources.ResourceManager resources,
                net.minecraft.util.profiling.ProfilerFiller preparing, net.minecraft.util.profiling.ProfilerFiller applying,
                java.util.concurrent.Executor background, java.util.concurrent.Executor game) {
            var waited = new java.util.concurrent.atomic.AtomicBoolean();
            var watched = new PreparationBarrier() {
                @Override
                public <T> CompletableFuture<T> wait(T prepared) {
                    waited.set(true);
                    return barrier.wait(prepared);
                }
            };
            CompletableFuture<Void> its;
            try {
                its = mods.reload(watched, resources, preparing, applying, background, game);
            } catch (RuntimeException | LinkageError e) {
                its = CompletableFuture.failedFuture(e);
            }
            return its.handle((done, e) -> {
                if (e != null) {
                    var why = e.getCause() == null ? e : e.getCause();
                    System.out.println("Resources121: " + mods.getName() + " didn't load a mod's client resources: " + why);
                    if (why.getStackTrace().length > 0) System.out.println("    at " + why.getStackTrace()[0]);
                }
                return null;
                // The others wait for each to have prepared.
            }).thenCompose(done -> waited.get() ? CompletableFuture.<Void>completedFuture(null) : barrier.<Void>wait(null));
        }

        @Override
        public String getName() {
            return mods.getName();
        }
    }
}
