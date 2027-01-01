package dev.horizonlab.platform121;

import dev.horizonlab.platform121.mixin.LevelAccess;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Holder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;

/**
 * Horizon's world as 1.21.1 mods see it (docs/java-bridge-121.md, M2): levels made without
 * their running parts, whose blocks are Horizon's. The mixins in {@code mixin/} send what mods'
 * code reads of a level to Horizon ({@code call "blockState"}) and what it sets back to it
 * ({@code event "setBlock"}, applied by Horizon after the call).
 *
 * <p>Within one call a mod reads its own writes. With no Horizon behind it (tests) the level
 * keeps its own blocks ({@link #standalone}).
 *
 * <p>First slice: block reads and writes. Block entities, entities, players, ticks, neighbour
 * updates and registries from data packs come next.
 */
public final class Mirror121 {
    private Mirror121() {}

    /** Horizon's side, set by the boot (Boot121.mirror): calls answered by Horizon... */
    public static volatile BiFunction<String, Object[], Object[]> call;
    /** A question from any thread, null when it can't be asked just now (Peer.aside). */
    public static volatile BiFunction<String, Object[], Object[]> aside = (method, args) -> null;
    /** Whether this thread is the one that may {@link #call} (Host.here). */
    public static volatile java.util.function.BooleanSupplier here = () -> true;

    /** ...and events it applies after the call. */
    public static volatile BiConsumer<String, Object[]> event;

    /** True: no Horizon behind the hooks, the level keeps its own blocks (tests). */
    public static volatile boolean standalone;

    private static final Map<String, ServerLevel> LEVELS = new HashMap<>();
    private static final Set<Level> MIRRORS = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private static final Map<String, BlockState> STATES = new java.util.concurrent.ConcurrentHashMap<>();
    /** This call's writes, per level, by packed position (and standalone's blocks). */
    private static final Map<net.minecraft.resources.ResourceKey<Level>, ServerLevel> SERVER_LEVELS = new java.util.LinkedHashMap<>();

    static Map<net.minecraft.resources.ResourceKey<Level>, ServerLevel> serverLevels() {
        return SERVER_LEVELS;
    }

    private static final Map<Level, Map<Long, BlockState>> WRITES = new java.util.IdentityHashMap<>();
    private static final Map<Level, Map<Long, BlockState>> READS = new java.util.IdentityHashMap<>();
    /**
     * Positions this call read as a block this runtime doesn't have (another runtime's, read as
     * air): its code never writes over them, which would erase the other runtime's block.
     */
    private static final Map<Level, Set<Long>> FOREIGN = new java.util.IdentityHashMap<>();
    private static boolean overwriting;

    /** This call's block entities, per level, by packed position: one object per position. */
    private record Held(Level level, long key, BlockEntity entity) {}

    /** The block entity each player's open menu was opened on, kept across calls. */
    private static final Map<java.util.UUID, Held> HELD = new HashMap<>();

    /** A player's menu closed: its block entity is Horizon's again at the next call. */
    static synchronized void release(java.util.UUID player) {
        HELD.remove(player);
    }

    private static final Map<Level, Map<Long, BlockEntity>> ENTITIES = new java.util.IdentityHashMap<>();
    /**
     * Block entities kept from one call to the next, with what each held when the last call
     * ended: while Horizon's copy is still that, the same object comes back, as a level keeps it
     * (what a machine works out once and does not save: Tech Reborn's iron furnace forgot its
     * smelting every tick, made again from its NBT).
     */
    private static final Map<Level, Map<Long, BlockEntity>> KEPT = new java.util.IdentityHashMap<>();
    private static final Map<BlockEntity, net.minecraft.nbt.CompoundTag> KEPT_TAG = new java.util.IdentityHashMap<>();
    /** Positions this call asked Horizon about and found nothing at. */
    private static final Map<Level, Set<Long>> NO_ENTITY = new java.util.IdentityHashMap<>();
    /** What each block entity held when it was made, as this side writes it: only a change goes back. */
    private static Map<BlockEntity, String> ENTITY_NBT = new java.util.IdentityHashMap<>();
    /** The position whose old block is being told it is going (its block entity stays readable). */
    private static long removing = Long.MIN_VALUE;

    /** Where the open world keeps the mods' data (worldData), by loader; null until Horizon said. */
    private static java.nio.file.Path worldData;

    private static java.nio.file.Path dataFolder(String dimension) {
        if (worldData != null) {
            var folder = worldData.resolve(dimension.replace(':', '_'));
            try {
                java.nio.file.Files.createDirectories(folder);
                return folder;
            } catch (java.io.IOException e) {
                System.err.println("Mirror121: the mods' world data can't be kept in " + folder + ": " + e);
            }
        }
        try {
            var folder = java.nio.file.Files.createTempDirectory("horizon-saved-data-" + dimension.replace(':', '_') + "-");
            folder.toFile().deleteOnExit();
            return folder;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static net.minecraft.world.level.storage.DimensionDataStorage storage(String dimension) {
        return new net.minecraft.world.level.storage.DimensionDataStorage(
                dataFolder(dimension).toFile(), net.minecraft.util.datafix.DataFixers.getDataFixer(), Server121.registries());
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

    /**
     * The world Horizon has open: what the mods keep in it (SavedData: Create's train networks, a
     * claims mod's claims) is read from `folder` and saved there. Levels made before this, or for
     * the world open before, load again over the new one's, and their players join again.
     */
    public static synchronized Object[] openWorldData(String folder) {
        if (folder.equals(opened)) return new Object[] {"true"};
        opened = folder;
        // The mods know one world a server: theirs stops with the one before (or with none), and starts for this one.
        var levels = java.util.List.copyOf(SERVER_LEVELS.values());
        boolean again = Server121.started();
        if (again) {
            Loader121.get().serverStop(Server121.server(), levels);
            if (worldData != null) saveWorldData();
        }
        atEnd();
        // Its seed, before the mods hear of it.
        if (call != null) {
            try {
                Object[] seed = call.apply("worldSeed", new Object[] {""});
                if (seed != null && seed.length > 0 && seed[0] instanceof Number n) {
                    Noises121.seed(Server121.worldData, n.longValue());
                    for (var level : java.util.List.copyOf(SERVER_LEVELS.values())) {
                        Noises121.set(level, level.getChunkSource().chunkMap);
                    }
                }
            } catch (RuntimeException e) {
                System.err.println("Mirror121: the world's seed wasn't read: " + e);
            }
        }
        worldData = java.nio.file.Path.of(folder).resolve(Loader121.get().getClass().getSimpleName().startsWith("Fabric") ? "fabric" : "neoforge");
        worldFolder(worldData.resolve("world"));
        // Their notes are the world's (ChunkNotes121).
        STAND_IN_CHUNKS.clear();
        for (var level : java.util.List.copyOf(SERVER_LEVELS.values())) {
            ((dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) level.getChunkSource()).horizon$setDataStorage(storage(dimension(level)));
            Loader121.get().readLevelData(level);
            if (!again) Server121.levelLoaded(level);
        }
        if (again) Loader121.get().serverStartAgain(Server121.server(), levels);
        // What was loaded before (a HUD looked at a block) asked for what wasn't there yet: loaded again when next asked for.
        KEPT.clear();
        KEPT_TAG.clear();
        TOLD.clear();
        for (var sections : SECTIONS.values()) sections.forget();
        WAITING.clear();
        SHAPED.clear();
        ClientBlockEntities121.forget();
        // They join it once the mods' notes on them are read (loadPlayers).
        SAVED_PLAYERS.clear();
        playersRead = false;
        UNREAD.clear();
        JOINING.addAll(PLAYERS.values());
        return new Object[] {"true"};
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
                Loader121.get().serverStop(Server121.server(), java.util.List.copyOf(SERVER_LEVELS.values()));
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
        if (worldData == null) return new Object[] {"false"};
        for (var chunk : java.util.List.copyOf(STAND_IN_CHUNKS.values())) ChunkNotes121.take(chunk);
        for (var level : java.util.List.copyOf(SERVER_LEVELS.values())) {
            try {
                SavedData121.save(level.getChunkSource().getDataStorage(), dimension(level));
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the mods' data of " + dimension(level) + " wasn't all saved: " + e);
            }
        }
        return new Object[] {"true"};
    }

    static sun.misc.Unsafe unsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * A stand-in of the client's own player that shares what the mirror player has (every field of
     * Entity, LivingEntity and Player, copied): what a mod's HUD reads of `Minecraft.player`.
     */
    static net.minecraft.client.player.LocalPlayer clientPlayerLike(net.minecraft.server.level.ServerPlayer from,
            net.minecraft.client.player.LocalPlayer to) {
        if (to == null) {
            to = make(net.minecraft.client.player.LocalPlayer.class);
            Client121.put(to, net.minecraft.client.player.LocalPlayer.class, net.minecraft.client.ClientRecipeBook.class,
                    new net.minecraft.client.ClientRecipeBook());
        }
        var unsafe = unsafe();
        // Its entry of the tab list (isSpectator reads it), which a client has from its connection.
        for (Field f : net.minecraft.client.player.AbstractClientPlayer.class.getDeclaredFields()) {
            if (f.getType() != net.minecraft.client.multiplayer.PlayerInfo.class) continue;
            long at = unsafe.objectFieldOffset(f);
            if (unsafe.getObject(to, at) == null) {
                unsafe.putObject(to, at, new net.minecraft.client.multiplayer.PlayerInfo(from.getGameProfile(), false));
            }
        }
        for (Class<?> c : new Class<?>[] {net.minecraft.world.entity.Entity.class,
                net.minecraft.world.entity.LivingEntity.class, net.minecraft.world.entity.player.Player.class}) {
            for (Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                long at = unsafe.objectFieldOffset(f);
                Class<?> t = f.getType();
                if (t == int.class) unsafe.putInt(to, at, unsafe.getInt(from, at));
                else if (t == long.class) unsafe.putLong(to, at, unsafe.getLong(from, at));
                else if (t == float.class) unsafe.putFloat(to, at, unsafe.getFloat(from, at));
                else if (t == double.class) unsafe.putDouble(to, at, unsafe.getDouble(from, at));
                else if (t == boolean.class) unsafe.putBoolean(to, at, unsafe.getBoolean(from, at));
                else if (t == byte.class) unsafe.putByte(to, at, unsafe.getByte(from, at));
                else if (t == short.class) unsafe.putShort(to, at, unsafe.getShort(from, at));
                else if (t == char.class) unsafe.putChar(to, at, unsafe.getChar(from, at));
                else unsafe.putObject(to, at, unsafe.getObject(from, at));
            }
        }
        to.containerMenu = ClientMenus121.shown(from.containerMenu);
        return to;
    }

    @SuppressWarnings("unchecked")
    public static <T> T make(Class<T> type) {
        try {
            T made = (T) unsafe().allocateInstance(type);
            loaderFields(made);
            return made;
        } catch (InstantiationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The fields a loader patched into the game's classes, which an allocated object has no
     * initializer for (NeoForge's ServerLevel.capListenerHolder): each one of the loader's own
     * types that can be made without arguments, made. Nothing under Fabric, which adds none.
     */
    @SuppressWarnings("deprecation")
    private static void loaderFields(Object made) {
        for (Class<?> c = made.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                boolean neo = field.getType().getName().startsWith("net.neoforged.");
                // NeoForge's patched-in collections on the game's own classes
                boolean patched = c.getName().startsWith("net.minecraft.") && field.getType() == java.util.ArrayList.class
                        && field.getName().equals("capturedBlockSnapshots");
                // A level's own empty maps its constructor makes (ServerLevel.dragonParts, read by
                // NeoForge's getPartEntities whenever entities in a box are asked for).
                boolean levelMap = made instanceof Level && c.getName().startsWith("net.minecraft.")
                        && field.getType() == it.unimi.dsi.fastutil.ints.Int2ObjectMap.class;
                // Collections mods' mixins add to a level and make in its constructor (Fabric
                // API's loadedChunks, which its chunk events keep).
                var type = field.getType();
                boolean levelCollection = made instanceof Level
                        && (type == java.util.Set.class || type == java.util.Map.class || type == java.util.List.class);
                if (!neo && !patched && !levelMap && !levelCollection) continue;
                try {
                    var unsafe = unsafe();
                    long offset = unsafe.objectFieldOffset(field);
                    if (unsafe.getObject(made, offset) != null) continue;
                    if (levelMap) {
                        unsafe.putObject(made, offset, new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>());
                        continue;
                    }
                    if (levelCollection) {
                        unsafe.putObject(made, offset, type == java.util.Set.class ? new java.util.HashSet<>()
                                : type == java.util.Map.class ? new java.util.HashMap<>() : new java.util.ArrayList<>());
                        continue;
                    }
                    var constructor = field.getType().getDeclaredConstructor();
                    constructor.setAccessible(true);
                    unsafe.putObject(made, offset, constructor.newInstance());
                } catch (NoSuchMethodException e) {
                    // needs arguments: left null
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    System.err.println("Mirror121: " + c.getSimpleName() + "." + field.getName() + " can't be made: " + e);
                }
            }
        }
    }

    public static net.minecraft.core.RegistryAccess registries() {
        return Server121.registries();
    }

    public static net.minecraft.world.level.entity.LevelEntityGetter<net.minecraft.world.entity.Entity> noEntities() {
        return NoEntities121.INSTANCE;
    }

    /** The entities of a mirror level: the mods' own (Entities121), nobody else's. */
    public static net.minecraft.world.level.entity.LevelEntityGetter<net.minecraft.world.entity.Entity> entities(Level level) {
        return Entities121.of(level);
    }

    /** The mods' entity types ("ns:name"), sorted. */
    public static Object[] modEntityTypes() {
        return new Object[] {BuiltInRegistries.ENTITY_TYPE.keySet().stream()
                .filter(id -> !"minecraft".equals(id.getNamespace()))
                .map(Object::toString).sorted().toArray(String[]::new)};
    }

    /** Makes one of the mods' entities (Entities121.spawn): {id} or {-1}. */
    public static Object[] spawnEntity(String dimension, String type, double x, double y, double z, double yaw) {
        begin0();
        try {
            return new Object[] {Entities121.spawn(level(dimension), type, x, y, z, yaw)};
        } finally {
            finish();
        }
    }

    /**
     * A player hits (`attack`) or uses one of the mods' entities with what is in their hand, as
     * the game's ServerPlayer.attack / interactOn would: the result code (0 passed, 1 taken,
     * 2 taken with a swing), the hand's item and count after.
     */
    public static Object[] entityAction(String uuid, String name, String dimension, int id, boolean attack,
            int hand, String item, int count, boolean creative, boolean sneaking,
            double px, double py, double pz, double yaw, double pitch, int charged) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var entity = Entities121.byId(id);
            if (entity == null) return new Object[] {0, item, count};
            var player = player(uuid, name, level);
            player.setPos(px, py, pz);
            player.setYRot((float) yaw);
            player.setXRot((float) pitch);
            player.setShiftKeyDown(sneaking);
            player.gameMode.changeGameModeForPlayer(creative ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL);
            var h = hand == 1 ? net.minecraft.world.InteractionHand.OFF_HAND : net.minecraft.world.InteractionHand.MAIN_HAND;
            var stack = item.isEmpty() || count <= 0 ? net.minecraft.world.item.ItemStack.EMPTY : stackOf(item, count);
            var before = stack.copy();
            player.setItemInHand(h, stack);
            int code;
            if (attack) {
                attack(player, entity, stack, charged);
                code = 2;
            } else {
                var result = player.interactOn(entity, h);
                code = !result.consumesAction() ? 0 : result.shouldSwing() ? 2 : 1;
            }
            var after = player.getItemInHand(h);
            return new Object[] {code, heldAfter(before, after), after.getCount()};
        } finally {
            finish();
        }
    }

    /**
     * `player` hits `entity` with `stack`, `charged` ticks after their last blow. What the held stack gives (its damage,
     * its enchantments' attributes) and the charge are a player's tick's doing, which a mirror player has none of.
     */
    private static void attack(net.minecraft.server.level.ServerPlayer player, net.minecraft.world.entity.Entity entity,
            net.minecraft.world.item.ItemStack stack, int charged) {
        var given = new java.util.ArrayList<Runnable>();
        stack.forEachModifier(net.minecraft.world.entity.EquipmentSlot.MAINHAND, (attribute, modifier) -> {
            var mine = player.getAttributes().getInstance(attribute);
            if (mine == null || mine.hasModifier(modifier.id())) return;
            mine.addTransientModifier(modifier);
            given.add(() -> mine.removeModifier(modifier.id()));
        });
        ((dev.horizonlab.platform121.mixin.LivingEntityUseAccess) player).horizon$setAttackStrength(charged);
        try {
            player.attack(entity);
        } finally {
            given.forEach(Runnable::run);
        }
    }

    /** Each level's players this tick (tickEntities), as ServerLevel.players gives them. */
    private static final Map<Level, List<net.minecraft.server.level.ServerPlayer>> PRESENT = new java.util.IdentityHashMap<>();

    /** ServerLevel.players of a mirror level (ServerLevelMixin). */
    public static List<net.minecraft.server.level.ServerPlayer> present(Level level) {
        synchronized (PRESENT) {
            // (A list of its own for a level that isn't here: the game's is no fixed one, and Moonlight empties it.)
            var here = PRESENT.get(level);
            return here != null ? here : new java.util.ArrayList<>();
        }
    }

    /** The keys (GLFW's codes) the mods bind. */
    public static Object[] modKeys() {
        return new Object[] {Keys121.modKeys()};
    }

    /** The mods' key bindings for the players' Controls (Keys121.list). */
    public static Object[] keyMappings() {
        return new Object[] {Keys121.list()};
    }

    /** The keys `uuid`'s Controls set them to: JSON, by the bindings' names. */
    public static Object[] keysChosen(String uuid, String keys) {
        Keys121.choose(java.util.UUID.fromString(uuid), keys);
        return new Object[] {"true"};
    }

    /** A key (GLFW's code) went down or up for a player while playing. */
    public static Object[] keyPress(String uuid, String name, int key, boolean down) {
        var player = PLAYERS.get(java.util.UUID.fromString(uuid));
        if (player != null) Keys121.press(player, key, down);
        return new Object[] {"true"};
    }

    /** A player's click, wheel or key for the mods' client half (Input121): {taken, swing}. */
    public static Object[] clientInput(String uuid, String name, String state, String input) {
        begin0();
        try {
            var s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
            var player = player(uuid, name, level(s.get("dimension").getAsString()));
            var said = Input121.run(player, s, com.google.gson.JsonParser.parseString(input).getAsJsonObject());
            return new Object[] {said.taken(), said.swing()};
        } finally {
            looked();
        }
    }

    /** What the mods draw on `player`'s HUD at a `width`x`height` GUI (Hud121): operations as JSON. */
    public static Object[] hud(String uuid, String name, String state, int width, int height) {
        begin0();
        try {
            var player = player(uuid, name, level(com.google.gson.JsonParser.parseString(state).getAsJsonObject()
                    .get("dimension").getAsString()));
            looks++;
            lookingFrom = player.blockPosition();
            return new Object[] {Hud121.frame(player, state, width, height)};
        } finally {
            lookingFrom = null;
            looked();
        }
    }

    /**
     * What the mods add to a stack's tooltip: {hover, after, image}, the first two as JSON lists of
     * components. `hover` goes under the name (a mod item's own lines, and those a tooltip mod puts
     * there), `after` at the end. `flags`: 1 advanced tooltips (F3+H), 2 shift held, 4 control, 8 alt.
     */
    public static Object[] tooltip(String snbt, int flags) {
        begin0();
        var client = Screens121.minecraft();
        var levelBefore = client.level;
        boolean halfBefore = clientHalf;
        try {
            var stack = stackOf(snbt, 1);
            if (stack.isEmpty()) return new Object[] {"[]", "[]", ""};
            half(true);
            Screens121.held(flags >> 1);
            var player = client.player;
            if (player != null && player.level() instanceof net.minecraft.client.multiplayer.ClientLevel level) client.level = level;
            var flag = (flags & 1) != 0 ? net.minecraft.world.item.TooltipFlag.ADVANCED : net.minecraft.world.item.TooltipFlag.NORMAL;
            var context = net.minecraft.world.item.Item.TooltipContext.of(registries());
            var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            var lines = new java.util.ArrayList<net.minecraft.network.chat.Component>();
            lines.add(stack.getHoverName());
            if (!"minecraft".equals(id.getNamespace())) {
                try {
                    stack.getItem().appendHoverText(stack, context, lines, flag);
                } catch (RuntimeException | LinkageError e) {
                    if (TOOLTIP_FAILED.add(id.toString())) System.out.println("Mirror121: " + id + "'s tooltip failed: " + e);
                }
            }
            // Stands where the lines Horizon writes itself (enchantments, attributes) are.
            var ours = net.minecraft.network.chat.Component.literal("");
            lines.add(ours);
            try {
                Loader121.get().tooltip(stack, player, lines, flag, context);
            } catch (RuntimeException | LinkageError e) {
                if (TOOLTIP_FAILED.add("mods on " + id)) System.out.println("Mirror121: a tooltip mod failed on " + id + ": " + e);
            }
            int at = lines.size();
            for (int i = 0; i < lines.size(); i++) if (lines.get(i) == ours) at = i;
            var hover = new com.google.gson.JsonArray();
            var after = new com.google.gson.JsonArray();
            for (int i = 1; i < lines.size(); i++) {
                if (i == at) continue;
                (i < at ? hover : after).add(com.google.gson.JsonParser.parseString(
                        net.minecraft.network.chat.Component.Serializer.toJson(lines.get(i), registries())));
            }
            return new Object[] {hover.toString(), after.toString(), ""};
        } finally {
            Screens121.held(0);
            client.level = levelBefore;
            half(halfBefore);
            looked();
        }
    }

    private static final Set<String> TOOLTIP_FAILED = new HashSet<>();

    /**
     * A tick of the player holding a key (GLFW's) over a stack in a screen, for the tooltip mods
     * that count how long (Ponder): the stack's tooltip as {@link #tooltip}'s, made in their client
     * with a screen open and the key down. A screen the mod opens is shown to them.
     */
    public static Object[] tooltipHeld(String uuid, String name, String state, String snbt, int flags, int key) {
        begin0();
        var s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
        var player = player(uuid, name, level(s.get("dimension").getAsString()));
        Client121.enter(player, s);
        var client = Screens121.minecraft();
        var screenBefore = client.screen;
        try {
            client.screen = new net.minecraft.client.gui.screens.Screen(net.minecraft.network.chat.Component.empty()) {};
            Client121.loaded(client);
            Keys121.holding(key);
            return tooltip(snbt, flags);
        } finally {
            client.screen = screenBefore;
            Keys121.release();
            Client121.leave();
        }
    }

    /** The mods' entities of `dimension` as 1.21.1 saves them (SNBT, each with its type's id). */
    public static Object[] saveEntities(String dimension) {
        begin0();
        try {
            return new Object[] {Entities121.save(level(dimension))};
        } finally {
            looked();
        }
    }

    /** Entities saveEntities gave, back into `dimension`: how many came back. */
    public static Object[] loadEntities(String dimension, String[] saved) {
        begin0();
        try {
            return new Object[] {Entities121.load(level(dimension), saved)};
        } finally {
            looked();
        }
    }

    /** The world closed: every dimension's mod entities go. */
    public static Object[] clearEntities() {
        Entities121.clear();
        return new Object[] {"true"};
    }

    /**
     * A natural spawn of one of the mods' types where Horizon's spawner picked it from a biome's
     * list: the type's and the mob's own checks (NaturalSpawner.spawnCategoryForPosition's), then
     * in. `distance` is the squared distance to the nearest player. {width, height, max cluster}
     * of what spawned, or {} when nothing did.
     */
    public static Object[] spawnNatural(String dimension, String type, double x, double y, double z, double yaw, double distance) {
        begin0();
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
                    || !net.minecraft.world.entity.SpawnPlacements.getPlacementType(entityType)
                            .isSpawnPositionOk(level, pos, entityType)
                    || !net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(entityType, level, natural, pos, level.getRandom())
                    || !level.noCollision(entityType.getSpawnAABB(x, y, z))) {
                return new Object[0];
            }
            if (!(entityType.create(level) instanceof net.minecraft.world.entity.Mob mob)) return new Object[0];
            mob.moveTo(x, y, z, (float) yaw, 0.0F);
            if (distance > (double) despawn * despawn && mob.removeWhenFarAway(distance)
                    || !mob.checkSpawnRules(level, natural)
                    || !mob.checkSpawnObstruction(level)) {
                return new Object[0];
            }
            mob.finalizeSpawn(level, new net.minecraft.world.DifficultyInstance(net.minecraft.world.Difficulty.NORMAL, level.getDayTime(), 0L, 0.0f), natural, null);
            if (!Entities121.add(level, mob)) return new Object[0];
            return new Object[] {(double) mob.getBbWidth(), (double) mob.getBbHeight(), mob.getMaxSpawnClusterSize()};
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Mirror121: a " + type + " didn't spawn: " + e);
            return new Object[0];
        } finally {
            finish();
        }
    }

