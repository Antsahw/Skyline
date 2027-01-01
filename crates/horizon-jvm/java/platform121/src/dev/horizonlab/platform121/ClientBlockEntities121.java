package dev.horizonlab.platform121;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;

/**
 * The client's own copies of the mods' block entities, for their renderers (the 26.3 bridge's
 * HorizonClientBlockEntities): made by the block entity's type, loaded from what the server would
 * send, ticked by the block's client ticker. A mod keeps what only its renderer needs there (the
 * level a tank's fluid is drawn at), which the server's own object never has.
 *
 * <p>There is no client level here: a copy stands in the mirror's, which says it is a client's
 * while a copy loads or ticks, and what the copy then does to the world is dropped, as a
 * client's prediction is ({@link Mirror121#clientHalf}). A type whose copy fails is drawn from
 * the server's object, as before.
 */
final class ClientBlockEntities121 {
    private ClientBlockEntities121() {}

    /** How long one call ticks copies; those left out tick at the next. */
    private static final long TICK_NANOS = 8_000_000L;
    private static final int MOST_TICKS = 4;
    /** Copies not drawn for this long (in ticks) are let go. */
    private static final int KEEP = 200;

    private static final class Copy {
        BlockEntity entity;
        int data;
        long tickedAt;
        long usedAt;
    }

    private static final Map<Level, Map<Long, Copy>> COPIES = new java.util.IdentityHashMap<>();
    private static final Set<BlockEntityType<?>> FAILED = new HashSet<>();
    private static long started;

    /** Block entities that told those who see them of a change (sendBlockUpdated) since they were last looked at. */
    private static final Set<BlockEntity> TOLD = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    /** What each that ever told shows a client beyond what it saves (a hash of its update tag). */
    private static final Map<BlockEntity, Integer> SHOWN = new java.util.WeakHashMap<>();

    static void told(BlockEntity server) {
        TOLD.add(server);
    }

    /**
     * What a client has of `server`, as a hash: what it saves, and what it sends clients alone (Create's station: whether
     * its train can be taken apart), asked for again only once it told of a change, as only then a client hears of it.
     */
    static int data(Level level, BlockEntity server) {
        int data = server.saveWithoutMetadata(level.registryAccess()).hashCode();
        if (TOLD.remove(server)) SHOWN.put(server, server.getUpdateTag(level.registryAccess()).hashCode());
        return data * 31 + SHOWN.getOrDefault(server, 0);
    }

    /** Another world: every copy is made again. */
    static void forget() {
        COPIES.clear();
    }

    /** How long a tick's {@link #tickNear} may take, and which of them is first this time. */
    private static final long NEAR_NANOS = 1_000_000L;
    private static int first;
    /** Whether a client ticks the block entity of a block in this state. */
    private static final Map<net.minecraft.world.level.block.state.BlockState, Boolean> TICKS = new java.util.IdentityHashMap<>();

