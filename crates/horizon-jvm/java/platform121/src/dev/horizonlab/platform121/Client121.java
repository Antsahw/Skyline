package dev.horizonlab.platform121;

import com.google.gson.JsonObject;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.HitResult;

/**
 * The client a player's game would have, for the mods' client half (as 1.20.1's Hud120 does): a
 * client level reading the mirror's, the player standing in it with what they wear and hold, what
 * their crosshair is on, the camera at their eyes. Once a tick for each player the mods' client
 * tick runs in it ({@link #tick}), then their HUD layers ({@link Hud121}) and what they draw in
 * the world ({@link World121}): goggles, placement outlines, selections.
 *
 * <p>What the client half does to the world is dropped, as a client's prediction is
 * ({@link Mirror121#clientHalf}); the payloads it sends its server half go out.
 */
public final class Client121 {
    private Client121() {}

    private static final Map<ServerLevel, ClientLevel> LEVELS = new IdentityHashMap<>();
    private static final Map<Level, ServerLevel> SERVERS = java.util.Collections.synchronizedMap(new IdentityHashMap<>());
    /** When each player last had a client tick here (System.nanoTime): their keys were read then. */
    private static final Map<UUID, Long> TICKED = new java.util.concurrent.ConcurrentHashMap<>();
    private static ClientLevel levelBefore;
    private static Entity cameraBefore;
    private static boolean halfBefore;

    /** The mirror level a client level reads, or null for any other level. */
    public static ServerLevel serverFor(Level level) {
        return level instanceof ClientLevel ? SERVERS.get(level) : null;
    }

    /** The block entity a client level has at `pos`: the client's own copy, one object while it is there. */
    public static BlockEntity blockEntity(ServerLevel server, BlockPos pos) {
        return ClientBlockEntities121.current(server, pos);
    }

    static boolean tickedLately(UUID player) {
        Long at = TICKED.get(player);
        return at != null && System.nanoTime() - at < 500_000_000L;
    }

    /** Sets a field of `on` declared in `in` by its type: names differ between the loaders' runtimes. */
    static void put(Object on, Class<?> in, Class<?> type, Object value) {
        for (Field f : in.getDeclaredFields()) {
            if (f.getType() != type || Modifier.isStatic(f.getModifiers())) continue;
            var unsafe = Mirror121.unsafe();
            unsafe.putObject(on, unsafe.objectFieldOffset(f), value);
            return;
        }
    }

    /**
     * The client level of `server`'s dimension: made without its constructor (no connection), it
     * answers from the mirror level (LevelMixin, ClientLevelMixin).
     */
    static synchronized ClientLevel level(ServerLevel server) {
        var made = LEVELS.get(server);
        if (made != null) return made;
        var level = Mirror121.make(ClientLevel.class);
        var data = new ClientLevel.ClientLevelData(net.minecraft.world.Difficulty.NORMAL, false, false);
        // (Where a player made anew is put: a free camera's.)
        data.setSpawn(BlockPos.ZERO, 0f);
        put(level, ClientLevel.class, ClientLevel.ClientLevelData.class, data);
        put(level, ClientLevel.class, net.minecraft.world.TickRateManager.class, new net.minecraft.world.TickRateManager());
        put(level, ClientLevel.class, Minecraft.class, Screens121.minecraft());
        put(level, ClientLevel.class, java.util.List.class, new java.util.ArrayList<>());
        var access = (dev.horizonlab.platform121.mixin.LevelAccess) level;
        access.horizon$setClientSide(true);
        access.horizon$setDimension(server.dimension());
        access.horizon$setDimensionType(server.dimensionTypeRegistration());
        access.horizon$setRandom(net.minecraft.util.RandomSource.create());
        access.horizon$setThreadSafeRandom(net.minecraft.util.RandomSource.createThreadSafe());
        access.horizon$setWorldBorder(server.getWorldBorder());
        access.horizon$setLevelData(data);
        access.horizon$setDamageSources(server.damageSources());
        access.horizon$setRegistryAccess(server.registryAccess());
        var chunks = Mirror121.make(net.minecraft.client.multiplayer.ClientChunkCache.class);
        put(chunks, net.minecraft.client.multiplayer.ClientChunkCache.class, ClientLevel.class, level);
        put(level, ClientLevel.class, net.minecraft.client.multiplayer.ClientChunkCache.class, chunks);
        try {
            put(level, ClientLevel.class, net.minecraft.client.renderer.DimensionSpecialEffects.class,
                    net.minecraft.client.renderer.DimensionSpecialEffects.forType(server.dimensionType()));
        } catch (RuntimeException | LinkageError e) {
            Server121.failed("the sky of " + server.dimension().location(), e);
        }
        SERVERS.put(level, server);
        LEVELS.put(server, level);
        // What mods add as a client's level is constructed (YUNG's Cave Biomes' sandstorms).
        Constructed121.run(level, connection, data, server.dimension(), server.dimensionTypeRegistration(), 12, 12,
                (java.util.function.Supplier<net.minecraft.util.profiling.ProfilerFiller>) () -> net.minecraft.util.profiling.InactiveProfiler.INSTANCE,
                false, server.getSeed());
        Loader121.get().clientLevelMade(level);
        return level;
    }

