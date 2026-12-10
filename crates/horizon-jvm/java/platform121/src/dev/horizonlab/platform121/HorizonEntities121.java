package dev.horizonlab.platform121;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

/**
 * Horizon's own entities (its mobs and dropped items) as the mods' code finds them in a box
 * (a vacuum hopper's items, a mob grinder's mobs): stand-ins kept by Horizon's id, at their
 * place with their health or stack. What the mods' code did to them in the call (an item
 * taken or shrunk, a mob hurt, an entity removed or moved) is told back when it ends.
 */
final class HorizonEntities121 {
    private HorizonEntities121() {}

    /** A stand-in as it was given: what is compared at the end of the call. */
    private record Seen(int id, float health, String stack, double x, double y, double z) {}

    private static final Map<Entity, Seen> TOUCHED = new IdentityHashMap<>();

    /** The stand-ins of Horizon's entities in `box` of `level`. */
    static synchronized List<Entity> in(Level level, AABB box) {
        var call = Mirror121.call;
        if (call == null || Mirror121.standalone || !(level instanceof ServerLevel server)) return List.of();
        Object[] answer;
        try {
            answer = call.apply("entitiesIn", new Object[] {Mirror121.dimension(level), box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ});
        } catch (RuntimeException e) {
            return List.of();
        }
        if (answer == null || answer.length < 4 || !(answer[0] instanceof int[] ids) || !(answer[1] instanceof String[] kinds)
                || !(answer[2] instanceof double[] numbers) || !(answer[3] instanceof String[] stacks)) return List.of();
        var out = new ArrayList<Entity>();
        for (int i = 0; i < ids.length; i++) {
            try {
                Entity entity = Event121.standIn(server, ids[i], kinds[i]);
                if (entity == null) continue;
                double x = numbers[i * 4], y = numbers[i * 4 + 1], z = numbers[i * 4 + 2];
                float health = (float) numbers[i * 4 + 3];
                entity.setPos(x, y, z);
                entity.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                if (entity instanceof LivingEntity living) living.setHealth(health);
                String stack = stacks[i];
                if (entity instanceof ItemEntity item) {
                    item.setItem(stack.isEmpty() ? ItemStack.EMPTY
                            : ItemStack.parseOptional(Registries121.provider(), Foreign121.in(net.minecraft.nbt.TagParser.parseTag(stack))));
                    stack = save(item.getItem());
                }
                if (!TOUCHED.containsKey(entity)) TOUCHED.put(entity, new Seen(ids[i], health, stack, x, y, z));
                out.add(entity);
            } catch (Exception | LinkageError e) {
                // one that can't be made is left out
            }
        }
        return out;
    }

    private static String save(ItemStack stack) {
        return stack.isEmpty() ? "" : Foreign121.out((net.minecraft.nbt.CompoundTag) stack.save(Registries121.provider()));
    }

    /** What the mods' code did to the stand-ins this call, told to Horizon; then forgotten. */
    static synchronized void flush() {
        if (TOUCHED.isEmpty()) return;
        for (var entry : TOUCHED.entrySet()) {
            Entity entity = entry.getKey();
            Seen seen = entry.getValue();
            String dimension = Mirror121.dimension(entity.level());
            try {
                if (entity.isRemoved()) {
                    Mirror121.emit("entityRemoved", new Object[] {dimension, seen.id()});
                    Event121.forget(seen.id());
                    continue;
                }
                if (entity instanceof ItemEntity item) {
                    String now = save(item.getItem());
                    if (!now.equals(seen.stack())) {
                        Mirror121.emit("entityItem", new Object[] {dimension, seen.id(), now});
                        if (now.isEmpty()) continue;
                    }
                }
                if (entity instanceof LivingEntity living && living.getHealth() < seen.health()) {
                    var source = living.getLastDamageSource();
                    String type = source == null ? "minecraft:generic"
                            : source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("minecraft:generic");
                    Mirror121.emit("entityHurt", new Object[] {dimension, seen.id(), (double) (seen.health() - living.getHealth()), type});
                }
                var motion = entity.getDeltaMovement();
                if (Math.abs(entity.getX() - seen.x()) + Math.abs(entity.getY() - seen.y()) + Math.abs(entity.getZ() - seen.z()) > 1.0e-4
                        || motion.lengthSqr() > 1.0e-8) {
                    Mirror121.emit("entityMoved", new Object[] {dimension, seen.id(), entity.getX(), entity.getY(), entity.getZ(), motion.x, motion.y, motion.z});
                }
            } catch (RuntimeException | LinkageError e) {
                // a stand-in that can't say keeps Horizon's entity as it was
            }
        }
        TOUCHED.clear();
    }
}
