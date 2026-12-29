package dev.horizonlab.platform120;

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
public final class Ticks120<T> extends LevelTicks<T> {
    private final Set<Long> chunks = new HashSet<>();
    private final java.util.Map<Long, LevelChunkTicks<T>> containers = new java.util.HashMap<>();

    public Ticks120() {
        super(pos -> true, () -> net.minecraft.util.profiling.InactiveProfiler.INSTANCE);
    }

    @Override
    public void schedule(ScheduledTick<T> tick) {
        if (Mirror120.clientHalf) return;
        ChunkPos chunk = new ChunkPos(tick.pos());
        if (chunks.add(chunk.toLong())) {
            var container = new LevelChunkTicks<T>();
            containers.put(chunk.toLong(), container);
            addContainer(chunk, container);
        }
        super.schedule(tick);
        // A mod set that listens to no ticks is asked for one only now and then.
        Mirror120.ticksAsked();
    }

    /**
     * The ticks still waiting, as JSON {chunk: SNBT of the saved ticks} (their delays counted from
     * `gameTime`, as a chunk saves them).
     */
    public String save(long gameTime, java.util.function.Function<T, String> name) {
        var out = new com.google.gson.JsonObject();
        for (var entry : containers.entrySet()) {
            var list = entry.getValue().save(gameTime, name);
            if (!list.isEmpty()) out.addProperty(Long.toString(entry.getKey()), list.toString());
        }
        return out.toString();
    }

    /** Ticks saved by {@link #save}, scheduled again to run `delay` ticks after `gameTime`. */
    public void load(String json, long gameTime, java.util.function.Function<String, java.util.Optional<T>> parse) {
        var in = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        for (var entry : in.entrySet()) {
            try {
                var list = (net.minecraft.nbt.ListTag) net.minecraft.nbt.TagParser.parseTag("{l:" + entry.getValue().getAsString() + "}").get("l");
                ChunkPos chunk = new ChunkPos(Long.parseLong(entry.getKey()));
                var container = LevelChunkTicks.load(list, parse, chunk);
                container.unpack(gameTime);
                containers.put(chunk.toLong(), container);
                chunks.add(chunk.toLong());
                addContainer(chunk, container);
            } catch (Exception e) {
                System.err.println("Ticks120: scheduled ticks of chunk " + entry.getKey() + " were not read: " + e);
            }
        }
    }
}