    /** Whether this level is one of these, whose chunks are the server half's. */
    public static boolean isStandIn(ClientLevel level) {
        return SERVERS.containsKey(level);
    }

    private static boolean started;

    /** The client half's start, before anything of it runs. */
    static void started() {
        if (started) return;
        started = true;
        Render121.hollowGui();
        Loader121.get().clientStarted(Screens121.minecraft());
    }

    /** `player`'s client stands in from here to {@link #leave}: `s` is the player as Horizon has them. */
    static void enter(ServerPlayer player, JsonObject s) {
        started();
        var client = Screens121.minecraft();
        var access = (dev.horizonlab.platform121.mixin.MinecraftAccess) client;
        place(player, s);
        var level = level(player.serverLevel());
        level.getLevelData().setGameTime(player.serverLevel().getGameTime());
        level.getLevelData().setDayTime(player.serverLevel().getDayTime());
        var local = Mirror121.clientPlayerLike(player, client.player);
        put(local, Entity.class, Level.class, level);
        put(local, LocalPlayer.class, Minecraft.class, client);
        if (local.input == null) local.input = new net.minecraft.client.player.Input();
        local.input.shiftKeyDown = player.isShiftKeyDown();
        int moving = INPUT.getOrDefault(player.getUUID(), 0);
        local.input.up = (moving & 1) != 0;
        local.input.down = (moving & 2) != 0;
        local.input.left = (moving & 4) != 0;
        local.input.right = (moving & 8) != 0;
        local.input.jumping = (moving & 16) != 0;
        local.input.forwardImpulse = (local.input.up ? 1 : 0) - (local.input.down ? 1 : 0);
        local.input.leftImpulse = (local.input.left ? 1 : 0) - (local.input.right ? 1 : 0);
        carry(local, player, s);
        var players = level.players();
        players.clear();
        players.add(local);
        GameType mode = player.gameMode.getGameModeForPlayer();
        for (Field f : net.minecraft.client.player.AbstractClientPlayer.class.getDeclaredFields()) {
            if (f.getType() != net.minecraft.client.multiplayer.PlayerInfo.class) continue;
            var unsafe = Mirror121.unsafe();
            put(unsafe.getObject(local, unsafe.objectFieldOffset(f)), net.minecraft.client.multiplayer.PlayerInfo.class, GameType.class, mode);
        }
        if (client.gameMode == null) {
            client.gameMode = Mirror121.make(MultiPlayerGameMode.class);
            put(client.gameMode, MultiPlayerGameMode.class, Minecraft.class, client);
            put(client.gameMode, MultiPlayerGameMode.class, BlockPos.class, new BlockPos(-1, -1, -1));
            put(client.gameMode, MultiPlayerGameMode.class, ItemStack.class, ItemStack.EMPTY);
        }
        for (Field f : MultiPlayerGameMode.class.getDeclaredFields()) {
            if (f.getType() != GameType.class || Modifier.isStatic(f.getModifiers())) continue;
            Mirror121.unsafe().putObject(client.gameMode, Mirror121.unsafe().objectFieldOffset(f), mode);
        }
        Render121.client();
        if (client.gameRenderer.getMainCamera() == null) {
            put(client.gameRenderer, net.minecraft.client.renderer.GameRenderer.class, net.minecraft.client.Camera.class,
                    new net.minecraft.client.Camera());
        }
        // What asks the field of view (a mod placing something on the screen over a block).
        put(client.gameRenderer, net.minecraft.client.renderer.GameRenderer.class, Minecraft.class, client);
        overlays(client);
        if (client.gameRenderer.lightTexture() == null) {
            // Asked how the darkness effect dims the light (Jade, every tick): it only looks at the player.
            var light = Mirror121.make(net.minecraft.client.renderer.LightTexture.class);
            put(light, net.minecraft.client.renderer.LightTexture.class, Minecraft.class, client);
            put(light, net.minecraft.client.renderer.LightTexture.class, net.minecraft.client.renderer.GameRenderer.class, client.gameRenderer);
            put(client.gameRenderer, net.minecraft.client.renderer.GameRenderer.class, net.minecraft.client.renderer.LightTexture.class, light);
        }
        access.horizon$setPlayer(local);
        connection(local, level);
        user(local.getGameProfile());
        levelBefore = client.level;
        cameraBefore = client.cameraEntity;
        halfBefore = Mirror121.clientHalf;
        client.level = level;
        client.cameraEntity = AWAY.getOrDefault(player.getUUID(), local);
        entered = player.getUUID();
        Mirror121.half(true);
        Screens121.clientFor(player);
        Screens121.held((s.has("sneaking") && s.get("sneaking").getAsBoolean()) ? 1 : 0);
        Hud121.part("the camera", () -> {
            var camera = client.gameRenderer.getMainCamera();
            camera.setup(level, local, false, false, 1f);
            camera.tick();
            camera.tick();
            camera.setup(level, local, false, false, 1f);
        });
        Hud121.part("the crosshair", () -> look(client, player, s));
        loaded(client);
    }

