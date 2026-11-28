package dev.horizonlab.bridge.r121;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;

import dev.horizonlab.bridge.remote.Host;

/**
 * The 1.21.1 client mods' code reaches, without a window (the start of what the 26.3 bridge's
 * HorizonClient is): a {@code Minecraft} made without its constructor (which would open the
 * window and start the game), set as {@code Minecraft.getInstance()}, in the order vanilla's
 * constructor fills it: the game folder and the player ({@link #make}, before Fabric's
 * entrypoints), then real {@code Options} ({@link #options}, after the client entrypoints:
 * mods register key mappings at start and Fabric API refuses them once Options exist).
 * Whatever else a mod's client start needs is found by the boot report and added here as the
 * phases go.
 */
final class Headless121 {
    private Headless121() {}

    /** Makes the client; returns what failed, or {@code null}. */
    static String make(Names121 n, ClassLoader game, Path gameDir) {
        try {
            Class<?> minecraftClass = n.cls("net.minecraft.client.Minecraft", game);
            Object minecraft = allocate(minecraftClass);
            n.field(minecraftClass, "instance").set(null, minecraft);
            File dir = gameDir.toFile();
            set(n, minecraftClass, minecraft, "gameDirectory", dir);
            // Its event loop's task queue (BlockableEventLoop's constructor makes it): mods
            // hand tasks to the client thread with execute(). They wait there until the
            // client ticks (a later phase runs them).
            set(n, minecraftClass, minecraft, "pendingRunnables", new java.util.concurrent.ConcurrentLinkedQueue<Runnable>());
            set(n, minecraftClass, minecraft, "name", "Client");
            // An offline player, as a launcher passes one: name, UUID, token, xuid, client id, type.
            Class<?> userClass = n.cls("net.minecraft.client.User", game);
            Class<?> typeClass = n.cls("net.minecraft.client.User$Type", game);
            Object legacy = n.callStatic(typeClass, "byName", "legacy");
            Object user = userClass.getConstructor(String.class, java.util.UUID.class, String.class, java.util.Optional.class, java.util.Optional.class, typeClass)
                    .newInstance("Horizon", java.util.UUID.fromString("00000000-0000-0000-0000-000000000000"), "0", java.util.Optional.empty(), java.util.Optional.empty(), legacy);
            set(n, minecraftClass, minecraft, "user", user);
            // The resource packs, as vanilla's constructor lists them: the built-in pack, the
            // servers' downloaded packs, the resourcepacks/ folder. Mods add sources of their
            // own at start (Simple Voice Chat, Moonlight), through Mixins on this object.
            Path packs = gameDir.resolve("resourcepacks");
            java.nio.file.Files.createDirectories(packs);
            set(n, minecraftClass, minecraft, "resourcePackDirectory", packs);
            // 1.21 checks the packs' folders with a DirectoryValidator (Minecraft.directoryValidator):
            // vanilla's forbids symbolic links the player has not allowed; here nothing is held back.
            Object validator = n.construct(n.cls("net.minecraft.world.level.validation.DirectoryValidator", game),
                    (java.nio.file.PathMatcher) p -> false);
            set(n, minecraftClass, minecraft, "directoryValidator", validator);
            Object clientSource = n.construct(n.cls("net.minecraft.client.resources.ClientPackSource", game), gameDir.resolve("assets"), validator);
            // The servers' downloaded packs (1.21 moved the class to ...resources.server and
            // gave it the user data of the launch); built when it can be, else the client has none.
            Object downloaded = null;
            try {
                Class<?> userData = n.cls("net.minecraft.client.main.GameConfig$UserData", game);
                // Authlib's PropertyMap (a game library, not on this class's own path): reflection.
                Class<?> props = Class.forName("com.mojang.authlib.properties.PropertyMap", true, game);
                Object data = n.construct(userData, user, props.getConstructor().newInstance(),
                        props.getConstructor().newInstance(), java.net.Proxy.NO_PROXY);
                downloaded = n.construct(n.cls("net.minecraft.client.resources.server.DownloadedPackSource", game),
                        minecraft, dir.toPath().resolve("server-resource-packs"), data);
                set(n, minecraftClass, minecraft, "downloadedPackSource", downloaded);
            } catch (Throwable e) {
                Host.log("headless client: no downloaded-pack source: " + Boot121.root(e));
            }
            Class<?> packType = n.cls("net.minecraft.server.packs.PackType", game);
            Class<?> packSource = n.cls("net.minecraft.server.packs.repository.PackSource", game);
            Object folder = n.construct(n.cls("net.minecraft.server.packs.repository.FolderRepositorySource", game), packs,
                    n.getStatic(packType, "CLIENT_RESOURCES"), n.getStatic(packSource, "DEFAULT"), validator);
            Class<?> repositorySource = n.cls("net.minecraft.server.packs.repository.RepositorySource", game);
            int count = downloaded == null ? 2 : 3;
            Object sources = java.lang.reflect.Array.newInstance(repositorySource, count);
            java.lang.reflect.Array.set(sources, 0, clientSource);
            if (downloaded != null) java.lang.reflect.Array.set(sources, 1, n.call(downloaded, "createRepositorySource"));
            java.lang.reflect.Array.set(sources, count - 1, folder);
            Object repository = n.construct(n.cls("net.minecraft.server.packs.repository.PackRepository", game), sources);
            set(n, minecraftClass, minecraft, "resourcePackRepository", repository);
            // The client's resource manager, empty: mods register reload listeners on it at
            // start (Jade's), which would otherwise fail their whole client entrypoint.
            // Nothing reloads it; the client's resources are read elsewhere (Models121).
            Object manager = n.construct(n.cls("net.minecraft.server.packs.resources.ReloadableResourceManager", game),
                    n.getStatic(packType, "CLIENT_RESOURCES"));
            set(n, minecraftClass, minecraft, "resourceManager", manager);
            return null;
        } catch (Throwable e) {
            return Boot121.root(e);
        }
    }

    /** The client's Options, once the client entrypoints ran; returns what failed, or {@code null}. */
    static String options(Names121 n, ClassLoader game, Path gameDir) {
        try {
            Class<?> minecraftClass = n.cls("net.minecraft.client.Minecraft", game);
            Object minecraft = n.getStatic(minecraftClass, "instance");
            Class<?> optionsClass = n.cls("net.minecraft.client.Options", game);
            Object options = optionsClass.getConstructor(minecraftClass, File.class).newInstance(minecraft, gameDir.toFile());
            set(n, minecraftClass, minecraft, "options", options);
            return null;
        } catch (Throwable e) {
            return Boot121.root(e);
        }
    }

    private static void set(Names121 n, Class<?> type, Object target, String field, Object value) throws ReflectiveOperationException {
        Field f = n.field(type, field);
        f.set(target, value);
    }

    /** An object of {@code type} without running a constructor (sun.misc.Unsafe, jdk.unsupported). */
    static Object allocate(Class<?> type) throws ReflectiveOperationException {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Method allocateInstance = unsafeClass.getMethod("allocateInstance", Class.class);
        return allocateInstance.invoke(theUnsafe.get(null), type);
    }
}