    /**
     * A mod's mob spawned with the chunk (the column x, z of chunk chunkX, chunkZ) as it is generated, of a
     * type Horizon picked from the biome's creatures: the surface there, its placement and rules, room
     * for its box, then the mob's own checks and finalizeSpawn as a chunk-generation spawn. {"true"} when one spawned.
     */
    public static Object[] spawnGenerated(String dimension, String type, int x, int z, int chunkX, int chunkZ, double yaw) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var entityType = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
            if (entityType == null || !entityType.canSummon()) return new Object[] {"false"};
            var placement = net.minecraft.world.entity.SpawnPlacements.getPlacementType(entityType);
            // NaturalSpawner.getTopNonCollidingPos (private): the surface of the type's heightmap.
            BlockPos pos = new BlockPos(x, level.getHeight(net.minecraft.world.entity.SpawnPlacements.getHeightmapType(entityType), x, z), z);
            if (level.dimensionType().hasCeiling()) {
                do {
                    pos = pos.below();
                } while (blockState(level, pos).isAir());
                do {
                    pos = pos.below();
                } while (!blockState(level, pos).isAir() && pos.getY() > level.getMinBuildHeight());
            }
            if (placement == net.minecraft.world.entity.SpawnPlacementTypes.ON_GROUND) {
                var below = pos.below();
                if (blockState(level, below).isPathfindable(net.minecraft.world.level.pathfinder.PathComputationType.LAND)) pos = below;
            }
            if (!placement.isSpawnPositionOk(level, pos, entityType)) return new Object[] {"false"};
            float width = entityType.getWidth();
            double fx = net.minecraft.util.Mth.clamp(x, (chunkX << 4) + width, (chunkX << 4) + 16.0 - width);
            double fz = net.minecraft.util.Mth.clamp(z, (chunkZ << 4) + width, (chunkZ << 4) + 16.0 - width);
            var reason = net.minecraft.world.entity.MobSpawnType.CHUNK_GENERATION;
            if (!level.noCollision(entityType.getSpawnAABB(fx, pos.getY(), fz))
                    || !net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(entityType, level, reason,
                            BlockPos.containing(fx, pos.getY(), fz), level.getRandom())) {
                return new Object[] {"false"};
            }
            if (!(entityType.create(level) instanceof net.minecraft.world.entity.Mob mob)) return new Object[] {"false"};
            mob.moveTo(fx, pos.getY(), fz, (float) yaw, 0.0F);
            if (!mob.checkSpawnRules(level, reason) || !mob.checkSpawnObstruction(level)) return new Object[] {"false"};
            mob.finalizeSpawn(level, new net.minecraft.world.DifficultyInstance(net.minecraft.world.Difficulty.NORMAL, level.getDayTime(), 0L, 0.0f), reason, null);
            return new Object[] {String.valueOf(Entities121.add(level, mob))};
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Mirror121: a " + type + " didn't spawn with its chunk: " + e);
            return new Object[] {"false"};
        } finally {
            finish();
        }
    }

    /** What the mods' entities in `dimension` look like this tick (Render121.renderEntities), as JSON. */
    public static Object[] renderEntities(String dimension) {
        begin0();
        try {
            return new Object[] {Render121.renderEntities(level(dimension))};
        } finally {
            looked();
        }
    }

    /** As {@link #renderEntities}, binary (Render121.renderEntitiesBinary): a tenth of the size. */
    public static Object[] renderEntitiesBin(String dimension) {
        begin0();
        try {
            return new Object[] {Render121.renderEntitiesBinary(level(dimension))};
        } finally {
            looked();
        }
    }

    /** Horizon's items and mobs in or on the mods' blocks (HorizonEntities121.touch); how many. */
    public static Object[] entitiesTouch(String dimension, int[] ids, String[] kinds, double[] numbers, String[] stacks,
            String[] uuids, String[] names, double[] at) {
        begin0();
        try {
            var level = level(dimension);
            var players = new java.util.ArrayList<net.minecraft.server.level.ServerPlayer>();
            for (int i = 0; i < uuids.length; i++) {
                var player = player(uuids[i], names[i], level);
                if (!player.isPassenger()) player.setPos(at[i * 4], at[i * 4 + 1], at[i * 4 + 2]);
                // 1 on the ground, 2 flying, 4 sneaking (a belt takes neither of the last two along), 8 in creative mode.
                int is = (int) at[i * 4 + 3];
                player.gameMode.changeGameModeForPlayer((is & 8) != 0 ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL);
                player.setOnGround((is & 1) != 0);
                player.getAbilities().flying = (is & 2) != 0;
                player.setShiftKeyDown((is & 4) != 0);
                players.add(player);
            }
            HorizonEntities121.touch(level, ids, kinds, numbers, stacks, players);
            return new Object[] {ids.length};
        } finally {
            finish();
        }
    }

    /** A tick of the mods' entities in `dimension` and where they are after (Entities121.snapshot). */
    public static Object[] tickEntities(String dimension, String[] uuids, String[] names, double[] at, double[] others) {
        return PlayerWatch121.withItems(PLAYERS.values(), () -> tickEntitiesNow(dimension, uuids, names, at, others));
    }

    private static Object[] tickEntitiesNow(String dimension, String[] uuids, String[] names, double[] at, double[] others) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            // Horizon's players in this level, where they stand: what a mob's checkDespawn and its
            // goals (a golem looking for a player, a cow following wheat) ask the level for.
            List<net.minecraft.server.level.ServerPlayer> here = new java.util.ArrayList<>();
            for (int i = 0; i < uuids.length && i * 3 + 2 < at.length; i++) {
                var player = player(uuids[i], names[i], level);
                // A rider is where its vehicle puts it.
                if (!player.isPassenger()) player.setPos(at[i * 3], at[i * 3 + 1], at[i * 3 + 2]);
                here.add(player);
            }
            synchronized (PRESENT) {
                PRESENT.put(level, here);
            }
            // A mob looks at the blocks all around it: in cubes from the first.
            misses = FEW;
            // And at the same ones tick after tick: those the last few read, with this side's own writes in. A block
            // Horizon changed meanwhile is seen that late.
            // (Where what is known of the world is kept between calls anyway, that has it, and newer.)
            var seen = known(level).kept ? new MobReads() : MOB_READS.get(level);
            if (seen == null || ++seen.age >= MOB_READS_TICKS) MOB_READS.put(level, seen = new MobReads());
            unsure();
            READS.put(level, seen.states);
            FOREIGN.put(level, seen.foreign);
            HorizonEntities121.cells(true);
            try {
                Entities121.tick(level);
            } finally {
                HorizonEntities121.cells(false);
            }
            var wrote = WRITES.get(level);
            if (wrote != null) seen.states.putAll(wrote);
            String riding = Riders121.tick(here);
            ClientEntities121.tick(level, here);
            var all = Entities121.snapshot(level);
            return new Object[] {all[0], all[1], all[2], riding, Solids121.near(Entities121.all(level), here, others)};
        } finally {
            finish();
        }
    }

    /** What the standalone mirror was told to do, for tests (with Horizon behind it these are events it applies). */
    private static final java.util.List<String> EMITTED = new java.util.ArrayList<>();

    /** An event for Horizon, applied after the call. */
    /** A packet a mod sent a mirror player (the loader's payloads: Loader121.sent). */
    public static void sentToPlayer(net.minecraft.server.level.ServerPlayer player, net.minecraft.network.protocol.Packet<?> packet) {
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket chat) {
            message(player.getUUID(), chat.content(), chat.overlay());
        } else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket bar) {
            message(player.getUUID(), bar.text(), true);
        } else {
            Loader121.get().sent(player, packet);
        }
    }

    /** Words for a player: a line of chat, or (`overlay`) over their hotbar. */
    public static void message(java.util.UUID player, net.minecraft.network.chat.Component text, boolean overlay) {
        emit("message", new Object[] {player.toString(),
                net.minecraft.network.chat.Component.Serializer.toJson(text, registries()), overlay ? 1 : 0});
    }

    /**
     * A payload the player's client half sent the server, given to the mod's receiver. Whether
     * one took it; what the receiver did goes back as every call's does.
     */
    public static Object[] receivePacket(String uuid, String name, String dimension, String channel, byte[] body, String state) {
        begin0();
        var level = level(dimension);
        var player = player(uuid, name, level);
        // The receiver finds the player as Horizon has them: where they stand, what they carry
        // (super glue wears as it is spent, a schematic is written into the stack held).
        String[] given = null;
        String offhand = null;
        String[] worn = null;
        if (!state.isEmpty()) {
            var s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
            Client121.place(player, s);
            var carried = s.getAsJsonObject("carried");
            given = takeInventory(player, carried.get("items").getAsString());
            var off = com.google.gson.JsonParser.parseString(carried.get("offhand").getAsString()).getAsJsonArray();
            player.getInventory().offhand.set(0, off.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : stackOf(off.get(0)));
            offhand = key(player.getInventory().offhand.get(0));
            worn = takeWorn(player, carried);
            player.getInventory().selected = carried.get("selected").getAsInt();
        }
        boolean taken;
        try {
            taken = Screens121.laidOut(player, () -> Loader121.get().receive(player, channel, body));
            if (!taken) Dropped121.note(Dropped121.Kind.LOST, "packet to the server " + channel, "no receiver on the server half");
        } finally {
            finish();
        }
        var changed = given == null ? new com.google.gson.JsonObject() : changed(player, given);
        if (offhand != null) {
            var now = player.getInventory().offhand.get(0);
            if (!key(now).equals(offhand)) changed.addProperty("40", written(now));
        }
        if (worn != null) changedWorn(player, worn, changed);
        return new Object[] {String.valueOf(taken), changed.toString()};
    }

    /**
     * `player` goes on using what they hold (a bow drawn, a slingshot, a charge), as LivingEntity's tick does, or lets
     * go of it: {whether they still use it, the slots that changed}.
     */
    public static Object[] useHeld(String uuid, String name, String dimension, String state, boolean release) {
        begin0();
        var player = player(uuid, name, level(dimension));
        var s = com.google.gson.JsonParser.parseString(state).getAsJsonObject();
        Client121.place(player, s);
        var carried = s.getAsJsonObject("carried");
        String[] given = takeInventory(player, carried.get("items").getAsString());
        var off = com.google.gson.JsonParser.parseString(carried.get("offhand").getAsString()).getAsJsonArray();
        var had = player.getInventory().offhand.get(0);
        var offhand = off.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : stackOf(off.get(0));
        if (!key(had).equals(key(offhand))) player.getInventory().offhand.set(0, offhand);
        String before = key(player.getInventory().offhand.get(0));
        String[] worn = takeWorn(player, carried);
        player.getInventory().selected = carried.get("selected").getAsInt();
        try {
            if (player.isUsingItem()) {
                // The stack in the hand may be another object of the same by now.
                var held = player.getItemInHand(player.getUsedItemHand());
                var use = (dev.horizonlab.platform121.mixin.LivingEntityUseAccess) player;
                if (net.minecraft.world.item.ItemStack.isSameItem(held, player.getUseItem())) use.horizon$setUseItem(held);
                if (release) player.releaseUsingItem();
                else use.horizon$updatingUsingItem();
            }
        } finally {
            finish();
        }
        var changed = changed(player, given);
        var now = player.getInventory().offhand.get(0);
        if (!key(now).equals(before)) changed.addProperty("40", written(now));
        changedWorn(player, worn, changed);
        return new Object[] {String.valueOf(player.isUsingItem()), changed.toString()};
    }

    /** The first of the armour's slots, which go from the feet up. */
    private static final int WORN = net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE;

    /** `player` wears what Horizon says (`carried`): what that is, for {@link #changedWorn}. */
    private static String[] takeWorn(net.minecraft.server.level.ServerPlayer player, com.google.gson.JsonObject carried) {
        var armor = player.getInventory().armor;
        var slots = com.google.gson.JsonParser.parseString(carried.get("armor").getAsString()).getAsJsonArray();
        var worn = new String[armor.size()];
        for (int i = 0; i < worn.length; i++) {
            var stack = i < slots.size() ? stackOf(slots.get(i)) : net.minecraft.world.item.ItemStack.EMPTY;
            worn[i] = key(stack);
            if (!key(armor.get(i)).equals(worn[i])) armor.set(i, stack);
        }
        return worn;
    }

    /** The armour that isn't as {@link #takeWorn} left it: put on, taken off or worn down by a mod. */
    private static void changedWorn(net.minecraft.server.level.ServerPlayer player, String[] worn, com.google.gson.JsonObject changed) {
        for (int i = 0; i < worn.length; i++) {
            var now = player.getInventory().armor.get(i);
            if (!key(now).equals(worn[i])) changed.addProperty(Integer.toString(WORN + i), written(now));
        }
    }

    /** Every slot of `player`'s, as text to compare. */
    private static String[] slotKeys(net.minecraft.server.level.ServerPlayer player) {
        var keys = new String[player.getInventory().getContainerSize()];
        for (int i = 0; i < keys.length; i++) keys[i] = key(player.getInventory().getItem(i));
        return keys;
    }

    private static String written(net.minecraft.world.item.ItemStack stack) {
        return stack.isEmpty() ? "" : Foreign121.out((net.minecraft.nbt.CompoundTag) stack.save(Registries121.provider()));
    }

    /** The slots that aren't as {@link #takeInventory} `given` them any more: {slot: SNBT, or "" for empty}. */
    private static com.google.gson.JsonObject changed(net.minecraft.server.level.ServerPlayer player, String[] given) {
        var changed = new com.google.gson.JsonObject();
        var items = player.getInventory().items;
        for (int i = 0; i < given.length && i < items.size(); i++) {
            var now = items.get(i);
            if (!key(now).equals(given[i])) changed.addProperty(Integer.toString(i), written(now));
        }
        return changed;
    }

    /**
     * While a player works their open screen: what its client half sends the server, kept to be
     * given to the server half's receivers in the same call (a button's action shows at once in
     * the inventory it changes).
     */
    private static java.util.List<Object[]> sentByScreen;

    /**
     * The mods' client code runs over the level (ClientBlockEntities121): what it would do to the
     * world is dropped, and block entities it asks for are the client's copies.
     */
    static boolean clientHalf;

    /** Which half runs from here on this thread: the client's or the server's, which the loader is told too. */
    static void half(boolean client) {
        clientHalf = client;
        Loader121.get().side(client);
    }

    /** What the mods' client half does that goes to Horizon after all: its particles and sounds. */
    /** The client's own copy of a mod's entity (ClientEntities121), if one is kept. */
    public static net.minecraft.world.entity.Entity clientEntity(ServerLevel level, int id) {
        return ClientEntities121.byId(level, id);
    }

    public static void effectFromClient(Runnable then) {
        if (!Input121.quiet) fromClient(then);
    }

    /** The client half's words to its player, which go to Horizon whatever else it does stays. */
    public static void fromClient(Runnable then) {
        boolean before = clientHalf;
        half(false);
        try {
            then.run();
        } finally {
            half(before);
        }
    }

    /** While a client's tick runs for what it shows and plays ({@link #animateTicks}): that goes to Horizon, the rest stays. */
    private static boolean effects;

    /** A particle or a sound a mirror level's client code makes: dropped by a server's level, as vanilla's. */
    public static boolean effects() {
        return effects;
    }

    private static final net.minecraft.util.RandomSource ANIMATE = net.minecraft.util.RandomSource.create();
    private static final java.util.Set<String> ANIMATE_FAILED = new java.util.HashSet<>();

    /**
     * Block.animateTick of the blocks at `positions` (x, y, z each), as a client calls it on the blocks around its player:
     * the particles and sounds the blocks' client code makes go to Horizon (LevelMixin), which picks the blocks as often
     * as ClientLevel.animateTick would. Then the client's tick of the block entities at `machines`, those near a player.
     */
    public static synchronized Object[] animateTicks(String dimension, int[] positions, int[] machines) {
        begin0();
        ServerLevel level = level(dimension);
        var access = (dev.horizonlab.platform121.mixin.LevelAccess) level;
        boolean before = clientHalf;
        effects = true;
        try {
            ClientBlockEntities121.tickNear(level, machines);
            half(true);
            access.horizon$setClientSide(true);
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                BlockState state = blockState(level, pos);
                try {
                    state.getBlock().animateTick(state, level, pos, ANIMATE);
                } catch (RuntimeException | LinkageError e) {
                    String block = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    if (ANIMATE_FAILED.add(block)) System.out.println("a " + block + "'s animateTick failed: " + e);
                }
            }
            return new Object[0];
        } finally {
            effects = false;
            access.horizon$setClientSide(false);
            half(before);
            looked();
        }
    }

    public static synchronized void emit(String name, Object[] args) {
        // A client's changes to the world are dropped; what it sends its server is not.
        if (clientHalf && !name.equals("serverPacket") && !(effects && (name.equals("particles") || name.equals("sound")))) {
            Dropped121.note(name.equals("packet") ? Dropped121.Kind.LOST : Dropped121.Kind.EXPECTED, "client half's " + name, "only the server half changes the world");
            return;
        }
        if (sentByScreen != null && name.equals("serverPacket")) {
            sentByScreen.add(args);
            return;
        }
        if (standalone) EMITTED.add(name + java.util.Arrays.toString(args));
        else if (event != null) event.accept(name, args);
    }

    /** The events a standalone mirror emitted since the last call, one per line. */
    public static synchronized Object[] takeEvents() {
        String all = String.join("\n", EMITTED);
        EMITTED.clear();
        return new Object[] {all};
    }

    /**
     * Level.addFreshEntity on a mirror level. Horizon owns the world's entities and a mirror level
     * has nowhere to put one, so an item a mod drops or ejects is sent for Horizon to spawn (a
     * chest spilling its contents, a machine putting its output into the world), experience
     * as Horizon's own orbs, and vanilla's other entities as they are saved. The stack crosses as the game saves it (components included).
     *
     * @return whether the entity was taken, which is what vanilla's caller reads.
     */
    public static boolean addEntity(Level level, net.minecraft.world.entity.Entity entity) {
        if (clientHalf) return false;
        if (gameTesting) return Entities121.add(level, entity);
        if (entity instanceof net.minecraft.world.entity.ExperienceOrb orb) {
            emit("spawnXp", new Object[] {dimension(level), orb.getX(), orb.getY(), orb.getZ(), orb.getValue()});
            return true;
        }
        if (Entities121.modded(entity)) return Entities121.add(level, entity);
        if (!(entity instanceof net.minecraft.world.entity.item.ItemEntity dropped)) {
            // Vanilla's others (an arrow, lit TNT, a minecart, a mob): Horizon's own, as this side saves them.
            var tag = new net.minecraft.nbt.CompoundTag();
            if (entity.save(tag)) {
                emit("addEntity", new Object[] {dimension(level), tag.toString()});
                return true;
            }
            String kind = String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
            if (kind.equals("minecraft:lightning_bolt")) {
                emit("addEntity", new Object[] {dimension(level), "{id:\"minecraft:lightning_bolt\",Pos:[" + entity.getX() + "d,"
                        + entity.getY() + "d," + entity.getZ() + "d]}"});
                return true;
            }
            if (TURNED_AWAY.add(kind)) System.err.println("Mirror121: a mod put a " + kind + " into the world, which can't be saved: left out");
            return false;
        }
        var stack = dropped.getItem();
        if (stack.isEmpty()) return false;
        var motion = dropped.getDeltaMovement();
        HorizonEntities121.born(dropped);
        emit("spawnItem", new Object[] {
            dimension(level), dropped.getX(), dropped.getY(), dropped.getZ(), motion.x, motion.y, motion.z,
            Foreign121.out((net.minecraft.nbt.CompoundTag) stack.save(Registries121.provider()))
        });
        return true;
    }

    private static final Set<String> TURNED_AWAY = new HashSet<>();

    /** Drops a stack at a position through the level, as a mod's code does (for tests). */
    public static Object[] dropItem(String dimension, double x, double y, double z, String item, int count) {
        begin0();
        var level = level(dimension);
        var stack = new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)), count);
        boolean taken = level.addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(level, x, y, z, stack));
        return new Object[] {String.valueOf(taken)};
    }

    /** Whether `state` is a mod's block: not vanilla's, which Horizon runs. */
    public static boolean modded(BlockState state) {
        return !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace());
    }

    public static boolean isMirror(Level level) {
        // (Asked with each block read: the same level nearly always.)
        if (level == lastMirror) return true;
        if (!MIRRORS.contains(level)) return false;
        lastMirror = level;
        return true;
    }

    private static volatile Level lastMirror;

    private static boolean noLoaded;

    /**
     * Whether Horizon has the chunk at `x`, `z` loaded. A mod asks before it takes something for gone: Create's contraption
     * leaves, its blocks with it, when its bearing isn't where it was.
     */
    public static boolean chunkLoaded(Level level, int x, int z) {
        long key = net.minecraft.world.level.ChunkPos.asLong(x, z);
        // (Create's pipes ask it of each neighbour each tick, nearly always of the same few chunks.)
        int i = (x & 7) << 3 | z & 7;
        if (LOADED[i] == key && LOADED_CALL[i] == calls && level == loadedIn) return true;
        boolean is = chunkIsLoaded(level, x, z);
        if (level != loadedIn) {
            java.util.Arrays.fill(LOADED_CALL, -1);
            loadedIn = level;
        }
        if (is) {
            LOADED[i] = key;
            LOADED_CALL[i] = calls;
        }
        return is;
    }

    private static int calls;
    private static Level loadedIn;
    private static final long[] LOADED = new long[64];
    private static final int[] LOADED_CALL = new int[64];

    private static synchronized boolean chunkIsLoaded(Level level, int x, int z) {
        if (standalone || call == null || noLoaded) return true;
        var sections = known(level);
        // (Land being generated, or another level than the one that runs: nothing is known of it here.)
        if (!sections.kept) return true;
        long key = net.minecraft.world.level.ChunkPos.asLong(x, z);
        if (sections.there.contains(key)) return true;
        if (sections.loaded.containsKey(key)) return sections.loaded.get(key);
        Object[] answer;
        try {
            answer = call.apply("loaded", new Object[] {dimension(level), new int[] {x, z}});
        } catch (RuntimeException e) {
            // A game older than this question.
            noLoaded = true;
            return true;
        }
        boolean is = !(answer != null && answer.length > 0 && answer[0] instanceof int[] said && said.length > 0 && said[0] == 0);
        sections.loaded.put(key, is);
        return is;
    }

    /** What kind of dimension it is (the Nether's heat and ceiling): vanilla's own, or as the packs' `dimension` files say. */
    private static net.minecraft.core.Holder<net.minecraft.world.level.dimension.DimensionType> typeOf(
            net.minecraft.core.RegistryAccess registries, String dimension) {
        var types = registries.registryOrThrow(Registries.DIMENSION_TYPE);
        switch (dimension) {
            case "minecraft:the_nether":
                return types.getHolderOrThrow(BuiltinDimensionTypes.NETHER);
            case "minecraft:the_end":
                return types.getHolderOrThrow(BuiltinDimensionTypes.END);
            default:
                var stem = registries.registry(Registries.LEVEL_STEM).map(r -> r.get(ResourceLocation.parse(dimension))).orElse(null);
                return stem != null ? stem.type() : types.getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD);
        }
    }

    /** A mod keeps a chunk loaded, or no longer. */
    public static void forceChunk(Level level, net.minecraft.world.level.ChunkPos pos, boolean on) {
        emit("forceChunk", new Object[] {dimension(level), pos.x, pos.z, on});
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
                || Server121.registries().registry(Registries.LEVEL_STEM).map(r -> r.containsKey(key.location())).orElse(false);
        return known ? level(id) : null;
    }

    /** A level of Horizon's ({@code minecraft:overworld}), made once. */
    public static synchronized ServerLevel level(String dimension) {
        ServerLevel known = LEVELS.get(dimension);
        if (known != null) return known;
        String d = dimension;
        {
            ServerLevel level = make(ServerLevel.class);
            LevelAccess access = (LevelAccess) level;
            access.horizon$setDimension(net.minecraft.resources.ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(d)));
            access.horizon$setRandom(RandomSource.create());
            access.horizon$setThreadSafeRandom(RandomSource.createThreadSafe());
            access.horizon$setWorldBorder(new net.minecraft.world.level.border.WorldBorder());
            var registries = Server121.registries();
            access.horizon$setDimensionType(typeOf(registries, d));
            access.horizon$setRegistryAccess(registries);
            access.horizon$setLevelData(Server121.worldData);
            ((dev.horizonlab.platform121.mixin.ServerLevelAccess) level).horizon$setServerLevelData(Server121.worldData);
            access.horizon$setDamageSources(new net.minecraft.world.damagesource.DamageSources(registries));
            ((dev.horizonlab.platform121.mixin.ServerLevelAccess) level).horizon$setServer(Server121.server());
            // Ticks mods schedule are kept (Horizon runs them: tickBlocks), not run here.
            var serverLevel = (dev.horizonlab.platform121.mixin.ServerLevelAccess) level;
            serverLevel.horizon$setBlockTicks(new Ticks121<>());
            serverLevel.horizon$setFluidTicks(new Ticks121<>());
            serverLevel.horizon$setBlockEvents(new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>());
            serverLevel.horizon$setBlockEventsToReschedule(new java.util.ArrayList<>(64));
            serverLevel.horizon$setPlayers(new java.util.ArrayList<>());
            serverLevel.horizon$setNavigatingMobs(new it.unimi.dsi.fastutil.objects.ObjectOpenHashSet<>());
            serverLevel.horizon$setCustomSpawners(java.util.List.of());
            serverLevel.horizon$setRandomSequences(new net.minecraft.world.RandomSequences(0L));
            serverLevel.horizon$setSleepStatus(new net.minecraft.server.players.SleepStatus());
            Client121.put(level, ServerLevel.class, net.minecraft.world.level.StructureManager.class, new Structures121(level));
            // Chunks are Horizon's, but a level's saved data (SavedData: a mod's world state) lives
            // in the chunk source's data storage, in the open world's folder (openWorldData).
            var chunks = make(net.minecraft.server.level.ServerChunkCache.class);
            var chunkAccess = (dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) chunks;
            chunkAccess.horizon$setLevel(level);
            chunkAccess.horizon$setDataStorage(storage(d));
            var map = make(net.minecraft.server.level.ChunkMap.class);
            ((dev.horizonlab.platform121.mixin.ChunkMapAccess) map)
                    .horizon$setWorldGenContext(make(net.minecraft.world.level.chunk.status.WorldGenContext.class));
            // Nobody watches its chunks and it tracks nothing: empty, not missing. Mods ask who does before they send
            // them something (Mekanism's networks, Sophisticated Storage's lids), and stopped at the null.
            Client121.put(map, net.minecraft.server.level.ChunkMap.class, net.minecraft.server.level.PlayerMap.class,
                    new net.minecraft.server.level.PlayerMap());
            Client121.put(map, net.minecraft.server.level.ChunkMap.class, it.unimi.dsi.fastutil.ints.Int2ObjectMap.class,
                    new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>());
            Client121.put(map, net.minecraft.server.level.ChunkMap.class, ServerLevel.class, level);
            for (var field : net.minecraft.server.level.ChunkMap.class.getDeclaredFields()) {
                if (field.getType() == it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap.class) {
                    unsafe().putObject(map, unsafe().objectFieldOffset(field), new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<>());
                }
            }
            chunkAccess.horizon$setChunkMap(map);
            serverLevel.horizon$setChunkSource(chunks);
            Noises121.set(level, map);
            // What mods add as a level is constructed (YUNG's Cave Biomes' sandstorms, a level's own state).
            var stem = registries.registry(Registries.LEVEL_STEM).map(all -> all.get(level.dimension().location())).orElse(null);
            if (stem == null) stem = new net.minecraft.world.level.dimension.LevelStem(typeOf(registries, d), Worldgen121.generator());
            Constructed121.run(level, Server121.server(), Worldgen121.storage(), Server121.worldData, level.dimension(), stem, registries,
                    typeOf(registries, d), java.util.List.of(), level.getSeed(), level.getRandomSequences(),
                    (java.util.concurrent.Executor) Runnable::run);
            SERVER_LEVELS.put(level.dimension(), level);
            MIRRORS.add(level);
            // Before the mods hear of it: one may ask for another level then.
            LEVELS.put(d, level);
            Loader121.get().readLevelData(level);
            Server121.levelLoaded(level);
            return level;
        }
    }

    /** A call's start: what the last call read and wrote is forgotten (Horizon holds it now). */
    public static synchronized void begin() {
        unsure();
        calls++;
        Dropped121.tick();
        Gl121.here();
        Loader121.get().side(clientHalf);
        if (!standalone) {
            WRITES.clear();
            ENTITIES.clear();
            // (Cleared, it keeps the room of the biggest call ever, gone through at each small one.)
            if (!ENTITY_NBT.isEmpty()) ENTITY_NBT = new java.util.IdentityHashMap<>();
            // The block entity an open menu was made for stays the same object: a machine's
            // menu is valid only while its block entity is the level's (RebornCore's checks).
            for (var held : HELD.values()) {
                ENTITIES.computeIfAbsent(held.level(), l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).put(held.key(), held.entity());
                try {
                    var tag = held.entity().saveWithFullMetadata(Registries121.provider());
                    ENTITY_NBT.put(held.entity(), untold(held.entity(), tag) ? "" : tag.toString());
                } catch (RuntimeException e) {
                    // Emitted again at the call's end, as any block entity not seen before.
                }
            }
        }
        OffThread121.serve();
        unsure();
        READS.clear();
        SECTIONS.putAll(ASIDE);
        ASIDE.clear();
        for (var sections : SECTIONS.values()) {
            sections.asked = false;
            sections.cubes.clear();
            sections.loaded.clear();
        }
        // (Hardly ever another: for ten seconds.)
        if (System.nanoTime() - biomesSince > 10_000_000_000L) {
            biomesSince = System.nanoTime();
            BIOME_READS.clear();
        }
        misses = 0;
        AHEAD.clear();
        FOREIGN.clear();
        overwriting = false;
        NO_ENTITY.clear();
    }

    /**
     * The call is over: every block entity a mod changed goes back to Horizon (a mod's own type
     * as opaque NBT), compared as this side writes them.
     */
    public static synchronized void finish() {
        placedReady();
        HorizonEntities121.flush();
        PlayerWatch121.flush(PLAYERS.values());
        replacedLeave();
        // Only those that said they changed (setChanged), and those Horizon has no copy from this side of yet; all
        // of them every 20th call, for a mod that changes one without saying so.
        finishes++;
        // (The machines' tick, which has them all, goes round them a few at a time.)
        boolean all = !machinesTick && finishes % 20 == 0;
        // One a mod held on to and changed without asking the level for it.
        if (!standalone) {
            for (BlockEntity entity : CHANGED) {
                Level level = entity.getLevel();
                long key = entity.getBlockPos().asLong();
                if (level == null || KEPT.getOrDefault(level, Map.of()).get(key) != entity) continue;
                if (ENTITIES.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).putIfAbsent(key, entity) == null) ENTITY_NBT.put(entity, "");
            }
        }
        for (var level : ENTITIES.entrySet()) {
            String dimension = dimension(level.getKey());
            var kept = KEPT.getOrDefault(level.getKey(), Map.of());
            for (var made : level.getValue().entrySet()) {
                BlockEntity entity = made.getValue();
                // (Kept for the next call already, as it is now, when another runtime may hold the world.)
                if (later(level.getKey(), made.getKey(), entity)) continue;
                if (!all && !CHANGED.contains(entity) && (!machinesTick || place(made.getKey()) % 256 != machineTicks % 256) && !quiet(entity)
                        && ENTITY_NBT.containsKey(entity) && (standalone || kept.get(made.getKey()) == entity)) continue;
                String now;
                try {
                    var tag = entity.saveWithFullMetadata(Registries121.provider());
                    now = tag.toString();
                    if (!standalone) keepForNext(level.getKey(), made.getKey(), entity, tag);
                } catch (RuntimeException e) {
                    System.err.println("Mirror121: a block entity didn't save: " + e);
                    continue;
                }
                if (now.equals(ENTITY_NBT.get(entity))) continue;
                BlockPos pos = BlockPos.of(made.getKey());
                emit("setBlockEntity", new Object[] {dimension, pos.getX(), pos.getY(), pos.getZ(), now});
                ENTITY_NBT.put(entity, now);
                TOLD.remove(entity);
                WAITING.remove(entity);
                asWritten(level.getKey(), made.getKey(), entity, now);
                var sections = SECTIONS.get(level.getKey());
                if (sections != null && sections.same.containsKey(made.getKey())) sections.sent.add(made.getKey());
            }
        }
        CHANGED.clear();
    }

    /** Whether the call is the machines' tick, and how many of those there were. */
    private static boolean machinesTick;
    private static long machineTicks;
    /** Changed in their tick and not told yet: since which tick. */
    private static final Map<BlockEntity, Long> WAITING = new java.util.IdentityHashMap<>();
    private static final int TOLD_EVERY = 40;

    /**
     * Whether what a machine's own tick changed in it waits: it is told every fortieth tick, when anything else looks at it in
     * a call that tells, and before the world is saved ({@link #tellWaiting}). Written out each tick, that was a third of a
     * factory's. Only one Horizon has a copy of; one its players look into (a menu) is told at once.
     */
    private static boolean later(Level level, long key, BlockEntity entity) {
        if (!machinesTick || standalone) return false;
        var sections = SECTIONS.get(level);
        if (sections == null || !sections.same.containsKey(key) || KEPT.getOrDefault(level, Map.of()).get(key) != entity) return false;
        if (!CHANGED.contains(entity) && !WAITING.containsKey(entity)) return false;
        for (var held : HELD.values()) if (held.entity() == entity) return false;
        long since = WAITING.computeIfAbsent(entity, e -> machineTicks - Math.floorMod(key * 31, TOLD_EVERY / 2));
        if (machineTicks - since < TOLD_EVERY) return true;
        WAITING.remove(entity);
        CHANGED.add(entity);
        return false;
    }

    /** Before the world is saved: what waits to be told ({@link #later}). */
    public static Object[] tellWaiting(String dimension) {
        begin0();
        var level = level(dimension);
        for (var entity : new java.util.ArrayList<>(WAITING.keySet())) {
            if (entity.getLevel() != level) continue;
            WAITING.remove(entity);
            if (!entity.isRemoved()) CHANGED.add(entity);
        }
        finish();
        return new Object[] {"true"};
    }

    /**
     * The end of a call that only looks (a frame, the HUD), whose changes nobody takes: what a
     * block entity said it changed is left for the next call that ends with {@link #finish}.
     * Saved here it was taken for told, and the block entity made again from Horizon's older
     * copy (a pump's pipes lost their pressure).
     */
    private static synchronized void looked() {
        HorizonEntities121.flush();
        PlayerWatch121.flush(PLAYERS.values());
    }

    /** A block told to those who see it (sendBlockUpdated): what its block entity shows them changed, said or not. */
    public static synchronized void updated(Level level, BlockPos pos) {
        BlockEntity entity = ENTITIES.getOrDefault(level, Map.of()).get(key(pos));
        if (entity == null) return;
        CHANGED.add(entity);
        Render121.touched(entity);
        ClientBlockEntities121.told(entity);
    }

    /** Block entities that said they changed since the last call's end (BlockEntityChangedMixin). */
    private static final java.util.Set<BlockEntity> CHANGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static long finishes;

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

    /** ServerLevel.destroyBlockProgress: how far `by` has got with the block at `pos`. */
    public static void cracks(Level level, int by, BlockPos pos, int progress) {
        if (!standalone) emit("cracks", new Object[] {dimension(level), by, pos.getX(), pos.getY(), pos.getZ(), progress});
    }

    /** A block entity said it changed (its setChanged). */
    public static void changed(BlockEntity entity) {
        CHANGED.add(entity);
        Render121.touched(entity);
    }

    static String dimension(Level level) {
        return level.dimension().location().toString();
    }

    private static long key(BlockPos pos) {
        return pos.asLong();
    }

    /** The block at {@code pos}: this call's write, else this call's read, else Horizon's. */
    public static BlockState blockState(Level level, BlockPos pos) {
        return here.getAsBoolean() ? stateHere(level, pos) : OffThread121.blockState(level, pos);
    }

    /**
     * What was read last in this call, by place: machines ask for the same blocks over and over (a pipe for its neighbours,
     * several times a tick), and each answer went through four maps. Good until {@link #unsure}.
     */
    private static final int SURE = 1 << 14;
    private static final long[] SURE_AT = new long[SURE], SURE_ENTITY_AT = new long[SURE];
    private static final int[] SURE_WHEN = new int[SURE], SURE_ENTITY_WHEN = new int[SURE];
    private static final BlockState[] SURE_STATES = new BlockState[SURE];
    private static final BlockEntity[] SURE_ENTITIES = new BlockEntity[SURE];
    private static Level sureLevel;
    private static int sure = 1;

    /** Something was written, or another call began: what was read is asked again. */
    private static void unsure() {
        sure++;
    }

    private static int place(long key) {
        return (int) (key * 0x9E3779B97F4A7C15L >>> 50);
    }

    private static synchronized BlockState stateHere(Level level, BlockPos pos) {
        long k = key(pos);
        int i = place(k);
        if (level == sureLevel && SURE_WHEN[i] == sure && SURE_AT[i] == k) return SURE_STATES[i];
        BlockState state = stateRead(level, pos, k);
        if (level != sureLevel) {
            sureLevel = level;
            unsure();
        }
        SURE_AT[i] = k;
        SURE_STATES[i] = state;
        SURE_WHEN[i] = sure;
        return state;
    }

    private static BlockState stateRead(Level level, BlockPos pos, long k) {
        var written = WRITES.get(level);
        if (written != null && !written.isEmpty() && written.containsKey(k)) return written.get(k);
        if (standalone) return Blocks.AIR.defaultBlockState();
        var read = READS.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        BlockState state = read.isEmpty() ? null : read.get(k);
        if (state == null) state = inSection(level, pos);
        if (state == null && !level.isOutsideBuildHeight(pos) && (known(level).kept || known(level).land != 0)
                && section(level, pos)) state = inSection(level, pos);
        if (state == null && ++misses > FEW && !oneByOne && !level.isOutsideBuildHeight(pos)) {
            if (lookingFrom == null && !HorizonEntities121.mobsTicking() && section(level, pos)) return inSection(level, pos);
            cube(level, pos);
            state = read.get(k);
        }
        if (state == null) {
            Object[] answer = call.apply("blockState", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
            state = answer == null || answer.length == 0 || !(answer[0] instanceof String name) ? Blocks.AIR.defaultBlockState() : state(name);
            // Air itself: a mod's own block may count as air (what is between Create's crushing wheels).
            if (state == Blocks.AIR.defaultBlockState() && answer != null && answer.length > 0 && answer[0] instanceof String name && !isAirName(name)) {
                FOREIGN.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(k);
            }
            read.put(k, state);
        }
        return state;
    }

    /**
     * What the block at {@code pos} reads as for the rest of this call, without it being a write:
     * an event told before Horizon sets it (a placed block, seen as placed).
     */
    public static synchronized void seen(Level level, BlockPos pos, BlockState state) {
        unsure();
        READS.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).put(key(pos), state);
    }

    private static final Map<Long, net.minecraft.world.level.chunk.LevelChunk> STAND_IN_CHUNKS = new java.util.LinkedHashMap<>(64, 0.75f, true);

    /** The chunk at {@code x}, {@code z} of `level` for code that asks for a chunk itself: it reads through to the level. */
    public static synchronized net.minecraft.world.level.chunk.LevelChunk standInChunk(Level level, int x, int z) {
        long k = net.minecraft.world.level.ChunkPos.asLong(x, z) ^ ((long) System.identityHashCode(level) << 1);
        var chunk = STAND_IN_CHUNKS.get(k);
        if (chunk == null || chunk.getLevel() != level) {
            chunk = new StandInChunk121(level, new net.minecraft.world.level.ChunkPos(x, z));
            STAND_IN_CHUNKS.put(k, chunk);
            ChunkNotes121.give(chunk);
            // The one not asked for longest is let go, what the mods keep on it kept.
            if (STAND_IN_CHUNKS.size() > 256) {
                var eldest = STAND_IN_CHUNKS.entrySet().iterator().next();
                ChunkNotes121.take(eldest.getValue());
                STAND_IN_CHUNKS.remove(eldest.getKey());
            }
        }
        return chunk;
    }

    /** A heightmap's height at a column as Horizon says it (the level's bottom where it doesn't). */
    public static synchronized int height(Level level, net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
        if (standalone) return level.getMinBuildHeight();
        // (In land being generated what is known lasts for this call alone, in which its heights stay as they are.)
        var sections = known(level);
        if (sections.heights.size() > 1024) {
            sections.heights.clear();
            sections.columns = null;
        }
        var here = sections.heights.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(x >> 4, z >> 4), k -> new Heights());
        // (Where machines work something changes every tick: half a second old is good enough for leaves and butterflies.)
        long now = level.getGameTime();
        if (here.changed && Math.abs(now - here.at) >= 10) here.forget();
        int[] of = here.of[type.ordinal()];
        if (of == null) {
            Object[] answer;
            try {
                answer = call.apply("heights", new Object[] {dimension(level), type.name(), x >> 4, z >> 4});
            } catch (RuntimeException e) {
                answer = null;
            }
            if (answer == null || answer.length == 0 || !(answer[0] instanceof int[] all) || all.length != 256) return askHeight(level, type, x, z);
            here.of[type.ordinal()] = of = all;
            here.at = now;
            here.land = sections.land;
        }
        return of[(z & 15) << 4 | x & 15];
    }

    /** A chunk's heightmaps as Horizon told them, by z and x. */
    private static final class Heights {
        final int[][] of = new int[net.minecraft.world.level.levelgen.Heightmap.Types.values().length][];
        long at;
        /** The placement in land being generated it was read in. */
        int land;
        /** A block of the chunk changed since. */
        boolean changed;

        void forget() {
            java.util.Arrays.fill(of, null);
            changed = false;
        }
    }

    private static int askHeight(Level level, net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
        Object[] answer = call.apply("height", new Object[] {dimension(level), type.name(), x, z});
        return answer != null && answer.length > 0 && answer[0] instanceof Integer i ? i : level.getMinBuildHeight();
    }

    /** Whether the structure being started may stand in the biome at `pos`, as Horizon says it. */
    static synchronized boolean structureTakes(Level level, BlockPos pos) {
        if (call == null) return true;
        Object[] answer = call.apply("structureTakes", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        return answer == null || answer.length == 0 || !Boolean.FALSE.equals(answer[0]);
    }

    private static final Map<Level, net.minecraft.world.entity.ai.village.poi.PoiManager> POI = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean poiFailed;

    /**
     * A mirror level's points of interest: an empty manager of its own, in a folder of the runtime's temporary directory
     * nothing is saved to. A mob looking for a village or its hive finds none, rather than throw every tick.
     */
    public static net.minecraft.world.entity.ai.village.poi.PoiManager poi(ServerLevel level) {
        if (poiFailed) return null;
        try {
            return POI.computeIfAbsent(level, l -> {
                var dir = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "horizon-poi-" + ProcessHandle.current().pid(),
                        dimension(l).replace(':', '_'));
                return new net.minecraft.world.entity.ai.village.poi.PoiManager(
                        new net.minecraft.world.level.chunk.storage.RegionStorageInfo("horizon", l.dimension(), "poi"), dir,
                        net.minecraft.util.datafix.DataFixers.getDataFixer(), false, l.registryAccess(), Server121.server(), l);
            });
        } catch (RuntimeException | LinkageError e) {
            poiFailed = true;
            System.err.println("Mirror121: no points of interest for the mirror levels: " + e);
            return null;
        }
    }

    private static final Map<String, Holder<net.minecraft.world.level.biome.Biome>> BIOMES = new java.util.concurrent.ConcurrentHashMap<>();

    /** The biome at a position (block coordinates) as Horizon says it (plains where it doesn't). */
    public static Holder<net.minecraft.world.level.biome.Biome> biome(Level level, int x, int y, int z) {
        var registry = Server121.registries().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
        if (!here.getAsBoolean()) return biomeOf(registry, level, "minecraft:plains", x, y, z);
        return biomeHere(registry, level, x, y, z);
    }

    private static synchronized Holder<net.minecraft.world.level.biome.Biome> biomeHere(
            net.minecraft.core.Registry<net.minecraft.world.level.biome.Biome> registry, Level level, int x, int y, int z) {
        String id = "minecraft:plains";
        // Biomes come in 4x4x4 cells: one question a cell, kept for the call.
        var cells = BIOME_READS.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        long cell = BlockPos.asLong(x >> 2, y >> 2, z >> 2);
        var known = cells.get(cell);
        if (known != null) return known;
        var there = biomeOf(registry, level, id, x, y, z);
        cells.put(cell, there);
        return there;
    }

    private static final Map<Level, Map<Long, Holder<net.minecraft.world.level.biome.Biome>>> BIOME_READS = new java.util.WeakHashMap<>();
    private static long biomesSince = System.nanoTime();

    private static Holder<net.minecraft.world.level.biome.Biome> biomeOf(net.minecraft.core.Registry<net.minecraft.world.level.biome.Biome> registry,
            Level level, String id, int x, int y, int z) {
        if (!standalone) {
            Object[] answer = (here.getAsBoolean() ? call : aside).apply("biome", new Object[] {dimension(level), x, y, z});
            if (answer != null && answer.length > 0 && answer[0] instanceof String s) id = s;
        }
        return BIOMES.computeIfAbsent(id, name -> {
            var key = ResourceLocation.tryParse(name);
            var found = key == null ? java.util.Optional.<Holder.Reference<net.minecraft.world.level.biome.Biome>>empty()
                    : registry.getHolder(key);
            return found.<Holder<net.minecraft.world.level.biome.Biome>>map(h -> h)
                    .orElseGet(() -> registry.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS));
        });
    }

    /** The light at a position as Horizon says it (sky << 4 | block); full sky light where it doesn't. */
    public static synchronized int light(Level level, BlockPos pos) {
        if (standalone) return 0xF0;
        // (Kept for half a second: creatures ask it of where they are, several times a tick each.)
        long now = System.nanoTime();
        if (now - lightSince > 500_000_000L) {
            lightSince = now;
            LIGHT_READS.clear();
        }
        var kept = LIGHT_READS.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
        long at = pos.asLong();
        int known = kept.getOrDefault(at, -1);
        if (known >= 0) return known;
        Object[] answer = call.apply("light", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        int light = answer != null && answer.length > 0 && answer[0] instanceof Integer i ? i : 0xF0;
        kept.put(at, light);
        return light;
    }

    private static final Map<Level, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> LIGHT_READS = new java.util.IdentityHashMap<>();
    private static long lightSince;

    private static final Map<Level, Light121> LIGHTS = new java.util.IdentityHashMap<>();

    /** The light engine of a mirror level (ServerChunkCacheMixin). */
    public static synchronized net.minecraft.server.level.ThreadedLevelLightEngine lightEngine(Level level) {
        return LIGHTS.computeIfAbsent(level, Light121::of);
    }

    /** Level.setBlock on a mirror level: kept for this call, sent to Horizon at its end. */
    public static synchronized boolean setBlock(Level level, BlockPos pos, BlockState state, int flags) {
        if (level.isOutsideBuildHeight(pos)) return false;
        // A click's client part changes nothing here, but it is told it did, as Java's client would be: told no, a mod's
        // item says there is no room (Create's large water wheel) for a block its server half then places.
        if (clientHalf) return Input121.quiet && blockState(level, pos) != state;
        BlockState before = blockState(level, pos);
        if (before == state) return false;
        long key = key(pos);
        var foreign = FOREIGN.get(level);
        var section = SECTIONS.containsKey(level) ? SECTIONS.get(level).foreign.get(BlockPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4)) : null;
        if (!overwriting && (foreign != null && foreign.contains(key) || section != null && section.contains(key))) return false;
        // The same block in another state keeps its block entity: read before the write, or one not
        // asked for yet in this call was made anew, empty.
        if (before.getBlock() == state.getBlock() && before.hasBlockEntity()) blockEntity(level, pos);
        boolean captured = Loader121.get().capturing(level, pos, flags);
        unsure();
        WRITES.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).put(key, state);
        emit("setBlock", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ(), name(state), flags});
        if (before.getBlock() != state.getBlock()) changedAt(level, pos);
        // The old block hears it is going, as vanilla's LevelChunk.setBlockState tells it: a mod's
        // container drops what it holds. Only a mod's block: Horizon runs vanilla's removal itself.
        if (!"minecraft".equals(BuiltInRegistries.BLOCK.getKey(before.getBlock()).getNamespace())) {
            unsure();
            removing = key;
            try {
                before.onRemove(level, pos, state, (flags & 64) != 0);
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the block at " + pos.toShortString() + " (" + before + ") failed as it went: " + e);
            } finally {
                unsure();
                removing = Long.MIN_VALUE;
            }
        }
        // The new block hears it is there, as vanilla's LevelChunk.setBlockState tells it (a mod's
        // block schedules its ticks here). Only a mod's block, as above.
        if (!captured && !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) {
            try {
                state.onPlace(level, pos, before, (flags & 64) != 0);
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the block at " + pos.toShortString() + " (" + state + ") failed as it came: " + e);
            }
        }
        // The block entity the new block has: a chunk makes it with the block, a mirror level has none.
        if (state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block) {
            BlockEntity had = ENTITIES.getOrDefault(level, Map.of()).get(key);
            if (had != null && had.getType().isValid(state)) {
                // As LevelChunk.setBlockState tells it: its own code reads its state from itself.
                had.setBlockState(state);
                return true;
            }
            BlockEntity entity = block.newBlockEntity(pos.immutable(), state);
            if (entity != null) {
                joins(entity, level);
                onLoad(entity);
                PLACED.add(entity);
                keep(level, key, entity, "");
                return true;
            }
        }
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        if (made != null) {
            unsure();
            BlockEntity gone = made.remove(key);
            if (gone != null) {
                ENTITY_NBT.remove(gone);
                leaves(gone);
            }
        }
        return true;
    }

    /**
     * Level.getBlockEntity of a mirror level: this call's, else Horizon's, loaded as a chunk loads
     * it (so a mod's own type is made by its own code from its own NBT). Null where there is none.
     */
    public static BlockEntity blockEntity(Level level, BlockPos pos) {
        // (Only on Horizon's own thread: a mod's reads blocks elsewhere, and does without what they hold.)
        return here.getAsBoolean() ? entityHere(level, pos) : null;
    }

    private static synchronized BlockEntity entityHere(Level level, BlockPos pos) {
        if (clientHalf || removing != Long.MIN_VALUE) return entityRead(level, pos);
        long k = key(pos);
        int i = place(k);
        if (level == sureLevel && SURE_ENTITY_WHEN[i] == sure && SURE_ENTITY_AT[i] == k) return SURE_ENTITIES[i];
        BlockEntity entity = entityRead(level, pos);
        // (Reading it read its block: the level is that one's now. None is asked again, one may be made.)
        if (entity != null && level == sureLevel) {
            SURE_ENTITY_AT[i] = k;
            SURE_ENTITIES[i] = entity;
            SURE_ENTITY_WHEN[i] = sure;
        }
        return entity;
    }

    private static BlockEntity entityRead(Level level, BlockPos pos) {
        if (clientHalf) {
            BlockEntity copy = ClientBlockEntities121.at(level, pos);
            if (copy != null) return copy;
        }
        long key = key(pos);
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        BlockEntity known = made == null ? null : made.get(key);
        if (known != null && key == removing) return known;
        if (known != null) {
            BlockState now = blockState(level, pos);
            if (known.getType().isValid(now)) {
                if (known.getBlockState() != now) known.setBlockState(now);
                return known;
            }
            unsure();
            made.remove(key);
            ENTITY_NBT.remove(known);
        }
        Set<Long> none = NO_ENTITY.get(level);
        if (none != null && none.contains(key)) return null;
        if (level.isOutsideBuildHeight(pos)) return null;
        var sections = known(level);
        if (sections.kept) {
            BlockState now = blockState(level, pos);
            if (!now.hasBlockEntity()) {
                NO_ENTITY.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(key);
                return null;
            }
            // Horizon's copy is what this side last wrote: nothing to ask for.
            String same = sections.same.get(key);
            BlockEntity entity = same == null ? null : KEPT.getOrDefault(level, Map.of()).get(key);
            if (entity != null && !entity.isRemoved() && entity.getType().isValid(now)) {
                if (entity.getBlockState() != now) entity.setBlockState(now);
                keep(level, key, entity, same);
                return entity;
            }
        }
        String snbt = null;
        var ahead = AHEAD.get(level);
        if (ahead != null && ahead.containsKey(key)) {
            snbt = ahead.get(key);
        } else if (!standalone && call != null) {
            Object[] answer = call.apply("blockEntity", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
            snbt = answer != null && answer.length > 0 && answer[0] instanceof String s ? s : null;
        }
        // Horizon's copy where the block has none now (a waystone's top half gone, air): stale,
        // nothing to make (loading it threw, and every frame asked again).
        if (snbt != null && !blockState(level, pos).hasBlockEntity()) {
            NO_ENTITY.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(key);
            return null;
        }
        // As this side last had it and told it, Horizon's copy the same to the letter: nothing to read or write again.
        BlockEntity same = snbt == null ? null : KEPT.getOrDefault(level, Map.of()).get(key);
        Told told = same == null ? null : TOLD.get(same);
        if (told != null && told.horizons().equals(snbt) && !CHANGED.contains(same) && !quiet(same)) {
            BlockState now = blockState(level, pos);
            if (same.getType().isValid(now)) {
                if (same.getBlockState() != now) same.setBlockState(now);
                keep(level, key, same, told.ours());
                asWritten(level, key, same, told.ours());
                return same;
            }
        }
        BlockEntity entity = snbt == null ? null : kept(level, key, pos, snbt);
        if (entity == null && snbt != null) entity = load(level, pos, snbt);
        if (entity == null && snbt == null) {
            // A mod's block that has one where Horizon has none (placed by a command or a
            // structure): made here, and sent with what the call changed.
            BlockState state = blockState(level, pos);
            if (state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block
                    && (standalone || !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace()))) {
                BlockEntity fresh = block.newBlockEntity(pos.immutable(), state);
                if (fresh != null) {
                    addBlockEntity(level, fresh);
                    return fresh;
                }
            }
        }
        if (entity == null) {
            NO_ENTITY.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(key);
            return null;
        }
        var tag = entity.saveWithFullMetadata(Registries121.provider());
        boolean untold = untold(entity, tag);
        String ours = untold ? "" : Foreign121.out(tag);
        keep(level, key, entity, ours);
        if (!untold && snbt != null) {
            TOLD.put(entity, new Told(snbt, ours));
            asWritten(level, key, entity, ours);
        } else {
            TOLD.remove(entity);
        }
        return entity;
    }

    /** Horizon's copy of `entity` is `ours`, until Horizon says otherwise. Vanilla's are Horizon's own, and read each time. */
    private static void asWritten(Level level, long key, BlockEntity entity, String ours) {
        var sections = SECTIONS.get(level);
        if (sections != null && sections.kept && !clientHalf && !vanilla(entity)) sections.same.put(key, ours);
    }

    /** A block entity as Horizon wrote it when it was last read, and as this side writes the same. */
    private record Told(String horizons, String ours) {}

    private static final Map<BlockEntity, Told> TOLD = new java.util.WeakHashMap<>();
    /** What the block entities a call is about hold (Horizon's SNBT, null for none), asked for all at once. */
    private static final Map<Level, Map<Long, String>> AHEAD = new java.util.IdentityHashMap<>();

    private static boolean oneByOne;
    /** Blocks this call asked for one at a time; past {@link #FEW} it is one that looks around, and reads in cubes. */
    private static int misses;
    private static final int FEW = 6;

    /**
     * What the client's half saw away from the player, kept for a while: every tick mods look at hundreds of places around
     * for a leaf to fall or a firefly to rise, and each was asked of Horizon again. What is near is always asked.
     */
    private record Around(int at, BlockState[] states) {}

    private static final Map<Long, Around> AROUND = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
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

    /** The blocks a level's mob ticks read lately, and which of them this runtime doesn't have ({@link #tickEntities}). */
    private static final class MobReads {
        final Map<Long, BlockState> states = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        final Set<Long> foreign = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        int age;
    }

    private static final Map<Level, MobReads> MOB_READS = new java.util.WeakHashMap<>();
    private static final int MOB_READS_TICKS = 5;

    /**
     * What this side knows of a level's blocks from one call to the next. The first look of a call asks Horizon once what
     * changed since the last ({@link #known}); the rest is read here. Asked for anew each call, a factory's tick was some
     * thousand questions, each waited for.
     */
    private static final class Sections {
        /** Whole 16x16x16 sections. */
        final Map<Long, BlockState[]> whole = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        /** Those among them that are air here and a mod's block there. */
        final Map<Long, Set<Long>> foreign = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        /** Block entities Horizon holds as this side last wrote them: that text, by position. */
        final Map<Long, String> same = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        /** Those among them this side has written and not yet heard of. */
        final Set<Long> sent = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        /** Heights of columns, by chunk: asked for by the mods' maps and overlays every frame. */
        final Map<Long, Heights> heights = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        /** The chunks of `whole` and `heights`, and of how many keys: only taken out (and `null` made of this) or added. */
        int[] columns;
        int columnsOf;

        /** The chunks of `whole`: Horizon says each call which of them are gone, so one here is loaded. */
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet there = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        /** Whether other chunks are loaded, as asked in this call. */
        final it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap loaded = new it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap();

        int[] columns() {
            int of = whole.size() + heights.size();
            if (columns != null && columnsOf == of) return columns;
            var all = new java.util.LinkedHashSet<Long>();
            for (long key : whole.keySet()) all.add(net.minecraft.world.level.ChunkPos.asLong(BlockPos.getX(key), BlockPos.getZ(key)));
            there.clear();
            there.addAll(all);
            all.addAll(heights.keySet());
            int[] at = new int[all.size() * 2];
            int n = 0;
            for (long column : all) {
                at[n++] = net.minecraft.world.level.ChunkPos.getX(column);
                at[n++] = net.minecraft.world.level.ChunkPos.getZ(column);
            }
            columnsOf = of;
            return columns = at;
        }

        final Map<Long, Integer> cubes = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        /** Those of `whole` read where no chunk is loaded: good for the call alone. */
        final Set<Long> gone = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        long last = Long.MIN_VALUE;
        BlockState[] lastStates;
        /** Asked in this call; and whether Horizon says what changes (one generating land does not). */
        boolean asked, kept;
        /** Of land being generated: the placement this is read in (else 0), and by section the one it was read in. */
        int land;
        final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap readAt = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        long blocksAt, entitiesAt;

        void forget() {
            whole.clear();
            gone.clear();
            foreign.clear();
            same.clear();
            sent.clear();
            heights.clear();
            columns = null;
            last = Long.MIN_VALUE;
            lastStates = null;
        }
    }

    private static final int MOST_SECTIONS = 3000;
    private static final Map<Level, Sections> ASIDE = new java.util.IdentityHashMap<>();

    /** What is known of `level`, as it is now. */
    private static Sections known(Level level) {
        var sections = SECTIONS.computeIfAbsent(level, l -> new Sections());
        if (sections.asked) return sections;
        sections.asked = true;
        // (Read where no chunk was: it may be there now.)
        if (!sections.gone.isEmpty()) {
            sections.whole.keySet().removeAll(sections.gone);
            sections.gone.clear();
            sections.columns = null;
            sections.last = Long.MIN_VALUE;
            sections.lastStates = null;
        }
        if (standalone || call == null) return sections;
        int[] at = sections.columns();
        Object[] answer;
        try {
            answer = call.apply("changed", new Object[] {dimension(level), sections.blocksAt, sections.entitiesAt, at});
        } catch (RuntimeException e) {
            answer = null;
        }
        if (answer == null || answer.length < 5 || !(answer[0] instanceof Long blocks) || !(answer[1] instanceof Long entities)
                || !(answer[2] instanceof int[] chunks) || !(answer[3] instanceof int[] ours) || !(answer[4] instanceof int[] others)) {
            // Another world than the level (land being generated): what is known is put by until the next call.
            ASIDE.put(level, sections);
            sections = new Sections();
            sections.asked = true;
            SECTIONS.put(level, sections);
            return sections;
        }
        if (sections.whole.size() > MOST_SECTIONS) sections.forget();
        sections.kept = true;
        unsure();
        sections.blocksAt = blocks;
        sections.entitiesAt = entities;
        if (chunks.length > 0) {
            var gone = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
            for (int i = 0; i + 1 < chunks.length; i += 2) gone.add(net.minecraft.world.level.ChunkPos.asLong(chunks[i], chunks[i + 1]));
            java.util.function.LongPredicate there = key -> gone.contains(net.minecraft.world.level.ChunkPos.asLong(BlockPos.getX(key), BlockPos.getZ(key)));
            sections.whole.keySet().removeIf(there::test);
            sections.foreign.keySet().removeIf(there::test);
            for (long column : gone) {
                sections.there.remove(column);
                var heights = sections.heights.get(column);
                if (heights != null) heights.changed = true;
            }
            sections.columns = null;
            sections.last = Long.MIN_VALUE;
            sections.lastStates = null;
        }
        // Written by this side's calls: as it wrote them. By anything else: read again.
        for (int i = 0; i + 2 < ours.length; i += 3) {
            long key = BlockPos.asLong(ours[i], ours[i + 1], ours[i + 2]);
            if (!sections.sent.remove(key)) sections.same.remove(key);
        }
        for (int i = 0; i + 2 < others.length; i += 3) {
            long key = BlockPos.asLong(others[i], others[i + 1], others[i + 2]);
            sections.sent.remove(key);
            sections.same.remove(key);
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
        for (int i = 0; i < names.length; i++) kinds[i] = state(names[i]);
        var states = new BlockState[4096];
        for (int i = 0; i < 4096; i++) states[i] = kinds[blocks[i * 2] & 255 | (blocks[i * 2 + 1] & 255) << 8];
        return states;
    }

    /** Whether the section `pos` is in was read whole for it. */
    private static boolean section(Level level, BlockPos pos) {
        var sections = known(level);
        int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
        long key = BlockPos.asLong(x, y, z);
        if (!sections.kept && sections.land == 0 && sections.cubes.merge(key, 1, Integer::sum) <= CUBES) return false;
        Object[] answer;
        try {
            answer = call.apply("section", new Object[] {dimension(level), x << 4, y << 4, z << 4});
        } catch (RuntimeException e) {
            return false;
        }
        if (answer == null || answer.length < 2 || !(answer[0] instanceof String[] names) || !(answer[1] instanceof byte[] blocks)) return false;
        var kinds = new BlockState[names.length];
        var foreign = new boolean[names.length];
        for (int i = 0; i < names.length; i++) {
            kinds[i] = state(names[i]);
            foreign[i] = kinds[i] == Blocks.AIR.defaultBlockState() && !isAirName(names[i]);
        }
        var states = new BlockState[4096];
        for (int i = 0; i < 4096; i++) {
            int kind = blocks[i * 2] & 255 | (blocks[i * 2 + 1] & 255) << 8;
            states[i] = kinds[kind];
            if (foreign[kind]) {
                sections.foreign.computeIfAbsent(key, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(BlockPos.asLong((x << 4) + (i & 15), (y << 4) + (i >> 8), (z << 4) + (i >> 4 & 15)));
            }
        }
        sections.whole.put(key, states);
        if (answer.length > 2 && Boolean.FALSE.equals(answer[2])) sections.gone.add(key);
        if (sections.land != 0) sections.readAt.put(key, sections.land);
        sections.last = Long.MIN_VALUE;
        return true;
    }

    /** The 4x4x4 cube a position is in, read at once. */
    private static void cube(Level level, BlockPos pos) {
        int x0 = pos.getX() & ~3, y0 = pos.getY() & ~3, z0 = pos.getZ() & ~3;
        var read = READS.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        long whole = BlockPos.asLong(x0, y0, z0);
        boolean away = away(pos);
        if (away) {
            if (aroundIn != level || AROUND.size() > 20000) {
                AROUND.clear();
                aroundIn = level;
            }
            var kept = AROUND.get(whole);
            if (kept != null && looks - kept.at() < AROUND_LASTS) {
                for (int i = 0; i < 64; i++) {
                    if (kept.states()[i] != null) read.putIfAbsent(BlockPos.asLong(x0 + (i & 3), y0 + (i >> 4), z0 + (i >> 2 & 3)), kept.states()[i]);
                }
                return;
            }
        }
        int[] positions = new int[192];
        int n = 0;
        for (int i = 0; i < 64; i++) {
            int x = x0 + (i & 3), y = y0 + (i >> 4), z = z0 + (i >> 2 & 3);
            if (level.isOutsideBuildHeight(y) || read.containsKey(BlockPos.asLong(x, y, z))) continue;
            positions[n++] = x;
            positions[n++] = y;
            positions[n++] = z;
        }
        Object[] answer;
        try {
            answer = call.apply("blockStates", new Object[] {dimension(level), java.util.Arrays.copyOf(positions, n)});
        } catch (RuntimeException e) {
            oneByOne = true;
            return;
        }
        if (answer == null || answer.length == 0 || !(answer[0] instanceof String[] states)) return;
        for (int i = 0; i < states.length; i++) put(level, read, BlockPos.asLong(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2]), states[i]);
        if (away) {
            var kept = new BlockState[64];
            for (int i = 0; i < 64; i++) kept[i] = read.get(BlockPos.asLong(x0 + (i & 3), y0 + (i >> 4), z0 + (i >> 2 & 3)));
            // Not all at once again: each lasts a little longer or shorter.
            AROUND.put(whole, new Around(looks - (int) (whole * 0x9E3779B97F4A7C15L >>> 59), kept));
        }
    }

    private static void put(Level level, Map<Long, BlockState> read, long key, String name) {
        BlockState state = state(name);
        // A block this runtime doesn't have reads as air, and is never written over.
        if (state == Blocks.AIR.defaultBlockState() && !isAirName(name)) FOREIGN.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(key);
        read.putIfAbsent(key, state);
    }

    /**
     * The blocks at these positions (x, y, z each) and what they hold, asked in one question: one at a time, a
     * factory's thousand machines were two thousand questions a tick, each waited for.
     */
    private static void ahead(Level level, int[] positions) {
        if (standalone || call == null || positions.length < 6) return;
        var sections = known(level);
        if (sections.kept) {
            // Only those Horizon may hold otherwise.
            int[] unknown = new int[positions.length];
            int n = 0;
            for (int i = 0; i + 2 < positions.length; i += 3) {
                if (sections.same.containsKey(BlockPos.asLong(positions[i], positions[i + 1], positions[i + 2]))) continue;
                unknown[n++] = positions[i];
                unknown[n++] = positions[i + 1];
                unknown[n++] = positions[i + 2];
            }
            if (n == 0) return;
            positions = java.util.Arrays.copyOf(unknown, n);
        }
        Object[] answer;
        try {
            answer = oneByOne ? null : call.apply("blocksAhead", new Object[] {dimension(level), positions});
        } catch (RuntimeException e) {
            // A game older than this question: asked one at a time.
            oneByOne = true;
            return;
        }
        if (answer == null || answer.length < 2 || !(answer[0] instanceof String[] states) || !(answer[1] instanceof String[] held)) return;
        var read = READS.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        var ahead = AHEAD.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        for (int i = 0; i < states.length && i * 3 + 2 < positions.length; i++) {
            long key = BlockPos.asLong(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2]);
            put(level, read, key, states[i]);
            ahead.put(key, held[i].isEmpty() ? null : held[i]);
        }
    }

    /** The block entity kept at `key` from an earlier call, if Horizon's `snbt` is still what it held then. */
    private static BlockEntity kept(Level level, long key, BlockPos pos, String snbt) {
        Map<Long, BlockEntity> kept = KEPT.get(level);
        BlockEntity entity = kept == null ? null : kept.get(key);
        if (entity == null) return null;
        try {
            var now = comparable(net.minecraft.nbt.TagParser.parseTag(snbt));
            BlockState state = blockState(level, pos);
            if (now.equals(KEPT_TAG.get(entity)) && entity.getType().isValid(state)) {
                if (entity.getBlockState() != state) entity.setBlockState(state);
                return entity;
            }
            // Vanilla's stays the one object while its block stands: a mod holds on to a chest it once looked
            // up (its item handler), and put into an older one its items were gone.
            if (vanilla(entity) && entity.getType().isValid(state)) {
                refresh(entity, state, snbt, now);
                return entity;
            }
        } catch (Exception e) {
            // Read from its NBT, as any other.
        }
        kept.remove(key);
        KEPT_TAG.remove(entity);
        // Another is made of it: this one hears so as this call ends, or a mod's network goes on working on it (AE2's
        // cells took items into a drive that was no longer there).
        REPLACED.add(entity);
        return null;
    }

    private static final java.util.List<BlockEntity> REPLACED = new java.util.ArrayList<>();

    /** Those another was made for leave as a chunk's do when it unloads: their block still stands. */
    private static void replacedLeave() {
        for (int i = 0; i < REPLACED.size() && i < 4096; i++) {
            BlockEntity entity = REPLACED.get(i);
            if (entity.isRemoved()) continue;
            try {
                Loader121.get().blockEntityUnloads(entity);
                entity.setRemoved();
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the block entity at " + entity.getBlockPos().toShortString() + " failed as it unloaded: " + e);
            }
        }
        REPLACED.clear();
    }

    private static boolean vanilla(BlockEntity entity) {
        var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType());
        return type != null && "minecraft".equals(type.getNamespace());
    }

    /** What Horizon has in a vanilla block entity now (a player took something out), into the object the mods know. */
    private static void refresh(BlockEntity entity, BlockState state, String snbt, net.minecraft.nbt.CompoundTag now) throws Exception {
        if (entity.getBlockState() != state) entity.setBlockState(state);
        entity.loadWithComponents(Foreign121.in(net.minecraft.nbt.TagParser.parseTag(snbt)), Registries121.provider());
        KEPT_TAG.put(entity, now);
        TOLD.remove(entity);
        CHANGED.remove(entity);
    }

    /** At most this many vanilla block entities are read before each tick for the mods that may hold on to one. */
    private static final int MOST_VANILLA = 1024;

    /** Where the vanilla ones among {@link #KEPT} are (one gone since may still be named): the mods' own are thousands. */
    private static final Map<Level, it.unimi.dsi.fastutil.longs.LongOpenHashSet> VANILLA_KEPT = new java.util.IdentityHashMap<>();

    /** `positions`, and those of the vanilla block entities kept from earlier calls. */
    private static int[] withVanillas(Level level, int[] positions) {
        var kept = KEPT.get(level);
        if (standalone || kept == null) return positions;
        var theirs = VANILLA_KEPT.get(level);
        if (theirs == null || theirs.isEmpty()) return positions;
        int[] all = java.util.Arrays.copyOf(positions, positions.length + 3 * Math.min(MOST_VANILLA, theirs.size()));
        int n = positions.length;
        for (long key : theirs) {
            if (n == all.length) break;
            if (!kept.containsKey(key)) continue;
            BlockPos at = BlockPos.of(key);
            all[n++] = at.getX();
            all[n++] = at.getY();
            all[n++] = at.getZ();
        }
        return java.util.Arrays.copyOf(all, n);
    }

    /**
     * Before the mods' machines tick: the vanilla block entities they may hold on to (a chest beside a
     * funnel) hold what Horizon has in them, are in this call, whose end tells Horizon of what changed, and
     * hear they are gone where their block is.
     */
    private static void vanillas(Level level) {
        var kept = KEPT.get(level);
        var ahead = AHEAD.get(level);
        if (standalone || kept == null || ahead == null) return;
        var theirs = VANILLA_KEPT.get(level);
        if (theirs == null) return;
        for (long key : theirs.toLongArray()) {
            BlockEntity entity = kept.get(key);
            if (entity == null || !vanilla(entity)) {
                theirs.remove(key);
                continue;
            }
            if (!ahead.containsKey(key)) continue;
            BlockPos pos = BlockPos.of(key);
            BlockState state = blockState(level, pos);
            String snbt = ahead.get(key);
            if (snbt == null || !entity.getType().isValid(state)) {
                kept.remove(key);
                KEPT_TAG.remove(entity);
                going(entity);
                continue;
            }
            blockEntity(level, pos);
        }
    }

    /**
     * A kept block entity changed since Horizon was last told, without saying so (no setChanged):
     * taken as it is for what Horizon has, the change was never sent, and the block entity later
     * made again without it.
     */
    private static boolean untold(BlockEntity entity, net.minecraft.nbt.CompoundTag tag) {
        var told = KEPT_TAG.get(entity);
        return told != null && !told.equals(comparable(tag));
    }

    /** What a block entity holds, without where it is: compared with Horizon's copy. */
    private static net.minecraft.nbt.CompoundTag comparable(net.minecraft.nbt.CompoundTag tag) {
        var copy = tag.copy();
        for (String k : new String[] {"x", "y", "z", "id", "keepPacked"}) copy.remove(k);
        return copy;
    }

    /** `entity` is kept for the next call, holding `tag`. */
    private static void keepForNext(Level level, long key, BlockEntity entity, net.minecraft.nbt.CompoundTag tag) {
        Map<Long, BlockEntity> kept = KEPT.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        if (kept.size() > 32768) {
            for (var gone : kept.values()) KEPT_TAG.remove(gone);
            kept.clear();
        }
        BlockEntity before = kept.put(key, entity);
        if (before != entity && vanilla(entity)) VANILLA_KEPT.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(key);
        if (before != null && before != entity) KEPT_TAG.remove(before);
        KEPT_TAG.put(entity, comparable(tag));
    }

    private static BlockEntity load(Level level, BlockPos pos, String snbt) {
        openFirst();
        try {
            var tag = Foreign121.in(net.minecraft.nbt.TagParser.parseTag(snbt));
            BlockState state = blockState(level, pos);
            BlockEntity entity = ownKind(state, pos, tag);
            if (entity == null) entity = BlockEntity.loadStatic(pos.immutable(), state, tag, Registries121.provider());
            if (entity != null) {
                // The one at its place from here on: a mod that looks itself up as it loads would have it loaded again.
                unsure();
                ENTITIES.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).put(key(pos), entity);
                joins(entity, level);
                onLoad(entity);
                ready(entity);
            }
            return entity;
        } catch (Exception e) {
            System.err.println("Mirror121: the block entity at " + pos.toShortString() + " didn't load: " + e);
            return null;
        }
    }

    /**
     * The block entity of a mod's block that Horizon holds as the vanilla one the block is modelled on, which can't stand
     * there (Apotheosis' shelf, a chiseled bookshelf of its own kind): the block makes its own, with what the other had.
     */
    private static BlockEntity ownKind(BlockState state, BlockPos pos, net.minecraft.nbt.CompoundTag tag) {
        var id = ResourceLocation.tryParse(tag.getString("id"));
        if (id == null || !"minecraft".equals(id.getNamespace()) || !(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block)) return null;
        var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.get(id);
        if (type == null || type.isValid(state)) return null;
        BlockEntity own = block.newBlockEntity(pos.immutable(), state);
        if (own != null) own.loadWithComponents(tag, Registries121.provider());
        return own;
    }

    /** A chunk tells the mods a block entity is in the level (Fabric's BLOCK_ENTITY_LOAD: a machine makes its slot configuration). */
    private static void onLoad(BlockEntity entity) {
        try {
            if (entity.getLevel() instanceof ServerLevel server) {
                Loader121.get().blockEntityLoaded(entity, server);
            }
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: the block entity at " + entity.getBlockPos().toShortString() + " failed to load: " + e);
        }
    }

    /** New ones placed in this call: told they are ready once it is over (a block's setPlacedBy gives them the rest). */
    private static final java.util.List<BlockEntity> PLACED = new java.util.ArrayList<>();

    private static void ready(BlockEntity entity) {
        try {
            if (entity.getLevel() instanceof ServerLevel && !entity.isRemoved()) Loader121.get().blockEntityReady(entity);
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: the block entity at " + entity.getBlockPos().toShortString() + " failed as it came: " + e);
        }
    }

    private static void placedReady() {
        for (int i = 0; i < PLACED.size() && i < 4096; i++) ready(PLACED.get(i));
        PLACED.clear();
    }

    /**
     * A block entity joins its level, as LevelChunk.setBlockEntity has it: its level, then
     * clearRemoved, where many mods sign their machine up (a multiblock's part, a network's node).
     */
    private static void joins(BlockEntity entity, Level level) {
        entity.setLevel(level);
        try {
            entity.clearRemoved();
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: the block entity at " + entity.getBlockPos().toShortString() + " failed as it joined: " + e);
        }
    }

    /** Horizon's block at `pos`, or a mod's, is another: said to the loader, whichever side changed it. */
    private static void changedAt(Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel server)) return;
        try {
            Loader121.get().blockChanged(server, pos.immutable());
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add("block changed " + e.getClass().getName())) System.err.println("Mirror121: a listener of the block at " + pos.toShortString() + " failed: " + e);
        }
    }

    /** ... and leaves it with its block. */
    private static void leaves(BlockEntity entity) {
        if (entity.getLevel() != null) changedAt(entity.getLevel(), entity.getBlockPos());
        try {
            if (!entity.isRemoved()) entity.setRemoved();
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: the block entity at " + entity.getBlockPos().toShortString() + " failed as it left: " + e);
        }
    }

    /** Level.setBlockEntity: a mod's own, for this call and for Horizon when it ends. */
    public static synchronized void addBlockEntity(Level level, BlockEntity entity) {
        if (clientHalf) return;
        joins(entity, level);
        onLoad(entity);
        PLACED.add(entity);
        keep(level, entity.getBlockPos().asLong(), entity, "");
    }

    /** Level.removeBlockEntity: gone for the rest of this call. */
    public static synchronized void removeBlockEntity(Level level, BlockPos pos) {
        if (clientHalf) return;
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        BlockEntity here = null;
        if (made != null) {
            unsure();
            here = made.remove(pos.asLong());
            if (here != null) ENTITY_NBT.remove(here);
        }
        Map<Long, BlockEntity> kept = KEPT.get(level);
        if (kept != null) {
            BlockEntity gone = kept.remove(pos.asLong());
            if (gone != null) KEPT_TAG.remove(gone);
            if (gone != null && gone != here) going(gone);
        }
        NO_ENTITY.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(pos.asLong());
        if (here != null) going(here);
    }

    /**
     * A block entity hears it is taken from the level, as LevelChunk.removeBlockEntity tells it: a
     * machine leaves its network here (Create's shafts stop, at once and not at their next check).
     */
    private static void going(BlockEntity entity) {
        if (entity.isRemoved()) return;
        try {
            entity.setRemoved();
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add("gone " + entity.getType())) {
                System.err.println("Mirror121: the block entity at " + entity.getBlockPos().toShortString() + " failed as it went: " + e);
            }
        }
    }

    private static void keep(Level level, long key, BlockEntity entity, String nbt) {
        // (Its own place alone: a machines' tick reads thousands, one after the other.)
        SURE_ENTITY_WHEN[place(key)] = 0;
        ENTITIES.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).put(key, entity);
        ENTITY_NBT.put(entity, nbt);
        Set<Long> none = NO_ENTITY.get(level);
        if (none != null) none.remove(key);
    }

    /** A state's name as Horizon's calls carry it: {@code minecraft:oak_stairs[facing=north]}. */
    static String name(BlockState state) {
        StringBuilder out = new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        var properties = new java.util.TreeMap<String, String>();
        for (var property : state.getProperties()) {
            properties.put(property.getName(), valueName(state, property));
        }
        if (!properties.isEmpty()) {
            out.append('[');
            boolean first = true;
            for (var e : properties.entrySet()) {
                if (!first) out.append(',');
                out.append(e.getKey()).append('=').append(e.getValue());
                first = false;
            }
            out.append(']');
        }
        return out.toString();
    }

    private static <T extends Comparable<T>> String valueName(BlockState state, net.minecraft.world.level.block.state.properties.Property<T> property) {
        return property.getName(state.getValue(property));
    }

    private static final Set<String> UNKNOWN = new HashSet<>();

    private static boolean isAirName(String name) {
        int bracket = name.indexOf('[');
        String id = bracket < 0 ? name : name.substring(0, bracket);
        return id.equals("minecraft:air") || id.equals("minecraft:cave_air") || id.equals("minecraft:void_air") || id.equals("air");
    }

    /** A state by name; air for a block this game doesn't have. */
    /** 26.3's name of a block or an item (its states' after it) as this version has it: a chain is an iron one since. */
    static String old(String name) {
        return name.equals("minecraft:iron_chain") || name.startsWith("minecraft:iron_chain[") ? "minecraft:chain" + name.substring(20) : name;
    }

    public static synchronized BlockState state(String name) {
        BlockState known = STATES.get(name);
        if (known != null) return known;
        BlockState parsed;
        try {
            parsed = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), old(name), false).blockState();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            // A property this game's block lacks: the block's default state; no block: air.
            int bracket = name.indexOf('[');
            var id = net.minecraft.resources.ResourceLocation.tryParse(bracket < 0 ? name : name.substring(0, bracket));
            parsed = id != null && BuiltInRegistries.BLOCK.containsKey(id)
                    ? BuiltInRegistries.BLOCK.get(id).defaultBlockState() : Blocks.AIR.defaultBlockState();
            if (UNKNOWN.add(name)) System.err.println("Mirror121: no block state " + name + " (" + e.getMessage() + "), using " + name(parsed));
        }
        STATES.put(name, parsed);
        return parsed;
    }

    // --- calls from Horizon (Boot121.mirror) ---------------------------------------------

    /** The block at a position, as its state's name. */
    public static Object[] blockAt(String dimension, int x, int y, int z) {
        begin0();
        return new Object[] {name(level(dimension).getBlockState(new BlockPos(x, y, z)))};
    }

    /** Places a state by name through Level.setBlock, as a mod's code does; answers whether it changed. */
    public static Object[] place(String dimension, int x, int y, int z, String state) {
        begin0();
        // Horizon asks for this block here: whatever was there goes, another runtime's too.
        overwriting = true;
        boolean changed = level(dimension).setBlock(new BlockPos(x, y, z), state(state), 3);
        finish();
        return new Object[] {String.valueOf(changed)};
    }

    /** The block entity at a position as NBT text ("" for none), as it would go back to Horizon. */
    public static Object[] entityAt(String dimension, int x, int y, int z) {
        begin0();
        BlockEntity entity = level(dimension).getBlockEntity(new BlockPos(x, y, z));
        return new Object[] {entity == null ? "" : Foreign121.out(entity.saveWithFullMetadata(Registries121.provider()))};
    }

    /** Puts a stack into slot {@code slot} of the container block entity at a position, as a mod's code does. */
    public static Object[] setSlot(String dimension, int x, int y, int z, int slot, String item, int count) {
        begin0();
        var entity = level(dimension).getBlockEntity(new BlockPos(x, y, z));
        if (!(entity instanceof net.minecraft.world.Container container)) return new Object[] {"false"};
        var id = ResourceLocation.parse(item);
        container.setItem(slot, new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(id), count));
        entity.setChanged();
        finish();
        return new Object[] {"true"};
    }

    /** What a server answers mods' code (the registries and data of the data packs), as counts, for tests. */
    public static Object[] serverData(String dimension) {
        var level = level(dimension);
        var damage = level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE);
        int recipes = level.getServer().getRecipeManager().getRecipes().size();
        boolean fall = damage.containsKey(ResourceLocation.parse("minecraft:fall"));
        boolean tagged = state("minecraft:oak_planks").is(net.minecraft.tags.BlockTags.PLANKS);
        return new Object[] {"recipes=" + recipes + " fall=" + fall + " planks=" + tagged
                + " biomes=" + level.registryAccess().registryOrThrow(Registries.BIOME).size()};
    }

    private static final Map<java.util.UUID, net.minecraft.server.level.ServerPlayer> PLAYERS = new HashMap<>();

    /** Horizon's player as a mod's code sees one: a server player on this level, with no connection. */
    /** The players' mod data of a past session, by UUID, until each comes back. */
    private static final Map<String, String> SAVED_PLAYERS = new HashMap<>();
    /** Whether the open world's were read; until then its players wait in {@link #JOINING} to join. */
    private static boolean playersRead;
    private static final java.util.Set<net.minecraft.server.level.ServerPlayer> JOINING = new java.util.LinkedHashSet<>();
    /** The players whose notes didn't load: what mods give them as they join may be a second time. */
    private static final java.util.Set<java.util.UUID> UNREAD = new java.util.HashSet<>();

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

    /** The mods hear that `player` joined, on both halves. */
    private static void join(net.minecraft.server.level.ServerPlayer player) {
        sayHolders();
        PlayerWatch121.joining(player, playersRead && !UNREAD.contains(player.getUUID()), () ->
                Server121.fire("player join", () -> Loader121.get().playerJoined(Server121.server(), player)));
        onClient(player, "client join", Loader121.get()::clientJoined);
        // What the server's packets bring a client as it joins, for mods that listen to those (EMI).
        onClient(player, "client sync", client -> {
            Constructed121.heard(client.player.connection, new net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket(
                    Server121.data().getRecipeManager().getOrderedRecipes()));
            Constructed121.heard(client.player.connection, new net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket(
                    net.minecraft.tags.TagNetworkSerialization.serializeTagsToNetwork(Server121.server().registries())));
        });
    }

    /**
     * What the mods keep on each player (data attachments: a worn backpack), as JSON
     * {"<loader>": {uuid: snbt}}, to keep with the world. Players the mods keep nothing on are
     * left out; one of a past session not seen this one is kept as it was.
     */
    public static synchronized Object[] savePlayers() {
        var mine = new com.google.gson.JsonObject();
        SAVED_PLAYERS.forEach(mine::addProperty);
        for (var entry : PLAYERS.entrySet()) {
            try {
                var tag = PlayerNotes121.of(entry.getValue());
                if (tag != null && !tag.isEmpty()) mine.addProperty(entry.getKey().toString(), tag.toString());
                else mine.remove(entry.getKey().toString());
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: " + entry.getKey() + "'s mod data wasn't saved: " + e);
            }
        }
        var all = new com.google.gson.JsonObject();
        all.add(Loader121.get().name(), mine);
        return new Object[] {all.toString()};
    }

    /** Takes back what {@link #savePlayers} gave: this loader's part, applied as each player comes. */
    public static synchronized Object[] loadPlayers(String json) {
        boolean read = false;
        try {
            var all = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            var mine = all.getAsJsonObject(Loader121.get().name());
            if (mine != null) {
                for (var entry : mine.entrySet()) {
                    var id = java.util.UUID.fromString(entry.getKey());
                    String snbt = entry.getValue().getAsString();
                    var player = PLAYERS.get(id);
                    if (player != null) noted(player, snbt);
                    else SAVED_PLAYERS.put(entry.getKey(), snbt);
                }
            }
            read = true;
        } catch (Exception | LinkageError e) {
            System.err.println("Mirror121: the players' mod data didn't load: " + e);
        }
        begin0();
        try {
            playersRead = read;
            var waiting = java.util.List.copyOf(JOINING);
            JOINING.clear();
            for (var player : waiting) join(player);
        } finally {
            finish();
        }
        return new Object[] {""};
    }

    private static void noted(net.minecraft.server.level.ServerPlayer player, String snbt) {
        try {
            notes(player, snbt);
        } catch (Exception | LinkageError e) {
            UNREAD.add(player.getUUID());
            System.err.println("Mirror121: " + player.getScoreboardName() + "'s mod data didn't load: " + e);
        }
    }

    /** What the mods kept on `player`: all of it, or as a world saved before that has it (the loader's attachments alone). */
    private static void notes(net.minecraft.server.level.ServerPlayer player, String snbt)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var tag = net.minecraft.nbt.TagParser.parseTag(snbt);
        if (tag.contains(PlayerNotes121.MARK)) PlayerNotes121.give(player, tag);
        else Loader121.get().loadPlayerData(player, tag);
    }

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
     * A player teleported by the mods' code to x y z in `level` (`relative`: the axes given as offsets): there in the
     * mirror, and Horizon told to move its player (`teleport`: uuid, dimension, x, y, z, yaw, pitch).
     */
    public static void teleported(net.minecraft.server.level.ServerPlayer player, ServerLevel level, double x, double y, double z,
            float yRot, float xRot, java.util.Set<net.minecraft.world.entity.RelativeMovement> relative) {
        // (Where to, whatever is `relative`: that says how the client is told, as in ServerGamePacketListenerImpl.teleport.)
        if (player.isPassenger()) player.stopRiding();
        if (level == player.level()) player.absMoveTo(x, y, z, yRot, xRot);
        event.accept("teleport", new Object[] {player.getUUID().toString(), dimension(level), x, y, z, (double) yRot, (double) xRot});
    }

    /** Someone with empty hands, for code that wants a player where there is none yet: nobody joined, and no mod hears of them. */
    static net.minecraft.server.level.ServerPlayer nobody(ServerLevel level) {
        return made(new java.util.UUID(0, 0), "Horizon", level);
    }

    private static net.minecraft.server.level.ServerPlayer made(java.util.UUID id, String name, ServerLevel level) {
        var player = new net.minecraft.server.level.ServerPlayer(Server121.server(), level,
                new com.mojang.authlib.GameProfile(id, name), net.minecraft.server.level.ClientInformation.createDefault());
        // A packet listener that swallows what is sent to it (ServerCommonPacketListenerMixin).
        var listener = make(net.minecraft.server.network.ServerGamePacketListenerImpl.class);
        listener.player = player;
        player.connection = listener;
        Client121.put(listener, net.minecraft.server.network.ServerCommonPacketListenerImpl.class, net.minecraft.network.Connection.class,
                Client121.line(net.minecraft.network.protocol.PacketFlow.SERVERBOUND, packet -> listener.send(packet)));
        return player;
    }

    static synchronized net.minecraft.server.level.ServerPlayer player(String uuid, String name, ServerLevel level) {
        var id = java.util.UUID.fromString(uuid);
        var player = PLAYERS.get(id);
        if (player == null) {
            player = made(id, name, level);
            PLAYERS.put(id, player);
            // What the mods kept on this player last session (a worn backpack).
            String saved = SAVED_PLAYERS.remove(uuid);
            if (saved != null) noted(player, saved);
            Server121.server().getPlayerList().getPlayers().add(player);
            // As a player who joined: mods' JOIN listeners (a welcome packet, per-player state).
            if (opened.isEmpty() || playersRead) join(player);
            else JOINING.add(player);
        }
        if (player.level() != level) {
            // Elsewhere without its vehicle.
            if (player.isPassenger()) player.stopRiding();
            player.setServerLevel(level);
        }
        return player;
    }

    /**
     * A player uses an item on a block, as vanilla's game mode does (a mod block's {@code use}
     * and {@code useItemOn}): the result code (0 pass, 1 consumed, 2 consumed with a swing) and
     * the held stack after it.
     */
    public static Object[] useBlock(String uuid, String name, String dimension, int x, int y, int z, int face,
            double hx, double hy, double hz, int hand, String item, int count, boolean creative,
            double px, double py, double pz, double yaw, double pitch, boolean sneaking) {
        begin0();
        ServerLevel level = level(dimension);
        var player = player(uuid, name, level);
        player.setShiftKeyDown(sneaking);
        player.setPos(px, py, pz);
        player.setYRot((float) yaw);
        player.setXRot((float) pitch);
        player.gameMode.changeGameModeForPlayer(creative ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL);
        var h = hand == 1 ? net.minecraft.world.InteractionHand.OFF_HAND : net.minecraft.world.InteractionHand.MAIN_HAND;
        var stack = sameStack(player.getItemInHand(h), stackOf(item, count));
        var before = stack.copy();
        player.setItemInHand(h, stack);
        var hit = new net.minecraft.world.phys.BlockHitResult(new net.minecraft.world.phys.Vec3(hx, hy, hz),
                net.minecraft.core.Direction.from3DDataValue(face), new BlockPos(x, y, z), false);
        var menuBefore = player.containerMenu;
        TITLES.remove(player);
        var result = player.gameMode.useItemOn(player, level, stack, h, hit);
        if (result.consumesAction()) Create121.valueBox(player, level, h, hit);
        var after = player.getItemInHand(h);
        finish();
        // A mod's item that refused (a station with no track picked) ends the click as one that took it.
        boolean refused = result == net.minecraft.world.InteractionResult.FAIL && !before.isEmpty()
                && !"minecraft".equals(BuiltInRegistries.ITEM.getKey(before.getItem()).getNamespace());
        int code = refused ? 1 : !result.consumesAction() ? 0 : result.shouldSwing() ? 2 : 1;
        // A menu the click opened (a chest, a machine): its type and title, for Horizon to show its
        // screen. Empty when none did.
        String menu = "";
        String title = "";
        if (player.containerMenu != menuBefore && player.containerMenu != player.inventoryMenu) {
            var type = player.containerMenu.getType();
            menu = String.valueOf(BuiltInRegistries.MENU.getKey(type));
            var made = ENTITIES.get(level);
            var onBlock = made == null ? null : made.get(key(new BlockPos(x, y, z)));
            if (onBlock == null && !stack.isEmpty()) {
                Screens121.openedByItem(player.containerMenu);
                // As in useItem: the screen works on this stack object, which stays the player's.
                HELD_OPEN.put(player, after);
            }
            if (onBlock != null) HELD.put(player.getUUID(), new Held(level, key(new BlockPos(x, y, z)), onBlock));
            var named = TITLES.get(player);
            title = named == null ? "" : net.minecraft.network.chat.Component.Serializer.toJson(named, Registries121.provider());
        }
        return new Object[] {code, heldAfter(before, after), after.getCount(), menu, title};
    }

    /**
     * A player uses an item at nothing, as vanilla's game mode does ({@code ServerPlayerGameMode.useItem}:
     * the item's own use, a backpack or a guide book opening its screen, the loaders' events):
     * the result code (0 pass, 1 consumed, 2 consumed with a swing), the held stack after it
     * (as SNBT when it has components), the menu it opened, and the other slots it changed (armour
     * put on, a bucket's second item).
     */
    public static Object[] useItem(String uuid, String name, String dimension, int hand, String item, int count,
            boolean creative, double px, double py, double pz, double yaw, double pitch, boolean sneaking) {
        begin0();
        ServerLevel level = level(dimension);
        var player = player(uuid, name, level);
        player.setShiftKeyDown(sneaking);
        player.setPos(px, py, pz);
        player.setYRot((float) yaw);
        player.setXRot((float) pitch);
        player.gameMode.changeGameModeForPlayer(creative ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL);
        var h = hand == 1 ? net.minecraft.world.InteractionHand.OFF_HAND : net.minecraft.world.InteractionHand.MAIN_HAND;
        var stack = sameStack(player.getItemInHand(h), stackOf(item, count));
        var before = stack.copy();
        player.setItemInHand(h, stack);
        var had = slotKeys(player);
        var menuBefore = player.containerMenu;
        TITLES.remove(player);
        net.minecraft.world.InteractionResult result;
        try {
            result = player.gameMode.useItem(player, level, stack, h);
        } finally {
            finish();
        }
        var after = player.getItemInHand(h);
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
        String menu = "";
        String title = "";
        if (player.containerMenu != menuBefore && player.containerMenu != player.inventoryMenu) {
            menu = String.valueOf(BuiltInRegistries.MENU.getKey(player.containerMenu.getType()));
            if (!stack.isEmpty()) Screens121.openedByItem(player.containerMenu);
            // The screen works on this stack object: it stays the player's while it is open.
            HELD_OPEN.put(player, after);
            var named = TITLES.get(player);
            title = named == null ? "" : net.minecraft.network.chat.Component.Serializer.toJson(named, Registries121.provider());
        }
        int inHand = hand == 1 ? net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND : player.getInventory().selected;
        var changed = new com.google.gson.JsonObject();
        for (int i = 0; i < had.length; i++) {
            var now = player.getInventory().getItem(i);
            if (i != inHand && !key(now).equals(had[i])) changed.addProperty(Integer.toString(i), written(now));
        }
        return new Object[] {code, heldAfter(before, after), after.getCount(), menu, title, changed.toString()};
    }

    /** `now`, as the object it was when nothing about it changed: mods tell by it that the same stack is still held (what a mechanical arm was pointed at). */
    static net.minecraft.world.item.ItemStack sameStack(net.minecraft.world.item.ItemStack had, net.minecraft.world.item.ItemStack now) {
        return !now.isEmpty() && net.minecraft.world.item.ItemStack.matches(had, now) ? had : now;
    }

    /**
     * The held stack after a use, for Horizon: its id alone where only its count may have changed
     * (Horizon keeps what it had on it), the whole stack as SNBT when its components did (a belt's
     * first shaft, a tool's wear) or it is another item.
     */
    private static String heldAfter(net.minecraft.world.item.ItemStack before, net.minecraft.world.item.ItemStack after) {
        if (after.isEmpty()) return "minecraft:air";
        var had = before.is(after.getItem()) ? before.getComponentsPatch() : net.minecraft.core.component.DataComponentPatch.EMPTY;
        if (after.getComponentsPatch().equals(had)) return BuiltInRegistries.ITEM.getKey(after.getItem()).toString();
        return Foreign121.out((net.minecraft.nbt.CompoundTag) after.save(Registries121.provider()));
    }

    /**
     * A player broke the block at a position (it was {@code state}; Horizon removed it already):
     * Fabric's {@code PlayerBlockBreakEvents.AFTER} for the mods that listen (a vein miner, a
     * tree feller). What the listeners did goes back as every call's does.
     */
    public static Object[] afterBreak(String uuid, String name, String dimension, int x, int y, int z,
            String state, boolean creative) {
        begin0();
        ServerLevel level = level(dimension);
        var player = player(uuid, name, level);
        player.gameMode.changeGameModeForPlayer(creative ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL);
        Loader121.get().afterBreak(level, player, new BlockPos(x, y, z), state(state));
        finish();
        return new Object[] {"true"};
    }

    /** A sound the mods' code played in a level: to Horizon, which plays it for the players near, by name. */
    public static void sound(Level level, double x, double y, double z,
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
            net.minecraft.sounds.SoundSource source, float volume, float pitch) {
        String id = sound.unwrapKey().map(k -> k.location().toString())
                .orElseGet(() -> sound.value().getLocation().toString());
        emit("sound", new Object[] {dimension(level), x, y, z, id, source.ordinal(), (double) volume, (double) pitch});
    }

    /**
     * Particles the mods' code sent its players: to Horizon, as the type's id, and for block, item
     * and dust particles with the parameter the type has (a block state's name, an item's id).
     */
    public static void particles(Level level, net.minecraft.core.particles.ParticleOptions options,
            double x, double y, double z, int count, double dx, double dy, double dz, double speed) {
        String text = String.valueOf(BuiltInRegistries.PARTICLE_TYPE.getKey(options.getType()));
        if (options instanceof net.minecraft.core.particles.BlockParticleOption block) {
            text += " " + name(block.getState());
        } else if (options instanceof net.minecraft.core.particles.ItemParticleOption item) {
            text += " " + BuiltInRegistries.ITEM.getKey(item.getItem().getItem());
        } else if (options instanceof net.minecraft.core.particles.DustParticleOptions dust) {
            var c = dust.getColor();
            text += " " + c.x() + " " + c.y() + " " + c.z() + " " + dust.getScale();
        } else if (options instanceof net.minecraft.core.particles.DustColorTransitionOptions dust) {
            var from = dust.getFromColor();
            var to = dust.getToColor();
            text += " " + from.x() + " " + from.y() + " " + from.z() + " " + dust.getScale()
                    + " " + to.x() + " " + to.y() + " " + to.z();
        } else if (!(options instanceof net.minecraft.core.particles.SimpleParticleType) && !text.startsWith("minecraft:")) {
            // A mod's particle whose look is in its options (Create's rotation indicator: colour,
            // radius, axis): the mod's own draws it, where there is a client to.
            if (level instanceof net.minecraft.server.level.ServerLevel server) {
                Particles121.add(server, options, x, y, z, count, dx, dy, dz, speed);
            }
            return;
        }
        emit("particles", new Object[] {dimension(level), text, x, y, z, count, dx, dy, dz, speed});
    }

    /**
     * Runs a command (without the slash) as a player at a position, with the commands the game and
     * the mods registered. Answers the command's result (0 for a failure), then what it said to the
     * player as JSON texts, one per element.
     */
    /** {@link #command} over the mods' own entities alone: Horizon's hear it from Horizon ({@code /kill @e}). */
    public static Object[] commandEach(String uuid, String name, String dimension, double x, double y, double z,
            int permission, String command) {
        HorizonEntities121.hidden = true;
        try {
            return command(uuid, name, dimension, x, y, z, permission, command);
        } finally {
            HorizonEntities121.hidden = false;
        }
    }

    public static Object[] command(String uuid, String name, String dimension, double x, double y, double z,
            int permission, String command) {
        begin0();
        overwriting = true; // a player's command may replace any block (finish clears it)
        ServerLevel level = level(dimension);
        var player = player(uuid, name, level);
        var said = new java.util.ArrayList<String>();
        var source = new net.minecraft.commands.CommandSource() {
            @Override public void sendSystemMessage(net.minecraft.network.chat.Component text) {
                said.add(net.minecraft.network.chat.Component.Serializer.toJson(text, Registries121.provider()));
            }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        var stack = new net.minecraft.commands.CommandSourceStack(source, new net.minecraft.world.phys.Vec3(x, y, z),
                net.minecraft.world.phys.Vec2.ZERO, level, permission, name,
                net.minecraft.network.chat.Component.literal(name), Server121.server(), player);
        int result = 0;
        try {
            result = Server121.server().getCommands().getDispatcher().execute(command, stack);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            said.add(net.minecraft.network.chat.Component.Serializer.toJson(
                    net.minecraft.network.chat.Component.literal(e.getMessage()).withStyle(net.minecraft.ChatFormatting.RED),
                    Registries121.provider()));
        }
        finish();
        var out = new Object[1 + said.size()];
        out[0] = result;
        for (int i = 0; i < said.size(); i++) out[1 + i] = said.get(i);
        return out;
    }

    /**
     * A player breaks a mod's block (x, y, z), as 1.21.1's {@code ServerPlayerGameMode.destroyBlock}
     * does with the tool in hand: the block's own going (playerWillDestroy, removal, destroy), its
     * own loot with the real tool (the right tool, fortune, silk touch) dropped, the tool worn and
     * Fabric's break events. `enchantments`: {@code id=level}, comma separated. Answers whether it
     * went, then the tool as it is after: its item ("" for none), count and damage.
     */
    public static Object[] breakBlock(String uuid, String name, String dimension, int x, int y, int z,
            String item, int count, int damage, String enchantments, boolean creative,
            double px, double py, double pz, double yaw, double pitch) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var player = player(uuid, name, level);
            player.setPos(px, py, pz);
            player.setYRot((float) yaw);
            player.setXRot((float) pitch);
            player.gameMode.changeGameModeForPlayer(creative ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL);
            var stack = item.isEmpty() || count <= 0
                    ? net.minecraft.world.item.ItemStack.EMPTY
                    : new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)), count);
            if (!stack.isEmpty() && damage > 0) stack.setDamageValue(damage);
            if (!stack.isEmpty() && !enchantments.isEmpty()) {
                var registry = Server121.server().registryAccess().registryOrThrow(Registries.ENCHANTMENT);
                for (String each : enchantments.split(",")) {
                    int at = each.lastIndexOf('=');
                    if (at <= 0) continue;
                    try {
                        var key = net.minecraft.resources.ResourceKey.create(Registries.ENCHANTMENT, ResourceLocation.parse(each.substring(0, at)));
                        int lvl = Integer.parseInt(each.substring(at + 1));
                        registry.getHolder(key).ifPresent(h -> stack.enchant(h, lvl));
                    } catch (RuntimeException e) {
                        // An enchantment the runtime doesn't know: the tool goes without it.
                    }
                }
            }
            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
            BlockPos pos = new BlockPos(x, y, z);
            boolean goes;
            try {
                goes = player.gameMode.destroyBlock(pos);
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: breaking the block at " + pos.toShortString() + " failed: " + e);
                goes = false;
            }
            var after = player.getMainHandItem();
            return new Object[] {goes ? 1 : 0,
                    after.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(after.getItem()).toString(),
                    after.getCount(), after.getDamageValue()};
        } finally {
            finish();
        }
    }

    /**
     * A player is about to break the block at a position (Horizon removes it right after): the
     * block's own going, as {@code ServerPlayerGameMode.destroyBlock} runs it before the removal
     * (playerWillDestroy, then onRemove), so a mod's container drops what it holds. Only a mod's
     * block: Horizon runs vanilla's.
     */
    public static Object[] beforeBreak(String uuid, String name, String dimension, int x, int y, int z, boolean creative) {
        begin0();
        ServerLevel level = level(dimension);
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = blockState(level, pos);
        if (!"minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) {
            var player = player(uuid, name, level);
            player.gameMode.changeGameModeForPlayer(creative ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL);
            try {
                state.getBlock().playerWillDestroy(level, pos, state, player);
                state.onRemove(level, pos, Blocks.AIR.defaultBlockState(), false);
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the block at " + pos.toShortString() + " (" + state + ") failed as it went: " + e);
            }
        }
        finish();
        return new Object[] {"true"};
    }

    /**
     * Horizon's explosion of `radius` takes the mod's block at (x, y, z): its own code drops what it
     * drops (the loot with the blast's radius, {@code spawnAfterBreak}) and removes it, then
     * {@code wasExploded}. {"1"} when the block was taken, {"0"} when there was nothing to take.
     */
    public static Object[] explodeBlock(String dimension, int x, int y, int z, double radius, boolean decay) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = blockState(level, pos);
            if (state.isAir()) return new Object[] {"0"};
            var interaction = decay
                    ? net.minecraft.world.level.Explosion.BlockInteraction.DESTROY_WITH_DECAY
                    : net.minecraft.world.level.Explosion.BlockInteraction.DESTROY;
            var explosion = new net.minecraft.world.level.Explosion(level, null, null, null,
                    x + 0.5, y + 0.5, z + 0.5, (float) radius, false, interaction,
                    net.minecraft.core.particles.ParticleTypes.EXPLOSION,
                    net.minecraft.core.particles.ParticleTypes.EXPLOSION_EMITTER,
                    net.minecraft.sounds.SoundEvents.GENERIC_EXPLODE);
            if (state.getBlock().dropFromExplosion(explosion)) {
                var entity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
                var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN,
                                net.minecraft.world.phys.Vec3.atCenterOf(pos))
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL,
                                net.minecraft.world.item.ItemStack.EMPTY)
                        .withOptionalParameter(
                                net.minecraft.world.level.storage.loot.parameters.LootContextParams.BLOCK_ENTITY,
                                entity);
                if (decay) {
                    params.withParameter(
                            net.minecraft.world.level.storage.loot.parameters.LootContextParams.EXPLOSION_RADIUS,
                            (float) radius);
                }
                state.spawnAfterBreak(level, pos, net.minecraft.world.item.ItemStack.EMPTY, false);
                for (var drop : state.getDrops(params)) {
                    net.minecraft.world.level.block.Block.popResource(level, pos, drop);
                }
            }
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            state.getBlock().wasExploded(level, pos, explosion);
            return new Object[] {"1"};
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: blowing up the block at " + x + " " + y + " " + z + " failed: " + e);
            return new Object[] {"0"};
        } finally {
            finish();
        }
    }

    /** The names of the commands the game and the mods registered, space separated. */
    public static Object[] commandNames() {
        var names = new java.util.TreeSet<String>();
        Server121.server().getCommands().getDispatcher().getRoot().getChildren().forEach(n -> names.add(n.getName()));
        return new Object[] {String.join(" ", names)};
    }

    /**
     * These commands as a root of the data generator's commands report, the form Horizon's command
     * tree is in ({@code {"type": "root", "children": {...}}}). An argument of a mod's own type is
     * sent as a greedy string: the player's game still parses the line, and the command checks it
     * when it runs.
     */
    public static Object[] commandTree(String names) {
        var dispatcher = Server121.server().getCommands().getDispatcher();
        var root = new com.google.gson.JsonObject();
        root.addProperty("type", "root");
        var children = new com.google.gson.JsonObject();
        for (String name : names.split(" ")) {
            var node = dispatcher.getRoot().getChild(name);
            if (node == null) continue;
            try {
                var json = net.minecraft.commands.synchronization.ArgumentUtils.serializeNodeToJson(dispatcher, node);
                vanillaParsers(json);
                children.add(name, json);
            } catch (Throwable t) {
                System.err.println("Mirror121: command /" + name + " can't be sent to the players: " + t);
                children.add(name, anyArguments());
            }
        }
        root.add("children", children);
        return new Object[] {root.toString()};
    }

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
                var properties = new com.google.gson.JsonObject();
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

    static net.minecraft.network.chat.Component titleOf(net.minecraft.server.level.ServerPlayer player) {
        return TITLES.get(player);
    }

    private static final Map<net.minecraft.server.level.ServerPlayer, net.minecraft.network.chat.Component> TITLES = new java.util.IdentityHashMap<>();

    public static synchronized void menuTitle(net.minecraft.server.level.ServerPlayer player, net.minecraft.network.chat.Component title) {
        TITLES.put(player, title);
    }

    /** The mods' block tints (Tints121.blocks) as JSON, for the mesher. */
    public static Object[] blockTints() {
        return new Object[] {Tints121.blocks()};
    }

    /**
     * The scheduled block and fluid ticks the mods are waiting on in `dimension`, as JSON (Ticks121),
     * for Horizon to keep with the level.
     */
    @SuppressWarnings("unchecked")
    public static Object[] saveTicks(String dimension) {
        ServerLevel level = level(dimension);
        long time = level.getGameTime();
        var out = new com.google.gson.JsonObject();
        out.addProperty("block", ((Ticks121<net.minecraft.world.level.block.Block>) level.getBlockTicks())
                .save(time, b -> BuiltInRegistries.BLOCK.getKey(b).toString()));
        out.addProperty("fluid", ((Ticks121<net.minecraft.world.level.material.Fluid>) level.getFluidTicks())
                .save(time, f -> BuiltInRegistries.FLUID.getKey(f).toString()));
        return new Object[] {out.toString()};
    }

    /**
     * What {@link #saveTicks} wrote, back in the level (whatever it waited on before goes: it is
     * another world's). An empty `json` only clears.
     */
    public static Object[] loadTicks(String dimension, String json) {
        ServerLevel level = level(dimension);
        var access = (dev.horizonlab.platform121.mixin.ServerLevelAccess) level;
        var blocks = new Ticks121<net.minecraft.world.level.block.Block>();
        var fluids = new Ticks121<net.minecraft.world.level.material.Fluid>();
        access.horizon$setBlockTicks(blocks);
        access.horizon$setFluidTicks(fluids);
        if (json != null && !json.isEmpty()) {
            long time = level.getGameTime();
            var in = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            blocks.load(in.get("block").getAsString(), time,
                    id -> BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id)));
            fluids.load(in.get("fluid").getAsString(), time,
                    id -> BuiltInRegistries.FLUID.getOptional(ResourceLocation.parse(id)));
        }
        return new Object[] {"true"};
    }

    /**
     * The mods' spawn eggs as 1.21.1 draws them (vanilla's tinted egg and spots, which 26.3 no
     * longer has): {json} `{item: [egg colour, spots colour]}`, the two textures from the game's own
     * jar written into `dir`.
     */
    public static Object[] spawnEggs(String dir) throws java.io.IOException {
        var out = new com.google.gson.JsonObject();
        for (var item : BuiltInRegistries.ITEM) {
            if (!(item instanceof net.minecraft.world.item.SpawnEggItem egg)) continue;
            var id = BuiltInRegistries.ITEM.getKey(item);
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

    /** The mods' blocks that wear another block's model by code (Borrowed121): {json}. */
    public static Object[] borrowedModels() {
        return new Object[] {Borrowed121.export()};
    }

    /** What the mods make in code rather than ship in their jars, into `dir` (Made121.write): {json}. */
    public static Object[] runtimePacks(String dir) {
        return new Object[] {Made121.write(dir)};
    }

    /** The pools the mods add to loot tables in code (Loot121.added): {json}. */
    public static Object[] lootAdded() {
        return new Object[] {Loot121.added()};
    }

    /** The mods' block states drawn by code (Models121), baking the client's models first. */
    public static Object[] drawnByCode() {
        return new Object[] {Models121.drawnByCode()};
    }

    /** The quads of the block at a position, as its own model draws it there (Models121.render). */
    public static Object[] renderBlock(String dimension, int x, int y, int z) {
        begin0();
        try {
            return Models121.render(level(dimension), new BlockPos(x, y, z));
        } finally {
            finish();
        }
    }

    /** A payload the mods' client half sends (the mixin on ClientPlayNetworking.send). */
    public static void clientSend(net.minecraft.network.protocol.common.custom.CustomPacketPayload payload) {
        Loader121.get().clientSend(payload);
    }

    /** The mods' items drawn by their code (Render121.drawItems): {json}, textures into `dir`. */
    public static Object[] codeItems(String dir) {
        return new Object[] {Render121.drawItems(java.nio.file.Path.of(dir))};
    }

    /** What the mods' block entities at `positions` look like (Render121.renderBlockEntities): {json}. */
    public static Object[] renderBlockEntities(String dimension, int[] positions) {
        begin0();
        try {
            ahead(level(dimension), positions);
            return new Object[] {Render121.renderBlockEntities(level(dimension), positions)};
        } finally {
            finish();
        }
    }

    /**
     * The world's folder as the mods know it (MinecraftServer.getWorldPath): one of their own in the open
     * world's, made for them, so what they write there stays with that world.
     */
    static void worldFolder(java.nio.file.Path folder) {
        try {
            java.nio.file.Files.createDirectories(folder);
        } catch (java.io.IOException e) {
            System.err.println("Mirror121: the mods' world folder can't be made: " + e);
        }
        var at = Worldgen121.storage();
        ((dev.horizonlab.platform121.mixin.LevelStorageAccessAccess) at).horizon$setLevelDirectory(
                new net.minecraft.world.level.storage.LevelStorageSource.LevelDirectory(folder));
        // The paths it worked out before were another world's.
        for (var field : net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class.getDeclaredFields()) {
            if (field.getType() != Map.class) continue;
            if (unsafe().getObject(at, unsafe().objectFieldOffset(field)) instanceof Map<?, ?> known) known.clear();
        }
    }

    /** Vanilla's entities live here too, with no Horizon to have them. */
    private static boolean gameTesting;

    /** ServerLevel.addPlayer: a player of a mod's own making (a test's), not one of Horizon's. */
    public static void playerAdded(ServerLevel level, net.minecraft.server.level.ServerPlayer player) {
        synchronized (PRESENT) {
            var here = new java.util.ArrayList<>(PRESENT.getOrDefault(level, List.of()));
            here.add(player);
            PRESENT.put(level, here);
        }
        if (gameTesting) Entities121.add(level, player);
    }

    /** The mods' game tests, in the standalone mirror (GameTests121). */
    public static Object[] gameTests(String only) {
        standalone = true;
        gameTesting = true;
        begin0();
        try {
            return new Object[] {String.join("\n", GameTests121.run(only))};
        } finally {
            finish();
        }
    }

    /** A tick of the standalone mirror's level: its due blocks, its block entities, its entities. */
    static void standaloneTick(ServerLevel level) {
        long time = level.getGameTime() + 1;
        if (level.getLevelData() instanceof net.minecraft.world.level.storage.ServerLevelData data) data.setGameTime(time);
        placedReady();
        runDueTicks(level, time);
        for (var entry : new HashMap<>(ENTITIES.getOrDefault(level, Map.of())).entrySet()) {
            BlockPos pos = BlockPos.of(entry.getKey());
            BlockState state = blockState(level, pos);
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block)) continue;
            @SuppressWarnings({"rawtypes", "unchecked"})
            net.minecraft.world.level.block.entity.BlockEntityTicker ticker = block.getTicker(level, state, entry.getValue().getType());
            if (ticker != null) ticker.tick(level, pos, state, entry.getValue());
        }
        Entities121.tick(level);
    }

    /** ServerLevel.isHandlingTick: in its tick, which a listener of the tick's start asks. */
    private static void ticking(ServerLevel level, boolean now) {
        ((dev.horizonlab.platform121.mixin.ServerLevelAccess) level).horizon$setHandlingTick(now);
    }

    /** The mods' client half runs `then` as `player`'s game, in their level. */
    static void onClient(net.minecraft.server.level.ServerPlayer player, String what,
            java.util.function.Consumer<net.minecraft.client.Minecraft> then) {
        Client121.started();
        var client = Screens121.minecraft();
        boolean half = clientHalf;
        Screens121.clientFor(player);
        half(true);
        try {
            ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setPlayer(clientPlayerLike(player, client.player));
            Client121.inLevel(player, () -> {
                Client121.put(client.player, net.minecraft.world.entity.Entity.class, Level.class, client.level);
                Server121.fire(what, () -> then.accept(client));
                return null;
            });
        } finally {
            half(half);
            Screens121.clientFor(null);
        }
    }

    /** A player of Horizon's left: the mods hear it, and who comes back joins again. */
    public static Object[] playerLeft(String uuid) {
        var id = java.util.UUID.fromString(uuid);
        var player = PLAYERS.get(id);
        if (player == null) return new Object[] {"false"};
        begin0();
        try {
            if (!JOINING.remove(player)) {
                onClient(player, "client leave", Loader121.get()::clientLeft);
                Server121.fire("player leave", () -> Loader121.get().playerLeft(Server121.server(), player));
            }
            // Kept for when they come back, and for the next save.
            try {
                var tag = PlayerNotes121.of(player);
                if (tag != null && !tag.isEmpty()) SAVED_PLAYERS.put(uuid, tag.toString());
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: " + uuid + "'s mod data wasn't kept: " + e);
            }
            PLAYERS.remove(id);
            Server121.server().getPlayerList().getPlayers().remove(player);
            if (PLAYERS.isEmpty()) Client121.outOfLevel();
            return new Object[] {"true"};
        } finally {
            finish();
        }
    }

    /** A payload for the mods' client half (Loader121.clientReceive): whether a receiver took it. */
    public static Object[] clientPacket(String uuid, String channel, byte[] body) {
        begin0();
        Client121.started();
        try {
            var receiver = PLAYERS.get(java.util.UUID.fromString(uuid));
            Screens121.clientFor(receiver);
            if (receiver == null) return new Object[] {String.valueOf(Loader121.get().clientReceive(channel, body))};
            // The client's own player, as the mirror's has it, in the client's level: what a receiver works on.
            var client = Screens121.minecraft();
            ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setPlayer(
                    clientPlayerLike(receiver, client.player));
            boolean half = clientHalf;
            half(true);
            var screenBefore = client.screen;
            var real = Loader121.get().loadedClient();
            var shown = Screens121.shown(receiver);
            client.screen = shown;
            if (real != null) real.screen = shown;
            try {
                return new Object[] {String.valueOf(Client121.<Boolean>inLevel(receiver, () -> {
                    Client121.put(client.player, net.minecraft.world.entity.Entity.class, Level.class, client.level);
                    boolean taken;
                    Client121.receiving = true;
                    try {
                        taken = Loader121.get().clientReceive(channel, body);
                    } finally {
                        Client121.receiving = false;
                    }
                    if (!taken) Dropped121.note(Dropped121.Kind.LOST, "packet to the client " + channel, "no receiver on the client half");
                    return taken;
                }))};
            } finally {
                client.screen = screenBefore;
                if (real != null) real.screen = screenBefore;
                half(half);
            }
        } catch (RuntimeException | LinkageError e) {
            System.out.println("Mirror121: a client receiver of " + channel + " failed: " + e);
            return new Object[] {"false"};
        } finally {
            Screens121.clientFor(null);
            finish();
        }
    }

    /** The mods' placed features, which Horizon's generator asks this side to place. */
    public static Object[] modFeatures() {
        return new Object[] {Worldgen121.modFeatures()};
    }

    /** A mod's placed feature in the chunks Horizon is decorating (Worldgen121.place). */
    public static Object[] placeFeature(String dimension, String feature, long worldSeed, int chunkX, int chunkZ,
            int index, int step, int x, int y, int z, long region, int call, int[] changed) {
        begin0();
        var level = level(dimension);
        Sections usual = SECTIONS.get(level);
        if (region != 0) {
            SECTIONS.put(level, land(region, call, changed));
            if (LAND_CHECK) checkLand(level, feature);
        }
        try {
            boolean placed = Worldgen121.place(level(dimension), feature, worldSeed, chunkX, chunkZ, index, step,
                    new BlockPos(x, y, z));
            return new Object[] {String.valueOf(placed)};
        } finally {
            finish();
            if (region != 0) {
                if (usual == null) SECTIONS.remove(level);
                else SECTIONS.put(level, usual);
            }
        }
    }

    /** What was read of the regions being decorated, by their numbers: the next feature in one reads much of the same. */
    private static final java.util.LinkedHashMap<Long, Sections> LANDS = new java.util.LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Sections> eldest) {
            // (As many are decorated at once as Horizon has threads for it.)
            return size() > 24;
        }
    };

    /** Region `region` as known for its placement `call`: without the sections `changed` since they were read (x, y, z, and after which placement). */
    private static Sections land(long region, int call, int[] changed) {
        var land = LANDS.computeIfAbsent(region, k -> new Sections());
        land.land = call;
        land.asked = true;
        land.cubes.clear();
        land.loaded.clear();
        land.same.clear();
        land.sent.clear();
        land.last = Long.MIN_VALUE;
        land.lastStates = null;
        land.columns = null;
        for (int i = 0; i + 3 < changed.length; i += 4) {
            long key = BlockPos.asLong(changed[i], changed[i + 1], changed[i + 2]);
            if (land.readAt.containsKey(key) && land.readAt.get(key) <= changed[i + 3]) {
                land.readAt.remove(key);
                land.whole.remove(key);
                land.foreign.remove(key);
            }
            var heights = land.heights.get(net.minecraft.world.level.ChunkPos.asLong(changed[i], changed[i + 2]));
            if (heights != null && heights.land <= changed[i + 3]) heights.forget();
        }
        return land;
    }

    /** For a check (`HORIZON_LAND_CHECK=1`): what is kept of the region is asked again, and any of it that is old is said. */
    private static final boolean LAND_CHECK = "1".equals(System.getenv("HORIZON_LAND_CHECK"));
    private static long landRight, landOld;

    private static void checkLand(Level level, String feature) {
        var land = SECTIONS.get(level);
        for (var kept : land.whole.entrySet()) {
            int x = BlockPos.getX(kept.getKey()), y = BlockPos.getY(kept.getKey()), z = BlockPos.getZ(kept.getKey());
            var now = sectionOf(call.apply("section", new Object[] {dimension(level), x << 4, y << 4, z << 4}));
            tell(java.util.Arrays.equals(now, kept.getValue()), feature, "section " + x + " " + y + " " + z);
        }
        for (var kept : land.heights.entrySet()) {
            int x = net.minecraft.world.level.ChunkPos.getX(kept.getKey()), z = net.minecraft.world.level.ChunkPos.getZ(kept.getKey());
            for (var type : net.minecraft.world.level.levelgen.Heightmap.Types.values()) {
                int[] of = kept.getValue().of[type.ordinal()];
                if (of == null) continue;
                Object[] now = call.apply("heights", new Object[] {dimension(level), type.name(), x, z});
                tell(now.length > 0 && now[0] instanceof int[] all && java.util.Arrays.equals(all, of), feature, type + " of " + x + " " + z);
            }
        }
    }

    private static void tell(boolean right, String feature, String what) {
        if (right) landRight++;
        else landOld++;
        if (!right && landOld <= 20 || (landRight + landOld) % 100_000 == 0) {
            System.out.println("Mirror121: land kept: " + landRight + " right, " + landOld + " old" + (right ? "" : ": " + what + " at " + feature));
        }
    }

    public static Object[] modStructureTypes() {
        return new Object[] {Worldgen121.modStructureTypes()};
    }

    public static Object[] modPlacementTypes() {
        return new Object[] {Worldgen121.modPlacementTypes()};
    }

    /**
     * Whether a block of the mods' lasts on `ground` with nothing else around it (canSurvive), by state strings: what
     * Horizon's generator asks before it places a plant. True where its code can't say.
     */
    public static synchronized Object[] lastsOn(String plant, String ground) {
        begin0();
        var level = level("minecraft:overworld");
        var pos = new BlockPos(8, 200, 8);
        var read = READS.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        for (var at : BlockPos.betweenClosed(pos.offset(-2, -2, -2), pos.offset(2, 2, 2))) {
            read.put(at.asLong(), at.getY() < pos.getY() ? state(ground) : Blocks.AIR.defaultBlockState());
        }
        try {
            return new Object[] {String.valueOf(state(plant).canSurvive(level, pos))};
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add("lastsOn " + BuiltInRegistries.BLOCK.getKey(state(plant).getBlock()))) Server121.failed("where " + plant + " lasts (" + ground + ")", e);
            return new Object[] {"true"};
        } finally {
            unsure();
            READS.clear();
        }
    }

    public static Object[] placementChunk(String set, long seed, int chunkX, int chunkZ) {
        return new Object[] {String.valueOf(Worldgen121.placementChunk(set, seed, chunkX, chunkZ))};
    }

    /** A mod's structure's start in a chunk: {handle, position, piece boxes}. */
    public static Object[] structureStart(String dimension, String id, long seed, int chunkX, int chunkZ) {
        begin0();
        try {
            return Worldgen121.structureStart(level(dimension), id, seed, chunkX, chunkZ);
        } finally {
            looked();
        }
    }

    public static Object[] structurePlace(String dimension, long handle, long seed, int chunkX, int chunkZ,
            int index, int step) {
        begin0();
        try {
            return new Object[] {String.valueOf(Worldgen121.structurePlace(level(dimension), handle, seed, chunkX,
                    chunkZ, index, step))};
        } finally {
            finish();
        }
    }

    public static Object[] structureForget(long handle) {
        Worldgen121.structureForget(handle);
        return new Object[0];
    }

    /** The open world's data packs, by their paths: their recipes are the mods' machines' too (WorldPacks121). */
    public static Object[] worldPacks(String paths) {
        begin0();
        try {
            return new Object[] {WorldPacks121.open(paths)};
        } finally {
            looked();
        }
    }

    /** The mods with a settings screen (Config121): {id: name} as JSON. */
    public static Object[] configMods() {
        begin0();
        try {
            return new Object[] {Config121.mods()};
        } finally {
            looked();
        }
    }

    /** The mods' recipes of their own types, as JSON (Recipes121). */
    public static Object[] modRecipes() {
        begin0();
        try {
            return new Object[] {Recipes121.list()};
        } finally {
            looked();
        }
    }

    /** The players a mod opened a screen for (a payload's, a key's) since the last call. */
    public static Object[] openedScreens() {
        return new Object[] {String.join(",", Screens121.takeOpened())};
    }

    /** The mods' biome modifications as data (Worldgen121.biomeChanges). */
    /** The mods' TerraBlender regions and surfaces, as JSON (Regions121). */
    public static Object[] biomeRegions() {
        return new Object[] {Regions121.all(Server121.registries())};
    }

    public static Object[] biomeChanges() {
        return new Object[] {Worldgen121.biomeChanges()};
    }

    /** The mods' item tints (Tints121.items) as JSON. */
    public static Object[] itemTints() {
        return new Object[] {Tints121.items()};
    }

    /**
     * One frame of the screen of the menu a player has open, as Horizon's screen operations (JSON),
     * the window `width` by `height` and the mouse at (`mouseX`, `mouseY`). The player's 36 main
     * slots are Horizon's as they are now ({@code [[id, count, damage] | null, ...]}), and the
     * player stands where Horizon has them (a menu asks that to stay open). "" when no screen is
     * open (no menu, or its mod registered no screen).
     */
    public static Object[] screenFrame(String uuid, String inventory, double x, double y, double z,
            int width, int height, int mouseX, int mouseY) {
        var player = PLAYERS.get(java.util.UUID.fromString(uuid));
        if (player == null) return new Object[] {""};
        begin0();
        try {
            takeInventory(player, inventory);
            player.setPos(x, y, z);
            String frame = Screens121.frame(player, width, height, mouseX, mouseY);
            return new Object[] {frame == null ? "" : frame};
        } finally {
            looked();
        }
    }

    /** What the mods draw beside Horizon's own inventory ({@link Overlay121}), as {@link #screenFrame} has a screen. */
    public static Object[] overlayFrame(String uuid, String inventory, double x, double y, double z, int width, int height, int mouseX, int mouseY, int left, int top, int wide, int high) {
        Overlay121.panel(left, top, wide, high);
        Overlay121.asked = true;
        try {
            return screenFrame(uuid, inventory, x, y, z, width, height, mouseX, mouseY);
        } finally {
            Overlay121.asked = false;
        }
    }

    /** An input for them, as {@link #screenInput} has a screen's. */
    public static Object[] overlayInput(String uuid, String inventory, String input) {
        Overlay121.asked = true;
        try {
            return screenInput(uuid, inventory, input);
        } finally {
            Overlay121.asked = false;
        }
    }

    /**
     * One input of a player on their open screen (Screens121.input). Answers whether the screen is
     * still open, and the inventory slots the input changed as JSON ({@code {"<slot>": "<item
     * SNBT>"}}, an empty string for a slot emptied).
     */
    public static Object[] screenInput(String uuid, String inventory, String input) {
        var player = PLAYERS.get(java.util.UUID.fromString(uuid));
        if (player == null) return new Object[] {false, "{}"};
        begin0();
        String[] given = takeInventory(player, inventory);
        String[] craft = takeCraft(player, input);
        boolean open;
        boolean menu = player.containerMenu != player.inventoryMenu;
        var sent = new java.util.ArrayList<Object[]>();
        synchronized (Mirror121.class) {
            sentByScreen = sent;
        }
        try {
            open = Client121.inLevel(player, () -> Screens121.input(player, input));
        } finally {
            synchronized (Mirror121.class) {
                sentByScreen = null;
            }
        }
        try {
            for (Object[] packet : sent) {
                String channel = (String) packet[1];
                if (!Screens121.laidOut(player, () -> Loader121.get().receive(player, channel, (byte[]) packet[2]))) {
                    emit("serverPacket", packet);
                }
            }
            // The server half ended it with what it was told (a waystone chosen: the player is gone).
            if (open && menu && player.containerMenu == player.inventoryMenu) {
                Screens121.close(player);
                open = false;
            }
        } finally {
            finish();
        }
        var changed = changed(player, given);
        craftChanged(player, craft, changed);
        return new Object[] {open, changed.toString()};
    }

    /**
     * The player's own crafting grid with an input (a recipe viewer moves a recipe's items there): `craft` is Horizon's four
     * slots, put into the menu's; null when the input has none. The keys as given, for {@link #craftChanged}.
     */
    private static String[] takeCraft(net.minecraft.server.level.ServerPlayer player, String input) {
        var o = com.google.gson.JsonParser.parseString(input).getAsJsonObject();
        if (!o.has("craft") || player.containerMenu != player.inventoryMenu) return null;
        var slots = o.getAsJsonArray("craft");
        String[] given = new String[4];
        for (int i = 0; i < 4; i++) {
            var stack = i < slots.size() ? stackOf(slots.get(i)) : net.minecraft.world.item.ItemStack.EMPTY;
            given[i] = key(stack);
            var slot = player.inventoryMenu.getSlot(1 + i);
            if (!key(slot.getItem()).equals(given[i])) slot.set(stack);
        }
        return given;
    }

    /** What changed there since, among the changed slots as 100 to 103. */
    private static void craftChanged(net.minecraft.server.level.ServerPlayer player, String[] given, com.google.gson.JsonObject changed) {
        if (given == null) return;
        for (int i = 0; i < given.length; i++) {
            var now = player.inventoryMenu.getSlot(1 + i).getItem();
            if (!key(now).equals(given[i])) changed.addProperty(Integer.toString(100 + i), written(now));
        }
    }

    /** Horizon's inventory onto the player: each slot's key as given, to tell which changed. */
    /** The stack a screen opened from the hand works on, per player, while that screen is open. */
    private static final java.util.Map<net.minecraft.server.level.ServerPlayer, net.minecraft.world.item.ItemStack> HELD_OPEN =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** A slot as Horizon tells it: {@code [item, count, damage, whole stack's SNBT if it has components]}, or null. */
    static net.minecraft.world.item.ItemStack stackOf(com.google.gson.JsonElement slot) {
        if (slot == null || !slot.isJsonArray()) return net.minecraft.world.item.ItemStack.EMPTY;
        var a = slot.getAsJsonArray();
        // The whole stack when Horizon gave it (one with components: a backpack's contents).
        String id = old(a.get(0).getAsString());
        var known = ResourceLocation.tryParse(id);
        // An item this game lacks (another runtime's, a 26.3 mod's) is carried as paper
        // holding it, so it can go into a backpack and come back out as itself.
        var stack = a.size() > 3 ? stackOf(a.get(3).getAsString(), a.get(1).getAsInt())
                : known == null || !BuiltInRegistries.ITEM.containsKey(known)
                        ? stackOf("{id:\"" + id.replace("\"", "") + "\",count:" + a.get(1).getAsInt() + "}", a.get(1).getAsInt())
                        : new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(known), a.get(1).getAsInt());
        if (a.size() <= 3 && a.get(2).getAsInt() > 0) stack.setDamageValue(a.get(2).getAsInt());
        return stack;
    }

    private static String[] takeInventory(net.minecraft.server.level.ServerPlayer player, String json) {
        var items = player.getInventory().items;
        var slots = com.google.gson.JsonParser.parseString(json == null || json.isEmpty() ? "[]" : json).getAsJsonArray();
        String[] given = new String[Math.min(slots.size(), items.size())];
        var made = new net.minecraft.world.item.ItemStack[given.length];
        for (int i = 0; i < given.length; i++) {
            var slot = slots.get(i);
            var stack = stackOf(slot);
            given[i] = key(stack);
            made[i] = stack;
        }
        // A backpack opened from the hand: the slot holding its item keeps the object its screen
        // changes (Horizon's copy of it may read a little differently), so its changes are seen.
        var open = HELD_OPEN.get(player);
        if (open != null && player.containerMenu == player.inventoryMenu) {
            HELD_OPEN.remove(player);
            open = null;
        }
        if (open != null && !open.isEmpty()) {
            int at = -1;
            for (int i = 0; i < given.length; i++) {
                if (items.get(i) == open && made[i].is(open.getItem())) { at = i; break; }
            }
            if (at < 0) {
                for (int i = 0; i < given.length; i++) {
                    if (made[i].is(open.getItem()) && made[i].getCount() == open.getCount()) { at = i; break; }
                }
            }
            if (at >= 0) {
                made[at] = open;
                given[at] = key(open);
            }
        }
        // A slot whose stack is the same as given keeps its own object; one that isn't takes a
        // like stack from another slot before a new one: a backpack opened from the hand lives on
        // in the object its screen holds, which the hand's slot here may not have been (the
        // runtime's selected slot isn't Horizon's), and its contents change in that object.
        var before = new java.util.ArrayList<net.minecraft.world.item.ItemStack>(items);
        var used = new boolean[before.size()];
        var placed = new boolean[given.length];
        for (int i = 0; i < given.length; i++) {
            if (key(before.get(i)).equals(given[i])) {
                used[i] = true;
                placed[i] = true;
            }
        }
        for (int i = 0; i < given.length; i++) {
            if (placed[i]) continue;
            net.minecraft.world.item.ItemStack stack = made[i];
            if (!given[i].isEmpty()) {
                for (int j = 0; j < before.size(); j++) {
                    if (!used[j] && key(before.get(j)).equals(given[i])) {
                        used[j] = true;
                        stack = before.get(j);
                        break;
                    }
                }
            }
            items.set(i, stack);
        }
        return given;
    }

    /** A stack as Horizon tells one apart: its item, count and damage, and its components. */
    private static String key(net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty()) return "";
        String plain = BuiltInRegistries.ITEM.getKey(stack.getItem()) + "," + stack.getCount() + "," + stack.getDamageValue();
        if (stack.getComponentsPatch().isEmpty()) return plain;
        // As it is saved: a mod's component may print as its name alone, and change inside (a backpack's
        // contents, whose stacks shrink in place as they are taken out).
        try {
            return plain + "," + stack.save(Registries121.provider());
        } catch (RuntimeException e) {
            return plain + "," + stack.getComponentsPatch();
        }
    }

    /**
     * A stack Horizon gave: an item's id, or the whole stack as SNBT ({@code {id, count,
     * components}}) when it has components, read with the game's own codec; its item alone
     * when the components don't read.
     */
    static net.minecraft.world.item.ItemStack stackOf(String item, int count) {
        if (item == null || item.isEmpty()) return net.minecraft.world.item.ItemStack.EMPTY;
        if (!item.startsWith("{")) {
            return new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(old(item))), count);
        }
        net.minecraft.nbt.CompoundTag tag;
        try {
            tag = Foreign121.in(net.minecraft.nbt.TagParser.parseTag(item));
        } catch (Exception e) {
            System.err.println("Mirror121: a stack Horizon gave didn't read: " + e);
            return net.minecraft.world.item.ItemStack.EMPTY;
        }
        var parsed = net.minecraft.world.item.ItemStack.parse(Registries121.provider(), tag);
        if (parsed.isPresent()) {
            var stack = parsed.get();
            stack.setCount(count);
            return stack;
        }
        // Another runtime's item (a stand-in here) with components this game lacks: carried
        // whole, so it comes back to Horizon as it went.
        var carried = Foreign121.carried(tag);
        if (!carried.isEmpty()) {
            carried.setCount(Math.min(count, carried.getMaxStackSize()));
            return carried;
        }
        System.err.println("Mirror121: a stack's components didn't read, its item alone: " + item);
        return new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(tag.getString("id"))), count);
    }

    /**
     * A click in the menu the player has open (vanilla's {@code AbstractContainerMenu.clicked}:
     * pick up, quick move, swap...). {@code type} is the ClickType's ordinal. What changed in
     * block entities goes back as every call's does. Answers the menu's slots as
     * {@code "<id>x<count>"}, comma separated, empty for none; "" when the player has no menu.
     */
    public static Object[] menuClick(String uuid, int slot, int button, int type) {
        var player = PLAYERS.get(java.util.UUID.fromString(uuid));
        if (player == null || player.containerMenu == player.inventoryMenu) return new Object[] {""};
        begin0();
        player.containerMenu.clicked(slot, button, net.minecraft.world.inventory.ClickType.values()[type], player);
        player.containerMenu.broadcastChanges();
        finish();
        var out = new java.util.StringJoiner(",");
        for (var s : player.containerMenu.slots) {
            var stack = s.getItem();
            out.add(stack.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(stack.getItem()) + "x" + stack.getCount());
        }
        return new Object[] {out.toString()};
    }

    /**
     * The time of day and the weather, which the mods ask of a level (whether one can sleep, burns in the sun, grows in the rain):
     * {@code weather} 1 for rain, 2 for thunder with it. How dark it is follows from them, as a level's tick has it.
     */
    private static void sky(java.util.Collection<ServerLevel> levels, long dayTime, int weather) {
        boolean rain = (weather & 1) != 0, thunder = (weather & 2) != 0;
        var data = Server121.worldData;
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
     * One server tick: Fabric's tick events, as the game's own loop fires them (start and end of
     * the server's tick, and of each level's), for mods that count ticks or run per-tick work.
     */
    public static Object[] serverTick(long gameTime, long dayTime, int weather) {
        begin0();
        long began = System.nanoTime();
        var server = Server121.server();
        Server121.worldData.setGameTime(gameTime);
        sky(SERVER_LEVELS.values(), dayTime, weather);
        up();
        var loader = Loader121.get();
        loader.serverTickStart(server);
        for (var level : new java.util.ArrayList<>(SERVER_LEVELS.values())) {
            ticking(level, true);
            loader.levelTickStart(level);
            runDueTicks(level, gameTime);
            BlockEvents121.run(level);
            ticking(level, false);
            loader.levelTickEnd(level);
        }
        Server121.tickables();
        loader.serverTickEnd(server);
        // An item's cooldown (a mod's between two uses) runs out by the player's tick, which is Horizon's.
        // So is their age, which mods count by (Carry On takes no second click in a tick: at one age for ever it took none).
        for (var player : PLAYERS.values()) {
            player.getCooldowns().tick();
            player.tickCount++;
        }
        // Their open menus as ServerPlayer.tick has it: what changed in them meanwhile is told (AE2's list of a network).
        for (var player : List.copyOf(PLAYERS.values())) {
            var menu = player.containerMenu;
            if (menu == null || menu == player.inventoryMenu) continue;
            try {
                menu.broadcastChanges();
            } catch (RuntimeException | LinkageError e) {
                if (MENU_FAILED.add(menu.getClass())) System.err.println("Mirror121: " + menu.getClass().getName() + " failed as it ticked: " + e);
            }
        }
        // The players with a key down or a click waiting: a client tick each (the mods' keys).
        Keys121.tick(new java.util.HashMap<>(PLAYERS));
        finish();
        Server121.ticked(System.nanoTime() - began);
        return new Object[] {String.valueOf(SERVER_LEVELS.size())};
    }

    /**
     * The block and fluid ticks the mods' code asked for ({@code scheduleTick}) that are due: run as
     * the server level runs its own each tick, on Horizon's blocks.
     */
    private static void runDueTicks(ServerLevel level, long gameTime) {
        level.getBlockTicks().tick(gameTime, 65536, (pos, block) -> {
            BlockState state = blockState(level, pos);
            if (state.is(block) && !TICK_FAILED.contains("block:" + BuiltInRegistries.BLOCK.getKey(block))) {
                try {
                    state.tick(level, pos, level.random);
                } catch (RuntimeException | LinkageError e) {
                    if (TICK_FAILED.add("block:" + BuiltInRegistries.BLOCK.getKey(block)))
                        System.err.println("Mirror121: the scheduled tick of " + BuiltInRegistries.BLOCK.getKey(block) + " failed, and is left out from now on: " + e);
                }
            }
        });
        level.getFluidTicks().tick(gameTime, 65536, (pos, fluid) -> {
            var state = blockState(level, pos).getFluidState();
            if (state.is(fluid)) {
                try {
                    state.tick(level, pos);
                } catch (RuntimeException | LinkageError e) {
                    System.err.println("Mirror121: the scheduled tick of fluid " + BuiltInRegistries.FLUID.getKey(fluid) + " failed: " + e);
                }
            }
        });
    }

    private static final Set<String> TICK_FAILED = new HashSet<>();
    private static final Set<Class<?>> MENU_FAILED = new HashSet<>();

    /**
     * One tick of the block entities at {@code positions} (x, y, z each): each is loaded from
     * Horizon as a chunk would load it, its block's own ticker run once, and what changed goes back
     * when the call ends. A type whose tick throws is said once and left out from then on, so one
     * mod's bad tick doesn't stop the rest. How many were ticked.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    /**
     * A Horizon hopper (or dropper) pushes one item of {@code stacks} (its slots, in order, as
     * {@code [[id, count, damage(, snbt)] | null, ...]}) into the mod's block at (x, y, z)
     * through {@code face}: the slot whose item went in, -1 when none fit, -2 when the block holds
     * no items there. The block entity's change goes back as every call's does.
     */
    public static Object[] hopperInsert(String dimension, int x, int y, int z, int face, String stacks) {
        begin0();
        try {
            return new Object[] {Loader121.get().hopperInsert(level(dimension), new BlockPos(x, y, z), face, stacks(stacks))};
        } catch (RuntimeException | LinkageError e) {
            hopperFailed(x, y, z, e);
            return new Object[] {Hoppers121.NO_STORAGE};
        } finally {
            finish();
        }
    }

    /**
     * A Horizon hopper pulls one item out of the mod's block at (x, y, z) through {@code face}:
     * the first it offers that the hopper has room for. A code (0 moved, -1 nothing, -2 no
     * storage) and the item as SNBT.
     */
    public static Object[] hopperExtract(String dimension, int x, int y, int z, int face, boolean anyRoom, String partial) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var one = Loader121.get().hopperExtract(level, new BlockPos(x, y, z), face, anyRoom, stacks(partial));
            if (one == null) return new Object[] {Hoppers121.NO_STORAGE, ""};
            if (one.isEmpty()) return new Object[] {Hoppers121.NOTHING, ""};
            return new Object[] {0, Foreign121.out((net.minecraft.nbt.CompoundTag) one.save(level.registryAccess()))};
        } catch (RuntimeException | LinkageError e) {
            hopperFailed(x, y, z, e);
            return new Object[] {Hoppers121.NO_STORAGE, ""};
        } finally {
            finish();
        }
    }

    private static final java.util.Set<String> HOPPER_FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** A block whose storage threw: said once per position; to Horizon it holds no items. */
    private static void hopperFailed(int x, int y, int z, Throwable e) {
        if (HOPPER_FAILED.add(x + " " + y + " " + z)) {
            System.err.println("Mirror121: a hopper at the block at " + x + " " + y + " " + z + " could not move items: " + e);
        }
    }

    /** Stacks as Horizon gives a hopper's: an empty one for each null. */
    private static java.util.List<net.minecraft.world.item.ItemStack> stacks(String json) {
        var out = new java.util.ArrayList<net.minecraft.world.item.ItemStack>();
        var slots = com.google.gson.JsonParser.parseString(json == null || json.isEmpty() ? "[]" : json).getAsJsonArray();
        for (var slot : slots) {
            if (slot != null && slot.isJsonArray()) {
                var a = slot.getAsJsonArray();
                var stack = stackOf(a.size() > 3 ? a.get(3).getAsString() : a.get(0).getAsString(), a.get(1).getAsInt());
                if (a.size() <= 3 && a.get(2).getAsInt() > 0) stack.setDamageValue(a.get(2).getAsInt());
                out.add(stack);
            } else {
                out.add(net.minecraft.world.item.ItemStack.EMPTY);
            }
        }
        return out;
    }

    /**
     * A mob Horizon runs died at (x, y, z) (its type {@code type}; {@code damage} its damage
     * type; {@code player} the killer's UUID and {@code name}, empty for none, holding
     * {@code weapon}): the mods hear it (NeoForge's LivingDeathEvent then LivingDropsEvent,
     * Fabric's death events) and say what it drops of {@code drops} (SNBT each), which they may
     * add to or take from. A death a mod cancelled answers its drops untouched.
     */
    public static Object[] mobDied(String dimension, String type, double x, double y, double z, String damage,
            String player, String name, String weapon, String[] drops) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var kind = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse(type));
            if (!(kind.create(level) instanceof net.minecraft.world.entity.LivingEntity mob)) return new Object[] {drops};
            mob.setPos(x, y, z);
            net.minecraft.server.level.ServerPlayer killer = player.isEmpty() ? null : player(player, name, level);
            if (killer != null && !weapon.isEmpty()) {
                killer.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stackOf(weapon, 1));
            }
            var source = killer != null ? level.damageSources().playerAttack(killer) : damageSource(level, damage);
            if (Loader121.get().livingDeath(mob, source)) return new Object[] {drops};
            var entities = new java.util.ArrayList<net.minecraft.world.entity.item.ItemEntity>();
            for (String drop : drops) {
                var stack = stackOf(drop, 1);
                if (drop.startsWith("{")) {
                    try {
                        stack.setCount(net.minecraft.nbt.TagParser.parseTag(drop).getInt("count"));
                    } catch (Exception e) {
                        // keeps 1
                    }
                }
                if (!stack.isEmpty()) entities.add(new net.minecraft.world.entity.item.ItemEntity(level, x, y, z, stack));
            }
            var left = Loader121.get().livingDrops(mob, source, entities, killer != null);
            if (left == null) return new Object[] {new String[0]};
            var out = new java.util.ArrayList<String>();
            for (var item : left) {
                if (!item.getItem().isEmpty()) out.add(Foreign121.out((net.minecraft.nbt.CompoundTag) item.getItem().save(level.registryAccess())));
            }
            return new Object[] {out.toArray(new String[0])};
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add("mobDied " + type)) System.err.println("Mirror121: the death of a " + type + " failed: " + e);
            return new Object[] {drops};
        } finally {
            finish();
        }
    }

    /** A damage type's source with no entity behind it; generic for one the level lacks. */
    static net.minecraft.world.damagesource.DamageSource damageSource(ServerLevel level, String damage) {
        try {
            var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DAMAGE_TYPE,
                    ResourceLocation.parse(damage));
            return new net.minecraft.world.damagesource.DamageSource(level.registryAccess()
                    .registryOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE).getHolderOrThrow(key));
        } catch (RuntimeException e) {
            return level.damageSources().generic();
        }
    }

    /**
     * A player's take of a result Horizon made: {@code kind} "crafted" (a crafting grid's,
     * {@code grid} its cells as SNBT or empty, row by row) or "smelted" (a furnace's), or a
     * ground item "picked" up at (x, y, z). The mods hear it (NeoForge's ItemCraftedEvent,
     * ItemSmeltedEvent, ItemEntityPickupEvent.Post); what they did goes back as every call's.
     */
    public static Object[] playerTook(String dimension, String kind, String player, String name, String stack,
            double x, double y, double z, String[] grid) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var who = player(player, name, level);
            var taken = stackOf(stack, 1);
            if (stack.startsWith("{")) {
                try {
                    taken.setCount(net.minecraft.nbt.TagParser.parseTag(stack).getInt("count"));
                } catch (Exception e) {
                    // keeps 1
                }
            }
            switch (kind) {
                case "crafted" -> {
                    var cells = new net.minecraft.world.SimpleContainer(Math.max(grid.length, 1));
                    for (int i = 0; i < grid.length; i++) {
                        if (!grid[i].isEmpty()) cells.setItem(i, stackOf(grid[i], 1));
                    }
                    Loader121.get().itemCrafted(who, taken, cells);
                }
                case "smelted" -> Loader121.get().itemSmelted(who, taken);
                case "picked" -> Loader121.get().itemPickedUp(who,
                        new net.minecraft.world.entity.item.ItemEntity(level, x, y, z, taken.copy()), taken);
                default -> {}
            }
            return new Object[] {"ok"};
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add(kind)) System.err.println("Mirror121: a player's " + kind + " take failed: " + e);
            return new Object[] {"ok"};
        } finally {
            finish();
        }
    }

    /** A player tames an animal Horizon runs (NeoForge's AnimalTameEvent): true when a mod cancelled it. */
    public static Object[] animalTamed(String dimension, String type, double x, double y, double z, String player, String name) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var kind = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse(type));
            if (!(kind.create(level) instanceof net.minecraft.world.entity.animal.Animal animal)) return new Object[] {false};
            animal.setPos(x, y, z);
            return new Object[] {Loader121.get().animalTame(animal, player(player, name, level))};
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add("tame " + type)) System.err.println("Mirror121: taming a " + type + " failed: " + e);
            return new Object[] {false};
        } finally {
            finish();
        }
    }

    /**
     * Horizon replaced a mod's block at a position by another (a piston's head, a fluid that
     * washed it away, a block Horizon set): its own going runs ({@code onRemove}: a container
     * drops what it holds), with the block entity the mirror last kept there. True when it ran.
     */
    public static Object[] removed(String dimension, int x, int y, int z, String oldState, String newState, String entity) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            BlockPos pos = new BlockPos(x, y, z);
            BlockState old = state(oldState), now = state(newState);
            long k = key(pos);
            seen(level, pos, old);
            // The mirror's own, which the mod's other blocks know, unless Horizon's copy held something
            // else when the block went (a hopper of its took from it): then that is what it holds.
            BlockEntity live = KEPT.getOrDefault(level, Map.of()).get(k);
            BlockEntity kept = entity.isEmpty() ? null : kept(level, k, pos, entity);
            if (kept == null && !entity.isEmpty()) {
                kept = load(level, pos, entity);
                if (kept != null && live != null) going(live);
            }
            if (kept == null) kept = live;
            if (kept != null) {
                unsure();
                ENTITIES.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).put(k, kept);
            }
            try {
                old.onRemove(level, pos, now, false);
            } catch (RuntimeException | LinkageError e) {
                if (EVENT_FAILED.add("removed " + old.getBlock())) System.err.println("Mirror121: " + old + " going failed: " + e);
            }
            seen(level, pos, now);
            var made = ENTITIES.get(level);
            unsure();
            if (made != null) made.remove(k);
            var keptHere = KEPT.get(level);
            if (keptHere != null) {
                var gone = keptHere.remove(k);
                if (gone != null) KEPT_TAG.remove(gone);
            }
            return new Object[] {kept != null};
        } finally {
            finish();
        }
    }

    /**
     * Horizon updated the neighbours of these positions (x, y, z each), and a mod's block is
     * among them: each mod's block beside one hears it as vanilla's neighbour updater tells it,
     * its shape updated for the side that changed ({@code updateShape}, replaced or broken when
     * its shape says so), then its {@code neighborChanged} (a mod's lamp lit by a lever flipped
     * beside it). How many heard.
     */
    public static Object[] neighbours(String dimension, int[] positions, int[] alone) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            int heard = 0;
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos source = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                BlockState from = level.getBlockState(source);
                changedAt(level, source);
                for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                    BlockPos at = source.relative(side);
                    BlockState state = level.getBlockState(at);
                    if ("minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) continue;
                    try {
                        BlockState shaped = state.updateShape(side.getOpposite(), from, level, at, source);
                        if (shaped != state) {
                            net.minecraft.world.level.block.Block.updateOrDestroy(state, shaped, level, at, 3);
                        }
                        level.getBlockState(at).handleNeighborChanged(level, at, from.getBlock(), source, false);
                        heard++;
                    } catch (RuntimeException | LinkageError e) {
                        if (EVENT_FAILED.add("neighbour " + state.getBlock()))
                            System.err.println("Mirror121: " + state + " failed hearing its neighbour: " + e);
                    }
                }
            }
            // One block that heard something by itself (a repeater's output), who from isn't said.
            for (int i = 0; i + 2 < alone.length; i += 3) {
                BlockPos at = new BlockPos(alone[i], alone[i + 1], alone[i + 2]);
                BlockState state = level.getBlockState(at);
                try {
                    state.handleNeighborChanged(level, at, Blocks.AIR, at, false);
                    heard++;
                } catch (RuntimeException | LinkageError e) {
                    if (EVENT_FAILED.add("neighbour " + state.getBlock()))
                        System.err.println("Mirror121: " + state + " failed hearing its neighbour: " + e);
                }
            }
            return new Object[] {heard};
        } finally {
            finish();
        }
    }

    /**
     * The redstone each block at {@code positions} gives toward each side, twelve numbers a
     * position: {@code getSignal} then {@code getDirectSignal}, for the sides in vanilla's order.
     * Only the mods' own blocks answer (a vanilla block's is Horizon's own).
     */
    public static Object[] blockSignals(String dimension, int[] positions) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            int count = positions.length / 3;
            int[] out = new int[count * 12];
            for (int i = 0; i < count; i++) {
                BlockPos pos = new BlockPos(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2]);
                try {
                    BlockState state = blockState(level, pos);
                    if (net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("minecraft")) continue;
                    for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                        int d = side.get3DDataValue();
                        out[i * 12 + d] = state.getSignal(level, pos, side);
                        out[i * 12 + 6 + d] = state.getDirectSignal(level, pos, side);
                    }
                } catch (RuntimeException | LinkageError e) {
                    if (EVENT_FAILED.add("signal " + pos)) System.err.println("Mirror121: the redstone at " + pos + " failed: " + e);
                }
            }
            return new Object[] {out};
        } finally {
            looked();
        }
    }

    /** A block's shapes where it stands, as last told; `outline` null: its state's own. */
    private record Shaped(int state, java.util.List<net.minecraft.world.phys.AABB> outline,
            java.util.List<net.minecraft.world.phys.AABB> solid) {}

    private static final Map<String, Map<BlockPos, Shaped>> SHAPED = new HashMap<>();

    /**
     * The blocks at `positions` whose shape differs from what was last told: {which (its index, how many boxes to
     * aim at, how many to walk into; -1 both: its state's own), the boxes (six numbers each)}. A mod's shape may
     * hang on its block entity or its neighbours, which no state says. `states`: Horizon's own number of each block's
     * state, which it keeps the answer for: told again once that is another.
     */
    public static Object[] blockShapes(String dimension, int[] positions, int[] states) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var told = SHAPED.computeIfAbsent(dimension, d -> new HashMap<>());
            var which = new java.util.ArrayList<Integer>();
            var boxes = new java.util.ArrayList<net.minecraft.world.phys.AABB>();
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                try {
                    BlockState state = blockState(level, pos);
                    var nowhere = net.minecraft.world.level.EmptyBlockGetter.INSTANCE;
                    var outline = state.getShape(level, pos).toAabbs();
                    var solid = state.getCollisionShape(level, pos).toAabbs();
                    boolean own;
                    try {
                        own = outline.equals(state.getShape(nowhere, BlockPos.ZERO).toAabbs())
                                && solid.equals(state.getCollisionShape(nowhere, BlockPos.ZERO).toAabbs());
                    } catch (RuntimeException | LinkageError e) {
                        own = false;
                    }
                    var now = own ? new Shaped(states[i / 3], null, null) : new Shaped(states[i / 3], outline, solid);
                    var before = told.put(pos, now);
                    if (now.equals(before) || before == null && own) continue;
                    which.add(i / 3);
                    which.add(own ? -1 : outline.size());
                    which.add(own ? -1 : solid.size());
                    if (own) continue;
                    boxes.addAll(outline);
                    boxes.addAll(solid);
                } catch (RuntimeException | LinkageError e) {
                    if (EVENT_FAILED.add("shape " + pos)) System.err.println("Mirror121: the shape at " + pos + " failed: " + e);
                }
            }
            double[] flat = new double[boxes.size() * 6];
            int at = 0;
            for (var box : boxes) {
                for (double d : new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ}) flat[at++] = d;
            }
            return new Object[] {which.stream().mapToInt(Integer::intValue).toArray(), flat};
        } finally {
            looked();
        }
    }

    /** The mods' block states that are redstone sources ({@code isSignalSource}), as states are named. */
    public static Object[] signalSources() {
        Server121.data();
        var out = new java.util.ArrayList<String>();
        for (var block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            if (net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("minecraft")) continue;
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                try {
                    if (state.isSignalSource()) out.add(BlockStateParser.serialize(state));
                } catch (RuntimeException | LinkageError e) {
                    // a block that can't say is not one
                }
            }
        }
        return new Object[] {out.toArray(new String[0])};
    }

    /** Which of Horizon's events ({@code names}) some mod listens to ({@link Loader121#listened}). */
    public static Object[] listened(String[] names) {
        Server121.data();
        try {
            return new Object[] {Loader121.get().listened(names)};
        } catch (RuntimeException | LinkageError e) {
            System.err.println("Mirror121: the mods' listeners couldn't be read: " + e);
            return new Object[] {new String[0]};
        }
    }

    /**
     * One of Horizon's events, told to the mods as their loader's ({@link Event121}): {@code json}
     * what Horizon says of it; the answer what they changed, as JSON ({@code {}} for nothing).
     */
    public static Object[] event(String dimension, String name, String json) {
        return PlayerWatch121.withItems(PLAYERS.values(), () -> eventNow(dimension, name, json));
    }

    /**
     * A player as Horizon has all of them (`state`: inventory, armour, off hand, ender chest, mode), for an event whose
     * mods may put another inventory in its place (one for each dimension): the slots go back as they are then.
     */
    private static final class Whole {
        private final net.minecraft.server.level.ServerPlayer player;
        private final net.minecraft.world.level.GameType mode;
        private final Map<String, String> had = new java.util.TreeMap<>();

        Whole(net.minecraft.server.level.ServerPlayer player, com.google.gson.JsonObject state) {
            this.player = player;
            Client121.place(player, state);
            Hud121.stats(player, state);
            var carried = state.getAsJsonObject("carried");
            var inventory = player.getInventory();
            put(carried.get("items").getAsString(), inventory.items);
            put(carried.get("armor").getAsString(), inventory.armor);
            put(carried.get("offhand").getAsString(), inventory.offhand);
            var ender = com.google.gson.JsonParser.parseString(state.get("ender").getAsString()).getAsJsonArray();
            for (int i = 0; i < ender.size() && i < player.getEnderChestInventory().getContainerSize(); i++) {
                player.getEnderChestInventory().setItem(i, stackOf(ender.get(i)));
            }
            mode = player.gameMode.getGameModeForPlayer();
            PlayerWatch121.counted(player);
            had.putAll(now());
        }

        private static void put(String json, java.util.List<net.minecraft.world.item.ItemStack> into) {
            var slots = com.google.gson.JsonParser.parseString(json).getAsJsonArray();
            for (int i = 0; i < slots.size() && i < into.size(); i++) into.set(i, stackOf(slots.get(i)));
        }

        /** 0 to 35, 36 to 39 the armour from the feet up, 40 the off hand, e0 to e26 the ender chest. */
        private Map<String, String> now() {
            var out = new java.util.TreeMap<String, String>();
            for (int i = 0; i < 41; i++) out.put(Integer.toString(i), key(player.getInventory().getItem(i)));
            for (int i = 0; i < 27; i++) out.put("e" + i, key(player.getEnderChestInventory().getItem(i)));
            return out;
        }

        void changed(com.google.gson.JsonObject out) {
            var slots = new com.google.gson.JsonObject();
            for (var slot : now().entrySet()) {
                if (slot.getValue().equals(had.get(slot.getKey()))) continue;
                String at = slot.getKey();
                slots.addProperty(at, written(at.startsWith("e") ? player.getEnderChestInventory().getItem(Integer.parseInt(at.substring(1)))
                        : player.getInventory().getItem(Integer.parseInt(at))));
            }
            if (slots.size() > 0) out.add("slots", slots);
            var mode = player.gameMode.getGameModeForPlayer();
            if (mode != this.mode) out.addProperty("mode", mode.getName());
        }
    }

    private static Object[] eventNow(String dimension, String name, String json) {
        begin0();
        try {
            var in = com.google.gson.JsonParser.parseString(json.isEmpty() ? "{}" : json).getAsJsonObject();
            var event = new Event121(level(dimension), in);
            var whole = in.has("whole") ? new Whole(event.playerOrThrow(), in.getAsJsonObject("whole")) : null;
            Loader121.get().event(name, event);
            if (whole != null) whole.changed(event.out);
            return new Object[] {event.out.toString()};
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add("event " + name)) Server121.failed("the " + name + " event", e);
            var failed = new com.google.gson.JsonObject();
            failed.addProperty("error", String.valueOf(e));
            return new Object[] {failed.toString()};
        } finally {
            finish();
        }
    }

    private static final java.util.Set<String> EVENT_FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** How many global loot modifiers the mods have (NeoForge's): none, and Horizon asks no more. */
    public static Object[] lootModifiers() {
        Server121.data();
        return new Object[] {Loader121.get().lootModifiers()};
    }

    /**
     * Horizon rolled loot table {@code table} (a block broken, a mob's death, a chest filled):
     * {@code items} (SNBT each) after the mods' global loot modifiers, as {@code
     * LootTable.getRandomItems} hands them its roll. The context as the roll's: where
     * ({@code origin}), the block ({@code block} its state, at {@code bx by bz}; empty for none),
     * the mob ({@code entity} its type; empty for none), the player ({@code player} a mirror
     * player's UUID; empty), the tool or weapon ({@code tool} SNBT or id; empty), an explosion's
     * radius (negative: none). The items, changed or not.
     */
    public static Object[] modifyLoot(String dimension, String table, double ox, double oy, double oz,
            String block, int bx, int by, int bz, String entity, String player, String tool, double explosion,
            String[] items) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            var stacks = new it.unimi.dsi.fastutil.objects.ObjectArrayList<net.minecraft.world.item.ItemStack>();
            for (String item : items) {
                var stack = stackOf(item, 1);
                if (item.startsWith("{")) {
                    try {
                        stack.setCount(net.minecraft.nbt.TagParser.parseTag(item).getInt("count"));
                    } catch (Exception e) {
                        // keeps 1
                    }
                }
                if (!stack.isEmpty()) stacks.add(stack);
            }
            var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN,
                            new net.minecraft.world.phys.Vec3(ox, oy, oz));
            net.minecraft.server.level.ServerPlayer who = player.isEmpty() ? null : PLAYERS.get(java.util.UUID.fromString(player));
            var held = tool.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : stackOf(tool, 1);
            net.minecraft.world.level.storage.loot.parameters.LootContextParamSet set;
            if (!block.isEmpty()) {
                BlockState state;
                try {
                    state = net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(
                            BuiltInRegistries.BLOCK.asLookup(), old(block), false).blockState();
                } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                    throw new IllegalArgumentException(block + ": " + e.getMessage());
                }
                params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.BLOCK_STATE, state)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL, held);
                if (who != null) {
                    PlayerWatch121.holds(who, net.minecraft.world.InteractionHand.MAIN_HAND, held);
                    params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, who);
                }
                if (explosion >= 0) params.withParameter(
                        net.minecraft.world.level.storage.loot.parameters.LootContextParams.EXPLOSION_RADIUS, (float) explosion);
                set = net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.BLOCK;
            } else if (!entity.isEmpty()) {
                var type = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse(entity));
                var mob = type.create(level);
                if (mob == null) return new Object[] {items};
                mob.setPos(ox, oy, oz);
                params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, mob);
                if (who != null) {
                    PlayerWatch121.holds(who, net.minecraft.world.InteractionHand.MAIN_HAND, held);
                    params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.DAMAGE_SOURCE,
                                    level.damageSources().playerAttack(who))
                            .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ATTACKING_ENTITY, who)
                            .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.DIRECT_ATTACKING_ENTITY, who)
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
            var id = ResourceLocation.parse(table.equals("minecraft:blocks/iron_chain") ? "minecraft:blocks/chain" : table);
            // The table's id is the loader's to set on the context (NeoForge's modifyLoot does).
            var context = new net.minecraft.world.level.storage.loot.LootContext.Builder(params.create(set))
                    .create(java.util.Optional.empty());
            var out = Loader121.get().modifyLoot(id, stacks, context);
            String[] answer = new String[out.size()];
            for (int i = 0; i < answer.length; i++) answer[i] = out.get(i).isEmpty() ? "" : Foreign121.out((net.minecraft.nbt.CompoundTag) out.get(i).save(level.registryAccess()));
            return new Object[] {answer};
        } catch (RuntimeException | LinkageError e) {
            if (LOOT_FAILED.add(table)) System.err.println("Mirror121: the loot modifiers on " + table + " failed: " + e);
            return new Object[] {items};
        } finally {
            finish();
        }
    }

    private static final java.util.Set<String> LOOT_FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();


    public static Object[] tickBlockEntities(String dimension, int[] positions) {
        return PlayerWatch121.withItems(PLAYERS.values(), () -> tickBlockEntitiesNow(dimension, positions));
    }

    private static Object[] tickBlockEntitiesNow(String dimension, int[] positions) {
        return tickedBlockEntities(dimension, positions);
    }

    /**
     * The mods' blocks Horizon put down itself (a command's), which their code didn't hear of: each
     * is told as LevelChunk.setBlockState tells one (a track joins its network). How many.
     */
    public static Object[] blocksPlaced(String dimension, int[] positions, String[] data) {
        begin0();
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
                    var tag = entity.saveWithoutMetadata(level.registryAccess());
                    tag.merge(net.minecraft.nbt.TagParser.parseTag(given));
                    entity.loadWithComponents(tag, level.registryAccess());
                    entity.setChanged();
                }
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                System.err.println("Mirror121: the data for the block at " + pos.toShortString() + " didn't read: " + e.getMessage());
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the block at " + pos.toShortString() + " (" + state + ") failed as it came: " + e);
            }
        }
        finish();
        return new Object[] {told};
    }

    /** States whose blocks do nothing by themselves (a chest's, a sign's): their block entities aren't even read for a tick. */
    private static final Set<BlockState> NO_TICKER = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private static Object[] tickedBlockEntities(String dimension, int[] positions) {
        begin0();
        ServerLevel level = level(dimension);
        HorizonEntities121.ticking(level);
        positions = HorizonEntities121.inOrder(positions);
        Lag121.tick(dimension);
        // Room for them all from the start.
        int many = positions.length / 3;
        if (ENTITY_NBT.isEmpty()) ENTITY_NBT = new java.util.IdentityHashMap<>(many);
        ENTITIES.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>(many));
        ahead(level, withVanillas(level, positions));
        vanillas(level);
        int ticked = 0;
        var sections = known(level);
        var kept = sections.kept ? KEPT.get(level) : null;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            long key = BlockPos.asLong(positions[i], positions[i + 1], positions[i + 2]);
            // As it was the tick before, for Horizon too: nothing to look up. (What it changes comes with CHANGED, and by
            // turns each goes the long way, for one that changes without saying so.)
            BlockEntity entity = kept == null || place(key) % 256 == machineTicks % 256 || !sections.same.containsKey(key) ? null : kept.get(key);
            BlockPos pos = entity == null ? new BlockPos(positions[i], positions[i + 1], positions[i + 2]) : entity.getBlockPos();
            BlockState state = blockState(level, pos);
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block) || NO_TICKER.contains(state)) continue;
            if (entity == null || entity.isRemoved() || entity.getBlockState() != state) entity = blockEntity(level, pos);
            if (entity == null) continue;
            if (!TICK_FAILED.isEmpty() && TICK_FAILED.contains(String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType())))) continue;
            net.minecraft.world.level.block.entity.BlockEntityTicker ticker = block.getTicker(level, state, entity.getType());
            if (ticker == null) {
                NO_TICKER.add(state);
                continue;
            }
            try {
                long began = Lag121.on ? System.nanoTime() : 0;
                ticker.tick(level, pos, blockState(level, pos), entity);
                if (began != 0) Lag121.spentOn(entity, began);
                ticked++;
            } catch (RuntimeException | LinkageError e) {
                String kind = String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()));
                if (TICK_FAILED.add(kind)) System.err.println("Mirror121: the tick of " + kind + " failed, and is left out from now on: " + e);
            }
        }
        machineTicks++;
        // Their turn has come, one that no longer ticks (out of range) too.
        for (var waiting : WAITING.entrySet()) if (machineTicks - waiting.getValue() >= TOLD_EVERY) CHANGED.add(waiting.getKey());
        machinesTick = true;
        try {
            finish();
        } finally {
            machinesTick = false;
        }
        return new Object[] {ticked};
    }

    /**
     * Block ticks at {@code positions} (x, y, z each): {@code random} 0 runs the scheduled tick
     * ({@code BlockState.tick}, what a block asked for with scheduleTick), 1 the random tick
     * ({@code randomTick}: crops growing, leaves decaying). A block whose tick throws is said
     * once and left out. How many ran.
     */
    public static Object[] tickBlocks(String dimension, int[] positions, int random) {
        return PlayerWatch121.withItems(PLAYERS.values(), () -> tickBlocksNow(dimension, positions, random));
    }

    private static Object[] tickBlocksNow(String dimension, int[] positions, int random) {
        begin0();
        ServerLevel level = level(dimension);
        int ticked = 0;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            BlockState state = blockState(level, pos);
            if (state.isAir()) continue;
            String kind = "block:" + BuiltInRegistries.BLOCK.getKey(state.getBlock());
            if (TICK_FAILED.contains(kind)) continue;
            try {
                if (random == 1) {
                    if (!state.isRandomlyTicking()) continue;
                    state.randomTick(level, pos, level.random);
                } else {
                    state.tick(level, pos, level.random);
                }
                ticked++;
            } catch (RuntimeException | LinkageError e) {
                if (TICK_FAILED.add(kind)) System.err.println("Mirror121: the tick of " + kind + " failed, and is left out from now on: " + e);
            }
        }
        finish();
        return new Object[] {ticked};
    }

    private static boolean ourFluid(net.minecraft.world.level.material.Fluid fluid) {
        var id = BuiltInRegistries.FLUID.getKey(fluid);
        return id != null && !id.getNamespace().equals("minecraft");
    }

    /**
     * The mods' fluid blocks (their LiquidBlocks): {ids}. Horizon leaves them to the mods' code, as its
     * water and lava don't run them.
     */
    public static Object[] modFluidBlocks() {
        var ids = new java.util.ArrayList<String>();
        for (var block : BuiltInRegistries.BLOCK) {
            if (block instanceof net.minecraft.world.level.block.LiquidBlock liquid
                    && ourFluid(liquid.defaultBlockState().getFluidState().getType())) {
                ids.add(BuiltInRegistries.BLOCK.getKey(block).toString());
            }
        }
        return new Object[] {ids.toArray(new String[0])};
    }

    /**
     * Horizon changed blocks at or beside {@code positions} (x, y, z each), a mod's fluid among them:
     * each such fluid's tick is scheduled at its own delay, as {@code LiquidBlock.onPlace} does.
     */
    public static Object[] fluidChanged(String dimension, int[] positions, long gameTime) {
        begin0();
        ServerLevel level = level(dimension);
        Server121.worldData.setGameTime(gameTime);
        int n = 0;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            var fluid = blockState(level, pos).getFluidState();
            if (fluid.isEmpty() || !ourFluid(fluid.getType())) continue;
            level.scheduleTick(pos, fluid.getType(), fluid.getType().getTickDelay(level));
            n++;
        }
        finish();
        return new Object[] {n};
    }

    /**
     * How the mods' fluids are drawn: {json} by the fluid block's id, {@code {"still", "flow", "tint",
     * "translucent"}}, the sprites as texture ids. Read from Fabric's fluid render handlers (their
     * stitched sprites' names, or the handler's own fields); a fluid none of these say is left out.
     */
    public static Object[] fluidLooks() {
        var out = new com.google.gson.JsonObject();
        for (var fluid : BuiltInRegistries.FLUID) {
            if (!ourFluid(fluid) || !(fluid instanceof net.minecraft.world.level.material.FlowingFluid flowing)
                    || fluid != flowing.getSource()) continue;
            var state = fluid.defaultFluidState();
            var block = state.createLegacyBlock();
            if (block.isAir()) continue;
            String still = null, flow = null;
            int tint = -1;
            String[] said = Loader121.get().fluidLook(fluid);
            if (said != null) {
                still = said[0];
                flow = said[1];
                try {
                    if (said[2] != null && !said[2].equals("null")) tint = Integer.parseInt(said[2]);
                } catch (NumberFormatException e) {
                    // not a number: no tint
                }
            }
            if (still == null || still.equals("null") || flow == null) {
                // A fluid's own settings (Reborn Core's getFluidSettings).
                try {
                    Object settings = fluid.getClass().getMethod("getFluidSettings").invoke(fluid);
                    still = String.valueOf(settings.getClass().getMethod("getStillTexture").invoke(settings));
                    flow = String.valueOf(settings.getClass().getMethod("getFlowingTexture").invoke(settings));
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

    static String fieldId(Object on, String name) {
        for (Class<?> c = on.getClass(); c != null; c = c.getSuperclass()) {
            try {
                var f = c.getDeclaredField(name);
                f.setAccessible(true);
                return String.valueOf(f.get(on));
            } catch (ReflectiveOperationException e) {
                // Up the classes.
            }
        }
        return null;
    }

    private static void begin0() {
        begin();
    }

    /** Whether `player` stands for one of Horizon's (not a mod's fake one, nor a client's copy). */
    static synchronized boolean isPlayer(net.minecraft.server.level.ServerPlayer player) {
        return !gameTesting && PLAYERS.get(player.getUUID()) == player;
    }

    /** A player of Horizon's in `level`, or null. */
    static synchronized net.minecraft.server.level.ServerPlayer somebodyIn(ServerLevel level) {
        for (var player : PLAYERS.values()) if (player.level() == level) return player;
        return null;
    }
}