    /** `then` with `player`'s client level the client's, for a screen of theirs, which ticks and draws over one. */
    static <T> T inLevel(ServerPlayer player, java.util.function.Supplier<T> then) {
        var client = Screens121.minecraft();
        var before = client.level;
        var real = Loader121.get().loadedClient();
        if (real == client) real = null;
        client.level = level(player.serverLevel());
        connection(client.player, client.level);
        if (real != null) {
            real.level = client.level;
            real.player = client.player;
        }
        try {
            return then.get();
        } finally {
            // (Left as it is after the first time: a client's world is there as long as one plays, and mods' own threads ask
            // for it between two calls, and for the player's connection. EMI and REI read the recipes on one.)
            if (before != null) client.level = before;
            if (real != null) {
                real.level = client.level;
                real.player = client.player;
            }
        }
    }

    /** The last player went: no world, as in the title screen. */
    static void outOfLevel() {
        var client = Screens121.minecraft();
        client.level = null;
        var real = Loader121.get().loadedClient();
        if (real != null && real != client) {
            real.level = null;
            real.player = null;
        }
    }

    /**
     * While the client's half takes a packet of its server's. Both halves are one program here, as in singleplayer:
     * a config sent across isn't put over the server's own (Minecraft.isLocalServer, which mods ask then).
     */
    public static volatile boolean receiving;

    private static net.minecraft.client.multiplayer.ClientPacketListener connection;

