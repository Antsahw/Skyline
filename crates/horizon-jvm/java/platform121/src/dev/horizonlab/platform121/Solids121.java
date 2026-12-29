package dev.horizonlab.platform121;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * What of the mods' entities a player bumps into and stands on: the box of one that says so
 * (Entity.canBeCollidedWith), and of an entity made of blocks (Create's contraptions: a piston's
 * load, a lift, a train's carriage) each of its blocks where it is now. Horizon's game moves the
 * player against them, and with the one they stand on.
 */
final class Solids121 {
    private Solids121() {}

    /** Boxes this near a player are told, in blocks from them. */
    private static final double NEAR = 5;
    private static final int MOST_BLOCKS = 8192;
    /** Eight numbers each: the entity's id, which of its boxes, and the box. */
    static final int EACH = 8;

    /** An entity's blocks by where they are in it, and that place in the world; null for one not made of blocks. */
    private record Built(Map<BlockPos, ?> blocks, Method toWorld) {}

    /** Of `entities`, near the players and Horizon's own mobs and items at `others` (x, y, z each). */
    static double[] near(List<Entity> entities, List<net.minecraft.server.level.ServerPlayer> who, double[] others) {
        var players = new java.util.ArrayList<AABB>();
        for (var player : who) players.add(player.getBoundingBox().inflate(NEAR));
        for (int i = 0; i + 2 < others.length; i += 3) {
            players.add(new AABB(others[i] - 1.5, others[i + 1] - 1.5, others[i + 2] - 1.5, others[i] + 1.5, others[i + 1] + 1.5, others[i + 2] + 1.5));
        }
        if (players.isEmpty()) return new double[0];
        var out = new it.unimi.dsi.fastutil.doubles.DoubleArrayList();
        for (Entity entity : entities) {
            if (entity.isRemoved()) continue;
            boolean close = false;
            var around = entity.getBoundingBox();
            for (var place : players) close |= around.intersects(place);
            if (!close) continue;
            try {
                var built = built(entity);
                if (built != null) blocks(entity, built, players, out);
                else if (entity.canBeCollidedWith()) add(out, entity, 0, entity.getBoundingBox());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                NOT_BUILT.put(entity.getClass(), Boolean.TRUE);
                System.out.println("Solids121: " + entity.getClass().getName() + " gives no boxes: " + e);
            }
        }
        return out.toDoubleArray();
    }

    private static final Map<Class<?>, Boolean> NOT_BUILT = new java.util.concurrent.ConcurrentHashMap<>();

    /** By shape rather than by name: `getContraption().getBlocks()` and `toGlobalVector(Vec3, float)`. */
    private static Built built(Entity entity) throws ReflectiveOperationException {
        if (NOT_BUILT.containsKey(entity.getClass())) return null;
        Method contraption, toWorld;
        try {
            contraption = entity.getClass().getMethod("getContraption");
            toWorld = entity.getClass().getMethod("toGlobalVector", Vec3.class, float.class);
        } catch (NoSuchMethodException e) {
            NOT_BUILT.put(entity.getClass(), Boolean.TRUE);
            return null;
        }
        Object made = contraption.invoke(entity);
        if (made == null || !(made.getClass().getMethod("getBlocks").invoke(made) instanceof Map<?, ?> blocks) || blocks.isEmpty()) return null;
        @SuppressWarnings("unchecked")
        var typed = (Map<BlockPos, ?>) blocks;
        return new Built(typed, toWorld);
    }

    private static void blocks(Entity entity, Built built, List<AABB> players,
            it.unimi.dsi.fastutil.doubles.DoubleArrayList out) throws ReflectiveOperationException {
        if (built.blocks().size() > MOST_BLOCKS) return;
        // Turned by quarters a box is a box again; between them its blocks keep their upright shape
        // where they have turned to, which leaves a platform's top level.
        Vec3 origin = world(entity, built, Vec3.ZERO), x = world(entity, built, new Vec3(1, 0, 0)).subtract(origin);
        boolean quarters = Math.max(Math.abs(x.x), Math.max(Math.abs(x.y), Math.abs(x.z))) > 0.999;
        for (var entry : built.blocks().entrySet()) {
            BlockPos at = entry.getKey();
            Vec3 where = world(entity, built, Vec3.atCenterOf(at));
            if (!near(where, players)) continue;
            BlockState state = ((net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo) entry.getValue()).state();
            int box = 0;
            for (AABB shape : state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
                Vec3 middle = shape.getCenter().add(at.getX(), at.getY(), at.getZ());
                Vec3 half = new Vec3(shape.getXsize() / 2, shape.getYsize() / 2, shape.getZsize() / 2);
                Vec3 now = world(entity, built, middle);
                if (quarters) {
                    Vec3 turned = world(entity, built, middle.add(half)).subtract(now);
                    half = new Vec3(Math.abs(turned.x), Math.abs(turned.y), Math.abs(turned.z));
                }
                add(out, entity, at.hashCode() * 31 + box++, new AABB(now.subtract(half), now.add(half)));
            }
        }
    }

    private static Vec3 world(Entity entity, Built built, Vec3 local) throws ReflectiveOperationException {
        return (Vec3) built.toWorld().invoke(entity, local, 1f);
    }

    private static boolean near(Vec3 where, List<AABB> players) {
        for (var place : players) {
            if (place.contains(where)) return true;
        }
        return false;
    }

    private static void add(it.unimi.dsi.fastutil.doubles.DoubleArrayList out, Entity entity, int which, AABB box) {
        out.add(entity.getId());
        out.add(which);
        out.add(box.minX);
        out.add(box.minY);
        out.add(box.minZ);
        out.add(box.maxX);
        out.add(box.maxY);
        out.add(box.maxZ);
    }
}