    /**
     * The client's tick of the block entities at `positions` (x, y, z each), near a player: what a machine shows and plays by
     * itself (a cooking pot's steam, a fan's air) goes to Horizon. Those drawn by code tick here too, and no second time as
     * they are drawn.
     */
    static void tickNear(Level level, int[] positions) {
        int count = positions.length / 3;
        if (count == 0) return;
        // What `tick` counts from: less is left of its time.
        long begun = System.nanoTime();
        started = begun + NEAR_NANOS - TICK_NANOS;
        long now = level.getGameTime();
        for (int i = 0; i < count; i++) {
            int at = (first + i) % count * 3;
            if (System.nanoTime() - begun > NEAR_NANOS) {
                // The others first next time.
                first = at / 3;
                return;
            }
            BlockPos pos = new BlockPos(positions[at], positions[at + 1], positions[at + 2]);
            BlockEntity server = level.getBlockEntity(pos);
            if (server == null || FAILED.contains(server.getType()) || !ticks(level, server)) continue;
            var copies = COPIES.get(level);
            var copy = copies == null ? null : copies.get(pos.asLong());
            // Written out to see whether it changed: once it said so, and now and then.
            boolean look = copy == null || TOLD.contains(server) || Math.floorMod(now + pos.hashCode(), 20) == 0;
            of(server, look ? data(level, server) : copy.data);
        }
        first = 0;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean ticks(Level level, BlockEntity server) {
        return TICKS.computeIfAbsent(server.getBlockState(), state -> {
            if (!(state.getBlock() instanceof EntityBlock block)) return false;
            var access = (dev.horizonlab.platform121.mixin.LevelAccess) level;
            access.horizon$setClientSide(true);
            try {
                return block.getTicker(level, state, (BlockEntityType) server.getType()) != null;
            } catch (RuntimeException | LinkageError e) {
                return false;
            } finally {
                access.horizon$setClientSide(false);
            }
        });
    }

    /** A call that draws: copies tick within its budget, and those long unused go. */
    static void begin(Level level) {
        started = System.nanoTime();
        var copies = COPIES.get(level);
        long now = level.getGameTime();
        if (copies != null && now % 40 < 2) copies.values().removeIf(c -> Math.abs(now - c.usedAt) > KEEP);
    }

    /** The copy at `pos`, if there is one (Level.getBlockEntity in the client's half). */
    static BlockEntity at(Level level, BlockPos pos) {
        var copies = COPIES.get(level);
        var copy = copies == null ? null : copies.get(pos.asLong());
        if (copy == null) return null;
        // Another block stands there by now, one no code draws, so its copy wasn't made anew.
        if (!copy.entity.getType().isValid(Mirror121.blockState(level, pos))) {
            copies.remove(pos.asLong());
            return null;
        }
        return copy.entity;
    }

    /**
     * The block entity a client level has at `pos`, as the server's is this tick: the same object
     * from one tick to the next, as a client's is (a value box remembers the side clicked).
     */
    static BlockEntity current(Level level, BlockPos pos) {
        var copies = COPIES.get(level);
        var copy = copies == null ? null : copies.get(pos.asLong());
        if (copy != null && copy.usedAt == level.getGameTime()) return copy.entity;
        // The server's own, not the copy the client's half is answered with.
        boolean half = Mirror121.clientHalf;
        Mirror121.half(false);
        BlockEntity server;
        try {
            server = level.getBlockEntity(pos);
        } finally {
            Mirror121.half(half);
        }
        if (server == null) {
            if (copy != null) copies.remove(pos.asLong());
            return null;
        }
        if (server.getLevel() == null) server.setLevel(level);
        return of(server, data(level, server));
    }

    /** The client's copy of `server`, holding what it holds (`data`, a hash of it) and ticked to now; `server` when it has none. */
    static BlockEntity of(BlockEntity server, int data) {
        if (FAILED.contains(server.getType())) return server;
        Level level = server.getLevel();
        long now = level.getGameTime();
        BlockPos pos = server.getBlockPos();
        var copies = COPIES.computeIfAbsent(level, l -> new HashMap<>());
        Copy copy = copies.get(pos.asLong());
        var access = (dev.horizonlab.platform121.mixin.LevelAccess) level;
        boolean before = Mirror121.clientHalf;
        Mirror121.half(true);
        access.horizon$setClientSide(true);
        try {
            if (copy == null || copy.entity.getType() != server.getType()) {
                BlockEntity made = server.getType().create(pos.immutable(), server.getBlockState());
                if (made == null) return server;
                copy = new Copy();
                copy.entity = made;
                copy.data = data;
                copy.tickedAt = now - 1;
                made.setLevel(level);
                made.loadWithComponents(server.getUpdateTag(level.registryAccess()), level.registryAccess());
                Loader121.get().clientLoad(made, server, true);
                copies.put(pos.asLong(), copy);
            }
            copy.usedAt = now;
            if (copy.entity.getBlockState() != server.getBlockState()) copy.entity.setBlockState(server.getBlockState());
            if (copy.data != data) {
                copy.data = data;
                Loader121.get().clientLoad(copy.entity, server, false);
            }
            tick(level, copy, now);
            return copy.entity;
        } catch (RuntimeException | LinkageError e) {
            copies.remove(pos.asLong());
            if (FAILED.add(server.getType())) {
                System.out.println("ClientBlockEntities121: " + BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(server.getType())
                        + " has no client copy, its server one is drawn: " + e);
                int shown = 0;
                for (StackTraceElement at : e.getStackTrace()) {
                    System.out.println("    at " + at);
                    if (++shown >= 8) break;
                }
            }
            return server;
        } finally {
            access.horizon$setClientSide(false);
            Mirror121.half(before);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void tick(Level level, Copy copy, long now) {
        long due = Math.min(MOST_TICKS, now - copy.tickedAt);
        if (due < 0) due = 1;
        if (due == 0 || System.nanoTime() - started > TICK_NANOS) return;
        copy.tickedAt = now;
        var state = copy.entity.getBlockState();
        if (!(state.getBlock() instanceof EntityBlock block)) return;
        BlockEntityTicker ticker = block.getTicker(level, state, copy.entity.getType());
        if (ticker == null) return;
        for (long i = 0; i < due; i++) ticker.tick(level, copy.entity.getBlockPos(), state, copy.entity);
    }
}
