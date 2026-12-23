package dev.horizonlab.platform121;

import dev.horizonlab.platform121.mixin.MinecraftServerAccess;
import java.lang.reflect.Constructor;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.packs.resources.MultiPackResourceManager;

/**
 * The server a mirror level has (docs/java-bridge-121.md, M2): made without its constructor, with
 * the registries as vanilla's WorldLoader makes them (the built-in ones, then the data packs'
 * worldgen and dimensions: vanilla's and the mods') and the reloadable data (recipes, loot,
 * tags bound into the registries, advancements, functions). Nothing runs on it: Horizon has
 * the world, this holds what mods' code asks a server for.
 */
final class Server121 {
    private Server121() {}

    private static DedicatedServer server;
    private static LayeredRegistryAccess<RegistryLayer> layers;
    private static ReloadableServerResources data;
    private static MultiPackResourceManager packs;
    static net.minecraft.world.level.storage.PrimaryLevelData worldData;

    private static boolean started;

    /**
     * Fires a Fabric event: a listener that throws (one that wants a chunk source or a save
     * folder this server has not got yet) is said and left, so a mod's setup cannot stop the world.
     */
    static void fire(String what, Runnable event) {
        try {
            event.run();
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: a listener of " + what + " failed: " + e);
        }
    }

    /** A level of the server loaded: Fabric's world load event, then (once) the server started. */
    static void levelLoaded(net.minecraft.server.level.ServerLevel level) {
        fire("world load", () -> Loader121.get().levelLoaded(server, level));
        if (!started) {
            started = true;
            fire("server started", () -> Loader121.get().serverStarted(server));
            registerScreenCommands();
        }
    }

    /**
     * Mod Menu has no key bound by default and nothing else opens it here: `/modmenu` opens its
     * screen for the player (Cloth Config's screens open from the buttons in it), when it is among the mods.
     */
    private static void registerScreenCommands() {
        try {
            Class<?> mods = Class.forName("com.terraformersmc.modmenu.gui.ModsScreen");
            var constructor = mods.getConstructor(net.minecraft.client.gui.screens.Screen.class);
            server.getCommands().getDispatcher().register(
                    com.mojang.brigadier.builder.LiteralArgumentBuilder.<net.minecraft.commands.CommandSourceStack>literal("modmenu")
                            .executes(context -> {
                                var player = context.getSource().getPlayer();
                                if (player == null) return 0;
                                try {
                                    Screens121.clientFor(player);
                                    Screens121.setFree((net.minecraft.client.gui.screens.Screen) constructor.newInstance(
                                            (net.minecraft.client.gui.screens.Screen) null));
                                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                                    System.err.println("Server121: Mod Menu's screen can't be made: " + e);
                                    return 0;
                                } finally {
                                    Screens121.clientFor(null);
                                }
                                return 1;
                            }));
        } catch (ReflectiveOperationException | LinkageError e) {
            // Mod Menu isn't among the mods.
        }
    }

    static synchronized DedicatedServer server() {
        if (server == null) setUp();
        return server;
    }

    static RegistryAccess.Frozen registries() {
        server();
        return layers.compositeAccess();
    }

    static ReloadableServerResources data() {
        server();
        return data;
    }