    /** A connection to ask things of (its registries, how far the server sends), not to send through. */
    private static void connection(LocalPlayer player, ClientLevel level) {
        if (player == null) return;
        var type = net.minecraft.client.multiplayer.ClientPacketListener.class;
        if (connection == null) {
            connection = Mirror121.make(type);
            var common = net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl.class;
            put(connection, common, net.minecraft.network.Connection.class,
                    line(net.minecraft.network.protocol.PacketFlow.CLIENTBOUND, packet -> connection.send(packet)));
            put(connection, common, Minecraft.class, Screens121.minecraft());
            put(connection, type, java.util.UUID.class, java.util.UUID.randomUUID());
        }
        if (connection.getAdvancements() == null) {
            // The advancements there are, none of them made yet (Patchouli's locked pages).
            var type2 = net.minecraft.client.multiplayer.ClientAdvancements.class;
            var known = Mirror121.make(type2);
            put(known, type2, Minecraft.class, Screens121.minecraft());
            put(known, type2, net.minecraft.advancements.AdvancementTree.class, Server121.data().getAdvancements().tree());
            put(known, type2, java.util.Map.class, new java.util.HashMap<>());
            put(connection, type, type2, known);
        }
        put(player, net.minecraft.client.player.AbstractClientPlayer.class, ClientLevel.class, level);
        put(connection, type, ClientLevel.class, level);
        put(connection, type, net.minecraft.core.RegistryAccess.Frozen.class, level.registryAccess().freeze());
        // The game's parts that are on: with none, no creative tab has an item (JEI's list).
        put(connection, type, net.minecraft.world.flag.FeatureFlagSet.class, level.enabledFeatures());
        // Its recipes are the server's (JEI's plugins read them here).
        put(connection, type, net.minecraft.world.item.crafting.RecipeManager.class, Server121.data().getRecipeManager());
        // What a joined client's connection always has (Cardinal Components' scoreboard, a tab list's players).
        put(connection, type, net.minecraft.world.scores.Scoreboard.class, level.getScoreboard());
        put(connection, type, net.minecraft.world.item.alchemy.PotionBrewing.class, level.potionBrewing());
        put(connection, type, net.minecraft.util.RandomSource.class, level.random);
        var players = new java.util.HashMap<java.util.UUID, net.minecraft.client.multiplayer.PlayerInfo>();
        for (var there : Server121.server().getAllLevels()) {
            for (var each : Mirror121.present(there)) {
                players.put(each.getUUID(), new net.minecraft.client.multiplayer.PlayerInfo(each.getGameProfile(), false));
            }
        }
        put(connection, type, java.util.Map.class, players);
        // (Two sets: the players the tab list shows, then the dimensions there are.)
        var sets = new java.util.ArrayDeque<java.util.Set<?>>(java.util.List.of(new java.util.HashSet<>(players.values()),
                new java.util.HashSet<>(Server121.server().levelKeys())));
        for (var field : type.getDeclaredFields()) {
            if (field.getType() != java.util.Set.class || java.lang.reflect.Modifier.isStatic(field.getModifiers()) || sets.isEmpty()) continue;
            var unsafe = Mirror121.unsafe();
            unsafe.putObject(connection, unsafe.objectFieldOffset(field), sets.poll());
        }
        put(player, LocalPlayer.class, type, connection);
        // Where else a client keeps it (REI asks its level).
        put(level, ClientLevel.class, type, connection);
        if (Screens121.minecraft().gameMode != null) {
            put(Screens121.minecraft().gameMode, net.minecraft.client.multiplayer.MultiPlayerGameMode.class, type, connection);
        }
    }

    /**
     * What a player's packets run over, for mods asking whether it is open and which way it goes (JEI, Moonlight), or
     * sending through it themselves: `sends` has those.
     */
    static net.minecraft.network.Connection line(net.minecraft.network.protocol.PacketFlow takes,
            java.util.function.Consumer<net.minecraft.network.protocol.Packet<?>> sends) {
        var line = new Line121(takes, sends);
        put(line, net.minecraft.network.Connection.class, io.netty.channel.Channel.class, new io.netty.channel.embedded.EmbeddedChannel());
        put(line, net.minecraft.network.Connection.class, java.net.SocketAddress.class, java.net.InetSocketAddress.createUnresolved("horizon", 0));
        Loader121.get().connected(line);
        return line;
    }

