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

    /** ...and events it applies after the call. */
    public static volatile BiConsumer<String, Object[]> event;

    /** True: no Horizon behind the hooks, the level keeps its own blocks (tests). */
    public static volatile boolean standalone;

    private static final Map<String, ServerLevel> LEVELS = new HashMap<>();
    private static final Set<Level> MIRRORS = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private static final Map<String, BlockState> STATES = new HashMap<>();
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
    private static final Map<BlockEntity, String> ENTITY_NBT = new java.util.IdentityHashMap<>();
    /** The position whose old block is being told it is going (its block entity stays readable). */
    private static long removing = Long.MIN_VALUE;

    private static java.nio.file.Path dataFolder(String dimension) {
        try {
            var folder = java.nio.file.Files.createTempDirectory("horizon-saved-data-" + dimension.replace(':', '_') + "-");
            folder.toFile().deleteOnExit();
            return folder;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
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
        if (to == null) to = make(net.minecraft.client.player.LocalPlayer.class);
        var unsafe = unsafe();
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
            double px, double py, double pz, double yaw, double pitch) {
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
            var stack = item.isEmpty() || count <= 0 ? net.minecraft.world.item.ItemStack.EMPTY
                    : new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)), count);
            player.setItemInHand(h, stack);
            int code;
            if (attack) {
                player.attack(entity);
                code = 2;
            } else {
                var result = player.interactOn(entity, h);
                code = !result.consumesAction() ? 0 : result.shouldSwing() ? 2 : 1;
            }
            var after = player.getItemInHand(h);
            return new Object[] {code, after.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(after.getItem()).toString(), after.getCount()};
        } finally {
            finish();
        }
    }

    /** Each level's players this tick (tickEntities), as ServerLevel.players gives them. */
    private static final Map<Level, List<net.minecraft.server.level.ServerPlayer>> PRESENT = new java.util.IdentityHashMap<>();

    /** ServerLevel.players of a mirror level (ServerLevelMixin). */
    public static List<net.minecraft.server.level.ServerPlayer> present(Level level) {
        synchronized (PRESENT) {
            return PRESENT.getOrDefault(level, List.of());
        }
    }

    /** The keys (GLFW's codes) the mods bind. */
    public static Object[] modKeys() {
        return new Object[] {Keys121.modKeys()};
    }

    /** A key (GLFW's code) went down or up for a player while playing. */
    public static Object[] keyPress(String uuid, String name, int key, boolean down) {
        var player = PLAYERS.get(java.util.UUID.fromString(uuid));
        if (player != null) Keys121.press(player, key, down);
        return new Object[] {"true"};
    }

    /** What the mods draw on `player`'s HUD at a `width`x`height` GUI (Hud121): operations as JSON. */
    public static Object[] hud(String uuid, String name, String state, int width, int height) {
        begin0();
        try {
            var player = player(uuid, name, level(com.google.gson.JsonParser.parseString(state).getAsJsonObject()
                    .get("dimension").getAsString()));
            return new Object[] {Hud121.frame(player, state, width, height)};
        } finally {
            finish();
        }
    }

    /** The mods' entities of `dimension` as 1.21.1 saves them (SNBT, each with its type's id). */
    public static Object[] saveEntities(String dimension) {
        begin0();
        try {
            return new Object[] {Entities121.save(level(dimension))};
        } finally {
            finish();
        }
    }

    /** Entities saveEntities gave, back into `dimension`: how many came back. */
    public static Object[] loadEntities(String dimension, String[] saved) {
        begin0();
        try {
            return new Object[] {Entities121.load(level(dimension), saved)};
        } finally {
            finish();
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
            finish();
        }
    }

    /** As {@link #renderEntities}, binary (Render121.renderEntitiesBinary): a tenth of the size. */
    public static Object[] renderEntitiesBin(String dimension) {
        begin0();
        try {
            return new Object[] {Render121.renderEntitiesBinary(level(dimension))};
        } finally {
            finish();
        }
    }

    /** A tick of the mods' entities in `dimension` and where they are after (Entities121.snapshot). */
    public static Object[] tickEntities(String dimension, String[] uuids, String[] names, double[] at) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            // Horizon's players in this level, where they stand: what a mob's checkDespawn and its
            // goals (a golem looking for a player, a cow following wheat) ask the level for.
            List<net.minecraft.server.level.ServerPlayer> here = new java.util.ArrayList<>();
            for (int i = 0; i < uuids.length && i * 3 + 2 < at.length; i++) {
                var player = player(uuids[i], names[i], level);
                player.setPos(at[i * 3], at[i * 3 + 1], at[i * 3 + 2]);
                here.add(player);
            }
            synchronized (PRESENT) {
                PRESENT.put(level, here);
            }
            Entities121.tick(level);
            return Entities121.snapshot(level);
        } finally {
            finish();
        }
    }

    /** What the standalone mirror was told to do, for tests (with Horizon behind it these are events it applies). */
    private static final java.util.List<String> EMITTED = new java.util.ArrayList<>();

    /** An event for Horizon, applied after the call. */
    /** A packet a mod sent a mirror player (the loader's payloads: Loader121.sent). */
    public static void sentToPlayer(net.minecraft.server.level.ServerPlayer player, net.minecraft.network.protocol.Packet<?> packet) {
        Loader121.get().sent(player, packet);
    }

    /**
     * A payload the player's client half sent the server, given to the mod's receiver. Whether
     * one took it; what the receiver did goes back as every call's does.
     */
    public static Object[] receivePacket(String uuid, String name, String dimension, String channel, byte[] body) {
        begin0();
        var level = level(dimension);
        var player = player(uuid, name, level);
        boolean taken = Loader121.get().receive(player, channel, body);
        finish();
        return new Object[] {String.valueOf(taken)};
    }

    /**
     * While a player works their open screen: what its client half sends the server, kept to be
     * given to the server half's receivers in the same call (a button's action shows at once in
     * the inventory it changes).
     */
    private static java.util.List<Object[]> sentByScreen;

    public static synchronized void emit(String name, Object[] args) {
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
     * as Horizon's own orbs, and anything else is turned away until entities are a phase of
     * their own. The stack crosses as the game saves it (components included).
     *
     * @return whether the entity was taken, which is what vanilla's caller reads.
     */
    public static boolean addEntity(Level level, net.minecraft.world.entity.Entity entity) {
        if (entity instanceof net.minecraft.world.entity.ExperienceOrb orb) {
            emit("spawnXp", new Object[] {dimension(level), orb.getX(), orb.getY(), orb.getZ(), orb.getValue()});
            return true;
        }
        if (Entities121.modded(entity)) return Entities121.add(level, entity);
        if (!(entity instanceof net.minecraft.world.entity.item.ItemEntity dropped)) {
            String kind = String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
            if (TURNED_AWAY.add(kind)) System.err.println("Mirror121: a mod put a " + kind + " into the world; only dropped items arrive so far");
            return false;
        }
        var stack = dropped.getItem();
        if (stack.isEmpty()) return false;
        var motion = dropped.getDeltaMovement();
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

    public static boolean isMirror(Level level) {
        return MIRRORS.contains(level);
    }

    /** A level of Horizon's ({@code minecraft:overworld}), made once. */
    public static synchronized ServerLevel level(String dimension) {
        return LEVELS.computeIfAbsent(dimension, d -> {
            ServerLevel level = make(ServerLevel.class);
            LevelAccess access = (LevelAccess) level;
            access.horizon$setDimension(net.minecraft.resources.ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(d)));
            access.horizon$setRandom(RandomSource.create());
            access.horizon$setThreadSafeRandom(RandomSource.createThreadSafe());
            access.horizon$setWorldBorder(new net.minecraft.world.level.border.WorldBorder());
            var registries = Server121.registries();
            access.horizon$setDimensionType(registries.registryOrThrow(Registries.DIMENSION_TYPE)
                    .getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD));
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
            // Chunks are Horizon's, but a level's saved data (SavedData: a mod's world state) lives
            // in the chunk source's data storage; kept in a folder of the run's, for now.
            var chunks = make(net.minecraft.server.level.ServerChunkCache.class);
            var chunkAccess = (dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) chunks;
            chunkAccess.horizon$setLevel(level);
            chunkAccess.horizon$setDataStorage(new net.minecraft.world.level.storage.DimensionDataStorage(
                    dataFolder(d).toFile(), net.minecraft.util.datafix.DataFixers.getDataFixer(), Server121.registries()));
            var map = make(net.minecraft.server.level.ChunkMap.class);
            ((dev.horizonlab.platform121.mixin.ChunkMapAccess) map)
                    .horizon$setWorldGenContext(make(net.minecraft.world.level.chunk.status.WorldGenContext.class));
            chunkAccess.horizon$setChunkMap(map);
            serverLevel.horizon$setChunkSource(chunks);
            SERVER_LEVELS.put(level.dimension(), level);
            Server121.levelLoaded(level);
            MIRRORS.add(level);
            return level;
        });
    }

    /** A call's start: what the last call read and wrote is forgotten (Horizon holds it now). */
    public static synchronized void begin() {
        if (!standalone) {
            WRITES.clear();
            ENTITIES.clear();
            ENTITY_NBT.clear();
            // The block entity an open menu was made for stays the same object: a machine's
            // menu is valid only while its block entity is the level's (RebornCore's checks).
            for (var held : HELD.values()) {
                ENTITIES.computeIfAbsent(held.level(), l -> new HashMap<>()).put(held.key(), held.entity());
                try {
                    ENTITY_NBT.put(held.entity(), held.entity().saveWithFullMetadata(Registries121.provider()).toString());
                } catch (RuntimeException e) {
                    // Emitted again at the call's end, as any block entity not seen before.
                }
            }
        }
        READS.clear();
        FOREIGN.clear();
        overwriting = false;
        NO_ENTITY.clear();
    }

    /**
     * The call is over: every block entity a mod changed goes back to Horizon (a mod's own type
     * as opaque NBT), compared as this side writes them.
     */
    public static synchronized void finish() {
        HorizonEntities121.flush();
        // Only those that said they changed (setChanged), and those Horizon has no copy from this side of yet; all
        // of them every 20th call, for a mod that changes one without saying so.
        boolean all = ++finishes % 20 == 0;
        for (var level : ENTITIES.entrySet()) {
            String dimension = dimension(level.getKey());
            for (var made : level.getValue().entrySet()) {
                BlockEntity entity = made.getValue();
                // (Kept for the next call already, as it is now, when another runtime may hold the world.)
                if (!all && !CHANGED.contains(entity) && ENTITY_NBT.containsKey(entity)
                        && (standalone || KEPT.getOrDefault(level.getKey(), Map.of()).get(made.getKey()) == entity)) continue;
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
            }
        }
        CHANGED.clear();
    }

    /** Block entities that said they changed since the last call's end (BlockEntityChangedMixin). */
    private static final java.util.Set<BlockEntity> CHANGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static long finishes;

    /** A block entity said it changed (its setChanged). */
    public static void changed(BlockEntity entity) {
        CHANGED.add(entity);
    }

    static String dimension(Level level) {
        return level.dimension().location().toString();
    }

    private static long key(BlockPos pos) {
        return pos.asLong();
    }

    /** The block at {@code pos}: this call's write, else this call's read, else Horizon's. */
    public static synchronized BlockState blockState(Level level, BlockPos pos) {
        long k = key(pos);
        var written = WRITES.get(level);
        if (written != null && written.containsKey(k)) return written.get(k);
        if (standalone) return Blocks.AIR.defaultBlockState();
        var read = READS.computeIfAbsent(level, l -> new HashMap<>());
        BlockState state = read.get(k);
        if (state == null) {
            Object[] answer = call.apply("blockState", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
            state = answer == null || answer.length == 0 || !(answer[0] instanceof String name) ? Blocks.AIR.defaultBlockState() : state(name);
            if (state.isAir() && answer != null && answer.length > 0 && answer[0] instanceof String name && !isAirName(name)) {
                FOREIGN.computeIfAbsent(level, l -> new HashSet<>()).add(k);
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
        READS.computeIfAbsent(level, l -> new HashMap<>()).put(key(pos), state);
    }

    private static final Map<Long, net.minecraft.world.level.chunk.LevelChunk> STAND_IN_CHUNKS = new java.util.LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, net.minecraft.world.level.chunk.LevelChunk> eldest) {
            return size() > 256;
        }
    };

    /** An empty chunk at {@code x}, {@code z} of `level` for code that asks for a chunk itself. */
    public static synchronized net.minecraft.world.level.chunk.LevelChunk standInChunk(Level level, int x, int z) {
        long k = net.minecraft.world.level.ChunkPos.asLong(x, z) ^ ((long) System.identityHashCode(level) << 1);
        var chunk = STAND_IN_CHUNKS.get(k);
        if (chunk == null || chunk.getLevel() != level) {
            chunk = new net.minecraft.world.level.chunk.LevelChunk(level, new net.minecraft.world.level.ChunkPos(x, z));
            STAND_IN_CHUNKS.put(k, chunk);
        }
        return chunk;
    }

    /** A heightmap's height at a column as Horizon says it (the level's bottom where it doesn't). */
    public static synchronized int height(Level level, net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
        if (standalone) return level.getMinBuildHeight();
        Object[] answer = call.apply("height", new Object[] {dimension(level), type.name(), x, z});
        return answer != null && answer.length > 0 && answer[0] instanceof Integer i ? i : level.getMinBuildHeight();
    }

    private static final Map<String, Holder<net.minecraft.world.level.biome.Biome>> BIOMES = new HashMap<>();

    /** The biome at a position (block coordinates) as Horizon says it (plains where it doesn't). */
    public static synchronized Holder<net.minecraft.world.level.biome.Biome> biome(Level level, int x, int y, int z) {
        var registry = Server121.registries().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
        String id = "minecraft:plains";
        if (!standalone) {
            Object[] answer = call.apply("biome", new Object[] {dimension(level), x, y, z});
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
        Object[] answer = call.apply("light", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
        return answer != null && answer.length > 0 && answer[0] instanceof Integer i ? i : 0xF0;
    }

    private static final Map<Level, Light121> LIGHTS = new java.util.IdentityHashMap<>();

    /** The light engine of a mirror level (ServerChunkCacheMixin). */
    public static synchronized net.minecraft.server.level.ThreadedLevelLightEngine lightEngine(Level level) {
        return LIGHTS.computeIfAbsent(level, Light121::of);
    }

    /** Level.setBlock on a mirror level: kept for this call, sent to Horizon at its end. */
    public static synchronized boolean setBlock(Level level, BlockPos pos, BlockState state, int flags) {
        if (level.isOutsideBuildHeight(pos)) return false;
        BlockState before = blockState(level, pos);
        if (before == state) return false;
        long key = key(pos);
        var foreign = FOREIGN.get(level);
        if (!overwriting && foreign != null && foreign.contains(key)) return false;
        WRITES.computeIfAbsent(level, l -> new HashMap<>()).put(key, state);
        emit("setBlock", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ(), name(state), flags});
        // The old block hears it is going, as vanilla's LevelChunk.setBlockState tells it: a mod's
        // container drops what it holds. Only a mod's block: Horizon runs vanilla's removal itself.
        if (!before.isAir() && !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(before.getBlock()).getNamespace())) {
            removing = key;
            try {
                before.onRemove(level, pos, state, (flags & 64) != 0);
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the block at " + pos.toShortString() + " (" + before + ") failed as it went: " + e);
            } finally {
                removing = Long.MIN_VALUE;
            }
        }
        // The new block hears it is there, as vanilla's LevelChunk.setBlockState tells it (a mod's
        // block schedules its ticks here). Only a mod's block, as above.
        if (!state.isAir() && !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) {
            try {
                state.onPlace(level, pos, before, (flags & 64) != 0);
            } catch (RuntimeException | LinkageError e) {
                System.err.println("Mirror121: the block at " + pos.toShortString() + " (" + state + ") failed as it came: " + e);
            }
        }
        // The block entity the new block has: a chunk makes it with the block, a mirror level has none.
        if (state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block) {
            BlockEntity had = ENTITIES.getOrDefault(level, Map.of()).get(key);
            if (had != null && had.getType().isValid(state)) return true;
            BlockEntity entity = block.newBlockEntity(pos.immutable(), state);
            if (entity != null) {
                entity.setLevel(level);
                onLoad(entity);
                keep(level, key, entity, "");
                return true;
            }
        }
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        if (made != null) {
            BlockEntity gone = made.remove(key);
            if (gone != null) ENTITY_NBT.remove(gone);
        }
        return true;
    }

    /**
     * Level.getBlockEntity of a mirror level: this call's, else Horizon's, loaded as a chunk loads
     * it (so a mod's own type is made by its own code from its own NBT). Null where there is none.
     */
    public static synchronized BlockEntity blockEntity(Level level, BlockPos pos) {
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
            made.remove(key);
            ENTITY_NBT.remove(known);
        }
        Set<Long> none = NO_ENTITY.get(level);
        if (none != null && none.contains(key)) return null;
        if (level.isOutsideBuildHeight(pos)) return null;
        String snbt = null;
        if (!standalone && call != null) {
            Object[] answer = call.apply("blockEntity", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ()});
            snbt = answer != null && answer.length > 0 && answer[0] instanceof String s ? s : null;
        }
        // Horizon's copy where the block has none now (a waystone's top half gone, air): stale,
        // nothing to make (loading it threw, and every frame asked again).
        if (snbt != null && !blockState(level, pos).hasBlockEntity()) {
            NO_ENTITY.computeIfAbsent(level, l -> new HashSet<>()).add(key);
            return null;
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
            NO_ENTITY.computeIfAbsent(level, l -> new HashSet<>()).add(key);
            return null;
        }
        keep(level, key, entity, Foreign121.out(entity.saveWithFullMetadata(Registries121.provider())));
        return entity;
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
        } catch (Exception e) {
            // Read from its NBT, as any other.
        }
        kept.remove(key);
        KEPT_TAG.remove(entity);
        return null;
    }

    /** What a block entity holds, without where it is: compared with Horizon's copy. */
    private static net.minecraft.nbt.CompoundTag comparable(net.minecraft.nbt.CompoundTag tag) {
        var copy = tag.copy();
        for (String k : new String[] {"x", "y", "z", "id", "keepPacked"}) copy.remove(k);
        return copy;
    }

    /** `entity` is kept for the next call, holding `tag`. */
    private static void keepForNext(Level level, long key, BlockEntity entity, net.minecraft.nbt.CompoundTag tag) {
        Map<Long, BlockEntity> kept = KEPT.computeIfAbsent(level, l -> new HashMap<>());
        if (kept.size() > 8192) {
            for (var gone : kept.values()) KEPT_TAG.remove(gone);
            kept.clear();
        }
        BlockEntity before = kept.put(key, entity);
        if (before != null && before != entity) KEPT_TAG.remove(before);
        KEPT_TAG.put(entity, comparable(tag));
    }

    private static BlockEntity load(Level level, BlockPos pos, String snbt) {
        try {
            var tag = Foreign121.in(net.minecraft.nbt.TagParser.parseTag(snbt));
            BlockEntity entity = BlockEntity.loadStatic(pos.immutable(), blockState(level, pos), tag, Registries121.provider());
            if (entity != null) {
                entity.setLevel(level);
                onLoad(entity);
            }
            return entity;
        } catch (Exception e) {
            System.err.println("Mirror121: the block entity at " + pos.toShortString() + " didn't load: " + e);
            return null;
        }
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

    /** Level.setBlockEntity: a mod's own, for this call and for Horizon when it ends. */
    public static synchronized void addBlockEntity(Level level, BlockEntity entity) {
        entity.setLevel(level);
        onLoad(entity);
        keep(level, entity.getBlockPos().asLong(), entity, "");
    }

    /** Level.removeBlockEntity: gone for the rest of this call. */
    public static synchronized void removeBlockEntity(Level level, BlockPos pos) {
        Map<Long, BlockEntity> made = ENTITIES.get(level);
        if (made != null) {
            BlockEntity gone = made.remove(pos.asLong());
            if (gone != null) ENTITY_NBT.remove(gone);
        }
        Map<Long, BlockEntity> kept = KEPT.get(level);
        if (kept != null) {
            BlockEntity gone = kept.remove(pos.asLong());
            if (gone != null) KEPT_TAG.remove(gone);
        }
        NO_ENTITY.computeIfAbsent(level, l -> new HashSet<>()).add(pos.asLong());
    }

    private static void keep(Level level, long key, BlockEntity entity, String nbt) {
        ENTITIES.computeIfAbsent(level, l -> new HashMap<>()).put(key, entity);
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
    public static synchronized BlockState state(String name) {
        BlockState known = STATES.get(name);
        if (known != null) return known;
        BlockState parsed;
        try {
            parsed = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), name, false).blockState();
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
                var tag = Loader121.get().savePlayerData(entry.getValue());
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
        try {
            var all = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            var mine = all.getAsJsonObject(Loader121.get().name());
            if (mine != null) {
                for (var entry : mine.entrySet()) {
                    var id = java.util.UUID.fromString(entry.getKey());
                    String snbt = entry.getValue().getAsString();
                    var player = PLAYERS.get(id);
                    if (player != null) Loader121.get().loadPlayerData(player, net.minecraft.nbt.TagParser.parseTag(snbt));
                    else SAVED_PLAYERS.put(entry.getKey(), snbt);
                }
            }
        } catch (Exception | LinkageError e) {
            System.err.println("Mirror121: the players' mod data didn't load: " + e);
        }
        return new Object[] {""};
    }

    static synchronized net.minecraft.server.level.ServerPlayer player(String uuid, String name, ServerLevel level) {
        var id = java.util.UUID.fromString(uuid);
        var player = PLAYERS.get(id);
        if (player == null) {
            player = new net.minecraft.server.level.ServerPlayer(Server121.server(), level,
                    new com.mojang.authlib.GameProfile(id, name), net.minecraft.server.level.ClientInformation.createDefault());
            // A packet listener that swallows what is sent to it (ServerCommonPacketListenerMixin).
            var listener = make(net.minecraft.server.network.ServerGamePacketListenerImpl.class);
            listener.player = player;
            player.connection = listener;
            PLAYERS.put(id, player);
            // What the mods kept on this player last session (a worn backpack).
            String saved = SAVED_PLAYERS.remove(uuid);
            if (saved != null) {
                try {
                    Loader121.get().loadPlayerData(player, net.minecraft.nbt.TagParser.parseTag(saved));
                } catch (Exception | LinkageError e) {
                    System.err.println("Mirror121: " + name + "'s mod data didn't load: " + e);
                }
            }
            Server121.server().getPlayerList().getPlayers().add(player);
            // As a player who joined: mods' JOIN listeners (a welcome packet, per-player state).
            var joined = player;
            Server121.fire("player join", () -> Loader121.get().playerJoined(Server121.server(), joined));
        }
        if (player.level() != level) player.setServerLevel(level);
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
        var stack = stackOf(item, count);
        player.setItemInHand(h, stack);
        var hit = new net.minecraft.world.phys.BlockHitResult(new net.minecraft.world.phys.Vec3(hx, hy, hz),
                net.minecraft.core.Direction.from3DDataValue(face), new BlockPos(x, y, z), false);
        var menuBefore = player.containerMenu;
        TITLES.remove(player);
        var result = player.gameMode.useItemOn(player, level, stack, h, hit);
        var after = player.getItemInHand(h);
        finish();
        int code = !result.consumesAction() ? 0 : result.shouldSwing() ? 2 : 1;
        // A menu the click opened (a chest, a machine): its type and title, for Horizon to show its
        // screen. Empty when none did.
        String menu = "";
        String title = "";
        if (player.containerMenu != menuBefore && player.containerMenu != player.inventoryMenu) {
            var type = player.containerMenu.getType();
            menu = String.valueOf(BuiltInRegistries.MENU.getKey(type));
            var made = ENTITIES.get(level);
            var onBlock = made == null ? null : made.get(key(new BlockPos(x, y, z)));
            if (onBlock == null && !stack.isEmpty()) Screens121.openedByItem(player.containerMenu);
            if (onBlock != null) HELD.put(player.getUUID(), new Held(level, key(new BlockPos(x, y, z)), onBlock));
            var named = TITLES.get(player);
            title = named == null ? "" : net.minecraft.network.chat.Component.Serializer.toJson(named, Registries121.provider());
        }
        return new Object[] {code, BuiltInRegistries.ITEM.getKey(after.getItem()).toString(), after.getCount(), menu, title};
    }

    /**
     * A player uses an item at nothing, as vanilla's game mode does ({@code ServerPlayerGameMode.useItem}:
     * the item's own use, a backpack or a guide book opening its screen, the loaders' events):
     * the result code (0 pass, 1 consumed, 2 consumed with a swing), the held stack after it
     * (as SNBT when it has components), and the menu it opened.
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
        var stack = stackOf(item, count);
        player.setItemInHand(h, stack);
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
        String held = after.isEmpty() ? "minecraft:air"
                : after.getComponentsPatch().isEmpty() ? BuiltInRegistries.ITEM.getKey(after.getItem()).toString()
                : Foreign121.out((net.minecraft.nbt.CompoundTag) after.save(Registries121.provider()));
        return new Object[] {code, held, after.getCount(), menu, title};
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
        }
        emit("particles", new Object[] {dimension(level), text, x, y, z, count, dx, dy, dz, speed});
    }

    /**
     * Runs a command (without the slash) as a player at a position, with the commands the game and
     * the mods registered. Answers the command's result (0 for a failure), then what it said to the
     * player as JSON texts, one per element.
     */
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
        if (!state.isAir() && !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) {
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
            return new Object[] {Render121.renderBlockEntities(level(dimension), positions)};
        } finally {
            finish();
        }
    }

    /** A payload for the mods' client half (Loader121.clientReceive): whether a receiver took it. */
    public static Object[] clientPacket(String uuid, String channel, byte[] body) {
        begin0();
        try {
            var receiver = PLAYERS.get(java.util.UUID.fromString(uuid));
            Screens121.clientFor(receiver);
            if (receiver != null) {
                // The client's own player, as the mirror's has it: what a receiver reads of it.
                var client = Screens121.minecraft();
                ((dev.horizonlab.platform121.mixin.MinecraftAccess) client).horizon$setPlayer(
                        clientPlayerLike(receiver, client.player));
            }
            return new Object[] {String.valueOf(Loader121.get().clientReceive(channel, body))};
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
            int index, int step, int x, int y, int z) {
        begin0();
        try {
            boolean placed = Worldgen121.place(level(dimension), feature, worldSeed, chunkX, chunkZ, index, step,
                    new BlockPos(x, y, z));
            return new Object[] {String.valueOf(placed)};
        } finally {
            finish();
        }
    }

    public static Object[] modStructureTypes() {
        return new Object[] {Worldgen121.modStructureTypes()};
    }

    public static Object[] modPlacementTypes() {
        return new Object[] {Worldgen121.modPlacementTypes()};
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
            finish();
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

    /** The mods' recipes of their own types, as JSON (Recipes121). */
    public static Object[] modRecipes() {
        begin0();
        try {
            return new Object[] {Recipes121.list()};
        } finally {
            finish();
        }
    }

    /** The players a mod opened a screen for (a payload's, a key's) since the last call. */
    public static Object[] openedScreens() {
        return new Object[] {String.join(",", Screens121.takeOpened())};
    }

    /** The mods' biome modifications as data (Worldgen121.biomeChanges). */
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
            finish();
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
        boolean open;
        var sent = new java.util.ArrayList<Object[]>();
        synchronized (Mirror121.class) {
            sentByScreen = sent;
        }
        try {
            open = Screens121.input(player, input);
        } finally {
            synchronized (Mirror121.class) {
                sentByScreen = null;
            }
        }
        try {
            for (Object[] packet : sent) {
                String channel = (String) packet[1];
                if (!Loader121.get().receive(player, channel, (byte[]) packet[2])) {
                    emit("serverPacket", packet);
                }
            }
        } finally {
            finish();
        }
        var changed = new com.google.gson.JsonObject();
        var items = player.getInventory().items;
        for (int i = 0; i < given.length && i < items.size(); i++) {
            var now = items.get(i);
            if (!key(now).equals(given[i])) {
                changed.addProperty(Integer.toString(i), now.isEmpty() ? "" : Foreign121.out((net.minecraft.nbt.CompoundTag) now.save(Registries121.provider())));
            }
        }
        return new Object[] {open, changed.toString()};
    }

    /** Horizon's inventory onto the player: each slot's key as given, to tell which changed. */
    /** The stack a screen opened from the hand works on, per player, while that screen is open. */
    private static final java.util.Map<net.minecraft.server.level.ServerPlayer, net.minecraft.world.item.ItemStack> HELD_OPEN =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static String[] takeInventory(net.minecraft.server.level.ServerPlayer player, String json) {
        var items = player.getInventory().items;
        var slots = com.google.gson.JsonParser.parseString(json == null || json.isEmpty() ? "[]" : json).getAsJsonArray();
        String[] given = new String[Math.min(slots.size(), items.size())];
        var made = new net.minecraft.world.item.ItemStack[given.length];
        for (int i = 0; i < given.length; i++) {
            var slot = slots.get(i);
            var stack = net.minecraft.world.item.ItemStack.EMPTY;
            if (slot != null && slot.isJsonArray()) {
                var a = slot.getAsJsonArray();
                // The whole stack when Horizon gave it (one with components: a backpack's contents).
                String id = a.get(0).getAsString();
                var known = ResourceLocation.tryParse(id);
                // An item this game lacks (another runtime's, a 26.3 mod's) is carried as paper
                // holding it, so it can go into a backpack and come back out as itself.
                stack = a.size() > 3 ? stackOf(a.get(3).getAsString(), a.get(1).getAsInt())
                        : known == null || !BuiltInRegistries.ITEM.containsKey(known)
                                ? stackOf("{id:\"" + id.replace("\"", "") + "\",count:" + a.get(1).getAsInt() + "}", a.get(1).getAsInt())
                                : new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(known), a.get(1).getAsInt());
                if (a.size() <= 3 && a.get(2).getAsInt() > 0) stack.setDamageValue(a.get(2).getAsInt());
            }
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
        return BuiltInRegistries.ITEM.getKey(stack.getItem()) + "," + stack.getCount() + "," + stack.getDamageValue()
                + "," + stack.getComponentsPatch();
    }

    /**
     * A stack Horizon gave: an item's id, or the whole stack as SNBT ({@code {id, count,
     * components}}) when it has components, read with the game's own codec; its item alone
     * when the components don't read.
     */
    static net.minecraft.world.item.ItemStack stackOf(String item, int count) {
        if (item == null || item.isEmpty()) return net.minecraft.world.item.ItemStack.EMPTY;
        if (!item.startsWith("{")) {
            return new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(item)), count);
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
     * One server tick: Fabric's tick events, as the game's own loop fires them (start and end of
     * the server's tick, and of each level's), for mods that count ticks or run per-tick work.
     */
    public static Object[] serverTick(long gameTime) {
        begin0();
        var server = Server121.server();
        Server121.worldData.setGameTime(gameTime);
        var loader = Loader121.get();
        loader.serverTickStart(server);
        for (var level : new java.util.ArrayList<>(SERVER_LEVELS.values())) {
            loader.levelTickStart(level);
            runDueTicks(level, gameTime);
            loader.levelTickEnd(level);
        }
        loader.serverTickEnd(server);
        // The players with a key down or a click waiting: a client tick each (the mods' keys).
        Keys121.tick(new java.util.HashMap<>(PLAYERS));
        finish();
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
            // Horizon's copy, as it held it when the block went; else the mirror's own.
            BlockEntity kept = entity.isEmpty() ? null : load(level, pos, entity);
            if (kept == null) kept = KEPT.getOrDefault(level, Map.of()).get(k);
            if (kept != null) {
                ENTITIES.computeIfAbsent(level, l -> new HashMap<>()).put(k, kept);
            }
            try {
                old.onRemove(level, pos, now, false);
            } catch (RuntimeException | LinkageError e) {
                if (EVENT_FAILED.add("removed " + old.getBlock())) System.err.println("Mirror121: " + old + " going failed: " + e);
            }
            seen(level, pos, now);
            var made = ENTITIES.get(level);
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
    public static Object[] neighbours(String dimension, int[] positions) {
        begin0();
        try {
            ServerLevel level = level(dimension);
            int heard = 0;
            for (int i = 0; i + 2 < positions.length; i += 3) {
                BlockPos source = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
                BlockState from = level.getBlockState(source);
                for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                    BlockPos at = source.relative(side);
                    BlockState state = level.getBlockState(at);
                    if (state.isAir() || "minecraft".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) continue;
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
            finish();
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
        begin0();
        try {
            var in = com.google.gson.JsonParser.parseString(json.isEmpty() ? "{}" : json).getAsJsonObject();
            var event = new Event121(level(dimension), in);
            Loader121.get().event(name, event);
            return new Object[] {event.out.toString()};
        } catch (RuntimeException | LinkageError e) {
            if (EVENT_FAILED.add("event " + name)) System.err.println("Mirror121: the " + name + " event failed: " + e);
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
                            BuiltInRegistries.BLOCK.asLookup(), block, false).blockState();
                } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                    throw new IllegalArgumentException(block + ": " + e.getMessage());
                }
                params.withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.BLOCK_STATE, state)
                        .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.TOOL, held);
                if (who != null) {
                    who.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, held);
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
                    who.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, held);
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
            var id = ResourceLocation.parse(table);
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
        begin0();
        ServerLevel level = level(dimension);
        int ticked = 0;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            BlockPos pos = new BlockPos(positions[i], positions[i + 1], positions[i + 2]);
            BlockState state = blockState(level, pos);
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock block)) continue;
            BlockEntity entity = blockEntity(level, pos);
            if (entity == null) continue;
            String kind = String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()));
            if (TICK_FAILED.contains(kind)) continue;
            net.minecraft.world.level.block.entity.BlockEntityTicker ticker = block.getTicker(level, state, entity.getType());
            if (ticker == null) continue;
            try {
                ticker.tick(level, pos, blockState(level, pos), entity);
                ticked++;
            } catch (RuntimeException | LinkageError e) {
                if (TICK_FAILED.add(kind)) System.err.println("Mirror121: the tick of " + kind + " failed, and is left out from now on: " + e);
            }
        }
        finish();
        return new Object[] {ticked};
    }

    /**
     * Block ticks at {@code positions} (x, y, z each): {@code random} 0 runs the scheduled tick
     * ({@code BlockState.tick}, what a block asked for with scheduleTick), 1 the random tick
     * ({@code randomTick}: crops growing, leaves decaying). A block whose tick throws is said
     * once and left out. How many ran.
     */
    public static Object[] tickBlocks(String dimension, int[] positions, int random) {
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
}