    private static void setUp() {
        packs = Tags121.dataPacks();
        var access = Mirror121.make(DedicatedServer.class);
        layers = RegistryLayer.createRegistryAccess();
        var worldgen = net.minecraft.resources.RegistryDataLoader.load(packs,
                layers.getAccessForLoading(RegistryLayer.WORLDGEN), worldgenRegistries());
        layers = layers.replaceFrom(RegistryLayer.WORLDGEN, worldgen);
        var dimensions = net.minecraft.resources.RegistryDataLoader.load(packs,
                layers.getAccessForLoading(RegistryLayer.DIMENSIONS), net.minecraft.resources.RegistryDataLoader.DIMENSION_REGISTRIES);
        layers = layers.replaceFrom(RegistryLayer.DIMENSIONS, dimensions);
        try {
            data = ReloadableServerResources.loadResources(packs, layers, net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS,
                    net.minecraft.commands.Commands.CommandSelection.DEDICATED, 2,
                    net.minecraft.Util.backgroundExecutor(), Runnable::run).get();
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("the data packs didn't load", e);
        }
        data.updateRegistryTags();
        var serverAccess = (MinecraftServerAccess) access;
        serverAccess.horizon$setRegistries(layers);
        setResources(access, resources());
        worldData = new net.minecraft.world.level.storage.PrimaryLevelData(
                new net.minecraft.world.level.LevelSettings("Horizon", net.minecraft.world.level.GameType.SURVIVAL, false,
                        net.minecraft.world.Difficulty.NORMAL, true, new net.minecraft.world.level.GameRules(),
                        net.minecraft.world.level.WorldDataConfiguration.DEFAULT),
                new net.minecraft.world.level.levelgen.WorldOptions(0L, true, false),
                net.minecraft.world.level.storage.PrimaryLevelData.SpecialWorldProperty.NONE,
                com.mojang.serialization.Lifecycle.stable());
        serverAccess.horizon$setWorldData(worldData);
        serverAccess.horizon$setScoreboard(new net.minecraft.server.ServerScoreboard(access));
        // Its world's storage, the mirror's (a mod asks the world's name, or its folder).
        try {
            for (var field : net.minecraft.server.MinecraftServer.class.getDeclaredFields()) {
                if (field.getType() != net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class) continue;
                var unsafe = Mirror121.unsafe();
                unsafe.putObject(access, unsafe.objectFieldOffset(field), Worldgen121.storage());
            }
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Server121: the server's storage wasn't set: " + e);
        }
        // Its tick rate (a level asks its server's: Create's kinetic blocks read their speed
        // through it, and drew nothing without).
        try {
            for (var field : net.minecraft.server.MinecraftServer.class.getDeclaredFields()) {
                if (field.getType() != net.minecraft.server.ServerTickRateManager.class) continue;
                var unsafe = Mirror121.unsafe();
                unsafe.putObject(access, unsafe.objectFieldOffset(field),
                        new net.minecraft.server.ServerTickRateManager(access));
            }
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Server121: the server's tick rate wasn't set: " + e);
        }
        // A dedicated server's properties, as a server.properties of defaults (mods read them
        // when the server has started: its view distance, whether it is online).
        try {
            for (var field : DedicatedServer.class.getDeclaredFields()) {
                if (field.getType() != net.minecraft.server.dedicated.DedicatedServerSettings.class) continue;
                var file = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "horizon-server.properties");
                try {
                    if (!java.nio.file.Files.exists(file)) java.nio.file.Files.writeString(file, "");
                } catch (java.io.IOException e) {
                    // read as defaults all the same
                }
                var settings = new net.minecraft.server.dedicated.DedicatedServerSettings(file);
                var unsafe = Mirror121.unsafe();
                unsafe.putObject(access, unsafe.objectFieldOffset(field), settings);
            }
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Server121: the server's properties weren't made: " + e);
        }
        serverAccess.horizon$setLevels(Mirror121.serverLevels());
        var list = Mirror121.make(net.minecraft.server.dedicated.DedicatedPlayerList.class);
        var listAccess = (dev.horizonlab.platform121.mixin.PlayerListAccess) list;
        listAccess.horizon$setServer(access);
        var players = new java.util.concurrent.CopyOnWriteArrayList<net.minecraft.server.level.ServerPlayer>();
        listAccess.horizon$setPlayers(players);
        // A loader's own view of them (NeoForge's getPlayers reads its playersView): the same list.
        for (var field : net.minecraft.server.players.PlayerList.class.getDeclaredFields()) {
            if (field.getType() == java.util.List.class && !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                try {
                    field.setAccessible(true);
                    if (field.get(list) == null) field.set(list, players);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    System.out.println("[horizon-platform121] the player list's " + field.getName() + " can't be set: " + e);
                }
            }
        }
        listAccess.horizon$setPlayersByUUID(new java.util.concurrent.ConcurrentHashMap<>());
        access.setPlayerList(list);
        server = access;
        fire("server starting", () -> Loader121.get().serverStarting(server));
    }

    /**
     * Vanilla's worldgen registries and the mods' own: a mod registers a data-driven registry
     * through Fabric API's DynamicRegistries after the game's list is made, so they are added
     * here (found by reflection: Fabric's class, not part of the platform's compile classpath).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static java.util.List<net.minecraft.resources.RegistryDataLoader.RegistryData<?>> worldgenRegistries() {
        var all = new java.util.ArrayList<net.minecraft.resources.RegistryDataLoader.RegistryData<?>>(
                net.minecraft.resources.RegistryDataLoader.WORLDGEN_REGISTRIES);
        var keys = new java.util.HashSet<Object>();
        for (var data : all) keys.add(keyOf(data));
        for (var data : Loader121.get().modWorldgenRegistries()) if (keys.add(keyOf(data))) all.add(data);
        return all;
    }

    /** A RegistryData's key (its record's first component: names are the runtime's). */
    private static Object keyOf(Object data) {
        try {
            return data.getClass().getRecordComponents()[0].getAccessor().invoke(data);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The server's reloadable resources field, found by its type (a private record: its names
     * are the runtime's, not Mojang's): written without a constructor, as the rest.
     */
    private static void setResources(MinecraftServer server, Object resources) {
        for (var field : MinecraftServer.class.getDeclaredFields()) {
            if (field.getType() == resources.getClass()) {
                try {
                    var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                    f.setAccessible(true);
                    var unsafe = (sun.misc.Unsafe) f.get(null);
                    unsafe.putObject(server, unsafe.objectFieldOffset(field), resources);
                    return;
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        throw new IllegalStateException("no reloadable resources field in MinecraftServer");
    }

    /** MinecraftServer.ReloadableResources(resourceManager, managers): a private record. */
    private static Object resources() {
        try {
            for (Class<?> nested : MinecraftServer.class.getDeclaredClasses()) {
                if (nested.isRecord() && nested.getRecordComponents().length == 2
                        && nested.getRecordComponents()[0].getType().isAssignableFrom(packs.getClass())) {
                    Constructor<?> constructor = nested.getDeclaredConstructors()[0];
                    constructor.setAccessible(true);
                    return constructor.newInstance(packs, data);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("no MinecraftServer.ReloadableResources");
    }
}
