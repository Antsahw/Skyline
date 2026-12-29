package dev.horizonlab.platform120;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockEventData;
import net.minecraft.world.level.block.Block;

/**
 * The block events the mods ask for (`Level.blockEvent`: a bell rung, a lid, a pulley's rope): run at the level's next
 * tick as ServerLevel.runBlockEvents does, on the server's block and then on the players' client, which plays them.
 * Vanilla's blocks' are Horizon's.
 */
public final class BlockEvents120 {
    private BlockEvents120() {}

    private static final Map<ServerLevel, LinkedHashSet<BlockEventData>> ASKED = new java.util.WeakHashMap<>();
    private static final java.util.Set<Block> FAILED = new java.util.HashSet<>();

    public static synchronized void ask(ServerLevel level, BlockPos pos, Block block, int a, int b) {
        if ("minecraft".equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace())) return;
        ASKED.computeIfAbsent(level, l -> new LinkedHashSet<>()).add(new BlockEventData(pos.immutable(), block, a, b));
        Mirror120.ticksAsked();
    }

    /** Those asked for before this tick; what they ask for in turn waits for the next. */
    static void run(ServerLevel level) {
        List<BlockEventData> events;
        synchronized (BlockEvents120.class) {
            var asked = ASKED.remove(level);
            if (asked == null) return;
            events = List.copyOf(asked);
        }
        for (var event : events) {
            try {
                var before = Mirror120.blockState(level, event.pos());
                if (!before.is(event.block()) || !before.triggerEvent(level, event.pos(), event.paramA(), event.paramB())) continue;
                var player = Mirror120.somebodyIn(level);
                if (player == null) continue;
                var state = Mirror120.blockState(level, event.pos());
                Screens120.clientPlayer(player);
                Mirror120.in(true, level, () -> state.triggerEvent(net.minecraft.client.Minecraft.getInstance().level, event.pos(), event.paramA(), event.paramB()));
            } catch (RuntimeException | LinkageError e) {
                if (FAILED.add(event.block())) System.err.println("BlockEvents120: " + BuiltInRegistries.BLOCK.getKey(event.block()) + " failed: " + e);
            }
        }
    }
}
