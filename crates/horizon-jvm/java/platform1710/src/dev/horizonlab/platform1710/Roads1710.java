package dev.horizonlab.platform1710;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * LOTR's roads, asked for quickly: `LOTRRoads.isRoadNear` went through every road point of three by three thousand blocks
 * for each column of land made, several times a column, which was half of the time Middle-earth's land took. The points are
 * put in cells of 64 blocks here, and only those a road can be near in are looked at: the same answer, to the bit.
 */
public final class Roads1710 {
    private Roads1710() {}

    private static final int BITS = 6;
    /** As far as its lists reach for certain (they hold what is up to 500 blocks from any place that asks for them). */
    private static final int FARTHEST = 480;

    private record Grid(Object of, Map<?, ?> lists, int size, Map<Long, double[]> cells) {}

    private static volatile Grid grid;
    private static java.lang.reflect.Method slow;

    /** In the place of `isRoadNear(x, z, radius)`: the nearest road point's distance squared over the radius squared, or -1. */
    public static float near(Object points, int x, int z, int radius) {
        if (radius > FARTHEST || points == null) return itself(x, z, radius);
        Grid g = grid;
        if (g == null || g.of != points || g.size != g.lists.size()) {
            Map<?, ?> lists = (Map<?, ?>) Content1710.field(points, "pointMap");
            if (lists == null) return itself(x, z, radius);
            try {
                grid = g = new Grid(points, lists, lists.size(), cells(lists));
            } catch (ReflectiveOperationException e) {
                return itself(x, z, radius);
            }
        }
        double most = radius * radius;
        float best = -1;
        for (int cx = x - radius >> BITS, x1 = x + radius >> BITS; cx <= x1; cx++) {
            for (int cz = z - radius >> BITS, z1 = z + radius >> BITS; cz <= z1; cz++) {
                double[] c = g.cells.get(key(cx, cz));
                if (c == null) continue;
                for (int i = 0; i < c.length; i += 2) {
                    double dx = c[i] - x, dz = c[i + 1] - z, d = dx * dx + dz * dz;
                    if (d >= most) continue;
                    float part = (float) (d / most);
                    if (best == -1 || part < best) best = part;
                }
            }
        }
        return best;
    }

    private static long key(int cx, int cz) {
        return (long) cx << 32 | cz & 0xFFFFFFFFL;
    }

    private static Map<Long, double[]> cells(Map<?, ?> lists) throws ReflectiveOperationException {
        Class<?> point = World1710.type("lotr.common.world.map.LOTRRoads$RoadPoint");
        java.lang.reflect.Field px = point.getField("x"), pz = point.getField("z");
        Map<Long, double[]> cells = new HashMap<>();
        Map<Long, Integer> sizes = new HashMap<>();
        for (Map.Entry<?, ?> e : lists.entrySet()) {
            Map.Entry<?, ?> at = (Map.Entry<?, ?>) e.getKey();
            for (Object p : (List<?>) e.getValue()) {
                double x = px.getDouble(p), z = pz.getDouble(p);
                // Each is in the nine lists around it: taken from its own.
                if ((int) Math.round(x / 1000) != (Integer) at.getKey() || (int) Math.round(z / 1000) != (Integer) at.getValue()) continue;
                long k = key((int) Math.floor(x) >> BITS, (int) Math.floor(z) >> BITS);
                int n = sizes.getOrDefault(k, 0);
                double[] c = cells.get(k);
                if (c == null || n + 2 > c.length) cells.put(k, c = c == null ? new double[32] : Arrays.copyOf(c, c.length * 2));
                c[n] = x;
                c[n + 1] = z;
                sizes.put(k, n + 2);
            }
        }
        for (Map.Entry<Long, double[]> e : cells.entrySet()) e.setValue(Arrays.copyOf(e.getValue(), sizes.get(e.getKey())));
        return cells;
    }

    /** Their own way (kept as `isRoadNearSlow`). */
    static float itself(int x, int z, int radius) {
        try {
            if (slow == null) slow = World1710.type("lotr.common.world.map.LOTRRoads").getMethod("isRoadNearSlow", int.class, int.class, int.class);
            return (Float) slow.invoke(null, x, z, radius);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object points() throws Exception {
        java.lang.reflect.Field f = World1710.type("lotr.common.world.map.LOTRRoads").getDeclaredField("roadPointDatabase");
        f.setAccessible(true);
        return f.get(null);
    }

    /** For a test: how many of `n` places about the map are answered otherwise than by their own way. */
    static String check(int n) throws Exception {
        Object points = points();
        java.util.Random random = new java.util.Random(1);
        int[] radii = {4, 16, 32, 100, 256, 480};
        int wrong = 0, met = 0;
        List<double[]> some = new java.util.ArrayList<>();
        near(points, 0, 0, 4);
        for (double[] c : grid.cells.values()) if (random.nextInt(50) == 0) some.add(c);
        for (int i = 0; i < n; i++) {
            double[] c = some.get(random.nextInt(some.size()));
            int radius = radii[random.nextInt(radii.length)], off = radius * 2 + 8;
            int x = (int) c[0] + random.nextInt(off * 2) - off, z = (int) c[1] + random.nextInt(off * 2) - off;
            float a = near(points, x, z, radius), b = itself(x, z, radius);
            if (Float.compare(a, b) != 0) wrong++;
            if (b >= 0) met++;
        }
        return wrong + " wrong of " + n + ", a road near " + met + " of them; " + grid.cells.size() + " cells";
    }
}
