package dev.horizonlab.platform120;

import com.mojang.authlib.GameProfile;
import dev.horizonlab.platform120.mixin.LevelAccess;
import dev.horizonlab.platform120.mixin.ServerLevelAccess;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Horizon's world as 1.20.1 mods see it (docs/java-bridge-120.md, phase 3): a server, its levels
 * and its players made without their running parts. The mixins in this package send what mods'
 * code reads of a level to Horizon (Host "blockState") and what it sets back to Horizon
 * ("setBlock" events, applied by Horizon after the call), and quiet what a world with no server
 * behind it can't do (sounds, particles and neighbour updates for now). In the 1.20.1 runtime
 * every level and player is one of these: there is no other server.
 *
 * <p>Within one call from Horizon a mod reads its own writes: they are kept until the call ends
 * ({@link #begin}).
 */
public final class Mirror120 {
    private Mirror120() {}

    /**
     * Horizon's side, set by the boot (Boot120.mirror): calls answered by Horizon, and events
     * it applies after the call. Hooks rather than the bridge's Host, which the game's class
     * loader would load a second copy of, with no connection.
     */
    public static volatile BiFunction<String, Object[], Object[]> call;
    /** A question from any thread, null when it can't be asked just now (Peer.aside). */
    public static volatile BiFunction<String, Object[], Object[]> aside = (method, args) -> null;
    /** Whether this thread is the one that may {@link #call} (Host.here). */
    public static volatile java.util.function.BooleanSupplier here = () -> true;

    public static volatile BiConsumer<String, Object[]> event;

    static DedicatedServer server;
    static PlayerList playerList;
    static RegistryAccess.Frozen registries;
    /** The server's data packs as loaded (recipes, loot, tags, advancements, functions). */
    private static net.minecraft.server.ReloadableServerResources data;
    private static Holder<DimensionType> overworldType;
    /** The world's data a server has from level.dat: a new world's, shared by every level. */
    private static net.minecraft.world.level.storage.PrimaryLevelData worldData;
    private static final Map<String, ServerLevel> LEVELS = new HashMap<>();
    private static final Map<UUID, ServerPlayer> PLAYERS = new HashMap<>();
    /** Horizon's state names (26.3's) as 1.20.1 states, as read so far. */
    private static final Map<String, BlockState> STATES = new java.util.concurrent.ConcurrentHashMap<>();
    /** This call's writes, per level, by packed position. */
    private static final Map<Level, Map<Long, BlockState>> WRITES = new HashMap<>();
    /**
     * What this call has read of Horizon's blocks, per level, by packed position.
     *
     * <p>A read costs a round trip (tens of microseconds) whatever it carries, and the code on
     * this side reads the same position again and again -- a block's own `use` asks for its
     * state, then `setBlock` asks again to see whether it changed. Kept for the length of a
     * call only, which is as long as the answer is good for: within one call Horizon's world
     * changes only where this side writes, and a write is read from WRITES before this.
     */
    private static final Map<Level, Map<Long, BlockState>> READS = new HashMap<>();
    /**
     * This call's block entities, per level, by packed position. One position gives one object
     * for the whole call: mods keep what {@code getBlockEntity} gave them and change it in
     * place, and some compare it by identity.
     */
    private static final Map<Level, Map<Long, BlockEntity>> ENTITIES = new HashMap<>();
    /** Positions this call asked Horizon about and found nothing at (asked once). */
    private static final Map<Level, java.util.Set<Long>> NO_ENTITY = new HashMap<>();
    /**
     * What each of this call's block entities held when it was made, as this side writes it:
     * only one a mod changed goes back to Horizon. A new one gets "", so it always does.
     */
    private static final Map<BlockEntity, String> ENTITY_NBT = new java.util.IdentityHashMap<>();

    /**
     * The mods' client code runs over the level (ClientBlockEntities120): what it would do to the
     * world is dropped, and block entities it asks for are the client's copies.
     */
    static boolean clientHalf;

    /** Which half runs from here on this thread: the client's or the server's, which the loader is told too. */
    static void half(boolean client) {
        clientHalf = client;
        Loader120.get().side(client);
    }

    /**
     * Runs `code` in one half, and the caller's again after: `level` says it is that one's, and block entities asked for
     * are its own. A receiver of a packet runs in the half it is for, whichever sent it: Create's funnel, told in the
     * server's to flap, told itself again without end.
     */
    static void in(boolean client, Level level, Runnable code) {
        boolean half = clientHalf;
        boolean side = level != null && level.isClientSide;
        var access = (dev.horizonlab.platform120.mixin.LevelAccess) level;
        half(client);
        if (access != null) access.horizon$setClientSide(client);
        try {
            code.run();
        } finally {
            if (access != null) access.horizon$setClientSide(side);
            half(half);
        }
    }

    /** While a client's tick runs for what it shows and plays ({@link #animateTicks}): that goes to Horizon, the rest stays. */
    private static boolean effects;

    /** To Horizon, unless it is the mods' client half's doing. */
    static void emit(String name, Object[] args) {
        if (!clientHalf || effects && (name.equals("particles") || name.equals("sound"))) event.accept(name, args);
        else Dropped120.note(Dropped120.Kind.EXPECTED, "client half's " + name, "only the server half changes the world");
    }

    private static final Map<Long, net.minecraft.world.level.chunk.LevelChunk> STAND_IN_CHUNKS = new java.util.LinkedHashMap<>(64, 0.75f, true);

    /** The chunk at {@code x}, {@code z} of `level` for code that asks for a chunk itself: it reads through to the level. */
    public static synchronized net.minecraft.world.level.chunk.LevelChunk standInChunk(Level level, int x, int z) {
        long k = net.minecraft.world.level.ChunkPos.asLong(x, z) ^ ((long) System.identityHashCode(level) << 1);
        var chunk = STAND_IN_CHUNKS.get(k);
        if (chunk == null || chunk.getLevel() != level) {
            chunk = new StandInChunk120(level, new net.minecraft.world.level.ChunkPos(x, z));
            STAND_IN_CHUNKS.put(k, chunk);
            ChunkNotes120.give(chunk);
            // The one not asked for longest is let go, what the mods keep on it kept.
            if (STAND_IN_CHUNKS.size() > 256) {
                var eldest = STAND_IN_CHUNKS.entrySet().iterator().next();
                ChunkNotes120.take(eldest.getValue());
                STAND_IN_CHUNKS.remove(eldest.getKey());
            }
        }
        return chunk;
    }

    static synchronized void setUp() {
        if (server != null) return;
        server = Allocate.make(DedicatedServer.class);
        playerList = Allocate.make(DedicatedPlayerList.class);
        ((dev.horizonlab.platform120.mixin.MinecraftServerAccess) server).horizon$setPlayerList(playerList);
        ((dev.horizonlab.platform120.mixin.PlayerListAccess) playerList).horizon$setServer(server);
        var onIt = new java.util.concurrent.CopyOnWriteArrayList<ServerPlayer>();
        ((dev.horizonlab.platform120.mixin.PlayerListAccess) playerList).horizon$setPlayers(onIt);
        // Forge's view of them is a list of its own, which getPlayers gives and is added to here:
        // the same one, or broadcastAll goes through one that stays empty.
        for (var field : PlayerList.class.getDeclaredFields()) {
            if (field.getType() != List.class || java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            Allocate.unsafe().putObject(playerList, Allocate.unsafe().objectFieldOffset(field), onIt);
        }
        ((dev.horizonlab.platform120.mixin.PlayerListAccess) playerList).horizon$setPlayersByUUID(new java.util.concurrent.ConcurrentHashMap<>());
        // Empty, as a new server's, never read from or written to a file: nobody is an op, and
        // a mod asking (a written book resolving its text asks the reader's permission level)
        // gets that answer.
        var access = (dev.horizonlab.platform120.mixin.PlayerListAccess) playerList;
        var folder = new java.io.File("horizon-mirror");
        access.horizon$setOps(new net.minecraft.server.players.ServerOpList(new java.io.File(folder, "ops.json")));
        access.horizon$setBans(new net.minecraft.server.players.UserBanList(new java.io.File(folder, "banned-players.json")));
        access.horizon$setIpBans(new net.minecraft.server.players.IpBanList(new java.io.File(folder, "banned-ips.json")));
        access.horizon$setWhitelist(new net.minecraft.server.players.UserWhiteList(new java.io.File(folder, "whitelist.json")));
        ((dev.horizonlab.platform120.mixin.MinecraftServerAccess) server).horizon$setLevels(SERVER_LEVELS);
        ((dev.horizonlab.platform120.mixin.MinecraftServerAccess) server).horizon$setStorageSource(storage());
        // Made from no file: the constructor reads server.properties, and logs an error when
        // there is none. Vanilla's defaults are what an empty Properties gives.
        var settings = Allocate.make(net.minecraft.server.dedicated.DedicatedServerSettings.class);
        ((dev.horizonlab.platform120.mixin.DedicatedServerSettingsAccess) settings).horizon$setProperties(
                new net.minecraft.server.dedicated.DedicatedServerProperties(new java.util.Properties()));
        ((dev.horizonlab.platform120.mixin.DedicatedServerAccess) server).horizon$setSettings(settings);
        // The registries as vanilla's WorldLoader makes them: the built-in ones, then the data
        // packs' worldgen and dimensions (vanilla's and the mods'), then the reloadable data:
        // recipes, loot, tags (bound into the registries: mods ask `state.is(BlockTags.CAMPFIRES)`),
        // advancements and functions.
        var packs = Tags120.dataPacks();
        dataPacks = packs;
        var layers = net.minecraft.server.RegistryLayer.createRegistryAccess();
        var worldgen = net.minecraft.resources.RegistryDataLoader.load(packs,
                layers.getAccessForLoading(net.minecraft.server.RegistryLayer.WORLDGEN), worldgenRegistries());
        layers = layers.replaceFrom(net.minecraft.server.RegistryLayer.WORLDGEN, worldgen);
        var dimensions = net.minecraft.resources.RegistryDataLoader.load(packs,
                layers.getAccessForLoading(net.minecraft.server.RegistryLayer.DIMENSIONS), net.minecraft.resources.RegistryDataLoader.DIMENSION_REGISTRIES);
        layers = layers.replaceFrom(net.minecraft.server.RegistryLayer.DIMENSIONS, dimensions);
        registries = layers.compositeAccess();
        try {
            var reloadable = layers.getAccessForLoading(net.minecraft.server.RegistryLayer.RELOADABLE);
            data = OneThread120.await(here -> net.minecraft.server.ReloadableServerResources.loadResources(packs,
                    reloadable,
                    net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS, net.minecraft.commands.Commands.CommandSelection.INTEGRATED, 2,
                    net.minecraft.Util.backgroundExecutor(), here));
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("the data packs didn't load", e);
        }
        data.updateRegistryTags(registries);
        services(server);
        for (var field : net.minecraft.server.MinecraftServer.class.getDeclaredFields()) {
            if (field.getType() != net.minecraft.server.bossevents.CustomBossEvents.class) continue;
            Allocate.unsafe().putObject(server, Allocate.unsafe().objectFieldOffset(field), new net.minecraft.server.bossevents.CustomBossEvents());
        }
        // What mods have run each tick (addTickable): serverTick does.
        for (var field : net.minecraft.server.MinecraftServer.class.getDeclaredFields()) {
            if (field.getType() != List.class) continue;
            Allocate.unsafe().putObject(server, Allocate.unsafe().objectFieldOffset(field), TICKABLES);
            break;
        }
        // The packs and what was read of them, which the server's commands and functions are asked of.
        for (var field : net.minecraft.server.MinecraftServer.class.getDeclaredFields()) {
            var type = field.getType();
            if (!type.isRecord() || type.getRecordComponents().length != 2
                    || type.getRecordComponents()[1].getType() != data.getClass()) continue;
            try {
                var how = type.getDeclaredConstructors()[0];
                how.setAccessible(true);
                Allocate.unsafe().putObject(server, Allocate.unsafe().objectFieldOffset(field), how.newInstance(packs, data));
            } catch (ReflectiveOperationException e) {
                log("the server's data can't be given to it: " + e);
            }
        }
        // The structures in the mods' data (one placed by an item, a multiblock's picture in a book).
        for (var field : net.minecraft.server.MinecraftServer.class.getDeclaredFields()) {
            if (field.getType() != net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager.class) continue;
            Allocate.unsafe().putObject(server, Allocate.unsafe().objectFieldOffset(field),
                    new net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager(packs, storage(),
                            net.minecraft.util.datafix.DataFixers.getDataFixer(),
                            net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup()));
        }
        worldData = new net.minecraft.world.level.storage.PrimaryLevelData(
                new net.minecraft.world.level.LevelSettings("Horizon", GameType.SURVIVAL, false, net.minecraft.world.Difficulty.NORMAL,
                        true, new net.minecraft.world.level.GameRules(), net.minecraft.world.level.WorldDataConfiguration.DEFAULT),
                new net.minecraft.world.level.levelgen.WorldOptions(0L, true, false),
                net.minecraft.world.level.storage.PrimaryLevelData.SpecialWorldProperty.NONE,
                com.mojang.serialization.Lifecycle.stable());
        ((dev.horizonlab.platform120.mixin.MinecraftServerAccess) server).horizon$setWorldData(worldData);
        // What vanilla's loader hands the server over in: libraries wait for it to learn the world's registries
        // (BCLib), and may put their own dimensions in.
        try {
            registries = new net.minecraft.server.WorldStem(packs, data, layers, worldData).registries().compositeAccess();
        } catch (RuntimeException | LinkageError | AssertionError e) {
            log("a mod failed as the world's data was handed over: " + e);
        }
        // Statistics award score to objectives: an empty board (Horizon keeps the real one).
        ((dev.horizonlab.platform120.mixin.MinecraftServerAccess) server).horizon$setScoreboard(new net.minecraft.server.ServerScoreboard(server));
        overworldType = registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD);
    }

    private static net.minecraft.server.packs.resources.ResourceManager dataPacks;

    /** The data packs the registries were loaded from (vanilla's and the mods'). */
    static net.minecraft.server.packs.resources.ResourceManager dataPacks() {
        setUp();
        return dataPacks;
    }

    public static MinecraftServer server() {
        return server;
    }

    private static java.util.List<net.minecraft.resources.RegistryDataLoader.RegistryData<?>> worldgenRegistries() {
        return Loader120.get().worldgenRegistries();
    }

    public static RegistryAccess.Frozen registries() {
        setUp();
        return registries;
    }

    public static net.minecraft.server.ReloadableServerResources data() {
        setUp();
        return data;
    }

    /**
     * The mods' recipes of their own types (not vanilla's: those Horizon has already), for
     * Horizon's recipe viewers: a JSON array of {id, type, inputs: [[item ids of a slot]...],
     * outputs: [{item, count}]}, the inputs as the recipe's own {@code getIngredients} gives
     * them (tags resolved by the mod's code) and the output its {@code getResultItem}.
     */
    public static Object[] modRecipes() {
        setUp();
        var stations = new java.util.HashMap<ResourceLocation, String>();
        var out = new com.google.gson.JsonArray();
        int all = 0;
        for (var recipe : data.getRecipeManager().getRecipes()) {
            all++;
            var type = net.minecraft.core.registries.BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
            if (type == null || "minecraft".equals(type.getNamespace())) continue;
            try {
                var json = new com.google.gson.JsonObject();
                json.addProperty("id", recipe.getId().toString());
                json.addProperty("type", type.toString());
                var inputs = new com.google.gson.JsonArray();
                for (var ingredient : recipe.getIngredients()) {
                    var slot = new com.google.gson.JsonArray();
                    for (var stack : ingredient.getItems()) {
                        if (!stack.isEmpty()) slot.add(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                    }
                    inputs.add(slot);
                }
                json.add("inputs", inputs);
                var outputs = new com.google.gson.JsonArray();
                var result = recipe.getResultItem(registries);
                if (result != null && !result.isEmpty()) {
                    var o = new com.google.gson.JsonObject();
                    o.addProperty("item", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(result.getItem()).toString());
                    o.addProperty("count", result.getCount());
                    outputs.add(o);
                }
                json.add("outputs", outputs);
                details(recipe, inputs, json);
                String station = stations.computeIfAbsent(type, Mirror120::station);
                if (!station.isEmpty()) json.addProperty("station", station);
                if (inputs.size() > 0 && outputs.size() > 0) out.add(json);
            } catch (RuntimeException | LinkageError e) {
                log("recipe " + recipe.getId() + " can't be listed: " + e);
            }
        }
        log("the mods' recipes of their own types: " + out.size() + " of " + all + " recipes");
        return new Object[] {out.toString()};
    }

    /**
     * What a recipe of a mod's type keeps in its own fields, read by their names, as no
     * interface says: its time in ticks (`cookTime`, `processingTime`: an int named for time or
     * duration), experience (a float named for experience or xp), the container its result
     * comes in (an ItemStack named for a container: a cooking pot's bowl) and the ingredients
     * getIngredients leaves out (a cutting board's knife), added to `inputs`.
     */
    private static void details(net.minecraft.world.item.crafting.Recipe<?> recipe,
            com.google.gson.JsonArray inputs, com.google.gson.JsonObject json) {
        var listed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        listed.addAll(recipe.getIngredients());
        for (Class<?> c = recipe.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (var field : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                String name = field.getName().toLowerCase(java.util.Locale.ROOT);
                try {
                    field.setAccessible(true);
                    Object value = field.get(recipe);
                    if (field.getType() == int.class && !json.has("time")
                            && (name.contains("time") || name.contains("duration") || name.contains("ticks"))) {
                        int ticks = (Integer) value;
                        if (ticks > 0) json.addProperty("time", ticks);
                    } else if (field.getType() == float.class && !json.has("experience")
                            && (name.contains("experience") || name.equals("xp"))) {
                        float xp = (Float) value;
                        if (xp > 0) json.addProperty("experience", xp);
                    } else if (value instanceof ItemStack stack && name.contains("container") && !stack.isEmpty()) {
                        json.addProperty("container",
                                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                    } else if (value instanceof net.minecraft.world.item.crafting.Ingredient ingredient
                            && !listed.contains(ingredient) && !ingredient.isEmpty()) {
                        listed.add(ingredient);
                        var slot = new com.google.gson.JsonArray();
                        for (var stack : ingredient.getItems()) {
                            if (!stack.isEmpty()) slot.add(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                        }
                        if (slot.size() > 0) inputs.add(slot);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // A field it keeps to itself.
                }
            }
        }
    }

    /**
     * The item of the block a mod's recipe type is made in, by name, as no registry says:
     * the type's own path (`techreborn:grinder`), else an item of its mod that the path starts
     * (`farmersdelight:cooking` -> `cooking_pot`, `cutting` -> `cutting_board`); "" when none.
     */
    private static String station(ResourceLocation type) {
        String path = type.getPath();
        String exact = null, prefixed = null;
        for (var id : net.minecraft.core.registries.BuiltInRegistries.ITEM.keySet()) {
            if (!id.getNamespace().equals(type.getNamespace())) continue;
            if (id.getPath().equals(path)) exact = id.toString();
            else if (id.getPath().startsWith(path + "_") && (prefixed == null || id.toString().length() < prefixed.length())) {
                prefixed = id.toString();
            }
        }
        return exact != null ? exact : prefixed != null ? prefixed : "";
    }

    /**
     * The dimension type of the level `dimension`: its level stem's (a mod's dimension: its
     * build range, skylight, ceiling), vanilla's Nether and End theirs, else the Overworld's.
     */
    static Holder<DimensionType> typeOf(String dimension) {
        var types = registries.registryOrThrow(Registries.DIMENSION_TYPE);
        switch (dimension) {
            case "minecraft:the_nether":
                return types.getHolderOrThrow(BuiltinDimensionTypes.NETHER);
            case "minecraft:the_end":
                return types.getHolderOrThrow(BuiltinDimensionTypes.END);
            default:
                break;
        }
        var stem = registries.registry(Registries.LEVEL_STEM)
                .map(r -> r.get(new ResourceLocation(dimension))).orElse(null);
        return stem != null ? stem.type() : overworldType;
    }

    /** A level of Horizon's (`minecraft:overworld`), made once. */
    private static synchronized ServerLevel makeLevel(String dimension) {
        setUp();
        return LEVELS.computeIfAbsent(dimension, d -> {
            ServerLevel level = Allocate.make(ServerLevel.class);
            LevelAccess access = (LevelAccess) level;
            ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, new ResourceLocation(d));
            access.horizon$setDimension(key);
            access.horizon$setRandom(RandomSource.create());
            access.horizon$setDimensionType(typeOf(d));
            access.horizon$setThreadSafeRandom(RandomSource.createThreadSafe());
            access.horizon$setWorldBorder(new net.minecraft.world.level.border.WorldBorder());
            access.horizon$setLevelData(worldData);
            // A mob's goals and paths profile themselves, as a quiet server's do: into nothing.
            access.horizon$setProfiler(() -> net.minecraft.util.profiling.InactiveProfiler.INSTANCE);
            // What hurts a mob (a fall, a player): the damage types of this world's registries.
            access.horizon$setDamageSources(new net.minecraft.world.damagesource.DamageSources(registries()));
            ((ServerLevelAccess) level).horizon$setServerLevelData(worldData);
            ServerLevelAccess sl = (ServerLevelAccess) level;
            sl.horizon$setServer(server);
            // What the skipped constructor makes that mods' code reaches.
            sl.horizon$setPlayers(new java.util.ArrayList<>());
            sl.horizon$setNavigatingMobs(new it.unimi.dsi.fastutil.objects.ObjectOpenHashSet<>());
            sl.horizon$setBlockEvents(new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>());
            sl.horizon$setBlockEventsToReschedule(new java.util.ArrayList<>(64));
            sl.horizon$setCustomSpawners(java.util.List.of());
            sl.horizon$setDragonParts(new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>());
            sl.horizon$setSleepStatus(new net.minecraft.server.players.SleepStatus());
            for (var field : ServerLevel.class.getDeclaredFields()) {
                if (field.getType() != net.minecraft.world.level.StructureManager.class) continue;
                Allocate.unsafe().putObject(level, Allocate.unsafe().objectFieldOffset(field), new Structures120(level));
            }
            // The ticks mods' blocks ask for: kept, and run as they fall due (runDueTicks).
            sl.horizon$setBlockTicks(new Ticks120<>());
            // The mods' fluids' ticks are kept and run (FluidTicks120).
            sl.horizon$setFluidTicks(new FluidTicks120());
            sl.horizon$setRandomSequences(new net.minecraft.world.RandomSequences(0L));
            // A chunk source holding no chunks, with the level's saved data (Fabric API's
            // attachments, mods' SavedData) in the runtime's folder.
            var chunks = Allocate.make(net.minecraft.server.level.ServerChunkCache.class);
            var chunkAccess = (dev.horizonlab.platform120.mixin.ServerChunkCacheAccess) chunks;
            chunkAccess.horizon$setLevel(level);
            chunkAccess.horizon$setDataStorage(storage(d));
            // An empty chunk storage behind it. Nothing here holds chunks, but mods reach this
            // field through their own mixins to ask who is watching a chunk before sending a
            // block entity's network update (LibNetworkStack does, so Wired Redstone does when
            // it places a cable), and a null one throws inside the mod where nothing can answer.
            // Empty maps make every such lookup find nobody, which is the truth: Horizon has
            // the players, not this runtime.
            var chunkMap = Allocate.make(net.minecraft.server.level.ChunkMap.class);
            var mapAccess = (dev.horizonlab.platform120.mixin.ChunkMapAccess) chunkMap;
            // Every position answers with one holder that holds no chunk, rather than with
            // nothing: a mod asks for a holder and uses what comes back without checking
            // (LibNetworkStack calls getTickingChunk straight on it), so an absent one throws
            // inside the mod. A holder with no chunk sends it down its own empty path instead.
            // The default return value covers a lookup by either route -- the map directly, or
            // getVisibleChunkIfPresent -- since a mod's mixin may use either.
            var holder = Allocate.make(net.minecraft.server.level.ChunkHolder.class);
            var visible = new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<
                    net.minecraft.server.level.ChunkHolder>();
            visible.defaultReturnValue(holder);
            var updating = new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<
                    net.minecraft.server.level.ChunkHolder>();
            updating.defaultReturnValue(holder);
            mapAccess.horizon$setVisibleChunkMap(visible);
            mapAccess.horizon$setUpdatingChunkMap(updating);
            // Its level, by which it answers who sees a chunk (ChunkMapMixin), and nobody in its own lists: a funnel
            // that tells who is near of an item stopped at the missing ones.
            Allocate.put(chunkMap, net.minecraft.server.level.ChunkMap.class, ServerLevel.class, level);
            Allocate.put(chunkMap, net.minecraft.server.level.ChunkMap.class, net.minecraft.server.level.PlayerMap.class,
                    new net.minecraft.server.level.PlayerMap());
            chunkAccess.horizon$setChunkMap(chunkMap);
            sl.horizon$setChunkSource(chunks);
            Noises120.set(level, chunkMap);
            // Per-level state mods hang off the chunk storage rather than the level: GraphLib
            // builds the graph world every Wired Redstone cable is a node in at the end of
            // ChunkMap's constructor, and without it the cable's first tick throws before it
            // can run. The save access is what those handlers ask for the folder to keep their
            // own files in; the mirror's is beside the level's.
            Constructed120.run(chunkMap, level, storage(), net.minecraft.util.datafix.DataFixers.getDataFixer());
            // What mods do at the end of Level's and ServerLevel's constructors, with the
            // arguments a server gives them (Lithium's height cache, ...).
            java.util.function.Supplier<net.minecraft.util.profiling.ProfilerFiller> profiler = () -> net.minecraft.util.profiling.InactiveProfiler.INSTANCE;
            Constructed120.run(level, worldData, key, registries, typeOf(d), profiler, server, storage(), java.util.List.of());
            return level;
        });
    }

    /**
     * {@link #level(String)} with the level on the server's own list (overworld(), getLevel,
     * getAllLevels find it) and, once the server has started, loaded as a server loads one
     * (Fabric's ServerWorldEvents.LOAD).
     */
    static synchronized ServerLevel level(String dimension) {
        boolean known = LEVELS.containsKey(dimension);
        ServerLevel level = makeLevel(dimension);
        if (!known) {
            serverLevels().put(level.dimension(), level);
            Loader120.get().readLevelData(level);
            if (Loader120.get().serverStarted()) Loader120.get().levelLoaded(server, level);
        }
        return level;
    }

    private static net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess storage;

    /**
     * The save access a level's handlers, and the server's (getWorldPath: Porting Lib's
     * server configs), ask for the folder to keep their own files in: the runtime's own
     * `horizon-mirror`, never Horizon's world.
     */
    static synchronized net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess storage() {
        if (storage == null) {
            // Until a world opens (worldFolder).
            new java.io.File("horizon-mirror").mkdirs();
            storage = Allocate.make(net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class);
            ((dev.horizonlab.platform120.mixin.LevelStorageAccessAccess) storage)
                    .horizon$setLevelDirectory(
                            new net.minecraft.world.level.storage.LevelStorageSource.LevelDirectory(
                                    java.nio.file.Path.of("horizon-mirror")));
            ((dev.horizonlab.platform120.mixin.LevelStorageAccessAccess) storage)
                    .horizon$setResources(new java.util.concurrent.ConcurrentHashMap<>());
        }
        return storage;
    }

    /** The server's own list of its levels (MinecraftServer.levels), the same map. */
    private static final Map<ResourceKey<Level>, ServerLevel> SERVER_LEVELS = new java.util.LinkedHashMap<>();

    private static Map<ResourceKey<Level>, ServerLevel> serverLevels() {
        return SERVER_LEVELS;
    }

    /** Someone with empty hands, for code that wants a player where there is none yet: nobody joined, and no mod hears of them. */
    static ServerPlayer nobody(ServerLevel level) {
        return made(new UUID(0, 0), "Horizon", level);
    }

    private static ServerPlayer made(UUID id, String name, ServerLevel level) {
        var player = new ServerPlayer(server, level, new GameProfile(id, name));
        // A packet listener that swallows what is sent to it. A mod telling "the player"
        // about something sends through here, and vanilla's send would throw on the
        // connection a mirror player has not got (ServerGamePacketListenerMixin).
        player.connection = Allocate.make(
                net.minecraft.server.network.ServerGamePacketListenerImpl.class);
        // Whose connection it is: a packet sent through it goes to this player's client
        // half (ServerGamePacketListenerMixin, Packets120).
        player.connection.player = player;
        var connection = Allocate.make(net.minecraft.network.Connection.class);
        ((dev.horizonlab.platform120.mixin.ConnectionAccess) connection)
                .horizon$setChannel(new io.netty.channel.embedded.EmbeddedChannel());
        ((dev.horizonlab.platform120.mixin.ConnectionAccess) connection).horizon$setListener(player.connection);
        ((dev.horizonlab.platform120.mixin.ServerGamePacketListenerAccess) player.connection)
                .horizon$setConnection(connection);
        return player;
    }

    /** Horizon's player as a ServerPlayer of `level`, made once (vanilla's constructor). */
    static synchronized ServerPlayer player(String uuid, String name, ServerLevel level) {
        UUID id = UUID.fromString(uuid);
        ServerPlayer player = PLAYERS.get(id);
        if (player == null) {
            player = made(id, name, level);
            CONNECTIONS.put(((dev.horizonlab.platform120.mixin.ServerGamePacketListenerAccess) player.connection).horizon$getConnection(), player);
            PLAYERS.put(id, player);
            // On the server's player list, as a player who joined is: a mod's tick looking for
            // the players (getPlayers, getPlayer by UUID) finds Horizon's.
            playerList.getPlayers().add(player);
            ((dev.horizonlab.platform120.mixin.PlayerListAccess) playerList).horizon$setPlayersByUUID(
                    playersByUuid());
            // What the mods kept on this player last session.
            notes(player);
            join(player);
        }
        if (player.level() != level) player.setServerLevel(level);
        return player;
    }

    /** A server's view distance in chunks, as server.properties has it by default. */
    private static final int VIEW_DISTANCE = 10;

    /** The mirror's players in `level` who see the chunk at `pos` (PlayerLookupMixin). */
    public static java.util.Collection<ServerPlayer> tracking(net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.ChunkPos pos) {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer player : PLAYERS.values()) {
            if (player.level() != level) continue;
            var at = player.chunkPosition();
            if (Math.abs(at.x - pos.x) <= VIEW_DISTANCE && Math.abs(at.z - pos.z) <= VIEW_DISTANCE) out.add(player);
        }
        return out;
    }

    private static Map<UUID, ServerPlayer> playersByUuid() {
        var map = new java.util.concurrent.ConcurrentHashMap<UUID, ServerPlayer>(PLAYERS);
        return map;
    }


    /**
     * A round trip through Fabric's networking, for the tests: the server sends `uuid`'s player
     * 41 on `horizon:probe_down`; the client half's receiver (on Minecraft's execute, as mods
     * hand their work on) sends back one more on `horizon:probe_up`, which the server's receiver
     * (on the server's execute) keeps. Gives what each side got (-1: nothing) and whether each
     * side could say it can send (canSend). The receivers are registered on the first call.
     */
    public static Object[] packetProbe(String uuid, String name) {
        begin();
        try {
            ServerLevel level = level("minecraft:overworld");
            ServerPlayer player = player(uuid, name, level);
            return Loader120.get().packetProbe(player);
        } finally {
            finish();
        }
    }

    /**
     * The time of day and the weather, which the mods ask of a level (whether one can sleep, burns in the sun, grows in the rain):
     * {@code weather} 1 for rain, 2 for thunder with it. How dark it is follows from them, as a level's tick has it.
     */
    private static void sky(java.util.Collection<ServerLevel> levels, long dayTime, int weather) {
        boolean rain = (weather & 1) != 0, thunder = (weather & 2) != 0;
        var data = worldData;
        data.setDayTime(dayTime);
        data.setRaining(rain);
        data.setThundering(thunder);
        for (var level : levels) {
            boolean open = level.dimensionType().hasSkyLight() && !level.dimensionType().hasCeiling();
            level.setRainLevel(open && rain ? 1 : 0);
            level.setThunderLevel(open && thunder ? 1 : 0);
            level.updateSkyBrightness();
        }
    }

    /**
     * One server tick of `dimension` at Horizon's game time `gameTime` (phase 5): the 1.20.1
     * mods hear it through Fabric API's tick events (Events120), the server started first if it
     * hasn't. The server's tick count is Horizon's, so a mod doing something every 20 ticks
     * does it every second. Gives whether any mod listens to ticks: when none does, Horizon
     * asks less often. What the mods' listeners set and dropped goes back as every call's does.
     */
    public static Object[] serverTick(String dimension, long gameTime, long dayTime, int weather) {
        Lag120.tick(dimension);
        begin();
        try {
            ServerLevel level = level(dimension);
            worldData.setGameTime(gameTime);
            sky(LEVELS.values(), dayTime, weather);
            up();
            ((dev.horizonlab.platform120.mixin.MinecraftServerAccess) server).horizon$setTickCount((int) gameTime);
            Loader120.get().serverStart(server, LEVELS.values());
            // The players' client ticks, where the mods read the keys pressed since the last.
            Keys120.tick(PLAYERS);
            // What the mods inject into a player's tick (Architectury's and Collective's player
            // tick events): Horizon ticks its players itself.
            boolean playerTicks = Mixins120.tickPlayers(level, PLAYERS.values());
            // Their age, which mods count by: their tick is Horizon's.
            for (ServerPlayer player : PLAYERS.values()) if (player.level() == level) player.tickCount++;
            // Their open menus as ServerPlayer.tick has it: what changed in them meanwhile is told (AE2's list of a network).
            for (ServerPlayer player : List.copyOf(PLAYERS.values())) {
                var menu = player.containerMenu;
                if (menu == null || menu == player.inventoryMenu || player.level() != level) continue;
                try {
                    menu.broadcastChanges();
                } catch (RuntimeException | LinkageError e) {
                    if (MENU_FAILED.add(menu.getClass())) log(menu.getClass().getName() + " failed as it ticked: " + e);
                }
            }
            // Asked again next tick while a block waits for its own.
            boolean waiting = runDueTicks(level, gameTime);
            BlockEvents120.run(level);
            for (var each : TICKABLES) {
                try {
                    each.run();
                } catch (RuntimeException | LinkageError e) {
                    log("what a mod runs each tick failed: " + e);
                }
            }
            if (!Loader120.get().anyTickListeners()) return new Object[] {playerTicks || waiting || !TICKABLES.isEmpty()};
            Loader120.get().serverTick(server, level, gameTime);
            return new Object[] {true};
        } finally {
            finish();
        }
    }

    private static final List<Runnable> TICKABLES = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** A block asked for a tick: Horizon calls {@link #serverTick} at the next one. */
    static void ticksAsked() {
        var e = event;
        if (e != null) e.accept("ticksAsked", new Object[0]);
    }

    /** The mods' blocks whose own tick threw: said once, not run again. */
    private static final Set<net.minecraft.world.level.block.Block> BLOCK_TICK_FAILED = new java.util.HashSet<>();
    private static final Set<Class<?>> MENU_FAILED = new java.util.HashSet<>();
    /**
     * The block ticks the mods' code asked for ({@code scheduleTick}) that are due, run as the
     * server level runs its own, on Horizon's blocks: a pump that looks along its pipes, a button
     * that lets go. Vanilla's blocks tick by Horizon. Whether any still wait.
     */
    private static boolean runDueTicks(ServerLevel level, long gameTime) {
        level.getBlockTicks().tick(gameTime, 65536, (pos, block) -> {
            BlockState state = blockState(level, pos);
            if (!state.is(block) || BLOCK_TICK_FAILED.contains(block)) return;
            if ("minecraft".equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace())) return;
            try {
                state.tick(level, pos, level.random);
            } catch (RuntimeException | LinkageError e) {
                if (BLOCK_TICK_FAILED.add(block)) log("the scheduled tick of " + BuiltInRegistries.BLOCK.getKey(block)
                        + " failed, and is left out from now on: " + e);
            }
        });
        return level.getBlockTicks().count() > 0;
    }

    /** The dimension a mirror level stands for. */
    /** Whether the structure being started may stand in the biome at `pos`, as Horizon says it. */
    static synchronized boolean structureTakes(Level level, BlockPos pos) {
        if (call == null) return true;
        Object[] answer = call.apply("structureTakes", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        return answer == null || answer.length == 0 || !Boolean.FALSE.equals(answer[0]);
    }

    static String dimension(Level level) {
        return level.dimension().location().toString();
    }

    /** A line for Horizon's log. */
    public static void log(String line) {
        var e = event;
        if (e != null) e.accept("log", new Object[] {line});
        else System.out.println("[horizon-platform120] " + line);
    }

    /**
     * A new call from Horizon: what the last one wrote is Horizon's now.
     *
     * <p>The block entities are not cleared. They stay alive between calls, as the 26.3
     * bridge's do: a machine ticking twenty times a second would otherwise be read from
     * Horizon and written back on each tick, and anything a mod keeps in a field it never
     * saves would be lost between them. What is cleared is this call's own view: the writes,
     * and the positions found empty (a block can gain a block entity between calls).
     */
    static void begin() {
        Dropped120.tick();
        Gl120.here();
        Loader120.get().side(clientHalf);
        BIOMES.clear();
        WRITES.clear();
        OffThread120.serve();
        READS.clear();
        SECTIONS.putAll(ASIDE);
        ASIDE.clear();
        for (var sections : SECTIONS.values()) {
            sections.asked = false;
            sections.cubes.clear();
            if (!sections.kept) sections.forget();
        }
        LIGHT_READS.clear();
        NO_ENTITY.clear();
    }

    /**
     * The call is over: every block entity a mod changed goes back to Horizon, which keeps it
     * (a mod's own type as opaque NBT). Compared as this side writes them, so a difference is
     * the mod's change and not another serializer's spelling.
     */
    static void finish() {
        Screens120.openingOver();
        placedReady();
        HorizonEntities120.flush();
        PlayerWatch120.flush(PLAYERS.values());
        // Only those that said they changed (setChanged), and those Horizon has no copy from this side of yet; each by
        // turns as the machines tick, and all before a save, for a mod that changes one without saying so.
        boolean all = tellAll;
        for (Map.Entry<Level, Map<Long, BlockEntity>> level : ENTITIES.entrySet()) {
            String dimension = dimension(level.getKey());
            for (Map.Entry<Long, BlockEntity> made : level.getValue().entrySet()) {
                BlockEntity entity = made.getValue();
                boolean had = !ENTITY_NBT.getOrDefault(entity, "").isEmpty();
                if (!all && had && later(entity, made.getKey())) continue;
                if (!all && had && !CHANGED.contains(entity) && !quiet(entity)
                        && (!machinesTick || Math.floorMod(turn(made.getKey()), TURNS) != machineTicks % TURNS)) continue;
                String now;
                try {
                    now = entity.saveWithFullMetadata().toString();
                } catch (RuntimeException e) {
                    log("a block entity didn't save: " + e);
                    continue;
                }
                if (now.equals(ENTITY_NBT.get(entity))) continue;
                BlockPos pos = BlockPos.of(made.getKey());
                event.accept("setBlockEntity",
                        new Object[] {dimension, pos.getX(), pos.getY(), pos.getZ(), now});
                // Horizon has this now: only a later change goes back.
                ENTITY_NBT.put(entity, now);
                WAITING.remove(entity);
            }
        }
        CHANGED.clear();
    }

    /** Whether the call is the machines' tick, and how many of those there were; whether it is the one before a save. */
    private static boolean machinesTick, tellAll;
    private static long machineTicks;
    /** Changed in their tick and not told yet: since which tick. */
    private static final Map<BlockEntity, Long> WAITING = new java.util.IdentityHashMap<>();
    private static final int TOLD_EVERY = 40, TURNS = 64;

    /** Spreads the block entities over the turns. */
    private static int turn(long key) {
        return (int) (key * 0x9E3779B97F4A7C15L >>> 40);
    }

    /**
     * Whether what a machine's own tick changed in it waits: it is told every fortieth tick, and before the world is saved
     * ({@link #tellWaiting}). Written out each tick, that was a third of a factory's. Not one beside a player with a menu
     * open, nor one whose shape or signal Horizon asks for as it changes.
     */
    private static boolean later(BlockEntity entity, long key) {
        if (!machinesTick || !CHANGED.contains(entity) && !WAITING.containsKey(entity)) return false;
        Long since = WAITING.get(entity);
        if (since == null) {
            BlockState state = entity.getBlockState();
            if (state.getBlock().hasDynamicShape() || state.isSignalSource() || state.hasAnalogOutputSignal()) return false;
            // Vanilla's are Horizon's own (a chest beside a funnel): told at once, or what was taken out is there twice.
            if ("minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) return false;
            WAITING.put(entity, since = machineTicks - Math.floorMod(turn(key), TOLD_EVERY / 2));
        }
        boolean looked = false;
        for (var player : PLAYERS.values()) {
            looked |= player.containerMenu != player.inventoryMenu && player.blockPosition().distSqr(entity.getBlockPos()) < 100;
        }
        if (!looked && machineTicks - since < TOLD_EVERY) return true;
        WAITING.remove(entity);
        CHANGED.add(entity);
        return false;
    }

    /** What waits ({@link #later}) is told now: as chunks leave; and before the world is saved `all`, whether they said they changed or not. */
    public static Object[] tellWaiting(String dimension, boolean all) {
        begin();
        level(dimension);
        CHANGED.addAll(WAITING.keySet());
        tellAll = all;
        try {
            finish();
        } finally {
            tellAll = false;
        }
        return new Object[] {"true"};
    }

    /** Block entities that said they changed since the last call's end (BlockEntityChangedMixin). */
    private static final Set<BlockEntity> CHANGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** A block told to those who see it (sendBlockUpdated): what its block entity shows them changed, said or not. */
    public static synchronized void updated(Level level, BlockPos pos) {
        BlockEntity entity = ENTITIES.getOrDefault(level, Map.of()).get(pos.asLong());
        if (entity == null) return;
        CHANGED.add(entity);
        Render120.touched(entity);
        ClientBlockEntities120.told(entity);
    }

    /**
     * Whether a block entity's own setChanged stands in for vanilla's (Mekanism's): what it changes is not heard of,
     * and it is looked at after every call it was in.
     */
    private static boolean quiet(BlockEntity entity) {
        return QUIET.get(entity.getClass());
    }

    private static final ClassValue<Boolean> QUIET = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            // This method alone, never the class's list of them: that loads every class they name, a mod's that isn't
            // here among them (Create's name ComputerCraft's).
            try {
                var lookup = java.lang.invoke.MethodHandles.publicLookup();
                var found = lookup.findVirtual(type, SET_CHANGED, java.lang.invoke.MethodType.methodType(void.class));
                return lookup.revealDirect(found).getDeclaringClass() != BlockEntity.class;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return true;
            }
        }
    };
    /** BlockEntity.setChanged's name as it runs here (Fabric's games run under other names). */
    private static final String SET_CHANGED = setChangedName();

    private static String setChangedName() {
        // The only method of BlockEntity's own that takes nothing, gives nothing, is public and that Container has too.
        for (var method : BlockEntity.class.getDeclaredMethods()) {
            if (method.getParameterCount() != 0 || method.getReturnType() != void.class || !java.lang.reflect.Modifier.isPublic(method.getModifiers())) continue;
            for (var other : net.minecraft.world.Container.class.getMethods()) {
                if (other.getParameterCount() == 0 && other.getName().equals(method.getName())) return method.getName();
            }
        }
        return "setChanged";
    }

    /** A block entity said it changed (its setChanged). */
    public static void changed(BlockEntity entity) {
        CHANGED.add(entity);
        Render120.touched(entity);
    }

    /**
     * The block entity of a mod's block that Horizon holds as the vanilla one the block is modelled on, which can't stand
     * there: the block makes its own, with what the other had.
     */
    private static BlockEntity ownKind(BlockState state, BlockPos pos, net.minecraft.nbt.CompoundTag tag) {
        var id = ResourceLocation.tryParse(tag.getString("id"));
        if (id == null || !"minecraft".equals(id.getNamespace()) || !(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block)) return null;
        var type = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.get(id);
        if (type == null || type.isValid(state)) return null;
        BlockEntity own = block.newBlockEntity(pos.immutable(), state);
        if (own != null) own.load(tag);
        return own;
    }

    /**
     * Level.getBlockEntity of a mirror level: the one this call already made there, else
     * Horizon's, loaded as a chunk loads it (BlockEntity.loadStatic, so a mod's own type is
     * made by its own code from its own NBT). Null where Horizon has none.
     */
    public static BlockEntity blockEntity(Level level, BlockPos pos) {
        // (Only on Horizon's own thread: a mod's reads blocks elsewhere, and does without what they hold.)
        if (!here.getAsBoolean()) return null;
        if (clientHalf) {
            BlockEntity copy = ClientBlockEntities120.at(level, pos);
            if (copy != null) return copy;
        }
        long key = pos.asLong();
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        BlockEntity known = made == null ? null : made.get(key);
        if (known != null && key == removing) return known;
        if (known != null) {
            // Still the block it belongs to: the same object, as a chunk would keep it. The
            // state can still have moved on under it (a furnace lighting), so it is told.
            BlockState now = blockState(level, pos);
            if (known.getType().isValid(now)) {
                if (known.getBlockState() != now) known.setBlockState(now);
                return known;
            }
            // The block there is another one now: that block entity is gone with it.
            made.remove(key);
            ENTITY_NBT.remove(known);
        }
        java.util.Set<Long> none = NO_ENTITY.get(level);
        if (none != null && none.contains(key)) return null;
        if (level.isOutsideBuildHeight(pos)) return null;
        Object[] answer = call.apply("blockEntity",
                new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        String snbt = answer.length > 0 && answer[0] instanceof String s ? s : null;
        BlockEntity entity = snbt == null ? null : load(level, pos, snbt);
        if (entity == null && snbt == null) {
            // A mod's block that has one, where Horizon has none (placed by a command, or by a
            // structure): a chunk makes it with the block (LevelChunk.setBlockState), so it is
            // made here, and goes to Horizon with what the call changed. Vanilla's blocks'
            // are Horizon's to make.
            BlockState state = blockState(level, pos);
            if (state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block
                    && !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) {
                BlockEntity fresh = block.newBlockEntity(pos.immutable(), state);
                if (fresh != null) {
                    addBlockEntity(level, fresh);
                    return fresh;
                }
            }
        }
        if (entity == null) {
            NO_ENTITY.computeIfAbsent(level, l -> new java.util.HashSet<>()).add(key);
            return null;
        }
        keep(level, key, entity, entity.saveWithFullMetadata().toString());
        loaded(entity, false);
        return entity;
    }

    /** What Horizon had in a vanilla block entity when it was last read, by the object the mods know. */
    private static final Map<BlockEntity, String> HAD = new java.util.WeakHashMap<>();
    /** At most this many are read before each tick. */
    private static final int MOST_VANILLA = 512;

    /**
     * Before the mods' machines tick: the vanilla block entities they have looked at, and may hold on to
     * (a chest beside a funnel, by its item handler), hold what Horizon has in them now: a player took
     * something out, a hopper put something in. The same object while its block stands, as a chunk
     * keeps it; one whose block is gone hears it.
     */
    private static void vanillas(Level level) {
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        if (made == null || call == null) return;
        int read = 0;
        for (var entry : new ArrayList<>(made.entrySet())) {
            BlockEntity entity = entry.getValue();
            var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType());
            if (type == null || !"minecraft".equals(type.getNamespace())) continue;
            if (++read > MOST_VANILLA) break;
            BlockPos pos = BlockPos.of(entry.getKey());
            Object[] answer = call.apply("blockEntity", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
            String now = answer != null && answer.length > 0 && answer[0] instanceof String s ? s : null;
            if (now == null || !entity.getType().isValid(blockState(level, pos))) {
                removeBlockEntity(level, pos);
                continue;
            }
            if (now.equals(HAD.put(entity, now))) continue;
            try {
                entity.load(net.minecraft.nbt.TagParser.parseTag(now));
                ENTITY_NBT.put(entity, entity.saveWithFullMetadata().toString());
                CHANGED.remove(entity);
            } catch (Exception e) {
                log("the block entity at " + pos.toShortString() + " was not read again: " + e);
            }
        }
    }

    /** Horizon's block entity NBT as a 1.20.1 block entity; null when it can't be read. */
    private static BlockEntity load(Level level, BlockPos pos, String snbt) {
        openFirst();
        try {
            var tag = net.minecraft.nbt.TagParser.parseTag(snbt);
            BlockState state = blockState(level, pos);
            BlockEntity entity = ownKind(state, pos, tag);
            if (entity == null) entity = BlockEntity.loadStatic(pos.immutable(), state, tag);
            if (entity != null) joins(entity, level);
            return entity;
        } catch (Exception e) {
            // A type 1.20.1 hasn't got, or NBT it won't read: no block entity there.
            log("the block entity at " + pos.toShortString() + " didn't load: " + e);
            return null;
        }
    }

    /**
     * Level.addFreshEntity on a mirror level. Horizon owns this world's entities and a mirror
     * level has nowhere to put one, so an item a mod drops or ejects is sent for Horizon to
     * spawn (a chest spilling its contents, a machine putting its output into the world), and
     * anything else is turned away until entities are a phase of their own.
     *
     * <p>The stack crosses as its id, count and damage, as the held one does. What a mod put
     * in its NBT (an enchantment, a mod's own tag) is lost on the way, and will keep being
     * lost until the downgrade tables land.
     *
     * @return whether the entity was taken, which is what vanilla's caller reads.
     */
    public static boolean addEntity(Level level, net.minecraft.world.entity.Entity entity) {
        if (clientHalf) return false;
        // A mod's own entity lives in the mirror, with its mod's code (Entities120).
        if (gameTesting || Entities120.modded(entity)) return Entities120.add(level, entity);
        // A vanilla entity the mods' code made (the cow a sheared moobloom turns into, an arrow, lit
        // TNT, a minecart): Horizon's, as vanilla's are, from the entity as 1.20.1 saves it.
        if (!(entity instanceof net.minecraft.world.entity.item.ItemEntity) && !(entity instanceof net.minecraft.world.entity.ExperienceOrb)) {
            var tag = new net.minecraft.nbt.CompoundTag();
            if (entity.save(tag)) {
                event.accept("spawnEntity", new Object[] {dimension(level), tag.toString()});
                return true;
            }
        }
        // Experience a kill or a furnace gives: Horizon's own orbs, of the same value.
        if (entity instanceof net.minecraft.world.entity.ExperienceOrb orb) {
            event.accept("spawnXp", new Object[] {dimension(level), orb.getX(), orb.getY(), orb.getZ(), orb.getValue()});
            return true;
        }
        if (!(entity instanceof net.minecraft.world.entity.item.ItemEntity dropped)) {
            notEntities(entity);
            return false;
        }
        ItemStack stack = dropped.getItem();
        if (stack.isEmpty()) return false;
        var motion = dropped.getDeltaMovement();
        // The whole stack as 1.20.1 saves it, not just its name and count: an enchanted tool a
        // machine spat out keeps its enchantments, a renamed one its name. Horizon runs it
        // through vanilla's own 1.20.1 -> 26.3 fixes on the other side.
        spawnedItems++;
        HorizonEntities120.born(dropped);
        event.accept("spawnItem", new Object[] {
            dimension(level), dropped.getX(), dropped.getY(), dropped.getZ(),
            motion.x, motion.y, motion.z,
            stack.save(new net.minecraft.nbt.CompoundTag()).toString(),
        });
        return true;
    }

    /** Said once per kind: the entities a mirror level turns away (phase 6 is their own). */
    private static void notEntities(net.minecraft.world.entity.Entity entity) {
        String kind = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                .getKey(entity.getType()).toString();
        Dropped120.note(Dropped120.Kind.LOST, "entity " + kind, "Horizon takes none of this kind from a mod");
        if (TURNED_AWAY.add(kind)) {
            log("a mod put a " + kind + " into the world; only dropped items arrive so far");
        }
    }

    private static final java.util.Set<String> TURNED_AWAY = new java.util.HashSet<>();

    /** Items dropped into the world so far, for {@link #breakBlock} to see whether a break dropped any. */
    private static int spawnedItems;

    /**
     * A block entity joins its level, as LevelChunk.setBlockEntity has it: its level, then
     * clearRemoved, where many mods sign their machine up (a multiblock's part, a network's node).
     */
    private static void joins(BlockEntity entity, Level level) {
        entity.setLevel(level);
        try {
            entity.clearRemoved();
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror120: the block entity at " + entity.getBlockPos().toShortString() + " failed as it joined: " + e);
        }
    }

    /** ... and leaves it with its block. */
    private static void leaves(BlockEntity entity) {
        try {
            if (!entity.isRemoved()) entity.setRemoved();
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror120: the block entity at " + entity.getBlockPos().toShortString() + " failed as it left: " + e);
        }
    }

    /** The mirror players' connections, by themselves. */
    private static final Map<net.minecraft.network.Connection, ServerPlayer> CONNECTIONS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** Whose connection it is; null: no player's. */
    public static ServerPlayer playerOf(net.minecraft.network.Connection connection) {
        return CONNECTIONS.get(connection);
    }

    /**
     * The world's folder as the mods know it (MinecraftServer.getWorldPath): one of their own in the open
     * world's, made for them, so what they write there stays with that world.
     */
    static void worldFolder(java.nio.file.Path folder) {
        try {
            java.nio.file.Files.createDirectories(folder);
        } catch (java.io.IOException e) {
            System.err.println("Mirror120: the mods' world folder can't be made: " + e);
        }
        var at = storage();
        ((dev.horizonlab.platform120.mixin.LevelStorageAccessAccess) at).horizon$setLevelDirectory(
                new net.minecraft.world.level.storage.LevelStorageSource.LevelDirectory(folder));
        // The paths it worked out before were another world's.
        for (var field : net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class.getDeclaredFields()) {
            if (field.getType() != Map.class) continue;
            if (Allocate.unsafe().getObject(at, Allocate.unsafe().objectFieldOffset(field)) instanceof Map<?, ?> known) known.clear();
        }
    }

    /** A mod keeps a chunk loaded, or no longer. */
    public static void forceChunk(Level level, net.minecraft.world.level.ChunkPos pos, boolean on) {
        emit("forceChunk", new Object[] {dimension(level), pos.x, pos.z, on});
    }

    /** Vanilla's entities live here too, with no Horizon to have them. */
    private static boolean gameTesting;

    /** The mods' game tests, one call in a world of air (GameTests120). */
    public static Object[] gameTests(String only) {
        gameTesting = true;
        begin();
        try {
            return new Object[] {String.join("\n", GameTests120.run(only))};
        } finally {
            finish();
        }
    }

    /** A tick of the level a game test is in: its due blocks, its block entities, its entities. */
    static void gameTestTick(ServerLevel level) {
        long time = level.getGameTime() + 1;
        worldData.setGameTime(time);
        runDueTicks(level, time);
        for (var entry : new HashMap<>(ENTITIES.getOrDefault(level, Map.of())).entrySet()) {
            BlockPos pos = BlockPos.of(entry.getKey());
            BlockState state = blockState(level, pos);
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block)) continue;
            @SuppressWarnings({"rawtypes", "unchecked"})
            net.minecraft.world.level.block.entity.BlockEntityTicker ticker = block.getTicker(level, state, entry.getValue().getType());
            if (ticker != null) ticker.tick(level, pos, state, entry.getValue());
        }
        Entities120.tick(level);
    }

    /**
     * Mojang's services, which the mods' side never calls: no names looked up, no keys checked. The players
     * this side knows are found; any other has the id an offline name has.
     */
    private static void services(net.minecraft.server.MinecraftServer server) {
        var nobody = (com.mojang.authlib.GameProfileRepository) java.lang.reflect.Proxy.newProxyInstance(
                com.mojang.authlib.GameProfileRepository.class.getClassLoader(),
                new Class<?>[] {com.mojang.authlib.GameProfileRepository.class},
                (proxy, method, args) -> method.getReturnType() == java.util.Optional.class ? java.util.Optional.empty()
                        : method.getName().equals("hashCode") ? (Object) 0 : method.getName().equals("equals") ? (Object) (proxy == args[0])
                        : method.getName().equals("toString") ? "nobody" : null);
        var services = new net.minecraft.server.Services(null, com.mojang.authlib.yggdrasil.ServicesKeySet.EMPTY, nobody,
                new net.minecraft.server.players.GameProfileCache(nobody, new java.io.File("horizon-mirror", "usercache.json")));
        for (var field : net.minecraft.server.MinecraftServer.class.getDeclaredFields()) {
            if (field.getType() == net.minecraft.server.Services.class) Allocate.unsafe().putObject(server, Allocate.unsafe().objectFieldOffset(field), services);
        }
    }

    /** Each player's permission level, as their game's state last had it. */
    private static final Map<java.util.UUID, Integer> PERMISSIONS = new java.util.concurrent.ConcurrentHashMap<>();

    public static int permission(java.util.UUID player) {
        return player == null ? 0 : PERMISSIONS.getOrDefault(player, 0);
    }

    static void permission(java.util.UUID player, int level) {
        PERMISSIONS.put(player, level);
    }

    /** MinecraftServer.getLevel of a dimension nobody has been to yet: there is one, as a server has all of its. */
    public static ServerLevel levelAsked(net.minecraft.resources.ResourceKey<Level> key) {
        if (SERVER_LEVELS.containsKey(key)) return null;
        String id = key.location().toString();
        boolean known = id.equals("minecraft:overworld") || id.equals("minecraft:the_nether") || id.equals("minecraft:the_end")
                || registries.registry(Registries.LEVEL_STEM).map(r -> r.containsKey(key.location())).orElse(false);
        return known ? level(id) : null;
    }

    /** The client's own copy of a mod's entity (ClientEntities120), if one is kept. */
    public static net.minecraft.world.entity.Entity clientEntity(Level level, int id) {
        return ClientEntities120.byId(level, id);
    }

    /** Level.setBlockEntity: a mod's own, for this call and for Horizon when it ends. */
    public static void addBlockEntity(Level level, BlockEntity entity) {
        if (clientHalf) return;
        joins(entity, level);
        keep(level, entity.getBlockPos().asLong(), entity, "");
        loaded(entity, true);
    }

    /** New ones placed in this call: told they are ready once it is over (a block's setPlacedBy gives them the rest). */
    private static final List<BlockEntity> PLACED = new ArrayList<>();

    /** A mod's block entity is in the level now, as its chunk would say (Fabric's event); `placed`: new. */
    private static void loaded(BlockEntity entity, boolean placed) {
        if (!(entity.getLevel() instanceof ServerLevel level)) return;
        var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType());
        if (type == null || "minecraft".equals(type.getNamespace())) return;
        try {
            Loader120.get().blockEntityLoaded(entity, level);
        } catch (RuntimeException | LinkageError e) {
            log(kind(entity) + " at " + entity.getBlockPos().toShortString() + " failed to load: " + e);
        }
        if (placed) PLACED.add(entity);
        else ready(entity);
    }

    private static void ready(BlockEntity entity) {
        if (entity.isRemoved()) return;
        try {
            Loader120.get().blockEntityReady(entity);
        } catch (RuntimeException | LinkageError e) {
            log(kind(entity) + " at " + entity.getBlockPos().toShortString() + " failed as it came: " + e);
        }
    }

    private static void placedReady() {
        for (int i = 0; i < PLACED.size() && i < 4096; i++) ready(PLACED.get(i));
        PLACED.clear();
    }

    /** Level.removeBlockEntity: gone for the rest of this call. */
    public static void removeBlockEntity(Level level, BlockPos pos) {
        if (clientHalf) return;
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        if (made != null) {
            BlockEntity gone = made.remove(pos.asLong());
            if (gone != null) {
                ENTITY_NBT.remove(gone);
                // It hears it is taken from the level, as LevelChunk.removeBlockEntity tells it: a
                // machine leaves its network here (Create's shafts stop, at once).
                NO_ENTITY.computeIfAbsent(level, l -> new java.util.HashSet<>()).add(pos.asLong());
                try {
                    if (!gone.isRemoved()) gone.setRemoved();
                } catch (RuntimeException | LinkageError e) {
                    log("the block entity at " + pos.toShortString() + " failed as it went: " + e);
                }
            }
        }
        NO_ENTITY.computeIfAbsent(level, l -> new java.util.HashSet<>()).add(pos.asLong());
    }

    /** A block entity of this call, and what it held when it was made. */
    private static void keep(Level level, long key, BlockEntity entity, String nbt) {
        ENTITIES.computeIfAbsent(level, l -> new HashMap<>()).put(key, entity);
        ENTITY_NBT.put(entity, nbt);
        java.util.Set<Long> none = NO_ENTITY.get(level);
        if (none != null) none.remove(key);
    }

    /** Level.getBlockState of a mirror level: this call's own write, else Horizon's block. */
    public static BlockState blockState(Level level, BlockPos pos) {
        if (!here.getAsBoolean()) return OffThread120.blockState(level, pos);
        Map<Long, BlockState> writes = WRITES.get(level);
        if (writes != null) {
            BlockState written = writes.get(pos.asLong());
            if (written != null) return written;
        }
        if (level.isOutsideBuildHeight(pos)) return Blocks.VOID_AIR.defaultBlockState();
        Map<Long, BlockState> read = READS.computeIfAbsent(level, l -> new HashMap<>());
        BlockState known = read.get(pos.asLong());
        if (known == null) known = inSection(level, pos);
        if (known == null && known(level).kept && section(level, pos)) known = inSection(level, pos);
        if (known != null) return known;
        if (lookingFrom == null && !HorizonEntities120.mobsTicking() && section(level, pos)) return inSection(level, pos);
        // Not read yet: this position and the ones around it, in one call. Code that looks at a
        // block almost always looks at its neighbours too (what a pipe connects to, whether a
        // crop has soil under it), and one round trip for the lot beats one each.
        fill(level, pos, read);
        known = read.get(pos.asLong());
        // Where Horizon has no chunk loaded: air, as vanilla reads an unloaded position.
        return known == null ? Blocks.AIR.defaultBlockState() : known;
    }

    /** Each mirror level's light engine (Light120), made when first asked for. */
    private static final Map<Level, Light120> LIGHTS = new HashMap<>();

    /** A mirror level's light engine: Horizon's light. */
    public static synchronized net.minecraft.world.level.lighting.LevelLightEngine lightEngine(Level level) {
        return LIGHTS.computeIfAbsent(level, Light120::new);
    }

    /** Light Horizon has at `pos` (sky << 4 | block), read once per call; 15 sky where unloaded. */
    static int light(Level level, BlockPos pos) {
        Map<Long, Integer> read = LIGHT_READS.computeIfAbsent(level, l -> new HashMap<>());
        Integer known = read.get(pos.asLong());
        if (known != null) return known;
        Object[] answer = call.apply("light", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        int light = answer.length > 0 && answer[0] instanceof Integer i ? i : 0xF0;
        read.put(pos.asLong(), light);
        return light;
    }

    /** Light read this call, by level and position (as READS keeps blocks). */
    private static final Map<Level, Map<Long, Integer>> LIGHT_READS = new HashMap<>();

    /**
     * Which of `chunks` (ChunkPos.asLong) Horizon has loaded in `level`, in one call: a
     * position in a chunk it doesn't have reads "" (blockStates).
     */
    static Set<Long> loadedChunks(Level level, long[] chunks) {
        Set<Long> out = new HashSet<>();
        if (chunks.length == 0) return out;
        int[] ask = new int[chunks.length * 3];
        for (int i = 0; i < chunks.length; i++) {
            ask[i * 3] = net.minecraft.world.level.ChunkPos.getX(chunks[i]) << 4;
            ask[i * 3 + 1] = level.getMinBuildHeight();
            ask[i * 3 + 2] = net.minecraft.world.level.ChunkPos.getZ(chunks[i]) << 4;
        }
        Object[] answer = call.apply("blockStates", new Object[] {dimension(level), ask});
        if (answer.length == 0 || !(answer[0] instanceof String[] names)) return out;
        for (int i = 0; i < chunks.length && i < names.length; i++) if (!names[i].isEmpty()) out.add(chunks[i]);
        return out;
    }

    /** The mods' entities of `dimension`, as a save keeps them (Entities120.save). */
    public static Object[] saveEntities(String dimension) {
        begin();
        try {
            return new Object[] {Entities120.save(level(dimension))};
        } finally {
            finish();
        }
    }

    /** Entities a save kept, back into `dimension`; how many came. */
    public static Object[] loadEntities(String dimension, String[] saved) {
        begin();
        try {
            return new Object[] {Entities120.load(level(dimension), saved)};
        } finally {
            finish();
        }
    }

    /** The world closed: the mods' entities go with it. */
    public static Object[] clearEntities() {
        Entities120.clear();
        return new Object[0];
    }

    /**
     * The 4x4x4 cube (on the grid of four) holding `pos` into `read`, in one call: a feature
     * reads across its area (a tree its column and crown), and whole cubes read once each beat
     * overlapping 3x3x3s around each miss.
     */
    private static void fill(Level level, BlockPos pos, Map<Long, BlockState> read) {
        long whole = BlockPos.asLong(pos.getX() & ~3, pos.getY() & ~3, pos.getZ() & ~3);
        boolean away = away(pos);
        if (away) {
            if (aroundIn != level || AROUND.size() > 20000) {
                AROUND.clear();
                aroundIn = level;
            }
            var kept = AROUND.get(whole);
            if (kept != null && looks - kept.at() < AROUND_LASTS) {
                kept.states().forEach(read::putIfAbsent);
                return;
            }
        }
        ask(level, pos, read);
        if (!away) return;
        var states = new HashMap<Long, BlockState>();
        for (int i = 0; i < 64; i++) {
            long key = BlockPos.asLong((pos.getX() & ~3) + (i & 3), (pos.getY() & ~3) + (i >> 4), (pos.getZ() & ~3) + (i >> 2 & 3));
            var state = read.get(key);
            if (state != null) states.put(key, state);
        }
        // Not all at once again: each lasts a little longer or shorter.
        AROUND.put(whole, new Around(looks - (int) (whole * 0x9E3779B97F4A7C15L >>> 59), states));
    }

    /**
     * What the client's half saw away from the player, kept for a while: every tick mods look at hundreds of places around
     * for a leaf to fall or a firefly to rise, and each was asked of Horizon again. What is near is always asked.
     */
    private record Around(int at, Map<Long, BlockState> states) {}

    private static final Map<Long, Around> AROUND = new HashMap<>();
    private static Level aroundIn;
    /** The player looked around from, while the client's half ticks and draws ({@link #hud}); null else. */
    private static BlockPos lookingFrom;
    private static int looks;
    private static final int AROUND_LASTS = 100, NEAR = 8;

    private static boolean away(BlockPos pos) {
        var from = lookingFrom;
        return from != null && (Math.abs(pos.getX() - from.getX()) > NEAR || Math.abs(pos.getY() - from.getY()) > NEAR
                || Math.abs(pos.getZ() - from.getZ()) > NEAR);
    }

    /**
     * The 16x16x16 sections a call looks through: past {@link #CUBES} cubes of one the rest of it is asked for at once.
     * What the call itself sets and what it read before come first.
     */
    private static final class Sections {
        final Map<Long, Integer> cubes = new HashMap<>();
        final Map<Long, BlockState[]> whole = new HashMap<>();
        /** Those of `whole` read where no chunk is loaded: good for the call alone. */
        final Set<Long> gone = new HashSet<>();
        long last = Long.MIN_VALUE;
        BlockState[] lastStates;
        /** Asked in this call what changed; and whether Horizon says so (of land being generated it doesn't): kept from call to call then. */
        boolean asked, kept;
        /** Horizon's number of the last answer. */
        long blocksAt;

        void forget() {
            whole.clear();
            gone.clear();
            last = Long.MIN_VALUE;
            lastStates = null;
        }
    }

    private static final int MOST_SECTIONS = 3000;
    /** What is known of a level whose land is being generated in this call, put by until the next. */
    private static final Map<Level, Sections> ASIDE = new java.util.IdentityHashMap<>();

    /**
     * What is known of `level`, as it is now: the sections read in earlier calls, without those of chunks whose blocks changed
     * since. Read anew in each call they were most of a machine's tick.
     */
    private static Sections known(Level level) {
        var sections = SECTIONS.computeIfAbsent(level, l -> new Sections());
        if (sections.asked) return sections;
        sections.asked = true;
        // (Read where no chunk was: it may be there now.)
        if (!sections.gone.isEmpty()) {
            sections.whole.keySet().removeAll(sections.gone);
            sections.gone.clear();
            sections.last = Long.MIN_VALUE;
            sections.lastStates = null;
        }
        if (sections.whole.size() > MOST_SECTIONS) sections.forget();
        var columns = new java.util.LinkedHashSet<Long>();
        for (long key : sections.whole.keySet()) columns.add(net.minecraft.world.level.ChunkPos.asLong(BlockPos.getX(key), BlockPos.getZ(key)));
        int[] at = new int[columns.size() * 2];
        int n = 0;
        for (long column : columns) {
            at[n++] = net.minecraft.world.level.ChunkPos.getX(column);
            at[n++] = net.minecraft.world.level.ChunkPos.getZ(column);
        }
        Object[] answer;
        try {
            answer = call.apply("changed", new Object[] {dimension(level), sections.blocksAt, at});
        } catch (RuntimeException e) {
            answer = null;
        }
        if (answer == null || answer.length < 2 || !(answer[0] instanceof Long blocks) || !(answer[1] instanceof int[] chunks)) {
            // Another world than the level (land being generated), or a game older than the question.
            if (sections.kept) ASIDE.put(level, sections);
            sections = new Sections();
            sections.asked = true;
            SECTIONS.put(level, sections);
            return sections;
        }
        sections.kept = true;
        sections.blocksAt = blocks;
        if (chunks.length > 0) {
            var gone = new HashSet<Long>();
            for (int i = 0; i + 1 < chunks.length; i += 2) gone.add(net.minecraft.world.level.ChunkPos.asLong(chunks[i], chunks[i + 1]));
            sections.whole.keySet().removeIf(key -> gone.contains(net.minecraft.world.level.ChunkPos.asLong(BlockPos.getX(key), BlockPos.getZ(key))));
            sections.last = Long.MIN_VALUE;
            sections.lastStates = null;
        }
        return sections;
    }

    private static final Map<Level, Sections> SECTIONS = new java.util.IdentityHashMap<>();
    private static final int CUBES = 3;

    private static BlockState inSection(Level level, BlockPos pos) {
        var sections = known(level);
        if (sections.whole.isEmpty()) return null;
        long key = BlockPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        if (key != sections.last) {
            sections.last = key;
            sections.lastStates = sections.whole.get(key);
        }
        var states = sections.lastStates;
        return states == null ? null : states[(pos.getY() & 15) << 8 | (pos.getZ() & 15) << 4 | pos.getX() & 15];
    }

    /** A "section" answer's 4096 states (y, z, x), null where it is none. */
    static BlockState[] sectionOf(Object[] answer) {
        if (answer == null || answer.length < 2 || !(answer[0] instanceof String[] names) || !(answer[1] instanceof byte[] blocks)) return null;
        var kinds = new BlockState[names.length];
        for (int i = 0; i < names.length; i++) kinds[i] = names[i].isEmpty() ? Blocks.AIR.defaultBlockState() : state(names[i]);
        var states = new BlockState[4096];
        for (int i = 0; i < 4096; i++) states[i] = kinds[blocks[i * 2] & 255 | (blocks[i * 2 + 1] & 255) << 8];
        return states;
    }

    /** Whether the section `pos` is in was read whole for it. */
    private static boolean section(Level level, BlockPos pos) {
        var sections = known(level);
        int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
        long key = BlockPos.asLong(x, y, z);
        if (!sections.kept && sections.cubes.merge(key, 1, Integer::sum) <= CUBES) return false;
        Object[] answer;
        try {
            answer = call.apply("section", new Object[] {dimension(level), x << 4, y << 4, z << 4});
        } catch (RuntimeException e) {
            return false;
        }
        if (answer == null || answer.length < 2 || !(answer[0] instanceof String[] names) || !(answer[1] instanceof byte[] blocks)) return false;
        var kinds = new BlockState[names.length];
        for (int i = 0; i < names.length; i++) kinds[i] = names[i].isEmpty() ? Blocks.AIR.defaultBlockState() : state(names[i]);
        var states = new BlockState[4096];
        for (int i = 0; i < 4096; i++) {
            int kind = blocks[i * 2] & 255 | (blocks[i * 2 + 1] & 255) << 8;
            states[i] = kinds[kind];
        }
        sections.whole.put(key, states);
        if (answer.length > 2 && Boolean.FALSE.equals(answer[2])) sections.gone.add(key);
        sections.last = Long.MIN_VALUE;
        return true;
    }

    private static void ask(Level level, BlockPos pos, Map<Long, BlockState> read) {
        int[] wanted = new int[3 * 64];
        long[] keys = new long[64];
        int n = 0;
        int x0 = pos.getX() & ~3, y0 = pos.getY() & ~3, z0 = pos.getZ() & ~3;
        for (int dx = 0; dx < 4; dx++) {
            for (int dy = 0; dy < 4; dy++) {
                for (int dz = 0; dz < 4; dz++) {
                    int x = x0 + dx;
                    int y = y0 + dy;
                    int z = z0 + dz;
                    // Already known, or not a position Horizon has: left out of the ask.
                    if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) continue;
                    long key = BlockPos.asLong(x, y, z);
                    if (read.containsKey(key)) continue;
                    wanted[n * 3] = x;
                    wanted[n * 3 + 1] = y;
                    wanted[n * 3 + 2] = z;
                    keys[n] = key;
                    n++;
                }
            }
        }
        if (n == 0) return;
        int[] ask = n * 3 == wanted.length ? wanted : java.util.Arrays.copyOf(wanted, n * 3);
        Object[] answer = call.apply("blockStates", new Object[] {dimension(level), ask});
        if (answer.length == 0 || !(answer[0] instanceof String[] names)) return;
        for (int i = 0; i < n && i < names.length; i++) {
            // "" is Horizon saying it has no chunk there, which reads as air.
            read.put(keys[i], names[i].isEmpty() ? Blocks.AIR.defaultBlockState() : state(names[i]));
        }
    }

    /**
     * The position whose old block is being told it goes (setBlock's onRemove): its block
     * entity is still there for it, whatever block the position holds now, as a chunk keeps it
     * until the block's own onRemove takes it away.
     */
    private static long removing = Long.MIN_VALUE;

    /** Level.setBlock of a mirror level: kept for this call and sent to Horizon. */
    /** Players the mods' code has put to bed: up again here at the next tick, for sleeping is Horizon's from then on. */
    private static final java.util.Set<net.minecraft.server.level.ServerPlayer> SLEPT = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    public static void slept(net.minecraft.server.level.ServerPlayer player, net.minecraft.core.BlockPos pos) {
        SLEPT.add(player);
        event.accept("sleep", new Object[] {player.getUUID().toString(), dimension((ServerLevel) player.level()), (double) pos.getX(),
            (double) pos.getY(), (double) pos.getZ(), 0.0, 0.0});
    }

    private static void up() {
        for (var player : SLEPT) {
            player.clearSleepingPos();
            player.setPose(net.minecraft.world.entity.Pose.STANDING);
        }
        SLEPT.clear();
    }

    /**
     * A mirror player teleported by the mods' code to x y z in `level` (`relative`: the axes
     * given as offsets): moved there in the mirror, and Horizon told to move its player
     * (`teleport`: uuid, dimension, x, y, z, yaw, pitch).
     */
    public static void teleported(ServerPlayer player, ServerLevel level, double x, double y, double z,
            float yRot, float xRot, java.util.Set<net.minecraft.world.entity.RelativeMovement> relative) {
        // (Where to, whatever is `relative`: that says how the client is told, as in ServerGamePacketListenerImpl.teleport.)
        if (level == player.level()) player.absMoveTo(x, y, z, yRot, xRot);
        event.accept("teleport", new Object[] {player.getUUID().toString(), dimension(level), x, y, z, (double) yRot, (double) xRot});
    }

    public static boolean setBlock(Level level, BlockPos pos, BlockState state, int flags) {
        if (clientHalf || level.isOutsideBuildHeight(pos)) return false;
        BlockState before = blockState(level, pos);
        if (before == state) return false;
        long key = pos.asLong();
        // The same block in another state keeps its block entity: read before the write, or one not
        // asked for yet in this call was made anew, empty.
        if (before.getBlock() == state.getBlock() && before.hasBlockEntity()) blockEntity(level, pos);
        WRITES.computeIfAbsent(level, l -> new HashMap<>()).put(key, state);
        event.accept("setBlock", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ(), BlockStateParser.serialize(state), flags});
        // The old block hears it is going, as vanilla's LevelChunk.setBlockState tells it
        // (BlockState.onRemove, after the new state is in): a mod's container block drops what
        // it holds there (a cooking pot's ingredients) and its block entity goes. Only a mod's
        // block: Horizon runs a vanilla block's removal itself, and a chest told twice would
        // drop its contents twice.
        if (!"minecraft".equals(BuiltInRegistries.BLOCK.getKey(before.getBlock()).getNamespace())) {
            removing = key;
            try {
                before.onRemove(level, pos, state, (flags & 64) != 0);
            } catch (RuntimeException | LinkageError e) {
                log("the block at " + pos.toShortString() + " (" + before + ") failed as it went: " + e);
            } finally {
                removing = Long.MIN_VALUE;
            }
        }
        // The block entity the new block has: vanilla's LevelChunk.setBlockState makes it, and
        // a mirror level has no chunks to do it. Made here, so the mod's own code reads it back
        // in this call (a cooking pot it just placed) and Horizon gets it when the call ends.
        if (state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block) {
            // The one already there, when the new state is still its block: vanilla keeps it,
            // and a mod sets a block on the way through its own block entity's code (a jukebox
            // turns itself `has_record=true` while holding the record it was just given). A new
            // one here would be the empty one, and the change would be lost.
            BlockEntity had = ENTITIES.getOrDefault(level, Map.of()).get(key);
            // One left from before Horizon cleared the block here is not this block's.
            if (had != null && had.getType().isValid(state) && had.getType().isValid(before)) {
                // As LevelChunk.setBlockState tells it: its own code reads its state from itself.
                had.setBlockState(state);
                return true;
            }
            BlockEntity entity = block.newBlockEntity(pos.immutable(), state);
            if (entity != null) {
                joins(entity, level);
                // "": never what it saves, so a new one always reaches Horizon.
                keep(level, key, entity, "");
                loaded(entity, true);
                return true;
            }
        }
        // The block there has none now: forget the one the old block had.
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        if (made != null) {
            BlockEntity gone = made.remove(key);
            if (gone != null) {
                ENTITY_NBT.remove(gone);
                leaves(gone);
            }
        }
        return true;
    }

    /**
     * Horizon's state name as a 1.20.1 state. Names are 26.3's: a property 1.20.1 doesn't have
     * is dropped (the block's other properties kept), and a block 1.20.1 doesn't have reads as
     * stone, a solid block where one is (phase 3's placeholder).
     */
    static BlockState state(String name) {
        BlockState known = STATES.get(name);
        if (known != null) return known;
        BlockState state;
        try {
            state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), old(name), false).blockState();
        } catch (Exception e) {
            state = closest(old(name));
        }
        STATES.put(name, state);
        return state;
    }

    /** What blocks and items are called since 1.20.1, and were in it. */
    private static final Map<String, String> RENAMED = Map.of("minecraft:short_grass", "minecraft:grass",
            "minecraft:iron_chain", "minecraft:chain", "minecraft:turtle_scute", "minecraft:scute");

    /** 26.3's name of a block or an item (its states' after it) as 1.20.1 has it. */
    static String old(String name) {
        int bracket = name.indexOf('[');
        String was = RENAMED.get(bracket < 0 ? name : name.substring(0, bracket));
        return was == null ? name : bracket < 0 ? was : was + name.substring(bracket);
    }

    private static BlockState closest(String name) {
        int bracket = name.indexOf('[');
        String id = bracket < 0 ? name : name.substring(0, bracket);
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null || !BuiltInRegistries.BLOCK.containsKey(key)) return Blocks.STONE.defaultBlockState();
        BlockState state = BuiltInRegistries.BLOCK.get(key).defaultBlockState();
        if (bracket < 0) return state;
        for (String pair : name.substring(bracket + 1, name.length() - 1).split(",")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            String prop = pair.substring(0, eq), value = pair.substring(eq + 1);
            var property = state.getBlock().getStateDefinition().getProperty(prop);
            if (property == null) continue;
            state = with(state, property, value);
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState with(BlockState state, net.minecraft.world.level.block.state.properties.Property<T> property, String value) {
        return property.getValue(value).map(v -> state.setValue(property, v)).orElse(state);
    }

    /**
     * A player of Horizon's uses its held item on a block (right-click): vanilla's
     * ServerPlayerGameMode.useItemOn, so the block's own use, Fabric API's UseBlockCallback and
     * the item's useOn run as they do in 1.20.1. Returns the result (0 pass, 1 consumed, 2
     * consumed with a swing) and the held item after: id, count, damage.
     */
    public static Object[] useBlock(String uuid, String name, String dimension, int x, int y, int z, int face,
            double hx, double hy, double hz, int hand, String item, int count, int damage, boolean creative,
            double px, double py, double pz, double yaw, double pitch) {
        begin();
        ServerLevel level = level(dimension);
        ServerPlayer player = player(uuid, name, level);
        stand(player, px, py, pz, yaw, pitch, hx, hy, hz);
        mode(player, creative);
        Loader120.get().around(level, new BlockPos(x, y, z));
        InteractionHand h = hand == 1 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        ItemStack stack = item.startsWith("{") ? heldStack(item) : stack(item, count, damage);
        ItemStack before = stack.copy();
        stack = inHand(player, h, stack);
        BlockHitResult hit = new BlockHitResult(new Vec3(hx, hy, hz), Direction.from3DDataValue(face), new BlockPos(x, y, z), false);
        var menuBefore = player.containerMenu;
        Screens120.forgetTitle(player);
        InteractionResult result = player.gameMode.useItemOn(player, level, stack, h, hit);
        if (result.consumesAction()) Create120.valueBox(player, level, h, hit);
        ItemStack after = player.getItemInHand(h);
        // The clicked block's entity goes back at once, also one that changed without saying so
        // (a tank filled through Fabric's Transfer API).
        BlockEntity held = level.getBlockEntity(new BlockPos(x, y, z));
        if (held != null) changed(held);
        finish();
        int code = !result.consumesAction() ? 0 : result.shouldSwing() ? 2 : 1;
        // A menu the click opened (a cooking pot, a chest): its type and title, for Horizon to
        // show its screen. Empty when none did.
        Object clicked;
        try {
            clicked = level.getBlockEntity(hit.getBlockPos());
        } catch (RuntimeException e) {
            clicked = null;
        }
        String[] menu = opened(player, menuBefore, clicked);
        return new Object[] {code, heldAfter(before, after), after.getCount(), after.getDamageValue(),
                menu == null ? "" : menu[0], menu == null ? "" : menu[1]};
    }

    /**
     * The held stack after a use, for Horizon: its id alone where only its count or wear may have
     * changed (Horizon keeps what it had on it), the whole stack as SNBT when its NBT did (a belt's
     * first shaft) or it is another item with some.
     */
    private static String heldAfter(ItemStack before, ItemStack after) {
        String id = BuiltInRegistries.ITEM.getKey(after.getItem()).toString();
        if (after.isEmpty()) return id;
        var had = before.is(after.getItem()) ? unworn(before) : new net.minecraft.nbt.CompoundTag();
        return unworn(after).equals(had) ? id : after.save(new net.minecraft.nbt.CompoundTag()).toString();
    }

    private static net.minecraft.nbt.CompoundTag unworn(ItemStack stack) {
        var tag = stack.getTag() == null ? new net.minecraft.nbt.CompoundTag() : stack.getTag().copy();
        tag.remove("Damage");
        return tag;
    }

    /**
     * What a call opened for `player`: a menu ({kind, title JSON}), or else a screen the
     * client half opened itself ({"screen:" + its class, ""}), or null.
     */
    private static String[] opened(ServerPlayer player, net.minecraft.world.inventory.AbstractContainerMenu before, Object clicked) {
        String[] menu = Screens120.openedSince(player, before, clicked);
        if (menu != null) return menu;
        String screen = Screens120.clientOpenedSince(player);
        return screen == null ? null : new String[] {"screen:" + screen, ""};
    }


    /**
     * A key binding and a client-tick listener, for the tests, through Fabric's own API as a
     * mod registers them: `key.horizon.probe` on K, and a listener counting its clicks
     * (consumeClick) in each client tick. Gives the clicks counted so far.
     */
    /**
     * Horizon updated the neighbours of these positions (x, y, z each), and a mod's block is
     * among them: each mod's block beside one hears it as vanilla's neighbour updater tells it,
     * its shape updated for the side that changed (BlockState.updateShape, the block replaced or
     * broken when its shape says so) and then its neighborChanged. LibMultipart passes it on to
     * the parts in a container, so a cable joins the cable put beside it. How many heard.
     */
    public static Object[] neighbours(String dimension, int[] positions) {
        begin();
        try {
            ServerLevel level = level(dimension);
            int heard = 0;
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos source = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                Loader120.get().around(level, source);
                graphNodes(level, source);
                BlockState from = level.getBlockState(source);
                for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                    BlockPos at = source.relative(side);
                    BlockState state = level.getBlockState(at);
                    if ("minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) continue;
                    try {
                        BlockState shaped = state.updateShape(side.getOpposite(), from, level, at, source);
                        if (shaped != state) {
                            net.minecraft.world.level.block.Block.updateOrDestroy(state, shaped, level, at, 3);
                        }
                        level.getBlockState(at).neighborChanged(level, at, from.getBlock(), source, false);
                        heard++;
                    } catch (RuntimeException | LinkageError e) {
                        log("the block at " + at.toShortString() + " (" + state + ") failed hearing its neighbour: " + e);
                    }
                }
            }
            return new Object[] {heard};
        } finally {
            finish();
        }
    }

    /** GraphLib's universes (`GraphLibImpl.UNIVERSE`), or none without GraphLib. */
    private static Iterable<?> graphUniverses;
    private static boolean graphLooked;

    /**
     * GraphLib's nodes at `pos` found again, in every universe (`GraphWorld.updateNodes`).
     * GraphLib (Wired Redstone's wire networks) keeps nodes by position and drops them when the
     * mod's own code removes its block; a block Horizon changed (a command, an explosion)
     * never ran that code, and the stale node left a wire placed there later unpowered.
     */
    private static void graphNodes(ServerLevel level, BlockPos pos) {
        if (!graphLooked) {
            graphLooked = true;
            try {
                Object universes = Class.forName("com.kneelawk.graphlib.impl.GraphLibImpl").getField("UNIVERSE").get(null);
                if (universes instanceof Iterable<?> all) graphUniverses = all;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                // No GraphLib.
            }
        }
        if (graphUniverses == null) return;
        for (Object universe : graphUniverses) {
            try {
                Object world = universe.getClass().getMethod("getServerGraphWorld", ServerLevel.class).invoke(universe, level);
                if (world == null) continue;
                var update = world.getClass().getMethod("updateNodes", BlockPos.class);
                update.setAccessible(true);
                update.invoke(world, pos);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                log("GraphLib's nodes at " + pos.toShortString() + " not found again: " + cause);
            }
        }
    }

    /** The mods' block states drawn by code (Models120), baking the client's models first. */
    public static Object[] drawnByCode() {
        setUp();
        return new Object[] {Loader120.get().drawnByCode()};
    }

    /** The quads of the block at a position, as its own model draws it there (Models120.render). */
    public static Object[] renderBlock(String dimension, int x, int y, int z) {
        begin();
        try {
            return Loader120.get().render(level(dimension), new BlockPos(x, y, z));
        } finally {
            finish();
        }
    }

    /**
     * A mod's entity made at (x, y, z), as `/summon` makes one (SummonCommand.createEntity):
     * from `nbt` (SNBT, "" for none) when given, else made new and finalized as a command's
     * spawn. Its id, or -1 when there is no such type or it can't be made here.
     */
    public static Object[] summon(String dimension, String type, double x, double y, double z, String nbt) {
        begin();
        try {
            ServerLevel level = level(dimension);
            var entityType = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
            if (entityType == null) return new Object[] {-1};
            net.minecraft.world.entity.Entity entity;
            if (nbt.isEmpty()) {
                entity = entityType.create(level);
            } else {
                var tag = net.minecraft.nbt.TagParser.parseTag(nbt);
                tag.putString("id", type);
                entity = net.minecraft.world.entity.EntityType.loadEntityRecursive(tag, level, e -> {
                    e.moveTo(x, y, z, e.getYRot(), e.getXRot());
                    return e;
                });
            }
            if (entity == null) return new Object[] {-1};
            entity.moveTo(x, y, z, entity.getYRot(), entity.getXRot());
            if (nbt.isEmpty() && entity instanceof net.minecraft.world.entity.Mob mob) {
                mob.finalizeSpawn(level, level.getCurrentDifficultyAt(entity.blockPosition()),
                        net.minecraft.world.entity.MobSpawnType.COMMAND, null, null);
            }
            if (!level.addFreshEntity(entity)) return new Object[] {-1};
            for (var passenger : entity.getPassengers()) level.addFreshEntity(passenger);
            return new Object[] {entity.getId()};
        } catch (Exception | LinkageError e) {
            log("a " + type + " couldn't be made: " + e);
            return new Object[] {-1};
        } finally {
            finish();
        }
    }

    /** The mods' entity types (not vanilla's), for Horizon's commands to know. */
    public static Object[] modEntityTypes() {
        return new Object[] {net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.keySet().stream()
                .filter(id -> !"minecraft".equals(id.getNamespace()))
                .map(Object::toString).sorted().toArray(String[]::new)};
    }

    /**
     * Horizon replaced a mod's block at a position by another (a command, a piston, a fluid that
     * washed it away): its own going runs (onRemove: a container drops what it holds, a shaft leaves
     * its network), with its block entity as Horizon last held it.
     */
    public static Object[] removed(String dimension, int x, int y, int z, String oldState, String newState, String entity) {
        begin();
        try {
            ServerLevel level = level(dimension);
            BlockPos pos = new BlockPos(x, y, z);
            BlockState old = state(oldState), now = state(newState);
            long k = pos.asLong();
            READS.computeIfAbsent(level, l -> new HashMap<>()).put(k, old);
            BlockEntity kept = entity.isEmpty() ? null : load(level, pos, entity);
            if (kept != null) keep(level, k, kept, entity);
            READS.get(level).put(k, now);
            removing = k;
            try {
                old.onRemove(level, pos, now, false);
            } catch (RuntimeException | LinkageError e) {
                log(old + " going failed: " + e);
            } finally {
                removing = Long.MIN_VALUE;
            }
            var made = ENTITIES.get(level);
            if (made != null) made.remove(k);
            return new Object[] {kept != null};
        } finally {
            finish();
        }
    }

    /**
     * The mods' blocks Horizon put down itself (a command's), which their code didn't hear of: each
     * is told as LevelChunk.setBlockState tells one (a track joins its network). How many.
     */
    public static Object[] blocksPlaced(String dimension, int[] positions, String[] data) {
        begin();
        ServerLevel level = level(dimension);
        int told = 0;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            BlockState state = blockState(level, pos);
            if ("minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) continue;
            try {
                state.onPlace(level, pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), false);
                told++;
                String given = data[i / 3];
                var entity = given.isEmpty() ? null : blockEntity(level, pos);
                if (entity != null) {
                    // Over what it has, as BlockInput.place loads it.
                    var tag = entity.saveWithoutMetadata();
                    tag.merge(net.minecraft.nbt.TagParser.parseTag(given));
                    entity.load(tag);
                    entity.setChanged();
                }
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                log("the data for the block at " + pos.toShortString() + " didn't read: " + e.getMessage());
            } catch (RuntimeException | LinkageError e) {
                log("the block at " + pos.toShortString() + " (" + state + ") failed as it came: " + e);
            }
        }
        finish();
        return new Object[] {told};
    }

    /**
     * A tick of the mods' entities in `dimension` (Entities120.tick), and where they are after:
     * {numbers, types, categories} as Entities120.snapshot gives them, who rides what (Riders120) and what players
     * bump into (Solids120). `keys`: what each player holds (their input packet's flags).
     */
    public static Object[] tickEntities(String dimension, String[] uuids, String[] names, double[] at, int[] keys, double[] others) {
        return PlayerWatch120.withItems(PLAYERS.values(), () -> tickEntitiesNow(dimension, uuids, names, at, keys, others));
    }

    private static Object[] tickEntitiesNow(String dimension, String[] uuids, String[] names, double[] at, int[] keys, double[] others) {
        begin();
        try {
            ServerLevel level = level(dimension);
            // Horizon's players in this level, where they stand: what a mob's checkDespawn and
            // its goals (a golem looking for a player, a cow following wheat) ask the level for.
            List<ServerPlayer> here = new ArrayList<>();
            for (int i = 0; i < uuids.length && i * 3 + 2 < at.length; i++) {
                ServerPlayer player = player(uuids[i], names[i], level);
                // A rider is where its vehicle puts it.
                if (!player.isPassenger()) player.setPos(at[i * 3], at[i * 3 + 1], at[i * 3 + 2]);
                here.add(player);
            }
            synchronized (PRESENT) {
                PRESENT.put(level, here);
            }
            // The blocks the last few mob ticks read, again: a mob's goals and collisions read
            // the same blocks tick after tick, a round trip to Horizon per 4x4x4 cube each
            // (most of a tick's time with a hundred mobs). Kept MOB_READS_TICKS ticks, with
            // this side's own writes in: a block Horizon changed meanwhile is seen that late.
            Map<Long, BlockState> kept = MOB_READS.get(level);
            if (kept != null && MOB_READS_AGE.merge(level, 1, Integer::sum) <= MOB_READS_TICKS) {
                READS.put(level, kept);
            } else {
                MOB_READS_AGE.remove(level);
            }
            HorizonEntities120.cells(true);
            try {
                Entities120.tick(level);
            } finally {
                HorizonEntities120.cells(false);
            }
            Map<Long, BlockState> read = READS.computeIfAbsent(level, l -> new HashMap<>());
            Map<Long, BlockState> wrote = WRITES.get(level);
            if (wrote != null) read.putAll(wrote);
            MOB_READS.put(level, read);
            String riding = Riders120.tick(here, keys);
            ClientEntities120.tick(level, here);
            var all = Entities120.snapshot(level);
            return new Object[] {all[0], all[1], all[2], riding, Solids120.near(Entities120.all(level), here, others)};
        } finally {
            finish();
        }
    }

    /**
     * NaturalSpawner.spawnMobsForChunkGeneration's attempt at column (x, z) of a chunk being
     * generated, for one of the mods' types Horizon picked from the biome's creatures: the
     * type's surface there, its placement and rules, room for its box, then the mob's own
     * checks and finalizeSpawn as a chunk generation spawn. {true} when one spawned.
     */
    public static Object[] spawnGenerated(String dimension, String type, int x, int z, int chunkX, int chunkZ, double yaw) {
        begin();
        try {
            ServerLevel level = level(dimension);
            var entityType = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
            if (entityType == null || !entityType.canSummon()) return new Object[] {false};
            BlockPos pos = dev.horizonlab.platform120.mixin.NaturalSpawnerAccess.horizon$topNonColliding(level, entityType, x, z);
            if (!net.minecraft.world.level.NaturalSpawner.isSpawnPositionOk(
                    net.minecraft.world.entity.SpawnPlacements.getPlacementType(entityType), level, pos, entityType)) {
                if (SPAWN_TRACE) log("no " + type + " at " + pos.toShortString() + ": not a place for it (on " + level.getBlockState(pos.below()) + ")");
                return new Object[] {false};
            }
            float width = entityType.getWidth();
            int xo = chunkX << 4;
            int zo = chunkZ << 4;
            double fx = net.minecraft.util.Mth.clamp(x, xo + width, xo + 16.0 - width);
            double fz = net.minecraft.util.Mth.clamp(z, zo + width, zo + 16.0 - width);
            var reason = net.minecraft.world.entity.MobSpawnType.CHUNK_GENERATION;
            if (!level.noCollision(entityType.getAABB(fx, pos.getY(), fz))
                    || !net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(entityType, level, reason,
                            BlockPos.containing(fx, pos.getY(), fz), level.getRandom())) {
                if (SPAWN_TRACE) log("no " + type + " at " + pos.toShortString() + ": its rules (light "
                        + level.getRawBrightness(pos, 0) + ", on " + level.getBlockState(pos.below()) + ")");
                return new Object[] {false};
            }
            if (!(entityType.create(level) instanceof net.minecraft.world.entity.Mob mob)) return new Object[] {false};
            mob.moveTo(fx, pos.getY(), fz, (float) yaw, 0.0F);
            if (!mob.checkSpawnRules(level, reason) || !mob.checkSpawnObstruction(level)) return new Object[] {false};
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), reason, null, null);
            level.addFreshEntityWithPassengers(mob);
            if (SPAWN_TRACE) log("a " + type + " spawned with its chunk at " + mob.blockPosition().toShortString());
            return new Object[] {true};
        } catch (RuntimeException | LinkageError e) {
            log("a " + type + " didn't spawn with its chunk: " + e);
            return new Object[] {false};
        } finally {
            finish();
        }
    }

    /**
     * A sound the mods' code played in a level (ServerLevelMixin): to Horizon, which plays it
     * for its players near, by the sound's name (the mod's own sounds are in its content).
     * Every player hears it, the one whose action caused it too: vanilla leaves that one out
     * because their own client played it already, and here no client of theirs did.
     */
    public static void sound(Level level, double x, double y, double z,
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
            net.minecraft.sounds.SoundSource source, float volume, float pitch) {
        if (event == null) return;
        String id = sound.unwrapKey().map(k -> k.location().toString())
                .orElseGet(() -> sound.value().getLocation().toString());
        emit("sound", new Object[] {dimension(level), x, y, z, id, source.ordinal(), (double) volume, (double) pitch});
    }

    /**
     * Particles the mods' code sent its players (ServerLevelMixin): to Horizon, as vanilla's
     * own string of them (`minecraft:block minecraft:stone`, `minecraft:dust 1.0 0.0 0.0 1.0`),
     * with where, how many, the spread and the speed, as the packet carries them.
     */
    public static void particles(Level level, net.minecraft.core.particles.ParticleOptions options,
            double x, double y, double z, int count, double dx, double dy, double dz, double speed) {
        if (event == null) return;
        var id = BuiltInRegistries.PARTICLE_TYPE.getKey(options.getType());
        if (!(options instanceof net.minecraft.core.particles.SimpleParticleType) && id != null && !"minecraft".equals(id.getNamespace())) {
            // A mod's particle whose look is in its options (a colour, an axis): the mod's own draws it.
            if (level instanceof ServerLevel server) Particles120.add(server, options, x, y, z, count, dx, dy, dz, speed);
            return;
        }
        emit("particles", new Object[] {dimension(level), options.writeToString(), x, y, z, count, dx, dy, dz, speed});
    }

    private static final net.minecraft.util.RandomSource ANIMATE = net.minecraft.util.RandomSource.create();
    private static final java.util.Set<String> ANIMATE_FAILED = new java.util.HashSet<>();

    /**
     * Block.animateTick of the blocks at `positions` (x, y, z each), as a client calls it on the
     * blocks around its player: the particles and sounds the blocks' client code makes go to
     * Horizon (LevelMixin). Horizon picks which, as often as ClientLevel.animateTick would. Then the client's tick of the
     * block entities at `machines`, those near a player.
     */
    public static Object[] animateTicks(String dimension, int[] positions, int[] machines) {
        begin();
        try {
            ServerLevel level = level(dimension);
            effects = true;
            ClientBlockEntities120.tickNear(level, machines);
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                BlockState state = blockState(level, pos);
                try {
                    state.getBlock().animateTick(state, level, pos, ANIMATE);
                } catch (RuntimeException | LinkageError e) {
                    String block = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    if (ANIMATE_FAILED.add(block)) log("a " + block + "'s animateTick failed: " + e);
                }
            }
            return new Object[0];
        } finally {
            effects = false;
            finish();
        }
    }

    /**
     * The mods' blocks that have a block entity (EntityBlock.newBlockEntity of their default
     * state), and its type: {blocks, types}. Horizon makes one for such a block however it's
     * placed (a command, a structure), as a chunk does with the block.
     */
    public static Object[] modBlockEntityBlocks() {
        List<String> blocks = new ArrayList<>();
        List<String> types = new ArrayList<>();
        for (var block : BuiltInRegistries.BLOCK) {
            var id = BuiltInRegistries.BLOCK.getKey(block);
            if ("minecraft".equals(id.getNamespace())) continue;
            if (!(block instanceof net.minecraft.world.level.block.EntityBlock entityBlock)) continue;
            try {
                var made = entityBlock.newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
                if (made == null) continue;
                var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(made.getType());
                if (type == null) continue;
                blocks.add(id.toString());
                types.add(type.toString());
            } catch (RuntimeException | LinkageError e) {
                // One that can't be made without a level: Horizon leaves it to the mod's code.
            }
        }
        return new Object[] {blocks.toArray(new String[0]), types.toArray(new String[0])};
    }

    /** {ids, names} of the mods with a settings screen (Config120). */
    public static Object[] configMods() {
        return Config120.mods();
    }

    /**
     * A mod's settings screen, opened for a player of Horizon's (the client half standing in
     * for them): {kind} of what opened (`screen:<class>`), or {""}.
     */
    public static Object[] openConfig(String uuid, String name, String mod) {
        begin();
        try {
            ServerPlayer player = player(uuid, name, level("minecraft:overworld"));
            Screens120.clientPlayer(player);
            if (!Config120.open(mod)) return new Object[] {""};
            String[] menu = opened(player, player.containerMenu, null);
            return new Object[] {menu == null ? "" : menu[0]};
        } finally {
            finish();
        }
    }

    /**
     * What the mods draw on a player's HUD (Hud120): {frame}, the operations as JSON. `state`
     * is the player as Horizon has them: `dimension`, `health`, `max_health`, `absorption`,
     * `food`, `saturation`, `exhaustion`, `air`, `xp_level`, `xp_progress`, `hurtable`.
     */
    public static Object[] hud(String uuid, String name, String state, int width, int height) {
        begin();
        try {
            String dimension = com.google.gson.JsonParser.parseString(state).getAsJsonObject()
                    .get("dimension").getAsString();
            ServerPlayer player = player(uuid, name, level(dimension));
            looks++;
            lookingFrom = player.blockPosition();
            return new Object[] {Hud120.frame(player, state, width, height)};
        } finally {
            lookingFrom = null;
            finish();
        }
    }

    /** A player's click, wheel or key for the mods' client half (Input120): {taken, swing}. */
    public static Object[] clientInput(String uuid, String name, String state, String input) {
        begin();
        try {
            var s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
            ServerPlayer player = player(uuid, name, level(s.get("dimension").getAsString()));
            var said = Input120.run(player, s, com.google.gson.JsonParser.parseString(input).getAsJsonObject());
            return new Object[] {said.taken(), said.swing()};
        } finally {
            finish();
        }
    }

    /** The players a mod's client half opened a screen for (a key's) since the last call. */
    public static Object[] openedScreens() {
        return new Object[] {Screens120.takeOpened()};
    }

    /** Whether the client half hears clicks, the wheel and buttons (Forge's events). */
    public static Object[] hearsInput() {
        return new Object[] {Loader120.get().hearsClicks()};
    }

    /**
     * The mods' effects on a player acting this tick (phase 5k): `MobEffect.applyEffectTick`
     * where `isDurationEffectTick` says, as `MobEffectInstance.tick` runs it, on the runtime's
     * player with Horizon's numbers. Farmer's Delight's Nourishment takes back exhaustion, its
     * Comfort heals. `state` is the HUD's (Hud120: health, food...) with `effects`, all the
     * player's (`{id, duration, amplifier}`: Comfort asks for Regeneration), and `tick`, the
     * mods' ones due (`{id, ticks, amplifier}`, ticks as `tickServer` hands them). {state}: the
     * player's health, absorption, food, saturation, exhaustion and air after them.
     */
    public static Object[] effectTicks(String uuid, String name, String state) {
        begin();
        try {
            var s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
            ServerPlayer player = player(uuid, name, level(s.get("dimension").getAsString()));
            Hud120.stats(player, s);
            var active = new java.util.HashMap<net.minecraft.world.effect.MobEffect, net.minecraft.world.effect.MobEffectInstance>();
            for (var e : s.getAsJsonArray("effects")) {
                var o = e.getAsJsonObject();
                var effect = BuiltInRegistries.MOB_EFFECT.get(new ResourceLocation(o.get("id").getAsString()));
                if (effect == null) continue;
                active.put(effect, new net.minecraft.world.effect.MobEffectInstance(effect,
                        o.get("duration").getAsInt(), o.get("amplifier").getAsInt()));
            }
            ((dev.horizonlab.platform120.mixin.LivingEntityAccess) (Object) player).horizon$setActiveEffects(active);
            for (var e : s.getAsJsonArray("tick")) {
                var o = e.getAsJsonObject();
                var effect = BuiltInRegistries.MOB_EFFECT.get(new ResourceLocation(o.get("id").getAsString()));
                if (effect == null) continue;
                int amplifier = o.get("amplifier").getAsInt();
                try {
                    if (effect.isDurationEffectTick(o.get("ticks").getAsInt(), amplifier)) {
                        effect.applyEffectTick(player, amplifier);
                    }
                } catch (Throwable t) {
                    log("effect " + o.get("id").getAsString() + " failed: " + t);
                }
            }
            var food = player.getFoodData();
            var after = new com.google.gson.JsonObject();
            after.addProperty("health", player.getHealth());
            after.addProperty("absorption", player.getAbsorptionAmount());
            after.addProperty("food", food.getFoodLevel());
            after.addProperty("saturation", food.getSaturationLevel());
            after.addProperty("exhaustion", ((dev.horizonlab.platform120.mixin.FoodDataAccess) food).horizon$exhaustion());
            after.addProperty("air", player.getAirSupply());
            // All of it is in the answer.
            PlayerWatch120.given(player);
            return new Object[] {after.toString()};
        } finally {
            finish();
        }
    }

    /**
     * A tick of the player holding a key (GLFW's) over a stack in a screen, for the tooltip mods that count how long
     * (Ponder): the stack's tooltip as {@link #tooltip}'s, made in their client with a screen open and the key down.
     */
    public static Object[] tooltipHeld(String uuid, String name, String dimension, String snbt, int flags, int key) {
        begin();
        try {
            Screens120.clientPlayer(player(uuid, name, level(dimension)));
        } finally {
            finish();
        }
        Render120.client();
        var client = net.minecraft.client.Minecraft.getInstance();
        var before = client.screen;
        try {
            client.screen = new net.minecraft.client.gui.screens.Screen(net.minecraft.network.chat.Component.empty()) {};
            Keys120.holding(key);
            return tooltip(snbt, flags);
        } finally {
            client.screen = before;
            Keys120.release();
        }
    }

    /**
     * What the mods add to a stack's tooltip (phase 5n), as two lists of JSON components:
     * {hover, after}. `hover` is a mod item's own lines (`Item.appendHoverText`, which
     * getTooltipLines puts under the name), `after` what the tooltip mods add to any stack
     * (Fabric's ItemTooltipCallback, fired at the end of getTooltipLines with the whole list:
     * the lines it appended). Horizon draws the rest of the tooltip itself. `snbt` is the
     * stack as 1.20.1 saves it; `advanced`: 1 the F3+H tooltips, 2 shift held, 4 control, 8 alt.
     */
    public static Object[] tooltip(String snbt, int advanced) {
        begin();
        try {
            ItemStack stack = ItemStack.of(net.minecraft.nbt.TagParser.parseTag(snbt));
            Screens120.held(advanced >> 1);
            var flag = (advanced & 1) != 0 ? net.minecraft.world.item.TooltipFlag.ADVANCED
                    : net.minecraft.world.item.TooltipFlag.NORMAL;
            var hover = new java.util.ArrayList<net.minecraft.network.chat.Component>();
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (!stack.isEmpty() && !id.getNamespace().equals("minecraft")) {
                try {
                    stack.getItem().appendHoverText(stack, null, hover, flag);
                } catch (Throwable t) {
                    log(id + "'s tooltip failed: " + t);
                }
            }
            var all = new java.util.ArrayList<net.minecraft.network.chat.Component>();
            all.add(stack.getHoverName());
            all.addAll(hover);
            int before = all.size();
            try {
                Loader120.get().tooltip(stack, flag, all);
            } catch (RuntimeException | LinkageError t) {
                log("a tooltip mod failed on " + id + ": " + t);
            }
            var hoverJson = new com.google.gson.JsonArray();
            for (var line : hover) hoverJson.add(net.minecraft.network.chat.Component.Serializer.toJsonTree(line));
            var afterJson = new com.google.gson.JsonArray();
            for (int i = before; i < all.size(); i++) {
                afterJson.add(net.minecraft.network.chat.Component.Serializer.toJsonTree(all.get(i)));
            }
            String image = tooltipImage(id, stack, flag);
            return new Object[] {hoverJson.toString(), afterJson.toString(), image};
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            return new Object[] {"[]", "[]", ""};
        } finally {
            Screens120.held(0);
            finish();
        }
    }

    /**
     * A stack's tooltip pictures as JSON {w, h, ops}: its size and what they draw at the
     * origin, under one another. A mod item's image (`Item.getTooltipImage`, made a
     * ClientTooltipComponent where Fabric's TooltipComponentCallback answers: Farmer's
     * Delight's cooking pot shows its meal), and lines a mod made pictures (AppleSkin's food).
     * "" when it has none.
     */
    private static String tooltipImage(ResourceLocation id, ItemStack stack, net.minecraft.world.item.TooltipFlag flag) {
        var components = new ArrayList<net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent>();
        boolean vanilla = id.getNamespace().equals("minecraft");
        // The item's own image (a mod item's; a mod's mixin may give a vanilla item one, but
        // vanilla's own, a bundle's contents, is Horizon's to draw).
        try {
            var data = stack.getTooltipImage();
            if (data.isPresent()) {
                var component = clientTooltip(data.get());
                if (!vanilla || !component.getClass().getName().startsWith("net.minecraft.")) components.add(component);
            }
        } catch (Throwable t) {
            log(id + "'s tooltip image failed: " + t);
        }
        // Lines that are pictures: a mod's mixin into getTooltipLines adds a line that its
        // mixin into ClientTooltipComponent.create makes something other than text
        // (AppleSkin's food and saturation). The client player is the last one standing in.
        try {
            var player = Screens120.standingIn();
            if (player != null) Screens120.clientPlayer(player);
            var lines = stack.getTooltipLines(player == null ? null : net.minecraft.client.Minecraft.getInstance().player, flag);
            for (var line : lines) {
                var component = net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent.create(line.getVisualOrderText());
                if (!(component instanceof net.minecraft.client.gui.screens.inventory.tooltip.ClientTextTooltip)) {
                    components.add(component);
                }
            }
        } catch (Throwable t) {
            log(id + "'s tooltip lines failed: " + t);
        }
        if (components.isEmpty()) return "";
        synchronized (Hud120.class) {
            Graphics120 recording = Graphics120.begin();
            try {
                var font = Screens120.font();
                var recorder = Screens120.recorder();
                int w = 0, y = 0;
                // Under one another, as the tooltip lays its components out (2 between the
                // first and the rest, which Horizon's box already leaves).
                for (var component : components) {
                    w = Math.max(w, component.getWidth(font));
                    try {
                        recorder.pose().pushPose();
                        recorder.pose().translate(0, y, 0);
                        component.renderImage(font, 0, 0, recorder);
                        recorder.pose().popPose();
                        // What it draws with the font itself (its text), as the tooltip draws it.
                        component.renderText(TextRecorder120.of(font), 0, y, new org.joml.Matrix4f(), null);
                    } catch (Throwable t) {
                        log(id + "'s tooltip image failed: " + t);
                    }
                    y += component.getHeight();
                }
                if (w <= 0 || y <= 0) return "";
                var out = new com.google.gson.JsonObject();
                out.addProperty("w", w);
                out.addProperty("h", y);
                out.add("ops", recording.finish());
                return out.toString();
            } catch (Throwable t) {
                log(id + "'s tooltip image failed: " + t);
                return "";
            } finally {
                if (Graphics120.current() == recording) recording.finish();
            }
        }
    }

    /**
     * `ClientTooltipComponent.create`, asking Fabric's TooltipComponentCallback first (its
     * mixin into `create` may not be there: then vanilla's own knows only its bundle's).
     */
    private static net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent clientTooltip(
            net.minecraft.world.inventory.tooltip.TooltipComponent data) throws Exception {
        try {
            Class<?> callback = Class.forName("net.fabricmc.fabric.api.client.rendering.v1.TooltipComponentCallback");
            Object eventObject = callback.getField("EVENT").get(null);
            Object invoker = eventObject.getClass().getMethod("invoker").invoke(eventObject);
            Object made = callback.getMethod("getComponent", net.minecraft.world.inventory.tooltip.TooltipComponent.class)
                    .invoke(invoker, data);
            if (made instanceof net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent c) return c;
        } catch (ClassNotFoundException e) {
            // No Fabric rendering API: vanilla's own only.
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
        return net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent.create(data);
    }

    /** The vanilla methods mods inject into (Mojang's `owner.method`), for a look at the index. */
    public static Object[] mixinTargets() {
        return new Object[] {Mixins120.index().keySet().stream().sorted().toArray(String[]::new)};
    }

    /** Whether a fluid is a mod's (its own code runs it: phase 6e). */
    static boolean ourFluid(net.minecraft.world.level.material.Fluid fluid) {
        ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluid);
        return id != null && !id.getNamespace().equals("minecraft");
    }

    /**
     * The mods' fluid blocks (their LiquidBlocks: Tech Reborn's oil): {ids}. Horizon leaves
     * them to the mods' code (`LevelAccess::foreign_fluid`): its water and lava don't run them.
     */
    public static Object[] modFluidBlocks() {
        var ids = new java.util.ArrayList<String>();
        for (var block : BuiltInRegistries.BLOCK) {
            if (block instanceof net.minecraft.world.level.block.LiquidBlock liquid
                    && ourFluid(liquid.getFluidState(liquid.defaultBlockState()).getType())) {
                ids.add(BuiltInRegistries.BLOCK.getKey(block).toString());
            }
        }
        return new Object[] {ids.toArray(new String[0])};
    }

    /**
     * How the mods' fluids are drawn (phase 6e): {json}, by the fluid block's id, `{"still",
     * "flow", "tint", "translucent"}` as the 26.3 bridge's HorizonFluids gives them, the
     * sprites as texture ids (`techreborn:block/fluids/oil_still`). Read where they are kept,
     * not from the block atlas (this client stitches none): Fabric's SimpleFluidRenderHandler's
     * fields, a fluid's own settings (Reborn Core's `getFluidSettings`), else the handler's
     * sprites. A fluid none of these say is left out, drawn as its template.
     */
    public static Object[] fluidLooks() {
        var out = new com.google.gson.JsonObject();
        Object registry = null;
        java.lang.reflect.Method get = null;
        try {
            Class<?> r = Class.forName("net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandlerRegistry");
            registry = r.getField("INSTANCE").get(null);
            get = r.getMethod("get", net.minecraft.world.level.material.Fluid.class);
        } catch (Throwable t) {
            // No Fabric fluid rendering: only the fluids' own settings.
        }
        for (var fluid : BuiltInRegistries.FLUID) {
            if (!ourFluid(fluid) || !(fluid instanceof net.minecraft.world.level.material.FlowingFluid flowing)
                    || fluid != flowing.getSource()) {
                continue;
            }
            var state = fluid.defaultFluidState();
            var block = state.createLegacyBlock();
            if (block.isAir()) continue;
            String still = null, flow = null;
            int tint = -1;
            String[] own = Loader120.get().fluidLook(fluid);
            if (own != null && own[0] != null && own[1] != null) {
                still = own[0];
                flow = own[1];
                tint = Integer.parseInt(own[2]);
            }
            Object handler = null;
            try {
                if (registry != null) handler = get.invoke(registry, fluid);
            } catch (Throwable t) {
                handler = null;
            }
            if (handler != null && still == null) {
                still = idField(handler, "stillTexture");
                flow = idField(handler, "flowingTexture");
                try {
                    Object t = field(handler, "tint");
                    if (t instanceof Integer i) tint = i;
                } catch (Throwable t) {
                    // No tint of its own.
                }
            }
            if (still == null) {
                try {
                    Object settings = fluid.getClass().getMethod("getFluidSettings").invoke(fluid);
                    still = String.valueOf(settings.getClass().getMethod("getStillTexture").invoke(settings));
                    flow = String.valueOf(settings.getClass().getMethod("getFlowingTexture").invoke(settings));
                } catch (Throwable t) {
                    still = null;
                }
            }
            if (still == null && handler != null) {
                try {
                    Object sprites = handler.getClass().getMethod("getFluidSprites",
                            net.minecraft.world.level.BlockAndTintGetter.class, BlockPos.class,
                            net.minecraft.world.level.material.FluidState.class).invoke(handler, null, null, state);
                    var array = (net.minecraft.client.renderer.texture.TextureAtlasSprite[]) sprites;
                    still = array[0].contents().name().toString();
                    flow = array[1].contents().name().toString();
                } catch (Throwable t) {
                    still = null;
                }
            }
            if (still == null || flow == null || still.equals("null")) continue;
            var look = new com.google.gson.JsonObject();
            look.addProperty("still", still);
            look.addProperty("flow", flow);
            look.addProperty("tint", tint);
            look.addProperty("translucent", true);
            out.add(BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString(), look);
        }
        return new Object[] {out.toString()};
    }

    private static Object field(Object on, String name) throws ReflectiveOperationException {
        for (Class<?> c = on.getClass(); c != null; c = c.getSuperclass()) {
            try {
                var f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(on);
            } catch (NoSuchFieldException e) {
                // Up the classes.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static String idField(Object on, String name) {
        try {
            Object v = field(on, name);
            return v instanceof ResourceLocation id ? id.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static FluidTicks120 fluidTicksOf(ServerLevel level) {
        return level.getFluidTicks() instanceof FluidTicks120 t ? t : null;
    }

    /**
     * Horizon changed blocks at or beside `positions` (x, y, z each), a mod's fluid among
     * them: each such fluid's tick is scheduled at its own delay, as `LiquidBlock.onPlace` and
     * `neighborChanged` do. {ticks pending}.
     */
    public static Object[] fluidChanged(String dimension, int[] positions, long gameTime) {
        begin();
        try {
            ServerLevel level = level(dimension);
            worldData.setGameTime(gameTime);
            FluidTicks120 ticks = fluidTicksOf(level);
            if (ticks == null) return new Object[] {0};
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                var fluid = level.getFluidState(pos);
                if (fluid.isEmpty() || !ourFluid(fluid.getType())) continue;
                ticks.schedule(pos.asLong(), gameTime + fluid.getType().getTickDelay(level));
            }
            return new Object[] {ticks.count()};
        } finally {
            finish();
        }
    }

    /**
     * The mods' fluid ticks due in `dimension` by Horizon's `gameTime`: each runs
     * `FluidState.tick` (the mod's own spread, delay and drop-off), as ServerLevel.tickFluid
     * does, at most 4096 a call. What they set goes back as any call's writes; the ticks they
     * schedule are kept. {ticks still pending}.
     */
    public static Object[] fluidTicks(String dimension, long gameTime) {
        begin();
        try {
            ServerLevel level = level(dimension);
            worldData.setGameTime(gameTime);
            FluidTicks120 ticks = fluidTicksOf(level);
            if (ticks == null) return new Object[] {0};
            var due = new java.util.ArrayList<Map.Entry<Long, Long>>();
            for (var e : ticks.due.entrySet()) if (e.getValue() <= gameTime) due.add(e);
            due.sort(Map.Entry.comparingByValue());
            int ran = 0;
            for (var e : due) {
                if (ran++ >= 4096) break;
                long at = e.getKey();
                ticks.due.remove(at);
                BlockPos pos = BlockPos.of(at);
                var fluid = level.getFluidState(pos);
                if (fluid.isEmpty() || !ourFluid(fluid.getType())) continue;
                try {
                    fluid.tick(level, pos);
                } catch (Throwable t) {
                    log("fluid " + BuiltInRegistries.FLUID.getKey(fluid.getType()) + " at " + pos + " failed: " + t);
                }
            }
            return new Object[] {ticks.count()};
        } finally {
            finish();
        }
    }

    /** A message the mods sent a player (ServerPlayerMixin): to Horizon's, as JSON. */
    public static void message(ServerPlayer player, net.minecraft.network.chat.Component message, boolean overlay) {
        if (event == null) return;
        event.accept("message", new Object[] {player.getStringUUID(),
                net.minecraft.network.chat.Component.Serializer.toJson(message), overlay ? 1 : 0});
    }

    private static com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack> dispatcher() {
        return data == null ? null : data.getCommands().getDispatcher();
    }

    /**
     * Every command the server's dispatcher has, vanilla's and the mods' (Fabric API's command
     * callback registers the mods' as the server's data loads): {names}. Horizon takes the
     * ones that aren't its own.
     */
    public static Object[] commandNames() {
        var dispatcher = dispatcher();
        var names = new java.util.TreeSet<String>();
        if (dispatcher != null) dispatcher.getRoot().getChildren().forEach(n -> names.add(n.getName()));
        return new Object[] {names.toArray(new String[0])};
    }

    /**
     * These commands as a root of the data generator's commands report, the form Horizon's
     * command tree is in: {@code {"type": "root", "children": {...}}}. An argument of a mod's
     * own type is sent as a greedy string: the player's game still parses the line, and the
     * command checks it when it runs. As the 26.3 bridge's HorizonServer.commandTree.
     */
    public static Object[] commandTree(String names) {
        var dispatcher = dispatcher();
        com.google.gson.JsonObject root = new com.google.gson.JsonObject();
        root.addProperty("type", "root");
        com.google.gson.JsonObject children = new com.google.gson.JsonObject();
        if (dispatcher != null) {
            for (String name : names.split(" ")) {
                var node = dispatcher.getRoot().getChild(name);
                if (node == null) continue;
                try {
                    com.google.gson.JsonObject json =
                            net.minecraft.commands.synchronization.ArgumentUtils.serializeNodeToJson(dispatcher, node);
                    vanillaParsers(json);
                    children.add(name, json);
                } catch (Throwable t) {
                    log("command /" + name + " can't be sent to the players: " + t);
                    children.add(name, anyArguments());
                }
            }
        }
        root.add("children", children);
        return new Object[] {root.toString()};
    }

    /** A literal that runs alone or with anything after it (a greedy string). */
    private static com.google.gson.JsonObject anyArguments() {
        var literal = new com.google.gson.JsonObject();
        literal.addProperty("type", "literal");
        literal.addProperty("executable", true);
        var argument = new com.google.gson.JsonObject();
        argument.addProperty("type", "argument");
        argument.addProperty("parser", "brigadier:string");
        var properties = new com.google.gson.JsonObject();
        properties.addProperty("type", "greedy");
        argument.add("properties", properties);
        argument.addProperty("executable", true);
        var children = new com.google.gson.JsonObject();
        children.add("arguments", argument);
        literal.add("children", children);
        return literal;
    }

    private static void vanillaParsers(com.google.gson.JsonObject node) {
        if (node.has("parser")) {
            String parser = node.get("parser").getAsString();
            if (!parser.startsWith("minecraft:") && !parser.startsWith("brigadier:")) {
                node.addProperty("parser", "brigadier:string");
                com.google.gson.JsonObject properties = new com.google.gson.JsonObject();
                properties.addProperty("type", "greedy");
                node.add("properties", properties);
            }
        }
        if (node.has("children")) {
            for (var entry : node.getAsJsonObject("children").entrySet()) {
                vanillaParsers(entry.getValue().getAsJsonObject());
            }
        }
    }

    /**
     * A command line (no slash) run as a player of Horizon's at their permission level, as
     * vanilla's server runs a player's command: their command source, the dispatcher's parse
     * and its errors. What it says goes to the player (ServerPlayerMixin), what it does to the
     * world to Horizon as any call's changes do. {1}.
     */
    /** {@link #command} over the mods' own entities alone: Horizon's hear it from Horizon ({@code /kill @e}). */
    public static Object[] commandEach(String uuid, String name, String dimension, int permission, String line) {
        HorizonEntities120.hidden = true;
        try {
            return command(uuid, name, dimension, permission, line);
        } finally {
            HorizonEntities120.hidden = false;
        }
    }

    public static Object[] command(String uuid, String name, String dimension, int permission, String line) {
        begin();
        try {
            ServerPlayer player = player(uuid, name, level(dimension));
            var source = new net.minecraft.commands.CommandSourceStack(player, player.position(),
                    player.getRotationVector(), (ServerLevel) player.level(), permission,
                    player.getName().getString(), player.getDisplayName(), server, player);
            try {
                data.getCommands().performPrefixedCommand(source, line);
            } catch (Throwable t) {
                message(player, net.minecraft.network.chat.Component.literal(
                        "An error occurred while running /" + line + ": " + t), false);
                log("/" + line + " failed: " + t);
            }
            return new Object[] {1};
        } finally {
            finish();
        }
    }

    /** HORIZON_120_TRACE: why each of the mods' spawns did or didn't happen. */
    private static final boolean SPAWN_TRACE = System.getenv("HORIZON_120_TRACE") != null;

    /** What the mods' block entities at `positions` look like (Render120.renderBlockEntities). */
    public static Object[] renderBlockEntities(String dimension, int[] positions) {
        begin();
        try {
            return new Object[] {Render120.renderBlockEntities(level(dimension), positions)};
        } finally {
            finish();
        }
    }

    /** The blocks the mob ticks read lately, by level (tickEntities). */
    private static final Map<Level, Map<Long, BlockState>> MOB_READS = new HashMap<>();

    /** How many mob ticks the reads are kept for, and how many each level's have been. */
    private static final int MOB_READS_TICKS = 4;
    private static final Map<Level, Integer> MOB_READS_AGE = new HashMap<>();

    /** Each level's players this tick (tickEntities), as ServerLevel.players gives them. */
    private static final Map<Level, List<ServerPlayer>> PRESENT = new HashMap<>();

    /** ServerLevel.players of a mirror level (ServerLevelMixin). */
    public static List<ServerPlayer> present(Level level) {
        synchronized (PRESENT) {
            // (A list of its own for a level that isn't here: the game's is no fixed one, and Moonlight empties it.)
            var here = PRESENT.get(level);
            return here != null ? here : new ArrayList<>();
        }
    }

    /**
     * NaturalSpawner.spawnCategoryForPosition, from where Horizon's spawner has picked one of
     * the mods' types in a biome's list, a spot and a yaw: the type's own checks
     * (isValidSpawnPositionForType: its placement, SpawnPlacements' rules, room for its box),
     * then the mob's (isValidPositionForMob: too far to stay, its checkSpawnRules and
     * checkSpawnObstruction), finalizeSpawn as a natural spawn, and in. `distance` is the
     * squared distance to the nearest player. {width, height, max cluster size} of what
     * spawned, or {} for nothing.
     */
    public static Object[] spawnNatural(String dimension, String type, double x, double y, double z, double yaw, double distance) {
        begin();
        try {
            ServerLevel level = level(dimension);
            var entityType = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
            if (entityType == null) return new Object[0];
            var category = entityType.getCategory();
            BlockPos pos = BlockPos.containing(x, y, z);
            int despawn = category.getDespawnDistance();
            var natural = net.minecraft.world.entity.MobSpawnType.NATURAL;
            if (category == net.minecraft.world.entity.MobCategory.MISC
                    || !entityType.canSpawnFarFromPlayer() && distance > (double) despawn * despawn
                    || !entityType.canSummon()
                    || !net.minecraft.world.level.NaturalSpawner.isSpawnPositionOk(
                            net.minecraft.world.entity.SpawnPlacements.getPlacementType(entityType), level, pos, entityType)
                    || !net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(entityType, level, natural, pos, level.getRandom())
                    || !level.noCollision(entityType.getAABB(x, y, z))) {
                return new Object[0];
            }
            if (!(entityType.create(level) instanceof net.minecraft.world.entity.Mob mob)) return new Object[0];
            mob.moveTo(x, y, z, (float) yaw, 0.0F);
            if (distance > (double) despawn * despawn && mob.removeWhenFarAway(distance)
                    || !mob.checkSpawnRules(level, natural)
                    || !mob.checkSpawnObstruction(level)) {
                return new Object[0];
            }
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), natural, null, null);
            level.addFreshEntityWithPassengers(mob);
            return new Object[] {(double) mob.getBbWidth(), (double) mob.getBbHeight(), mob.getMaxSpawnClusterSize()};
        } catch (RuntimeException | LinkageError e) {
            log("a " + type + " didn't spawn: " + e);
            return new Object[0];
        } finally {
            finish();
        }
    }

    /**
     * A player of Horizon's attacks (`attack`) or uses one of the mods' entities, with `held`
     * (1.20.1 item NBT, "" for nothing) in that hand, standing and looking as {@link #stand}
     * says, `ticks` since their last blow (how charged it is).
     *
     * <ul>
     *   <li>An attack is ServerPlayer.attack, whose head is Fabric's AttackEntityCallback: the
     *       damage of the held item, its enchantments, knockback, a sweep over the mods' mobs
     *       around, the item's wear. A mob it kills drops its loot as any call's drops go.
     *   <li>A use is what ServerGamePacketListenerImpl.handleInteract does with an INTERACT_AT:
     *       Fabric's UseEntityCallback first, then the entity's interactAt at `(lx, ly, lz)`
     *       (relative to it), then Player.interactOn (the mob's own interact: milking, shearing,
     *       feeding, a spawn egg on its kind).
     * </ul>
     *
     * Gives as useItem: 0 passed, 1 taken, 2 taken with a swing; the held item after; a menu it
     * opened (kind, title).
     */
    public static Object[] entityAction(String uuid, String name, String dimension, int id, boolean attack, int hand,
            String held, boolean creative, boolean sneaking, int ticks, double lx, double ly, double lz,
            double px, double py, double pz, double yaw, double pitch) {
        begin();
        try {
            ServerLevel level = level(dimension);
            ServerPlayer player = player(uuid, name, level);
            stand(player, px, py, pz, yaw, pitch, px, py + 1.62, pz);
            mode(player, creative);
            player.setShiftKeyDown(sneaking);
            InteractionHand which = hand == 1 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            inHand(player, which, heldStack(held));
            net.minecraft.world.entity.Entity target = Entities120.of(level).get(id);
            if (target == null || target.isRemoved()) return new Object[] {0, held, "", "", new String[0]};
            var menuBefore = player.containerMenu;
            Screens120.forgetTitle(player);
            Screens120.clientPlayer(player);
            var inventory = player.getInventory();
            int heldSlot = which == InteractionHand.OFF_HAND ? 40 : inventory.selected;
            ItemStack[] before = new ItemStack[inventory.getContainerSize()];
            for (int slot = 0; slot < before.length; slot++) before[slot] = inventory.getItem(slot).copy();
            int code;
            if (attack) {
                ((dev.horizonlab.platform120.mixin.LivingEntityAccess) player).horizon$setAttackStrengthTicker(ticks);
                // The held item's damage and speed: LivingEntity.tick puts its modifiers on as
                // it notices the hand change, and this player never ticks.
                var modifiers = player.getMainHandItem().getAttributeModifiers(net.minecraft.world.entity.EquipmentSlot.MAINHAND);
                player.getAttributes().addTransientAttributeModifiers(modifiers);
                try {
                    player.attack(target);
                } finally {
                    player.getAttributes().removeAttributeModifiers(modifiers);
                }
                code = 1;
            } else {
                Vec3 at = new Vec3(lx, ly, lz);
                InteractionResult result = Loader120.get().useEntity(player, level, which, target,
                        new net.minecraft.world.phys.EntityHitResult(target, at.add(target.position())));
                if (result == InteractionResult.PASS) {
                    result = target.interactAt(player, at, which);
                    if (!result.consumesAction()) result = player.interactOn(target, which);
                }
                code = !result.consumesAction() ? 0 : result.shouldSwing() ? 2 : 1;
            }
            ItemStack after = player.getItemInHand(which);
            String[] menu = opened(player, menuBefore, null);
            return new Object[] {code, after.isEmpty() ? "" : after.save(new net.minecraft.nbt.CompoundTag()).toString(),
                    menu == null ? "" : menu[0], menu == null ? "" : menu[1], given(inventory, before, heldSlot)};
        } catch (RuntimeException | LinkageError e) {
            log("a player's " + (attack ? "attack on" : "use of") + " entity " + id + " failed: " + e);
            for (StackTraceElement at : e.getStackTrace()) log("    at " + at);
            return new Object[] {0, held, "", "", new String[0]};
        } finally {
            player(uuid, name, level(dimension)).setShiftKeyDown(false);
            finish();
        }
    }

    /**
     * What a call put into the player's inventory beside the held stack, as 1.20.1 item NBT:
     * a mob's milk in creative (ItemUtils.createFilledResult keeps the empty bucket there and
     * adds the full one), a mod's gift. Horizon gives it to its player, whose inventory this
     * one isn't; the copy here goes back as it was.
     */
    private static String[] given(net.minecraft.world.entity.player.Inventory inventory, ItemStack[] before, int heldSlot) {
        List<String> out = new ArrayList<>();
        for (int slot = 0; slot < before.length; slot++) {
            if (slot == heldSlot) continue;
            ItemStack now = inventory.getItem(slot);
            ItemStack was = before[slot];
            int added = ItemStack.isSameItemSameTags(now, was) ? now.getCount() - was.getCount()
                    : now.isEmpty() ? 0 : now.getCount();
            if (added > 0) out.add(now.copyWithCount(added).save(new net.minecraft.nbt.CompoundTag()).toString());
            inventory.setItem(slot, was);
        }
        return out.toArray(new String[0]);
    }

    /** What the mods' entities in `dimension` look like this tick (Render120.render), as JSON. */
    public static Object[] renderEntities(String dimension) {
        begin();
        try {
            return new Object[] {Render120.render(level(dimension))};
        } finally {
            finish();
        }
    }

    /**
     * {@link #tickEntities} and then, when there are any, {@link #renderEntitiesBin}'s looks, in one call: the
     * answers of the first and the looks last (docs/bridge-performance.md S3: a round trip less a tick).
     */
    public static Object[] tickEntitiesAndLooks(String dimension, String[] uuids, String[] names, double[] at, int[] keys, double[] others) {
        Object[] ticked = tickEntities(dimension, uuids, names, at, keys, others);
        Object[] out = java.util.Arrays.copyOf(ticked, ticked.length + 1);
        boolean none = ticked.length == 0 || !(ticked[0] instanceof double[] numbers) || numbers.length == 0;
        out[ticked.length] = none ? new byte[0] : renderEntitiesBin(dimension)[0];
        return out;
    }

    /** As {@link #renderEntities}, binary (Render120.renderBinary): a tenth of the size. */
    public static Object[] renderEntitiesBin(String dimension) {
        begin();
        try {
            return new Object[] {Render120.renderBinary(level(dimension))};
        } finally {
            finish();
        }
    }

    /** The mods' placed features, which Horizon's generator asks this side to place. */
    public static Object[] modFeatures() {
        setUp();
        return new Object[] {Worldgen120.modFeatures()};
    }

    /**
     * A mod's placed feature in the chunks Horizon is decorating (Worldgen120.place). The
     * level's blocks, heights and biomes are the region's for this call.
     */
    public static Object[] placeFeature(String dimension, String feature, long worldSeed, int chunkX, int chunkZ,
            int index, int step, int x, int y, int z) {
        begin();
        try {
            return new Object[] {Worldgen120.place(level(dimension), feature, worldSeed, chunkX, chunkZ, index, step,
                    new BlockPos(x, y, z))};
        } finally {
            finish();
        }
    }

    /**
     * The mods' spawn eggs drawn as 1.20.1 draws them (vanilla's tinted egg and spots, which
     * 26.3 no longer has): {json} `{item: [egg colour, spots colour]}`, with the two textures
     * from the game's own jar written into `dir` (`spawn_egg.png`, `spawn_egg_overlay.png`).
     */
    public static Object[] spawnEggs(String dir) throws java.io.IOException {
        setUp();
        var out = new com.google.gson.JsonObject();
        for (var item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            if (!(item instanceof net.minecraft.world.item.SpawnEggItem egg)) continue;
            var id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
            if ("minecraft".equals(id.getNamespace())) continue;
            var colours = new com.google.gson.JsonArray();
            colours.add(egg.getColor(0) & 0xFFFFFF);
            colours.add(egg.getColor(1) & 0xFFFFFF);
            out.add(id.toString(), colours);
        }
        var folder = java.nio.file.Path.of(dir);
        java.nio.file.Files.createDirectories(folder);
        for (String name : new String[] {"spawn_egg.png", "spawn_egg_overlay.png"}) {
            try (var in = net.minecraft.world.item.Item.class.getClassLoader()
                    .getResourceAsStream("assets/minecraft/textures/item/" + name)) {
                if (in != null) java.nio.file.Files.write(folder.resolve(name), in.readAllBytes());
            }
        }
        return new Object[] {out.toString()};
    }

    /** The mods' items drawn by their code (Render120.drawItems): {json}, textures into `dir`. */
    public static Object[] codeItems(String dir) {
        setUp();
        return new Object[] {Render120.drawItems(java.nio.file.Path.of(dir))};
    }

    /** What the mods make in code rather than ship in their jars, into `dir` (Made120.write): {json}. */
    public static Object[] runtimePacks(String dir) {
        setUp();
        return new Object[] {Made120.write(dir)};
    }

    /** The mods' block tints (Tints120.export): {json}. */
    public static Object[] blockTints() {
        setUp();
        return new Object[] {Tints120.export()};
    }

    /** The mods' item tints (Tints120.items): {json}. */
    public static Object[] itemTints() {
        setUp();
        return new Object[] {Tints120.items()};
    }

    /** The pools the mods add to loot tables in code (Loot120.added): {json}. */
    public static Object[] lootAdded() {
        setUp();
        return new Object[] {Loot120.added()};
    }

    /** The placement types of the mods' structure sets (Worldgen120.modPlacementTypes). */
    public static Object[] modPlacementTypes() {
        setUp();
        return new Object[] {Worldgen120.modPlacementTypes()};
    }

    /**
     * Whether a block of the mods' lasts on `ground` with nothing else around it (canSurvive), by state strings: what
     * Horizon's generator asks before it places a plant. True where its code can't say.
     */
    public static synchronized Object[] lastsOn(String plant, String ground) {
        setUp();
        var level = level("minecraft:overworld");
        var pos = new BlockPos(8, 200, 8);
        var read = READS.computeIfAbsent(level, l -> new HashMap<>());
        for (var at : BlockPos.betweenClosed(pos.offset(-2, -2, -2), pos.offset(2, 2, 2))) {
            read.put(at.asLong(), at.getY() < pos.getY() ? state(ground) : Blocks.AIR.defaultBlockState());
        }
        try {
            return new Object[] {String.valueOf(state(plant).canSurvive(level, pos))};
        } catch (RuntimeException | LinkageError e) {
            return new Object[] {"true"};
        } finally {
            READS.clear();
        }
    }

    /** Whether a chunk is a start chunk of a mod's structure set (Worldgen120.placementChunk). */
    public static Object[] placementChunk(String set, long seed, int chunkX, int chunkZ) {
        setUp();
        return new Object[] {Worldgen120.placementChunk(set, seed, chunkX, chunkZ)};
    }

    /** The structure types of the mods' own structures (Worldgen120.modStructureTypes). */
    public static Object[] modStructureTypes() {
        setUp();
        return new Object[] {Worldgen120.modStructureTypes()};
    }

    /**
     * A mod's structure's start in a chunk (Worldgen120.structureStart): heights asked of Horizon
     * through the level for this call. {handle, position, piece boxes}.
     */
    public static Object[] structureStart(String dimension, String id, long seed, int chunkX, int chunkZ) {
        begin();
        try {
            return Worldgen120.structureStart(level(dimension), id, seed, chunkX, chunkZ);
        } finally {
            finish();
        }
    }

    /** A kept start placed in the chunk Horizon is decorating (Worldgen120.structurePlace). */
    public static Object[] structurePlace(String dimension, long handle, long seed, int chunkX, int chunkZ,
            int index, int step) {
        begin();
        try {
            return new Object[] {Worldgen120.structurePlace(level(dimension), handle, seed, chunkX, chunkZ, index, step)};
        } finally {
            finish();
        }
    }

    /** Horizon let go of a kept start. */
    public static Object[] structureForget(long handle) {
        Worldgen120.structureForget(handle);
        return new Object[0];
    }

    /** A heightmap's height at a column of a mirror level: Horizon's, the level's bottom if it can't say. */
    public static int height(Level level, net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
        Object[] answer = call.apply("height", new Object[] {dimension(level), type.name(), x, z});
        return answer.length > 0 && answer[0] instanceof Integer h ? h : level.getMinBuildHeight();
    }

    private static final Map<Level, net.minecraft.world.entity.ai.village.poi.PoiManager> POI =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static volatile boolean poiFailed;

    /**
     * A mirror level's points of interest: an empty manager of its own, kept in a folder of the
     * runtime's temporary directory that nothing is saved to (it is never ticked). The mods
     * looking for one find none rather than throw; null if it can't be made.
     */
    public static net.minecraft.world.entity.ai.village.poi.PoiManager poi(net.minecraft.server.level.ServerLevel level) {
        if (poiFailed) return null;
        try {
            return POI.computeIfAbsent(level, l -> {
                String name = l.dimension().location().toString().replace(':', '_');
                var dir = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"),
                        "horizon-poi-" + ProcessHandle.current().pid(), name);
                return new net.minecraft.world.entity.ai.village.poi.PoiManager(dir,
                        net.minecraft.util.datafix.DataFixers.getDataFixer(), false, l.registryAccess(), l);
            });
        } catch (RuntimeException | LinkageError e) {
            poiFailed = true;
            log("points of interest: no manager for the mirror levels: " + e);
            return null;
        }
    }

    private static final Map<Level, Biomes120> BIOME_MANAGERS = new HashMap<>();

    /** A mirror level's biome manager, which asks Horizon (Biomes120). */
    public static net.minecraft.world.level.biome.BiomeManager biomeManager(Level level) {
        return BIOME_MANAGERS.computeIfAbsent(level, Biomes120::new);
    }

    private static final Map<Long, net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>> BIOMES = new HashMap<>();

    /** The biome at a position of a mirror level: Horizon's, plains where it can't say. */
    public static net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome(Level level, BlockPos pos) {
        if (!here.getAsBoolean()) return registries().registryOrThrow(Registries.BIOME).getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
        // Biomes come in 4x4x4 cells: one ask a cell, kept for the call.
        long cell = BlockPos.asLong(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2);
        var known = BIOMES.get(cell);
        if (known != null) return known;
        var biomes = registries().registryOrThrow(Registries.BIOME);
        Object[] answer = call.apply("biome", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> holder = null;
        if (answer.length > 0 && answer[0] instanceof String name) {
            var location = ResourceLocation.tryParse(name);
            if (location != null) {
                holder = biomes.getHolder(ResourceKey.create(Registries.BIOME, location)).orElse(null);
            }
        }
        if (holder == null) holder = biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
        BIOMES.put(cell, holder);
        return holder;
    }

    /** The mods' biome modifications as data (Worldgen120.biomeChanges). */
    /** The mods' TerraBlender regions and surfaces, as JSON (Regions120). */
    public static Object[] biomeRegions() {
        return new Object[] {Regions120.all(registries())};
    }

    public static Object[] biomeChanges() {
        return new Object[] {Worldgen120.biomeChanges()};
    }

    public static Object[] keyProbe() {
        return Loader120.get().keyProbe();
    }

    /** The keys the mods' key bindings are set to, as GLFW's codes (Keys120). */
    public static Object[] modKeys() {
        return new Object[] {Keys120.modKeys()};
    }

    /** The mods' key bindings for the players' Controls (Keys120.list). */
    public static Object[] keyMappings() {
        return new Object[] {Keys120.list()};
    }

    /** The keys `uuid`'s Controls set them to: JSON, by the bindings' names. */
    public static Object[] keysChosen(String uuid, String keys) {
        Keys120.choose(java.util.UUID.fromString(uuid), keys);
        return new Object[] {"true"};
    }

    /**
     * `uuid`'s player pressed (or let go of) a key the mods bind, while playing: it is set and
     * clicked on the mods' mappings, and their next client tick reads it (Keys120).
     */
    public static Object[] keyPress(String uuid, String name, int key, boolean down) {
        begin();
        try {
            ServerPlayer player = player(uuid, name, level("minecraft:overworld"));
            Keys120.press(player, key, down);
            return new Object[] {true};
        } finally {
            finish();
        }
    }

    /**
     * Horizon's player `uuid` left the game: their screen closes as a server's closes on
     * disconnect (what the cursor held goes back first), the mods hear Fabric's
     * ServerPlayConnectionEvents.DISCONNECT, and the mirror player goes from the server's
     * list; the next time they reach the mods' code they join again.
     */
    /**
     * A player of Horizon's is about to be hurt by `damageType` (LivingEntity.hurtServer past
     * its guards): what mods inject at the head of ServerPlayer's, Player's and LivingEntity's
     * {@code hurt}, on the player's mirror (Architectury's, Collective's and Puzzles Lib's hurt
     * events). {cancelled}.
     */
    public static Object[] playerHurt(String uuid, String name, String dimension, String damageType,
            double amount) {
        begin();
        try {
            ServerPlayer player = player(uuid, name, level(dimension));
            Object[] args = {damageSource(player.serverLevel(), damageType), (float) amount};
            // Horizon's own question: not one to hurt the player by.
            PlayerWatch120.asking = true;
            for (String target : new String[] {
                "net.minecraft.server.level.ServerPlayer.hurt",
                "net.minecraft.world.entity.player.Player.hurt",
                "net.minecraft.world.entity.LivingEntity.hurt",
            }) {
                if (Mixins120.fire(target, player, args, true).cancelled()) return new Object[] {true};
            }
            return new Object[] {false};
        } finally {
            PlayerWatch120.asking = false;
            finish();
        }
    }

    /** A player of Horizon's died of `damageType`: what mods inject into its {@code die}. */
    public static Object[] playerDied(String uuid, String name, String dimension, String damageType) {
        begin();
        try {
            ServerPlayer player = player(uuid, name, level(dimension));
            Object[] args = {damageSource(player.serverLevel(), damageType)};
            int ran = 0;
            for (String target : new String[] {
                "net.minecraft.server.level.ServerPlayer.die",
                "net.minecraft.world.entity.LivingEntity.die",
            }) {
                ran += Mixins120.fire(target, player, args, false).ran();
            }
            return new Object[] {ran};
        } finally {
            finish();
        }
    }

    /**
     * One of Horizon's vanilla mobs (`type`, at x y z) died of `damageType`, killed by Horizon's
     * player `killerUuid` when not "": the mods hear it as a death of theirs. A stand-in of the
     * type is made there (not added to the level), Fabric's ServerLivingEntityEvents.AFTER_DEATH
     * fires, then what mods inject into its {@code die} (Architectury's and Collective's death
     * events). What they spawn (extra drops) goes back with the call. {handlers that ran}.
     */
    public static Object[] mobDied(String dimension, String type, double x, double y, double z,
            String damageType, String killerUuid, String killerName) {
        begin();
        try {
            ServerLevel level = level(dimension);
            var kind = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
            if (kind == null) return new Object[] {0};
            var made = kind.create(level);
            if (!(made instanceof net.minecraft.world.entity.LivingEntity mob)) return new Object[] {0};
            mob.moveTo(x, y, z, 0f, 0f);
            mob.setHealth(0f);
            net.minecraft.world.damagesource.DamageSource source;
            if (killerUuid != null && !killerUuid.isEmpty()) {
                ServerPlayer killer = player(killerUuid, killerName, level);
                source = level.damageSources().playerAttack(killer);
                mob.setLastHurtByPlayer(killer);
            } else {
                source = damageSource(level, damageType);
            }
            int ran = 0;
            try {
                ran += Loader120.get().afterDeath(mob, source);
            } catch (RuntimeException | LinkageError e) {
                log("a mod's death listener failed for " + type + ": " + e);
            }
            ran += Mixins120.fire("net.minecraft.world.entity.LivingEntity.die", mob, new Object[] {source}, false).ran();
            return new Object[] {ran};
        } finally {
            finish();
        }
    }

    /**
     * One of Horizon's vanilla mobs (`type`, at x y z) is about to be hurt by `amount` of
     * `damageType` (LivingEntity.hurt past its guards; `byPlayer`: a player's attack): Fabric's
     * ServerLivingEntityEvents.ALLOW_DAMAGE, then what mods inject into `hurt` along the mob's
     * classes, on a stand-in of the type. {cancelled, listened}: `listened` false when no mod
     * listens to any mob's hurt, so Horizon stops asking.
     */
    public static Object[] mobHurt(String dimension, String type, double x, double y, double z,
            String damageType, double amount, int byPlayer) {
        begin();
        try {
            boolean allow = Loader120.get().listensToDamage();
            boolean hooked = Mixins120.index().keySet().stream().anyMatch(t -> t.endsWith(".hurt")
                    && !t.startsWith("net.minecraft.server.level.ServerPlayer.")
                    && !t.startsWith("net.minecraft.world.entity.player."));
            if (!allow && !hooked) return new Object[] {false, false};
            ServerLevel level = level(dimension);
            var kind = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
            if (kind == null) return new Object[] {false, true};
            var made = kind.create(level);
            if (!(made instanceof net.minecraft.world.entity.LivingEntity mob)) return new Object[] {false, true};
            mob.moveTo(x, y, z, 0f, 0f);
            var source = damageSource(level, byPlayer != 0 && (damageType == null || damageType.isEmpty())
                    ? "minecraft:player_attack" : damageType);
            if (allow) {
                try {
                    if (!Loader120.get().allowDamage(mob, source, (float) amount)) return new Object[] {true, true};
                } catch (RuntimeException | LinkageError e) {
                    log("a mod's damage listener failed for " + type + ": " + e);
                }
            }
            Object[] args = {source, (float) amount};
            for (Class<?> c = mob.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                String target = Names.mojangClass(c.getName()) + ".hurt";
                if (Mixins120.fire(target, mob, args, true).cancelled()) return new Object[] {true, true};
                if (c == net.minecraft.world.entity.LivingEntity.class) break;
            }
            return new Object[] {false, true};
        } finally {
            finish();
        }
    }

    /** A DamageSource of the damage type `id` (generic when the registry lacks it). */
    static net.minecraft.world.damagesource.DamageSource damageSource(ServerLevel level, String id) {
        var registry = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE);
        String name = id == null || id.isEmpty() ? "generic" : id;
        var location = net.minecraft.resources.ResourceLocation.tryParse(name);
        if (location != null) {
            var found = registry.getHolder(net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DAMAGE_TYPE, location));
            if (found.isPresent()) return new net.minecraft.world.damagesource.DamageSource(found.get());
        }
        // A death message names the type by its message id (death.attack.genericKill).
        for (var holder : registry.holders().toList()) {
            if (holder.value().msgId().equals(name)) return new net.minecraft.world.damagesource.DamageSource(holder);
        }
        return level.damageSources().generic();
    }

    public static Object[] playerLeft(String uuid) {
        ServerPlayer player = PLAYERS.get(UUID.fromString(uuid));
        if (player == null) return new Object[] {false};
        begin();
        try {
            Screens120.close(player);
            Keys120.forget(player.getUUID());
            Loader120.get().playerLeft(server, player);
            // Kept for when they come back, and for the next save.
            try {
                var notes = PlayerNotes120.of(player);
                if (notes != null) SAVED_PLAYERS.put(player.getUUID(), notes);
            } catch (RuntimeException | LinkageError e) {
                log(player.getScoreboardName() + "'s mod data wasn't kept: " + e);
            }
            PLAYERS.remove(player.getUUID());
            playerList.getPlayers().remove(player);
            ((dev.horizonlab.platform120.mixin.PlayerListAccess) playerList).horizon$setPlayersByUUID(playersByUuid());
            return new Object[] {true};
        } finally {
            finish();
        }
    }

    /**
     * A player of Horizon's right-clicks with `held` (1.20.1 item NBT) in `hand` (0 main, 1
     * off), at nothing or at a block that didn't take the click: 1.20.1's own
     * ServerPlayerGameMode.useItem, so the item's own use and Fabric's UseItemCallback run --
     * a wand's spell, a backpack or a guide book opening. Gives {code, the held item after as
     * 1.20.1 NBT, what opened (as useBlock's)}. The code is useBlock's (0 passed, 1 taken, 2
     * taken with a swing), except that a use the item holds over many ticks (eating, drawing a bow, raising a
     * shield) is let go and passed: Horizon runs those itself, for the content items it knows.
     */
    public static Object[] useItem(String uuid, String name, String dimension, int hand, String held, boolean creative,
            double px, double py, double pz, double yaw, double pitch) {
        begin();
        try {
            ServerLevel level = level(dimension);
            ServerPlayer player = player(uuid, name, level);
            stand(player, px, py, pz, yaw, pitch, px, py + 1.62, pz);
            mode(player, creative);
            InteractionHand which = hand == 1 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            inHand(player, which, heldStack(held));
            var menuBefore = player.containerMenu;
            Screens120.forgetTitle(player);
            Screens120.clientPlayer(player);
            ItemStack stack = player.getItemInHand(which);
            InteractionResult result = player.gameMode.useItem(player, level, stack, which);
            // As useBlock's: 0 passed, 1 taken, 2 taken with a swing of the arm.
            int code = !result.consumesAction() ? 0 : result.shouldSwing() ? 2 : 1;
            if (player.isUsingItem()) {
                var how = player.getUseItem().getUseAnimation();
                if (how == net.minecraft.world.item.UseAnim.EAT || how == net.minecraft.world.item.UseAnim.DRINK) {
                    // Eaten, drunk: that takes time, which passes in Horizon's game.
                    player.stopUsingItem();
                    code = 0;
                } else {
                    // Drawn, charged: goes on here, tick by tick (useHeld).
                    code = 1;
                }
            }
            ItemStack after = player.getItemInHand(which);
            String[] menu = opened(player, menuBefore, null);
            return new Object[] {code, after.isEmpty() ? "" : after.save(new net.minecraft.nbt.CompoundTag()).toString(),
                    menu == null ? "" : menu[0], menu == null ? "" : menu[1]};
        } finally {
            finish();
        }
    }

    /**
     * The mirror player where Horizon's player is: feet at (px, py, pz), looking (yaw, pitch)
     * in degrees as Minecraft counts them. A block placed faces the way they look
     * (BlockPlaceContext.getHorizontalDirection), and a block is placed only where they don't
     * stand. NaN for a position Horizon didn't give: the eyes at (hx, hy, hz), the old answer.
     */
    private static void stand(ServerPlayer player, double px, double py, double pz, double yaw, double pitch,
            double hx, double hy, double hz) {
        if (Double.isNaN(px) || Double.isNaN(py) || Double.isNaN(pz)) {
            player.setPos(hx, hy - 1.62, hz);
        } else {
            player.setPos(px, py, pz);
        }
        if (!Double.isNaN(yaw) && !Double.isNaN(pitch)) {
            player.setYRot((float) yaw);
            player.setXRot((float) pitch);
            player.setYHeadRot((float) yaw);
            player.yRotO = (float) yaw;
            player.xRotO = (float) pitch;
        }
    }

    /** When each player's item cooldowns were last run down (System.nanoTime). */
    private static final Map<UUID, Long> COOLED = new HashMap<>();

    /**
     * A mod's cooldowns between two uses of an item run out by the player's tick, which is
     * Horizon's: the ticks since the last use are run here, before the next.
     */
    private static void cool(ServerPlayer player) {
        long now = System.nanoTime();
        Long last = COOLED.put(player.getUUID(), now);
        long ticks = last == null ? 0 : Math.min(72_000, (now - last) / 50_000_000L);
        for (long i = 0; i < ticks; i++) player.getCooldowns().tick();
    }

    private static void mode(ServerPlayer player, boolean creative) {
        cool(player);
        GameType mode = creative ? GameType.CREATIVE : GameType.SURVIVAL;
        if (player.gameMode.getGameModeForPlayer() != mode) {
            ((dev.horizonlab.platform120.mixin.GameModeAccess) player.gameMode).horizon$setGameMode(mode, player.gameMode.getGameModeForPlayer());
        }
    }

    /** {@link #breakBlock}: the mods' block, broken by 1.20.1's own code. */
    static final int BREAK_THEIRS = 0;
    /** {@link #breakBlock}: another block, about to be broken by Horizon. */
    static final int BREAK_BEFORE = 1;
    /** {@link #breakBlock}: another block, just broken by Horizon. */
    static final int BREAK_AFTER = 2;

    /**
     * A player of Horizon's breaks the block at (x, y, z), holding `held` (1.20.1 item NBT, ""
     * for nothing), standing and looking as {@link #stand} says. `how`:
     *
     * <ul>
     *   <li>{@link #BREAK_THEIRS}: a 1.20.1 mod's block, broken by vanilla's
     *       ServerPlayerGameMode.destroyBlock, so the mod's own code runs as in 1.20.1: Fabric's
     *       PlayerBlockBreakEvents (BEFORE, AFTER, CANCELED, fired by Fabric itself), the block's
     *       playerWillDestroy, its block entity's contents dropped as it goes (a cooking pot's
     *       ingredients), its own loot table with the real tool, the tool's wear. What it set
     *       and dropped goes back as every call's changes do.
     *   <li>{@link #BREAK_BEFORE}: any other block, which Horizon breaks: only Fabric's
     *       PlayerBlockBreakEvents.BEFORE, so a 1.20.1 mod's listener may stop it (and then
     *       hears CANCELED, as Fabric does).
     *   <li>{@link #BREAK_AFTER}: the same block once Horizon broke it (`state` is what it was):
     *       PlayerBlockBreakEvents.AFTER.
     * </ul>
     *
     * Gives 1 when the break goes ahead (or went), 0 when a mod stopped it; and the held item
     * after, as 1.20.1 item NBT ("" for nothing).
     */
    public static Object[] breakBlock(String uuid, String name, String dimension, int x, int y, int z, String state,
            String held, boolean creative, double px, double py, double pz, double yaw, double pitch, int how) {
        begin();
        try {
            ServerLevel level = level(dimension);
            ServerPlayer player = player(uuid, name, level);
            stand(player, px, py, pz, yaw, pitch, x + 0.5, y + 0.5, z + 0.5);
            mode(player, creative);
            inHand(player, InteractionHand.MAIN_HAND, heldStack(held));
            BlockPos pos = new BlockPos(x, y, z);
            Loader120.get().around(level, pos);
            boolean goes;
            switch (how) {
                case BREAK_THEIRS -> {
                    // Breaking starts first, as a client's START_DESTROY_BLOCK does: a mod that
                    // takes apart one piece of a block (LibMultiPart's containers: a Wired
                    // Redstone gate on a cable) picks the piece aimed at there, and without it
                    // destroyBlock removes nothing. A block broken at once there is gone already.
                    BlockState was = level.getBlockState(pos);
                    var wasEntity = was.hasBlockEntity() ? level.getBlockEntity(pos) : null;
                    ItemStack tool = player.getMainHandItem().copy();
                    int dropsBefore = spawnedItems;
                    player.gameMode.handleBlockBreakAction(pos,
                            net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                            net.minecraft.core.Direction.UP, level.getMaxBuildHeight(), 0);
                    goes = level.getBlockState(pos) != was || player.gameMode.destroyBlock(pos);
                    // A survival break that went and dropped nothing: the block's own drops, as
                    // Block.dropResources gives them, in case the mod's path lost them on the way
                    // (vanilla's destroyBlock drops only when removeBlock says it removed).
                    // Only once the whole block is gone: a container losing one part keeps the rest.
                    if (goes && !creative && spawnedItems == dropsBefore && level.getBlockState(pos).isAir()
                            && player.hasCorrectToolForDrops(was)) {
                        var drops = net.minecraft.world.level.block.Block.getDrops(was, level, pos, wasEntity, player, tool);
                        log("no drops from " + was + " broken in survival; its loot gives " + drops);
                        for (ItemStack drop : drops) net.minecraft.world.level.block.Block.popResource(level, pos, drop);
                        was.spawnAfterBreak(level, pos, tool, true);
                    } else if (goes && !creative && spawnedItems == dropsBefore) {
                        log("no drops from " + was + " broken in survival; the block is now " + level.getBlockState(pos));
                    }
                }
                case BREAK_BEFORE -> {
                    BlockState was = level.getBlockState(pos);
                    var entity = level.getBlockEntity(pos);
                    goes = Loader120.get().beforeBreak(level, player, pos, was, entity);
                    if (!goes) Loader120.get().canceledBreak(level, player, pos, was, entity);
                }
                default -> {
                    Loader120.get().afterBreak(level, player, pos, state(state), null);
                    goes = true;
                }
            }
            ItemStack after = player.getMainHandItem();
            return new Object[] {goes ? 1 : 0, after.isEmpty() ? "" : after.save(new net.minecraft.nbt.CompoundTag()).toString()};
        } finally {
            finish();
        }
    }

    /**
     * The mods' block at x, y, z of `dimension` blown up by Horizon's explosion of `radius`
     * (vanilla 1.20.1's {@code Explosion.finalizeExplosion} for one block): its drops by its own
     * code ({@code getDrops} with the block entity, so a LibMultiPart container drops the parts
     * in it), then the block gone and its {@code wasExploded}. The drops land as spawned items,
     * the removal as a set block. `decay`: {@code DESTROY_WITH_DECAY}, the loot's explosion
     * decay drawn from the radius. 1 when there was a block.
     */
    public static Object[] explodeBlock(String dimension, int x, int y, int z, double radius, boolean decay) {
        begin();
        try {
            ServerLevel level = level(dimension);
            BlockPos pos = new BlockPos(x, y, z);
            Loader120.get().around(level, pos);
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) return new Object[] {0};
            var interaction = decay
                    ? net.minecraft.world.level.Explosion.BlockInteraction.DESTROY_WITH_DECAY
                    : net.minecraft.world.level.Explosion.BlockInteraction.DESTROY;
            var explosion = new net.minecraft.world.level.Explosion(level, null,
                    x + 0.5, y + 0.5, z + 0.5, (float) radius, false, interaction);
            if (state.getBlock().dropFromExplosion(explosion)) {
                var entity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
                var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN,
                                Vec3.atCenterOf(pos))
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL,
                                ItemStack.EMPTY)
                        .withOptionalParameter(
                                net.minecraft.world.level.storage.loot.parameters.LootContextParams.BLOCK_ENTITY,
                                entity);
                if (decay) {
                    params.withParameter(
                            net.minecraft.world.level.storage.loot.parameters.LootContextParams.EXPLOSION_RADIUS,
                            (float) radius);
                }
                state.spawnAfterBreak(level, pos, ItemStack.EMPTY, false);
                for (ItemStack drop : state.getDrops(params)) {
                    net.minecraft.world.level.block.Block.popResource(level, pos, drop);
                }
            }
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            state.getBlock().wasExploded(level, pos, explosion);
            return new Object[] {1};
        } finally {
            finish();
        }
    }

    /** A held item from 1.20.1 item NBT; empty for "" or one that doesn't read. */
    private static ItemStack heldStack(String snbt) {
        if (snbt == null || snbt.isEmpty()) return ItemStack.EMPTY;
        try {
            return ItemStack.of(net.minecraft.nbt.TagParser.parseTag(snbt));
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException | RuntimeException e) {
            log("a held item didn't read (" + e.getMessage() + "): " + snbt);
            return ItemStack.EMPTY;
        }
    }

    /** Horizon's items, mobs and players in or on the mods' blocks (HorizonEntities120.touch); how many. */
    public static Object[] entitiesTouch(String dimension, int[] ids, String[] kinds, double[] numbers, String[] stacks,
            String[] uuids, String[] names, double[] at) {
        begin();
        try {
            ServerLevel level = level(dimension);
            var players = new java.util.ArrayList<ServerPlayer>();
            for (int i = 0; i < uuids.length; i++) {
                ServerPlayer player = player(uuids[i], names[i], level);
                if (!player.isPassenger()) player.setPos(at[i * 4], at[i * 4 + 1], at[i * 4 + 2]);
                player.setOnGround(at[i * 4 + 3] != 0);
                players.add(player);
            }
            HorizonEntities120.touch(level, ids, kinds, numbers, stacks, players);
            return new Object[] {ids.length};
        } finally {
            finish();
        }
    }

    /** Where the open world keeps the mods' data; null until Horizon said. */
    private static java.io.File dataFolder;

    private static net.minecraft.world.level.storage.DimensionDataStorage storage(String dimension) {
        java.io.File data = dataFolder != null ? new java.io.File(dataFolder, dimension.replace(':', '_'))
                : new java.io.File("horizon-mirror/" + dimension.replace(':', '/') + "/data");
        data.mkdirs();
        return new net.minecraft.world.level.storage.DimensionDataStorage(data, net.minecraft.util.datafix.DataFixers.getDataFixer());
    }

    /** The world {@link #openWorldData} opened last. */
    private static String opened = "";

    /**
     * A mod's block entity is about to load, and may ask what its mod keeps in the world (a waystone which it is, and
     * makes itself a new one where it finds nothing): the world Horizon has open is opened first, if it isn't yet.
     */
    private static void openFirst() {
        if (call == null) return;
        Object[] answer;
        try {
            answer = call.apply("worldData", new Object[] {""});
        } catch (RuntimeException e) {
            return;
        }
        if (answer == null || answer.length == 0 || !(answer[0] instanceof String folder) || folder.isEmpty()) return;
        if (!folder.equals(opened)) openWorldData(folder);
    }

    /** The world Horizon has open: what the mods keep in it (SavedData) is read from `folder` and saved there. */
    public static synchronized Object[] openWorldData(String folder) {
        if (folder.equals(opened)) return new Object[] {"true"};
        opened = folder;
        // The mods know one world a server: theirs stops with the one before (or with none), and starts for this one.
        var levels = java.util.List.copyOf(SERVER_LEVELS.values());
        boolean again = Loader120.get().serverStarted();
        if (again) {
            Loader120.get().serverStop(server, levels);
            if (dataFolder != null) saveWorldData();
        }
        atEnd();
        // Its seed, before the mods hear of it.
        if (call != null) {
            try {
                Object[] seed = call.apply("worldSeed", new Object[] {""});
                if (seed != null && seed.length > 0 && seed[0] instanceof Number n) {
                    Noises120.seed(worldData, n.longValue());
                    for (var level : java.util.List.copyOf(SERVER_LEVELS.values())) {
                        Noises120.set(level, level.getChunkSource().chunkMap);
                    }
                }
            } catch (RuntimeException e) {
                System.err.println("Mirror120: the world's seed wasn't read: " + e);
            }
        }
        dataFolder = new java.io.File(folder);
        boolean fabric = Loader120.get().getClass().getSimpleName().startsWith("Fabric");
        worldFolder(dataFolder.toPath().resolve(fabric ? "world-fabric" : "world-forge"));
        // Their notes are the world's (ChunkNotes120).
        STAND_IN_CHUNKS.clear();
        for (ServerLevel level : java.util.List.copyOf(SERVER_LEVELS.values())) {
            ((dev.horizonlab.platform120.mixin.ServerChunkCacheAccess) level.getChunkSource()).horizon$setDataStorage(storage(dimension(level)));
            Loader120.get().readLevelData(level);
        }
        // What a mod read of the storage before belongs to no world: it reads its data as a level loads (Create's railways).
        if (again) Loader120.get().serverStartAgain(server, levels);
        // What was loaded before (a HUD looked at a block) asked for what wasn't there yet: loaded again when next asked for.
        ENTITIES.clear();
        ENTITY_NBT.clear();
        WAITING.clear();
        SHAPED.clear();
        SECTIONS.clear();
        ASIDE.clear();
        NO_ENTITY.clear();
        HAD.clear();
        ClientBlockEntities120.forget();
        SAVED_PLAYERS.clear();
        UNREAD.clear();
        playersRead = false;
        try {
            var file = playersFile();
            if (file.isFile()) {
                var all = net.minecraft.nbt.NbtIo.readCompressed(file);
                for (String id : all.getAllKeys()) SAVED_PLAYERS.put(UUID.fromString(id), all.getCompound(id));
            }
            playersRead = true;
        } catch (java.io.IOException | RuntimeException e) {
            log("what the mods keep on the players wasn't read: " + e);
        }
        for (ServerPlayer player : List.copyOf(PLAYERS.values())) {
            notes(player);
            // As the world they join is this one.
            join(player);
        }
        return new Object[] {"true"};
    }

    /** What the mods kept on the players of a past session, until each comes back. */
    private static final Map<UUID, net.minecraft.nbt.CompoundTag> SAVED_PLAYERS = new HashMap<>();

    private static java.io.File playersFile() {
        // Both loaders' mods keep theirs in one folder.
        boolean fabric = Loader120.get().getClass().getSimpleName().startsWith("Fabric");
        return new java.io.File(dataFolder, fabric ? "players-fabric.dat" : "players-forge.dat");
    }

    /** Whether the open world's were read, and the players whose own didn't load. */
    private static boolean playersRead;
    private static final java.util.Set<UUID> UNREAD = new java.util.HashSet<>();

    private static final java.util.Set<String> REPORTED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** A crash report was made: said once for each kind, while a developer traces. */
    public static void reported(String title, Throwable why) {
        if (System.getenv("HORIZON_SCREEN_DUMP") == null || why == null) return;
        var at = why.getStackTrace();
        if (REPORTED.size() < 200 && REPORTED.add(title + why.getClass() + (at.length > 0 ? at[0] : ""))) {
            System.out.println("A crash report was made: " + title + ": " + why);
            for (int i = 0; i < Math.min(8, at.length); i++) System.out.println("    at " + at[i]);
        }
    }

    private static boolean holdersSaid;

    /** For a test that tries every machine (HORIZON_SCREEN_DUMP): the mods' blocks that hold something, by name, in the game's folder. */
    private static void sayHolders() {
        if (holdersSaid || System.getenv("HORIZON_SCREEN_DUMP") == null) return;
        holdersSaid = true;
        var names = new StringBuilder();
        for (var block : BuiltInRegistries.BLOCK) {
            var id = BuiltInRegistries.BLOCK.getKey(block);
            if (block instanceof net.minecraft.world.level.block.EntityBlock && !"minecraft".equals(id.getNamespace())) names.append(id).append('\n');
        }
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("horizon-holders.txt"), names);
        } catch (java.io.IOException e) {
            System.out.println("horizon-holders.txt wasn't written: " + e);
        }
    }

    /** The mods hear that `player` joined. */
    private static void join(ServerPlayer player) {
        sayHolders();
        PlayerWatch120.joining(player, playersRead && !UNREAD.contains(player.getUUID()),
                () -> Loader120.get().playerJoined(server, player));
        // What the server's packets bring a client as it joins, for mods that listen to those (EMI).
        Screens120.clientPlayer(player);
        in(true, player.level(), () -> {
            var listener = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (listener == null) return;
            try {
                Constructed120.heard(listener, new net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket(
                        server.getRecipeManager().getRecipes()));
                // (That they came is what is listened to: the tags themselves are in the registries both halves share.)
                Constructed120.heard(listener, new net.minecraft.network.protocol.game.ClientboundUpdateTagsPacket(java.util.Map.of()));
            } catch (RuntimeException | LinkageError e) {
                log("the recipes and tags of joining couldn't be told: " + e);
            }
        });
    }

    private static void notes(ServerPlayer player) {
        var saved = SAVED_PLAYERS.remove(player.getUUID());
        if (saved == null) return;
        try {
            PlayerNotes120.give(player, saved);
        } catch (RuntimeException | LinkageError e) {
            UNREAD.add(player.getUUID());
            log(player.getScoreboardName() + "'s mod data didn't load: " + e);
        }
    }

    private static void savePlayers() {
        var all = new net.minecraft.nbt.CompoundTag();
        SAVED_PLAYERS.forEach((id, notes) -> all.put(id.toString(), notes));
        for (ServerPlayer player : List.copyOf(PLAYERS.values())) {
            try {
                var notes = PlayerNotes120.of(player);
                if (notes != null) all.put(player.getUUID().toString(), notes);
            } catch (RuntimeException | LinkageError e) {
                log(player.getScoreboardName() + "'s mod data wasn't saved: " + e);
            }
        }
        try {
            var file = playersFile();
            var part = new java.io.File(file.getPath() + ".part");
            file.getParentFile().mkdirs();
            net.minecraft.nbt.NbtIo.writeCompressed(all, part);
            java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException e) {
            log("what the mods keep on the players wasn't written: " + e);
        }
    }

    /**
     * The game ends (this process is told last): the mods write what they keep as their server stops, as
     * they would at a world's end. No longer than a moment, whatever one of them waits for.
     */
    private static void atEnd() {
        if (atEnd) return;
        atEnd = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            var last = new Thread(() -> {
                Loader120.get().serverStop(server, java.util.List.copyOf(SERVER_LEVELS.values()));
                saveWorldData();
            }, "The mods' server stops");
            last.setDaemon(true);
            last.start();
            try {
                last.join(1500);
            } catch (InterruptedException e) {
                // Ending anyway.
            }
        }, "Skyline's end"));
    }

    private static boolean atEnd;

    /** What the mods keep in the open world, written to its folder. */
    public static synchronized Object[] saveWorldData() {
        for (var chunk : java.util.List.copyOf(STAND_IN_CHUNKS.values())) ChunkNotes120.take(chunk);
        for (ServerLevel level : java.util.List.copyOf(SERVER_LEVELS.values())) {
            try {
                SavedData120.save(level.getChunkSource().getDataStorage(), dimension(level));
            } catch (RuntimeException | LinkageError e) {
                log("the mods' data of " + dimension(level) + " wasn't all saved: " + e);
            }
        }
        if (dataFolder != null) savePlayers();
        return new Object[] {"true"};
    }

    /**
     * One tick of the mods' block entities at `positions` (x, y, z each) of `dimension`: a
     * cooking pot cooks, a machine runs. Each is loaded from Horizon as a chunk would load it
     * ({@link #blockEntity}), its block's own ticker is run once, and what changed goes back
     * when the call ends ({@link #finish}) -- the same path a right-click takes.
     *
     * <p>Loaded and saved per tick rather than kept alive between them: a block entity's state
     * is what it saves (that is how one survives a restart), so a tick reads what the last one
     * wrote. A mod that keeps something only in a field, never in its NBT, loses it between
     * ticks; keeping them live is the next step, and the one that makes this cheap.
     */
    public static Object[] tickBlockEntities(String dimension, int[] positions, int[] missing) {
        return PlayerWatch120.withItems(PLAYERS.values(), () -> tickBlockEntitiesNow(dimension, positions, missing));
    }

    private static Object[] tickBlockEntitiesNow(String dimension, int[] positions, int[] missing) {
        begin();
        ServerLevel level = level(dimension);
        HorizonEntities120.ticking(level);
        positions = HorizonEntities120.inOrder(positions);
        // Horizon has none at `missing` (a command put the block down): one this side still
        // holds went with the block that was there before, so a new one is made.
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        for (int i = 0; made != null && i + 2 < missing.length; i += 3) {
            BlockEntity gone = made.remove(BlockPos.asLong(missing[i], missing[i + 1], missing[i + 2]));
            if (gone != null) ENTITY_NBT.remove(gone);
        }
        vanillas(level);
        int ticked = 0;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            Loader120.get().around(level, pos);
            if (tickOne(level, pos)) ticked++;
        }
        machineTicks++;
        machinesTick = true;
        try {
            finish();
        } finally {
            machinesTick = false;
        }
        return new Object[] {ticked};
    }

    /**
     * One frame of the screen of the menu `uuid`'s player has open (a cooking pot's), drawn at
     * `width` by `height` with the mouse at (`mouseX`, `mouseY`): the operations Horizon's
     * screen drawing reads, as JSON. Empty when they have no menu open, or its mod registered
     * no screen for it.
     */
    public static Object[] screenFrame(String uuid, String inventory, double x, double y, double z,
            int width, int height, int mouseX, int mouseY) {
        ServerPlayer player = PLAYERS.get(UUID.fromString(uuid));
        if (player == null) return new Object[] {""};
        begin();
        try {
            // The inventory slots the screen shows are Horizon's, as they are now, and the
            // player is where Horizon has them: a menu asks that to stay open.
            takeInventory(player, inventory);
            player.setPos(x, y, z);
            String frame = Screens120.frame(player, width, height, mouseX, mouseY);
            return new Object[] {frame == null ? "" : frame};
        } finally {
            finish();
        }
    }

    /** A stack with all it has on it (a crossbow's charge), "" for none. */
    private static String whole(ItemStack stack) {
        return stack.isEmpty() ? "" : stack.save(new net.minecraft.nbt.CompoundTag()).toString();
    }

    /**
     * `player` goes on using what they hold (a bow drawn, a slingshot, a charge), as LivingEntity's tick does, or lets
     * go of it: {whether they still use it, the slots that changed}.
     */
    public static Object[] useHeld(String uuid, String name, String dimension, String state, boolean release) {
        begin();
        ServerPlayer player = player(uuid, name, level(dimension));
        Hud120.stats(player, com.google.gson.JsonParser.parseString(state).getAsJsonObject());
        var items = player.getInventory().items;
        String[] given = new String[items.size()];
        for (int i = 0; i < given.length; i++) given[i] = whole(items.get(i));
        String before = whole(player.getInventory().offhand.get(0));
        try {
            if (player.isUsingItem()) {
                // The stack in the hand may be another object of the same by now.
                ItemStack held = player.getItemInHand(player.getUsedItemHand());
                var use = (dev.horizonlab.platform120.mixin.LivingEntityUseAccess) player;
                if (ItemStack.isSameItem(held, player.getUseItem())) use.horizon$setUseItem(held);
                if (release) player.releaseUsingItem();
                else use.horizon$updatingUsingItem();
            }
        } finally {
            finish();
        }
        var changed = new com.google.gson.JsonObject();
        for (int i = 0; i < given.length; i++) {
            ItemStack now = items.get(i);
            String is = whole(now);
            if (!is.equals(given[i])) changed.addProperty(Integer.toString(i), is);
        }
        ItemStack off = player.getInventory().offhand.get(0);
        if (!whole(off).equals(before)) changed.addProperty("40", whole(off));
        return new Object[] {String.valueOf(player.isUsingItem()), changed.toString()};
    }

    /** What the mods draw beside Horizon's own inventory ({@link Overlay120}), as {@link #screenFrame} has a screen. */
    public static Object[] overlayFrame(String uuid, String inventory, double x, double y, double z, int width, int height, int mouseX, int mouseY, int left, int top, int wide, int high) {
        Overlay120.panel(left, top, wide, high);
        Overlay120.asked = true;
        try {
            return screenFrame(uuid, inventory, x, y, z, width, height, mouseX, mouseY);
        } finally {
            Overlay120.asked = false;
        }
    }

    /** An input for them, as {@link #screenInput} has a screen's. */
    public static Object[] overlayInput(String uuid, String inventory, String input) {
        Overlay120.asked = true;
        try {
            return screenInput(uuid, inventory, input);
        } finally {
            Overlay120.asked = false;
        }
    }

    /**
     * One input of `uuid`'s player on their open screen (Screens120.input), with Horizon's
     * inventory as it is now ({@link #takeInventory}). Gives whether the screen is still open,
     * and the inventory slots the input changed as JSON ({@code {"<slot>": "<1.20.1 item NBT>"}},
     * an empty string for a slot emptied): a stack taken into the pot, one shift-clicked out,
     * what was on the cursor put back as the screen closed. What it did to the block entities
     * goes back as every call's does ({@link #finish}).
     */
    public static Object[] screenInput(String uuid, String inventory, String input) {
        ServerPlayer player = PLAYERS.get(UUID.fromString(uuid));
        if (player == null) return new Object[] {false, "{}"};
        begin();
        String[] given = takeInventory(player, inventory);
        String[] craft = takeCraft(player, input);
        boolean open;
        try {
            open = Screens120.input(player, input);
        } finally {
            finish();
        }
        com.google.gson.JsonObject changed = new com.google.gson.JsonObject();
        var items = player.getInventory().items;
        for (int i = 0; i < given.length && i < items.size(); i++) {
            ItemStack now = items.get(i);
            if (!key(now).equals(given[i])) {
                changed.addProperty(Integer.toString(i), now.isEmpty() ? "" : now.save(new net.minecraft.nbt.CompoundTag()).toString());
            }
        }
        craftChanged(player, craft, changed);
        return new Object[] {open, changed.toString()};
    }

    /**
     * The player's own crafting grid with an input (a recipe viewer moves a recipe's items there): `craft` is Horizon's four
     * slots, put into the menu's; null when the input has none. The keys as given, for {@link #craftChanged}.
     */
    private static String[] takeCraft(ServerPlayer player, String input) {
        var o = com.google.gson.JsonParser.parseString(input).getAsJsonObject();
        if (!o.has("craft") || player.containerMenu != player.inventoryMenu) return null;
        var menu = player.inventoryMenu;
        var grid = new ArrayList<ItemStack>();
        for (int i = 0; i < 4; i++) grid.add(menu.getSlot(1 + i).getItem());
        String[] given = takeSlots(grid, o.get("craft").toString());
        for (int i = 0; i < 4; i++) if (menu.getSlot(1 + i).getItem() != grid.get(i)) menu.getSlot(1 + i).set(grid.get(i));
        return given;
    }

    /** What changed there since, among the changed slots as 100 to 103. */
    private static void craftChanged(ServerPlayer player, String[] given, com.google.gson.JsonObject changed) {
        if (given == null) return;
        for (int i = 0; i < given.length; i++) {
            var now = player.inventoryMenu.getSlot(1 + i).getItem();
            if (!key(now).equals(given[i])) {
                changed.addProperty(Integer.toString(100 + i), now.isEmpty() ? "" : now.save(new net.minecraft.nbt.CompoundTag()).toString());
            }
        }
    }

    /**
     * Horizon's inventory onto the player here: `json` is its 36 main slots, hotbar first, each
     * {@code [id, count, damage]}, with a stack that has more to it whole as the 1.21.1 side and then as this one reads
     * it, or null. A slot already holding that stack keeps the one it has; the others take Horizon's. Gives each slot's key as
     * given, for saying afterwards which ones changed.
     */
    private static String[] takeInventory(ServerPlayer player, String json) {
        return takeSlots(player.getInventory().items, json);
    }

    /**
     * `stack` in the player's hand, or the one already there when it is the same: a mod may know it again by the object
     * (Create's arm forgets the targets chosen when another arm is in the hand).
     */
    private static ItemStack inHand(ServerPlayer player, InteractionHand hand, ItemStack stack) {
        ItemStack there = player.getItemInHand(hand);
        if (!there.isEmpty() && key(there).equals(key(stack))) return there;
        player.setItemInHand(hand, stack);
        return stack;
    }

    /** Slots as Horizon has them, into `items`; one that holds the same stays the same stack. */
    static String[] takeSlots(java.util.List<ItemStack> items, String json) {
        var slots = com.google.gson.JsonParser.parseString(json == null || json.isEmpty() ? "[]" : json).getAsJsonArray();
        String[] given = new String[Math.min(slots.size(), items.size())];
        for (int i = 0; i < given.length; i++) {
            var slot = slots.get(i);
            ItemStack stack = ItemStack.EMPTY;
            if (slot != null && slot.isJsonArray()) {
                var a = slot.getAsJsonArray();
                stack = stack(a.get(0).getAsString(), a.get(1).getAsInt(), a.get(2).getAsInt());
                if (a.size() > 4 && !stack.isEmpty()) {
                    try {
                        // One with more to it (enchantments, a schedule's stops), whole.
                        var whole = net.minecraft.nbt.TagParser.parseTag(a.get(4).getAsString());
                        if (whole.contains("tag", net.minecraft.nbt.Tag.TAG_COMPOUND)) stack.setTag(whole.getCompound("tag"));
                    } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                        log("a stack in a player's inventory didn't read: " + e.getMessage());
                    }
                }
            }
            given[i] = key(stack);
            if (!key(items.get(i)).equals(given[i])) items.set(i, stack);
        }
        return given;
    }

    /** A stack as Horizon tells one apart: its item, count and damage, and what else its tag holds. */
    private static String key(ItemStack stack) {
        if (stack.isEmpty()) return "";
        String key = BuiltInRegistries.ITEM.getKey(stack.getItem()) + "," + stack.getCount() + "," + stack.getDamageValue();
        if (!stack.hasTag()) return key;
        var tag = stack.getTag();
        if (tag.contains("Damage")) {
            tag = tag.copy();
            tag.remove("Damage");
        }
        return tag.isEmpty() ? key : key + "," + tag;
    }

    /** What a screen's drawing records: {@link Screens120#probe}. */
    public static Object[] screenProbe() {
        return Screens120.probe();
    }

    /**
     * The shapes of the blocks at `positions` (x, y, z each), as the mods give them *here*: a
     * block whose shape is its block entity's has none worth exporting (LibMultiPart's container
     * answers an empty shape with no parts in it, which is every one of its states in the
     * registry), so Horizon asks per position instead.
     *
     * <p>Flat, one position after another: a count of boxes, then that many boxes of six
     * doubles (x0 y0 z0 x1 y1 z1, inside the block). The outline shape, the one a click is
     * aimed at; a block whose outline is empty cannot be looked at or mined.
     */
    public static Object[] blockShapes(String dimension, int[] positions) {
        return shapes(dimension, positions, false);
    }

    /**
     * What the block at each position is to walk into: `getCollisionShape(level, pos)`, as
     * {@link #blockShapes} gives the outline. A thin Wired Redstone wire is one to step on, as in
     * 1.20.1, where Horizon's registry has every LibMultipart container shapeless.
     */
    public static Object[] collisionShapes(String dimension, int[] positions) {
        return shapes(dimension, positions, true);
    }

    /**
     * The redstone each block at `positions` gives toward each side, twelve numbers a position:
     * `getSignal(level, pos, side)` then `getDirectSignal`, for the sides in vanilla's order
     * (down, up, north, south, west, east; `side` as vanilla passes it, from the block reading
     * toward this one). A wire carrying power lights the lamp it runs into.
     */
    public static Object[] blockSignals(String dimension, int[] positions) {
        begin();
        try {
            ServerLevel level = level(dimension);
            int count = positions.length / 3;
            int[] out = new int[count * 12];
            for (int i = 0; i < count; i++) {
                BlockPos pos = new BlockPos(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2]);
                try {
                    BlockState state = blockState(level, pos);
                    for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                        int d = side.get3DDataValue();
                        out[i * 12 + d] = state.getSignal(level, pos, side);
                        out[i * 12 + 6 + d] = state.getDirectSignal(level, pos, side);
                    }
                } catch (RuntimeException | LinkageError e) {
                    shapeFailed(pos, e);
                }
            }
            return new Object[] {out};
        } finally {
            finish();
        }
    }

    /** The mods' block states that are redstone sources (`isSignalSource`), as Horizon names states. */
    public static Object[] signalSources() {
        setUp();
        java.util.List<String> out = new java.util.ArrayList<>();
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
            if ("minecraft".equals(id.getNamespace())) continue;
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                try {
                    if (state.isSignalSource()) {
                        out.add(net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(state));
                    }
                } catch (RuntimeException | LinkageError e) {
                    // A block that can't say is not one.
                }
            }
        }
        return new Object[] {out.toArray(new String[0])};
    }

    /** A block's shapes where it stands, as last told; {@code state}: the id Horizon has there. */
    private record Shaped(int state, java.util.List<net.minecraft.world.phys.AABB> outline,
            java.util.List<net.minecraft.world.phys.AABB> solid) {}

    private static final Map<String, Map<BlockPos, Shaped>> SHAPED = new HashMap<>();

    /**
     * Of the blocks at {@code positions}, those whose shape isn't what this last gave ({@code Mirror121.blockShapes}): a
     * shape can change without its mod saying that anything did. Their indices with how many boxes each has to aim at and
     * to walk into, and the boxes. A block nobody can aim at isn't read yet: asked again.
     */
    public static Object[] shapesChanged(String dimension, int[] positions, int[] states) {
        begin();
        try {
            ServerLevel level = level(dimension);
            var told = SHAPED.computeIfAbsent(dimension, d -> new HashMap<>());
            var which = new java.util.ArrayList<Integer>();
            var boxes = new java.util.ArrayList<net.minecraft.world.phys.AABB>();
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                try {
                    BlockState state = blockState(level, pos);
                    var now = new Shaped(states[i / 3], state.getShape(level, pos).toAabbs(), state.getCollisionShape(level, pos).toAabbs());
                    if (now.outline.isEmpty() || now.equals(told.put(pos, now))) continue;
                    which.add(i / 3);
                    which.add(now.outline.size());
                    which.add(now.solid.size());
                    boxes.addAll(now.outline);
                    boxes.addAll(now.solid);
                } catch (RuntimeException | LinkageError e) {
                    shapeFailed(pos, e);
                }
            }
            double[] flat = new double[boxes.size() * 6];
            int at = 0;
            for (var box : boxes) {
                for (double d : new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ}) flat[at++] = d;
            }
            return new Object[] {which.stream().mapToInt(Integer::intValue).toArray(), flat};
        } finally {
            finish();
        }
    }

    private static Object[] shapes(String dimension, int[] positions, boolean collision) {
        begin();
        ServerLevel level = level(dimension);
        // (What is told here is what Horizon has from now on: shapesChanged says the next one whatever it said before.)
        var told = SHAPED.get(dimension);
        java.util.List<Double> out = new java.util.ArrayList<>();
        for (int i = 0; i + 2 < positions.length; i += 3) {
            BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            if (told != null) told.remove(pos);
            int at = out.size();
            out.add(0.0);
            int boxes = 0;
            try {
                BlockState state = blockState(level, pos);
                var shape = collision ? state.getCollisionShape(level, pos) : state.getShape(level, pos);
                for (net.minecraft.world.phys.AABB box : shape.toAabbs()) {
                    out.add(box.minX);
                    out.add(box.minY);
                    out.add(box.minZ);
                    out.add(box.maxX);
                    out.add(box.maxY);
                    out.add(box.maxZ);
                    boxes++;
                }
            } catch (RuntimeException | LinkageError e) {
                // A mod that cannot say what shape it is keeps the one the registry has.
                shapeFailed(pos, e);
                while (out.size() > at + 1) out.remove(out.size() - 1);
                boxes = 0;
            }
            out.set(at, (double) boxes);
        }
        finish();
        double[] flat = new double[out.size()];
        for (int i = 0; i < flat.length; i++) flat[i] = out.get(i);
        return new Object[] {flat};
    }

    /**
     * A Horizon hopper (or dropper) pushes one item into the 1.20.1 mod's block at (x, y, z)
     * through `face` (Direction.get3DDataValue): `stacks` is its slots in order, as
     * {@code [[id, count, damage] | null, ...]}. Gives the index of the slot whose item went in,
     * -1 when none fitted, -2 when the block has no item storage on that face (Hoppers120).
     */
    public static Object[] hopperInsert(String dimension, int x, int y, int z, int face, String stacks) {
        begin();
        try {
            return new Object[] {Loader120.get().hopperInsert(level(dimension), new BlockPos(x, y, z), face, stacks(stacks))};
        } catch (RuntimeException | LinkageError e) {
            hopperFailed(x, y, z, e);
            return new Object[] {Hoppers120.NO_STORAGE};
        } finally {
            finish();
        }
    }

    /**
     * A Horizon hopper pulls one item out of the 1.20.1 mod's block at (x, y, z) through
     * `face`: the first it offers that the hopper has room for (`anyRoom`: an empty slot; else
     * one of `partial`, as in {@link #hopperInsert}). Gives a code (0 moved, -1 nothing, -2 no
     * storage) and the item as 1.20.1 NBT.
     */
    public static Object[] hopperExtract(String dimension, int x, int y, int z, int face, boolean anyRoom, String partial) {
        begin();
        try {
            ItemStack one = Loader120.get().hopperExtract(level(dimension), new BlockPos(x, y, z), face, anyRoom, stacks(partial));
            if (one == null) return new Object[] {Hoppers120.NO_STORAGE, ""};
            if (one.isEmpty()) return new Object[] {Hoppers120.NOTHING, ""};
            return new Object[] {0, one.save(new net.minecraft.nbt.CompoundTag()).toString()};
        } catch (RuntimeException | LinkageError e) {
            hopperFailed(x, y, z, e);
            return new Object[] {Hoppers120.NO_STORAGE, ""};
        } finally {
            finish();
        }
    }

    private static final java.util.Set<String> HOPPER_FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** A block whose storage threw: said once per position; to Horizon it holds no items. */
    private static void hopperFailed(int x, int y, int z, Throwable e) {
        if (HOPPER_FAILED.add(x + " " + y + " " + z)) {
            log("a hopper at the block at " + x + " " + y + " " + z + " could not move items: " + e);
        }
    }

    /** Stacks as {@code [[id, count, damage] | null, ...]}, an empty one for each null. */
    private static java.util.List<ItemStack> stacks(String json) {
        var out = new java.util.ArrayList<ItemStack>();
        var slots = com.google.gson.JsonParser.parseString(json == null || json.isEmpty() ? "[]" : json).getAsJsonArray();
        for (var slot : slots) {
            if (slot != null && slot.isJsonArray()) {
                var a = slot.getAsJsonArray();
                out.add(stack(a.get(0).getAsString(), a.get(1).getAsInt(), a.get(2).getAsInt()));
            } else {
                out.add(ItemStack.EMPTY);
            }
        }
        return out;
    }

    /** A shape that threw: said once, with where it was. */
    private static void shapeFailed(BlockPos pos, Throwable e) {
        if (SHAPE_FAILED.add(pos.toShortString())) {
            log("the shape of the block at " + pos.toShortString() + " could not be asked for: " + e);
        }
    }

    private static final java.util.Set<String> SHAPE_FAILED = new java.util.HashSet<>();

    /** One block entity's tick; false when there is nothing there to tick. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean tickOne(ServerLevel level, BlockPos pos) {
        BlockState state = blockState(level, pos);
        if (!(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block)) {
            return false;
        }
        BlockEntity entity = blockEntity(level, pos);
        if (entity == null) return false;
        if (TICK_FAILED.contains(kind(entity))) return false;
        net.minecraft.world.level.block.entity.BlockEntityTicker ticker =
                block.getTicker(level, state, entity.getType());
        if (ticker == null) return false;
        try {
            long began = Lag120.on ? System.nanoTime() : 0;
            ticker.tick(level, pos, state, entity);
            if (began != 0) Lag120.spentOn(entity, began);
        } catch (RuntimeException | LinkageError e) {
            // One mod's bad tick must not stop the rest of them.
            tickFailed(entity, e);
            return false;
        }
        return true;
    }

    /** A block entity type's id, for saying which one misbehaved. */
    private static String kind(BlockEntity entity) {
        return BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()) + "";
    }

    /**
     * A tick that threw: said once, and that type is not ticked again. A mod whose tick fails
     * once fails every tick, and the world would fill with the same line twenty times a second.
     */
    private static void tickFailed(BlockEntity entity, Throwable e) {
        if (TICK_FAILED.add(kind(entity))) {
            log("the tick of " + kind(entity) + " failed, and is left out from now on: " + e);
        }
    }

    private static final java.util.Set<String> TICK_FAILED = new java.util.HashSet<>();

    static ItemStack stack(String item, int count, int damage) {
        item = old(item);
        ResourceLocation id = ResourceLocation.tryParse(item);
        if (id == null || count <= 0) return ItemStack.EMPTY;
        Item it = BuiltInRegistries.ITEM.get(id);
        // The registry answers an id it hasn't got with air rather than nothing, so an item
        // 1.20.1 doesn't know would quietly become an empty hand and the click would pass with
        // no sign of why. Said once per id instead.
        if (it == net.minecraft.world.item.Items.AIR && !"minecraft:air".equals(item)) {
            if (UNKNOWN_ITEMS.add(item)) {
                log("this runtime has no item " + item + "; a click holding it is empty-handed");
            }
            return ItemStack.EMPTY;
        }
        ItemStack stack = new ItemStack(it, count);
        if (damage > 0) stack.setDamageValue(damage);
        return stack;
    }

    /** Item ids Horizon sent that 1.20.1 hasn't got, said once each. */
    private static final java.util.Set<String> UNKNOWN_ITEMS = new java.util.HashSet<>();

    /** Whether `player` stands for one of Horizon's (not a mod's fake one, nor a client's copy). */
    static synchronized boolean isPlayer(net.minecraft.server.level.ServerPlayer player) {
        return !gameTesting && PLAYERS.get(player.getUUID()) == player;
    }

    /**
     * A player goes to another dimension: about to (`before`), or there. The mods see all they have (`state`: with the
     * ender chest), and may put other things in its place: {{cancel, slots, mode}} as JSON.
     */
    public static Object[] playerTravels(String uuid, String name, String from, String to, boolean before, String state) {
        begin();
        var out = new com.google.gson.JsonObject();
        try {
            ServerLevel left = level(from), there = level(to);
            ServerPlayer player = player(uuid, name, before ? left : there);
            var s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
            Hud120.stats(player, s);
            var ender = new java.util.ArrayList<ItemStack>(java.util.Collections.nCopies(27, ItemStack.EMPTY));
            takeSlots(ender, s.get("ender").getAsString());
            for (int i = 0; i < 27; i++) player.getEnderChestInventory().setItem(i, ender.get(i));
            var had = slotsOf(player);
            var mode = player.gameMode.getGameModeForPlayer();
            out.addProperty("cancel", Loader120.get().travels(server, player, left, there, before));
            var changed = new com.google.gson.JsonObject();
            for (var slot : slotsOf(player).entrySet()) {
                if (!slot.getValue().equals(had.get(slot.getKey()))) changed.addProperty(slot.getKey(), slot.getValue());
            }
            if (changed.size() > 0) out.add("slots", changed);
            if (player.gameMode.getGameModeForPlayer() != mode) out.addProperty("mode", player.gameMode.getGameModeForPlayer().getName());
        } catch (RuntimeException | LinkageError e) {
            log("a player's journey failed: " + e);
        } finally {
            finish();
        }
        return new Object[] {out.toString()};
    }

    /** 0 to 35, 36 to 39 the armour from the feet up, 40 the off hand, e0 to e26 the ender chest. */
    private static Map<String, String> slotsOf(ServerPlayer player) {
        var out = new java.util.TreeMap<String, String>();
        for (int i = 0; i < 41; i++) out.put(Integer.toString(i), whole(player.getInventory().getItem(i)));
        for (int i = 0; i < 27; i++) out.put("e" + i, whole(player.getEnderChestInventory().getItem(i)));
        return out;
    }

    /** A player of Horizon's in `level`, or null. */
    static synchronized net.minecraft.server.level.ServerPlayer somebodyIn(ServerLevel level) {
        for (var player : PLAYERS.values()) if (player.level() == level) return player;
        return null;
    }

    /**
     * What the block at {@code pos} reads as for the rest of this call, without it being a write: an event told before
     * Horizon sets it (a placed block, seen as placed).
     */
    static void seen(Level level, BlockPos pos, BlockState state) {
        READS.computeIfAbsent(level, l -> new HashMap<>()).put(pos.asLong(), state);
    }

    /** Which of Horizon's events some mod listens to ({@link Loader120#listened}). */
    public static Object[] listened(String[] names) {
        return new Object[] {Loader120.get().listened(names)};
    }

    /**
     * One of Horizon's events, told to the mods as their loader's ({@link Event120}): {@code json} what Horizon says of it;
     * the answer what they changed, as JSON ({@code {}} for nothing).
     */
    public static Object[] event(String dimension, String name, String json) {
        return PlayerWatch120.withItems(PLAYERS.values(), () -> {
            begin();
            try {
                var told = new Event120(level(dimension), com.google.gson.JsonParser.parseString(json).getAsJsonObject());
                try {
                    Loader120.get().event(name, told);
                } catch (RuntimeException | LinkageError e) {
                    if (EVENT_FAILED.add(name + e.getClass())) log("the " + name + " event failed: " + e);
                }
                return new Object[] {told.out.toString()};
            } finally {
                finish();
            }
        });
    }

    private static final java.util.Set<String> EVENT_FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** How many global loot modifiers the mods have ({@link Loader120#lootModifiers}). */
    public static Object[] lootModifiers() {
        return new Object[] {Loader120.get().lootModifiers()};
    }

    private static ItemStack read(String snbt) {
        if (!snbt.startsWith("{")) return stack(snbt, 1, 0);
        try {
            return ItemStack.of(net.minecraft.nbt.TagParser.parseTag(snbt));
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }

    /**
     * Horizon's roll of loot table {@code table} after the mods' global loot modifiers: {@code block} the block broken
     * (else empty), {@code entity} the mob that died, {@code player} who did it, {@code tool} what they held.
     */
    public static Object[] modifyLoot(String dimension, String table, double ox, double oy, double oz,
            String block, int bx, int by, int bz, String entity, String player, String tool, double explosion,
            String[] items) {
        begin();
        try {
            ServerLevel level = level(dimension);
            var stacks = new it.unimi.dsi.fastutil.objects.ObjectArrayList<net.minecraft.world.item.ItemStack>();
            for (String item : items) {
                var stack = read(item);
                if (!stack.isEmpty()) stacks.add(stack);
            }
            var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN,
                            new net.minecraft.world.phys.Vec3(ox, oy, oz));
            net.minecraft.server.level.ServerPlayer who = player.isEmpty() ? null : PLAYERS.get(java.util.UUID.fromString(player));
            var held = tool.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : read(tool);
            net.minecraft.world.level.storage.loot.parameters.LootContextParamSet set;
            if (!block.isEmpty()) {
                BlockState state = state(block);
                params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.BLOCK_STATE, state)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL, held);
                if (who != null) {
                    PlayerWatch120.holds(who, net.minecraft.world.InteractionHand.MAIN_HAND, held);
                    params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, who);
                }
                if (explosion >= 0) params.withParameter(
                        net.minecraft.world.level.storage.loot.parameters.LootContextParams.EXPLOSION_RADIUS, (float) explosion);
                set = net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.BLOCK;
            } else if (!entity.isEmpty()) {
                var type = BuiltInRegistries.ENTITY_TYPE.get(new ResourceLocation(entity));
                var mob = type.create(level);
                if (mob == null) return new Object[] {items};
                mob.setPos(ox, oy, oz);
                params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, mob);
                if (who != null) {
                    PlayerWatch120.holds(who, net.minecraft.world.InteractionHand.MAIN_HAND, held);
                    params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.DAMAGE_SOURCE,
                                    level.damageSources().playerAttack(who))
                            .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.KILLER_ENTITY, who)
                            .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.DIRECT_KILLER_ENTITY, who)
                            .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.LAST_DAMAGE_PLAYER, who);
                } else {
                    params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.DAMAGE_SOURCE,
                            level.damageSources().generic());
                }
                set = net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.ENTITY;
            } else {
                if (who != null) params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, who);
                set = net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.CHEST;
            }
            var id = new ResourceLocation(table.startsWith("minecraft:blocks/") ? "minecraft:blocks/" + old("minecraft:" + table.substring(17)).substring(10) : table);
            // The table's id is the loader's to set on the context (NeoForge's modifyLoot does).
            var context = new net.minecraft.world.level.storage.loot.LootContext.Builder(params.create(set))
                    .create(null);
            var out = Loader120.get().modifyLoot(id, stacks, context);
            String[] answer = new String[out.size()];
            for (int i = 0; i < answer.length; i++) answer[i] = Event120.written(out.get(i));
            return new Object[] {answer};
        } catch (RuntimeException | LinkageError e) {
            if (LOOT_FAILED.add(table)) log("the loot modifiers on " + table + " failed: " + e);
            return new Object[] {items};
        } finally {
            finish();
        }
    }

    private static final java.util.Set<String> LOOT_FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();
}
