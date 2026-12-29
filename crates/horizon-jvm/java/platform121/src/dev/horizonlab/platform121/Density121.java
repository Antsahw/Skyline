package dev.horizonlab.platform121;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * One terrain height, asked for by a mod, costs vanilla a copy of the whole noise tree: what its parts share is walked
 * again for each, and every node of the copy is looked up by a hash of all below it. With a few biome mods that is most
 * of the time a river's course takes. While {@link #sharing}, a shared part is copied once and only the nodes the copy
 * changes are looked up; the heights are the same.
 */
public final class Density121 {
    private Density121() {}

    /** On the kinds of node {@code NoiseChunk.wrap} puts something else in place of. */
    public interface Replaced {}

    private static final ThreadLocal<Map<Object, Map<DensityFunction, DensityFunction>>> COPIES = new ThreadLocal<>();

    static <T> T sharing(Supplier<T> heights) {
        var before = COPIES.get();
        COPIES.set(new IdentityHashMap<>());
        try {
            return heights.get();
        } finally {
            if (before == null) COPIES.remove();
            else COPIES.set(before);
        }
    }

    /** What `visitor` has made of the parts it met, or null outside {@link #sharing}. */
    public static Map<DensityFunction, DensityFunction> copies(Object visitor) {
        var copies = COPIES.get();
        return copies == null ? null : copies.computeIfAbsent(visitor, v -> new IdentityHashMap<>());
    }

    /** Whether the copy of `node` is the node itself: vanilla's own, of a kind nothing is put in place of. */
    public static boolean itself(DensityFunction node) {
        return COPIES.get() != null && !(node instanceof Replaced) && node.getClass().getName().startsWith("net.minecraft.");
    }
}
