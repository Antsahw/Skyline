package dev.horizonlab.platform121;

import dev.horizonlab.platform121.mixin.LevelAccess;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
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
    private static final Map<Level, Map<Long, BlockState>> WRITES = new java.util.IdentityHashMap<>();
    private static final Map<Level, Map<Long, BlockState>> READS = new java.util.IdentityHashMap<>();

    private static sun.misc.Unsafe unsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T make(Class<T> type) {
        try {
            return (T) unsafe().allocateInstance(type);
        } catch (InstantiationException e) {
            throw new IllegalStateException(e);
        }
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
            access.horizon$setDimensionType(Registries121.provider().lookupOrThrow(Registries.DIMENSION_TYPE)
                    .getOrThrow(BuiltinDimensionTypes.OVERWORLD));
            MIRRORS.add(level);
            return level;
        });
    }

    /** A call's start: what the last call read and wrote is forgotten (Horizon holds it now). */
    public static synchronized void begin() {
        if (!standalone) WRITES.clear();
        READS.clear();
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
            state = answer == null || answer.length == 0 ? Blocks.AIR.defaultBlockState() : state((String) answer[0]);
            read.put(k, state);
        }
        return state;
    }

    /** Level.setBlock on a mirror level: kept for this call, sent to Horizon at its end. */
    public static synchronized boolean setBlock(Level level, BlockPos pos, BlockState state, int flags) {
        if (level.isOutsideBuildHeight(pos)) return false;
        BlockState before = blockState(level, pos);
        if (before == state) return false;
        WRITES.computeIfAbsent(level, l -> new HashMap<>()).put(key(pos), state);
        if (!standalone && event != null) {
            event.accept("setBlock", new Object[] {dimension(level), pos.getX(), pos.getY(), pos.getZ(), name(state), flags});
        }
        return true;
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

    /** A state by name; air for a block this game doesn't have. */
    public static synchronized BlockState state(String name) {
        BlockState known = STATES.get(name);
        if (known != null) return known;
        BlockState parsed;
        try {
            parsed = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), name, false).blockState();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            if (UNKNOWN.add(name)) System.err.println("Mirror121: no block state " + name + ": " + e.getMessage());
            parsed = Blocks.AIR.defaultBlockState();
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
        return new Object[] {String.valueOf(level(dimension).setBlock(new BlockPos(x, y, z), state(state), 3))};
    }

    private static void begin0() {
        begin();
    }
}
