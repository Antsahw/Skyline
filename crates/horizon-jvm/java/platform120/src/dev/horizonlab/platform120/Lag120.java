package dev.horizonlab.platform120;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;

/**
 * What the mods' time goes to, when asked (`tools/java_bridge/lag.py`): a file `lag-request` in the runtime's folder, how
 * many seconds in it, starts it; `lag-report` is the answer, a line each: what kind, its name, nanoseconds, how many times.
 * Off, it costs one look for the file a second.
 */
public final class Lag120 {
    private Lag120() {}

    private static final Path REQUEST = Path.of("lag-request"), REPORT = Path.of("lag-report");
    static volatile boolean on;
    private static long from, until, looked;
    /** By kind and name: nanoseconds, times. */
    private static final Map<String, long[]> SPENT = new HashMap<>();
    /** By block entity or entity, where it is. */
    private static final Map<Object, long[]> EACH = new java.util.IdentityHashMap<>();

    static synchronized void spent(String kind, String name, long since) {
        if (!on) return;
        var one = SPENT.computeIfAbsent(kind + "\t" + name, k -> new long[2]);
        one[0] += System.nanoTime() - since;
        one[1]++;
    }

    private static int depth;

    /** Horizon calls the mods' side: when it began, 0 when nobody asks or it is inside another call. */
    public static final java.util.function.LongSupplier BEGAN = () -> depth++ == 0 && on ? System.nanoTime() : 0;
    /** That call is over: its name, and what BEGAN gave. */
    public static final java.util.function.BiConsumer<String, Long> ENDED = (method, began) -> {
        depth--;
        if (began != 0) spent("call", method, began);
    };

    /** What the mods' side asks Horizon through, timed. */
    public static java.util.function.BiFunction<String, Object[], Object[]> asking(java.util.function.BiFunction<String, Object[], Object[]> call) {
        return (question, asked) -> {
            if (!on) return call.apply(question, asked);
            long began = System.nanoTime();
            try {
                return call.apply(question, asked);
            } finally {
                spent("ask", question, began);
            }
        };
    }

    static synchronized void spentOn(Object one, long since) {
        if (!on) return;
        var at = EACH.computeIfAbsent(one, k -> new long[2]);
        at[0] += System.nanoTime() - since;
        at[1]++;
    }

    /** The mods' server is about to tick (on 1.20.1 a level of it). */
    static synchronized void tick(String dimension) {
        long now = System.nanoTime();
        if (on) {
            SPENT.computeIfAbsent("tick\t" + dimension, k -> new long[2])[1]++;
            if (now >= until) write(now);
        } else if (now - looked > 1_000_000_000L) {
            looked = now;
            if (!Files.exists(REQUEST)) return;
            try {
                long seconds = Math.max(1, Math.min(120, Long.parseLong(Files.readString(REQUEST).trim())));
                Files.delete(REQUEST);
                Files.deleteIfExists(REPORT);
                from = now;
                until = now + seconds * 1_000_000_000L;
                on = true;
            } catch (java.io.IOException | NumberFormatException e) {
                System.err.println("Lag120: " + e);
            }
        }
    }

    private static void write(long now) {
        on = false;
        var out = new StringBuilder("time\t\t").append(now - from).append("\t1\n");
        for (var e : SPENT.entrySet()) out.append(e.getKey()).append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\n');
        for (var e : EACH.entrySet()) {
            BlockPos at;
            String kind, id;
            if (e.getKey() instanceof net.minecraft.world.level.block.entity.BlockEntity machine) {
                kind = "machine";
                id = String.valueOf(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(machine.getBlockState().getBlock()));
                at = machine.getBlockPos();
            } else if (e.getKey() instanceof net.minecraft.world.entity.Entity entity) {
                kind = "entity";
                id = String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
                at = entity.blockPosition();
            } else {
                continue;
            }
            out.append(kind).append('\t').append(id).append(' ').append(at.getX()).append(' ').append(at.getY()).append(' ').append(at.getZ())
                    .append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\n');
        }
        SPENT.clear();
        EACH.clear();
        try {
            // Whole when it is there.
            var part = Path.of("lag-report.part");
            Files.writeString(part, out);
            Files.move(part, REPORT, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException e) {
            System.err.println("Lag120: " + e);
        }
    }
}
