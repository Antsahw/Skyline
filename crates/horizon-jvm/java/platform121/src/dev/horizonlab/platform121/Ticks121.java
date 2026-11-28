package dev.horizonlab.platform121;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;

/**
 * A mirror level's scheduled ticks. A level's ticks live in containers, one per loaded chunk, and
 * a tick scheduled where there is none is dropped; Horizon holds the chunks, so a container is
 * made the first time something is scheduled in a chunk.
 */
public final class Ticks121<T> extends LevelTicks<T> {
    private final Set<Long> chunks = new HashSet<>();

    public Ticks121() {
        super(pos -> true, () -> net.minecraft.util.profiling.InactiveProfiler.INSTANCE);
    }

    @Override
    public void schedule(ScheduledTick<T> tick) {
        ChunkPos chunk = new ChunkPos(tick.pos());
        if (chunks.add(chunk.toLong())) addContainer(chunk, new LevelChunkTicks<>());
        super.schedule(tick);
    }
}