    /** Who the client says it is signed in as (Minecraft.getUser, getGameProfile): the player it has; no token is with it. */
    private static void user(com.mojang.authlib.GameProfile player) {
        var client = Screens121.minecraft();
        var had = client.getUser();
        if (had != null && had.getProfileId().equals(player.getId()) && had.getName().equals(player.getName())) return;
        put(client, Minecraft.class, net.minecraft.client.User.class, new net.minecraft.client.User(player.getName(), player.getId(), "",
                java.util.Optional.empty(), java.util.Optional.empty(), net.minecraft.client.User.Type.LEGACY));
        // What its account's servers would say of it: nothing.
        for (var field : Minecraft.class.getDeclaredFields()) {
            if (field.getType() != java.util.concurrent.CompletableFuture.class || !java.lang.reflect.Modifier.isFinal(field.getModifiers())
                    || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            Mirror121.unsafe().putObject(client, Mirror121.unsafe().objectFieldOffset(field),
                    java.util.concurrent.CompletableFuture.completedFuture(null));
        }
    }

    /** The client half's own connection, made with the first client player. */
    static net.minecraft.client.multiplayer.ClientPacketListener connection() {
        return connection;
    }

    private static boolean filled;
    /** Left as they are: the platform answers for these being missing, or they are the loaded client's own business. */
    private static final java.util.Set<Class<?>> NOT_FILLED = java.util.Set.of(net.minecraft.client.gui.Gui.class, Thread.class,
            net.minecraft.client.gui.screens.Screen.class, net.minecraft.client.gui.screens.Overlay.class,
            net.minecraft.client.server.IntegratedServer.class, net.minecraft.network.Connection.class,
            java.util.concurrent.CompletableFuture.class, java.util.function.Supplier.class);

    /** What the stand-in was never given (it has no constructor), from the client the loader loaded. */
    private static <T> void fill(Class<T> type, T client, T real) {
        if (client == null || real == null || client == real) return;
        var unsafe = Mirror121.unsafe();
        for (Field f : type.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || NOT_FILLED.contains(f.getType())) continue;
            long at = unsafe.objectFieldOffset(f);
            if (unsafe.getObject(client, at) == null) unsafe.putObject(client, at, unsafe.getObject(real, at));
        }
    }

    /** What the stand-in was never given, from the client the loader loaded: once, before anything of the mods' draws. */
    static void filled() {
        var client = Screens121.minecraft();
        var real = Loader121.get().loadedClient();
        if (real == null || real == client) return;
        if (filled) return;
        filled = true;
        fill(Minecraft.class, client, real);
        fill(net.minecraft.client.renderer.GameRenderer.class, client.gameRenderer, real.gameRenderer);
        // The window's handle, for what asks GLFW itself (a button that looks pressed): none is a crash.
        for (Field f : com.mojang.blaze3d.platform.Window.class.getDeclaredFields()) {
            if (f.getType() != long.class || Modifier.isStatic(f.getModifiers())) continue;
            long at = Mirror121.unsafe().objectFieldOffset(f);
            Mirror121.unsafe().putLong(client.getWindow(), at, Mirror121.unsafe().getLong(real.getWindow(), at));
        }
        fill(net.minecraft.client.resources.model.ModelManager.class, client.getModelManager(), real.getModelManager());
    }

    private static net.minecraft.client.gui.Gui overlaid;

