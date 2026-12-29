package dev.horizonlab.platform121;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * Chunk tickets the mods hold: vanilla's (ServerChunkCache.addRegionTicket) and the loader's chunk manager's, which come
 * the same way (AE2's spatial anchor, a chunk loader). One that lasts keeps its chunks loaded in Horizon until its last
 * owner lets go; one that runs out by itself (a teleport loading where it lands) asks for nothing Horizon doesn't do.
 */
public final class Tickets121 {
    private Tickets121() {}

    private record Spot(String dimension, long chunk) {}

    private record Owner(TicketType<?> type, long at, int distance, Object key) {}

    private static final Map<Spot, Set<Owner>> HELD = new HashMap<>();

    public static synchronized void ticket(ServerLevel level, TicketType<?> type, ChunkPos pos, int distance, Object key, boolean on) {
        if (type.timeout() != 0 || Mirror121.clientHalf) return;
        // Entities tick two chunks inside a ticket's reach (ChunkLevel): those are what it is taken for.
        int reach = Math.max(0, distance - 2);
        var owner = new Owner(type, pos.toLong(), distance, key);
        String dimension = level.dimension().location().toString();
        for (int x = pos.x - reach; x <= pos.x + reach; x++) {
            for (int z = pos.z - reach; z <= pos.z + reach; z++) {
                var chunk = new ChunkPos(x, z);
                var spot = new Spot(dimension, chunk.toLong());
                var owners = HELD.computeIfAbsent(spot, s -> new HashSet<>());
                boolean before = !owners.isEmpty();
                if (on) owners.add(owner);
                else owners.remove(owner);
                boolean now = !owners.isEmpty();
                if (!now) HELD.remove(spot);
                // (One let go that isn't known here was taken before the world was last closed.)
                if (on ? !before : !now) Mirror121.forceChunk(level, chunk, on);
            }
        }
    }
}
