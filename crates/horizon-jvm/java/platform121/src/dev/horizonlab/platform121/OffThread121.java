package dev.horizonlab.platform121;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The level as a mod's own threads read it (Ars Nouveau's and MineColonies' path finding): Horizon is only asked on the
 * thread its calls run on, so theirs read whole sections as they were a moment ago. One not read yet is asked for on the
 * side while Horizon waits for an answer from here ({@link Mirror121#aside}), else at its next call ({@link #serve}); a
 * reader waits a little for that, and takes air when it doesn't come.
 */
final class OffThread121 {
    private OffThread121() {}

    private record Where(String dimension, long section) {}

    private record Section(BlockState[] states, long when) {}

    private record Wanted(Where where, CompletableFuture<BlockState[]> answer) {}

    private static final long FRESH = 1_000_000_000L;
    private static final int KEPT = 2048;
    private static final Map<Where, Section> SECTIONS = new ConcurrentHashMap<>();
    private static final Map<Where, Wanted> WANTED = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<Wanted> QUEUE = new ConcurrentLinkedQueue<>();

    static BlockState blockState(Level level, BlockPos pos) {
        var where = new Where(Mirror121.dimension(level), BlockPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4));
        var section = SECTIONS.get(where);
        var states = section != null && System.nanoTime() - section.when() < FRESH ? section.states() : read(where);
        // Late: as it was before, sooner than nothing.
        if (states == null && section != null) states = section.states();
        return states == null ? Blocks.AIR.defaultBlockState() : states[(pos.getY() & 15) << 8 | (pos.getZ() & 15) << 4 | pos.getX() & 15];
    }

    private static BlockState[] read(Where where) {
        var states = section(where, Mirror121.aside.apply("section", at(where)));
        if (states != null) return states;
        var wanted = WANTED.computeIfAbsent(where, w -> {
            var one = new Wanted(w, new CompletableFuture<>());
            QUEUE.add(one);
            return one;
        });
        try {
            return wanted.answer().get(300, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            return null;
        }
    }

    /** What other threads wait for, asked now: on Horizon's own thread, as one of its calls begins. */
    static void serve() {
        if (QUEUE.isEmpty() || Mirror121.call == null) return;
        for (int i = 0; i < 64; i++) {
            var wanted = QUEUE.poll();
            if (wanted == null) return;
            WANTED.remove(wanted.where(), wanted);
            Object[] answer = null;
            try {
                answer = Mirror121.call.apply("section", at(wanted.where()));
            } catch (RuntimeException e) {
                // Air, as for a place that isn't loaded.
            }
            wanted.answer().complete(section(wanted.where(), answer));
        }
    }

    private static Object[] at(Where where) {
        return new Object[] {where.dimension(), BlockPos.getX(where.section()) << 4, BlockPos.getY(where.section()) << 4, BlockPos.getZ(where.section()) << 4};
    }

    private static BlockState[] section(Where where, Object[] answer) {
        var states = Mirror121.sectionOf(answer);
        if (states == null) return null;
        if (SECTIONS.size() > KEPT) SECTIONS.clear();
        SECTIONS.put(where, new Section(states, System.nanoTime()));
        return states;
    }
}