    /** The parts of the screen's own overlay (the boss bars, the chat, the tab list), which overlay mods ask about: made as Gui makes them. */
    private static void overlays(Minecraft client) {
        var gui = client.gui;
        if (gui == null || gui == overlaid) return;
        overlaid = gui;
        for (Field f : net.minecraft.client.gui.Gui.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || !f.getType().getName().startsWith("net.minecraft.")) continue;
            long at = Mirror121.unsafe().objectFieldOffset(f);
            if (Mirror121.unsafe().getObject(gui, at) != null) continue;
            for (var how : f.getType().getConstructors()) {
                var takes = how.getParameterTypes();
                Object[] with = takes.length == 1 && takes[0] == Minecraft.class ? new Object[] {client}
                        : takes.length == 2 && takes[0] == Minecraft.class && takes[1] == net.minecraft.client.gui.Gui.class ? new Object[] {client, gui} : null;
                if (with == null) continue;
                try {
                    Mirror121.unsafe().putObject(gui, at, how.newInstance(with));
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    // one that can't be without a window stays missing
                }
            }
        }
    }

    /** The loader's own client as the stand-in is now ({@link Loader121#loadedClient}). */
    static void loaded(Minecraft client) {
        var real = Loader121.get().loadedClient();
        if (real == null || real == client) return;
        real.level = client.level;
        real.player = client.player;
        real.gameMode = client.gameMode;
        real.cameraEntity = client.cameraEntity;
        real.hitResult = client.hitResult;
        real.crosshairPickEntity = client.crosshairPickEntity;
        real.screen = client.screen;
        put(real.gameRenderer, net.minecraft.client.renderer.GameRenderer.class, net.minecraft.client.Camera.class,
                client.gameRenderer.getMainCamera());
        filled();
    }

    /** The entities the players' cameras are at, those that aren't at their player (a mod's free camera). */
    private static final Map<UUID, Entity> AWAY = new java.util.HashMap<>();
    private static UUID entered;

    /** Whether a mod moved the camera off the player or back (Minecraft.setCameraEntity); null for neither. Horizon flies its own meanwhile. */
    private static Boolean camera(Minecraft client) {
        var real = Loader121.get().loadedClient();
        var at = real != null && real != client && real.cameraEntity != null && real.cameraEntity != client.cameraEntity ? real.cameraEntity : client.cameraEntity;
        boolean away = at != null && at != client.player;
        if (entered == null || away == AWAY.containsKey(entered)) return null;
        if (away) AWAY.put(entered, at);
        else AWAY.remove(entered);
        return away;
    }

    static void leave() {
        var client = Screens121.minecraft();
        Boolean moved = camera(client);
        if (levelBefore != null) client.level = levelBefore;
        client.cameraEntity = cameraBefore;
        var real = Loader121.get().loadedClient();
        if (real != null && real != client) {
            real.gameMode = null;
            real.cameraEntity = null;
        }
        Mirror121.half(halfBefore);
        if (moved != null) {
            var o = new JsonObject();
            o.addProperty("camera", moved);
            Mirror121.emit("playerChanged", new Object[] {entered.toString(), o.toString()});
        }
        Screens121.clientFor(null);
        Screens121.held(0);
    }

    /** The movement keys the mods took in the last client tick ({@link Keys121#letGo}). */
    static int letGo;

    /** The mods' client tick, with the keys `player` holds and pressed since the last. */
    static void tick(ServerPlayer player) {
        Long before = TICKED.put(player.getUUID(), System.nanoTime());
        Keys121.hold(player.getUUID());
        // A button held down is counted in the mods' client ticks (Create's value boxes open after five): as many as the
        // player's own game had, where a late server has fewer.
        var options = Screens121.minecraft().options;
        int ticks = before == null || !options.keyUse.isDown() && !options.keyAttack.isDown() ? 1
                : (int) Math.clamp(Math.round((System.nanoTime() - before) / 5.0e7), 1, 5);
        try {
            LetGo121.watch();
            for (int i = 0; i < ticks; i++) Hud121.part("the client tick", () -> Loader121.get().clientTick(Screens121.minecraft()));
            letGo = Keys121.letGo();
        } finally {
            Keys121.release();
        }
    }

    /** The movement keys each player holds: 1 forward, 2 back, 4 left, 8 right, 16 jump, 32 sneak, 64 sprint. */
    private static final Map<UUID, Integer> INPUT = new java.util.concurrent.ConcurrentHashMap<>();

    static int input(UUID player) {
        return INPUT.getOrDefault(player, 0);
    }

    /** The mirror's player where Horizon has them, looking and crouching as they do. */
    static void place(ServerPlayer player, JsonObject s) {
        // The slot in hand, for what asks the player's inventory rather than the hand (a menu of a held item locks it).
        if (s.has("carried")) player.getInventory().selected = s.getAsJsonObject("carried").get("selected").getAsInt();
        if (s.has("input")) INPUT.put(player.getUUID(), s.get("input").getAsInt());
        if (player.isPassenger()) {
            if (s.has("yaw")) player.setYRot(s.get("yaw").getAsFloat());
            if (s.has("pitch")) player.setXRot(s.get("pitch").getAsFloat());
            player.setYHeadRot(player.getYRot());
        } else if (s.has("pos") && s.get("pos").isJsonArray() && s.getAsJsonArray("pos").size() == 3) {
            var pos = s.getAsJsonArray("pos");
            float yaw = s.has("yaw") ? s.get("yaw").getAsFloat() : player.getYRot();
            float pitch = s.has("pitch") ? s.get("pitch").getAsFloat() : player.getXRot();
            player.moveTo(pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble(), yaw, pitch);
            player.setYHeadRot(yaw);
        }
        if (s.has("creative")) {
            player.gameMode.changeGameModeForPlayer(s.has("spectator") && s.get("spectator").getAsBoolean() ? GameType.SPECTATOR
                    : s.get("creative").getAsBoolean() ? GameType.CREATIVE : GameType.SURVIVAL);
        }
        if (s.has("sneaking")) {
            boolean sneaking = s.get("sneaking").getAsBoolean();
            player.setShiftKeyDown(sneaking);
            var pose = sneaking ? net.minecraft.world.entity.Pose.CROUCHING : net.minecraft.world.entity.Pose.STANDING;
            if (player.getPose() != pose) player.setPose(pose);
        }
    }

    /** What each player carries, as last told: the JSON and the client player's own inventory made from it. */
    private static final Map<UUID, Carried> CARRIED = new java.util.HashMap<>();

    /** The client's part of a click may have changed its inventory: taken from Horizon's again. */
    static void carriedChanged(UUID player) {
        var carried = CARRIED.get(player);
        if (carried != null) carried.told.clear();
    }

    private static final class Carried {
        final Map<String, String> told = new java.util.HashMap<>();
        net.minecraft.world.entity.player.Inventory inventory;
    }

    /**
     * What the player wears and holds, in an inventory of the client player's own: the mirror
     * player's is what an open screen works on, and stays as that left it.
     */
    private static void carry(LocalPlayer local, ServerPlayer player, JsonObject s) {
        if (!s.has("carried")) return;
        var carried = CARRIED.computeIfAbsent(player.getUUID(), id -> new Carried());
        if (carried.inventory == null) carried.inventory = new net.minecraft.world.entity.player.Inventory(local);
        var into = carried.inventory;
        var all = s.getAsJsonObject("carried");
        fill(carried, all, "items", into.items);
        fill(carried, all, "armor", into.armor);
        fill(carried, all, "offhand", into.offhand);
        into.selected = all.get("selected").getAsInt();
        put(local, net.minecraft.world.entity.player.Player.class, net.minecraft.world.entity.player.Inventory.class, into);
    }

    private static void fill(Carried carried, JsonObject all, String name, java.util.List<ItemStack> into) {
        String json = all.get(name).getAsString();
        if (json.equals(carried.told.put(name, json))) return;
        var slots = com.google.gson.JsonParser.parseString(json).getAsJsonArray();
        for (int i = 0; i < into.size(); i++) {
            // The same object while nothing about it changed: mods tell by it that the same stack is still held.
            into.set(i, Mirror121.sameStack(into.get(i), i < slots.size() ? Mirror121.stackOf(slots.get(i)) : ItemStack.EMPTY));
        }
    }

    /** What the crosshair is on (GameRenderer.pick), as `hitResult`: a block, or an entity before it. */
    private static void look(Minecraft client, ServerPlayer player, JsonObject s) {
        double reach = Math.max(player.blockInteractionRange(), player.entityInteractionRange());
        HitResult block = player.pick(player.blockInteractionRange(), 1f, false);
        var eye = player.getEyePosition(1f);
        var along = player.getViewVector(1f);
        double far = block.getType() == HitResult.Type.MISS ? reach : block.getLocation().distanceTo(eye);
        var box = player.getBoundingBox().expandTowards(along.scale(far)).inflate(1.0);
        var entity = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(player, eye, eye.add(along.scale(far)),
                box, e -> !e.isSpectator() && e.isPickable() && e != player, far * far);
        client.hitResult = entity != null ? entity : block;
        client.crosshairPickEntity = entity != null ? entity.getEntity() : null;
    }
}
