package dev.horizonlab.platform121;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;

/**
 * The mods' entities of a mirror level (docs/java-bridge-121.md, M5): the mods' mobs and
 * projectiles live here, tick here (their own code) and are told to Horizon as numbers (where
 * they stand, their box, their health) for it to draw and hurt. Vanilla's entities and players
 * are Horizon's, so this level's entity getter holds only the mods'.
 */
final class Entities121 implements LevelEntityGetter<Entity> {
    /** The ids of the mods' entities start high, clear of Horizon's own and of the 1.20.1 runtimes'. */
    static final int FIRST_ID = 0x7fff_0000;

    private static final Map<Level, Entities121> LEVELS = new HashMap<>();
    private static int nextId = FIRST_ID;
    private static final Set<String> FAILED = new HashSet<>();

    private final List<Entity> entities = new ArrayList<>();
    /** Its level: Horizon's own entities in it are asked for by box. */
    private final Level level;

    private Entities121(Level level) {
        this.level = level;
    }

    static synchronized Entities121 of(Level level) {
        return LEVELS.computeIfAbsent(level, Entities121::new);
    }

    /** Whether `entity` is a mod's: not vanilla's (Horizon's) and not a player. */
    static boolean modded(Entity entity) {
        if (entity instanceof net.minecraft.world.entity.player.Player) return false;
        return !"minecraft".equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getNamespace());
    }

    /** Level.addFreshEntity for a mod's entity: it lives here from now on. */
    static synchronized boolean add(Level level, Entity entity) {
        Entities121 here = of(level);
        if (here.entities.contains(entity)) return false;
        entity.setId(nextId++);
        here.entities.add(entity);
        return true;
    }

    /**
     * Makes one of the mods' entities of `type` at a place, as /summon does (a mob gets its
     * spawn, as a command spawn); its id, or -1 when the type is unknown or won't be summoned.
     */
    static int spawn(Level level, String type, double x, double y, double z, double yaw) {
        var entityType = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
        if (entityType == null || !entityType.canSummon()) return -1;
        Entity entity = entityType.create(level);
        if (entity == null) return -1;
        entity.moveTo(x, y, z, (float) yaw, 0.0f);
        if (entity instanceof net.minecraft.world.entity.Mob mob && level instanceof net.minecraft.server.level.ServerLevel server) {
            mob.finalizeSpawn(server, new net.minecraft.world.DifficultyInstance(net.minecraft.world.Difficulty.NORMAL, level.getDayTime(), 0L, 0.0f),
                    net.minecraft.world.entity.MobSpawnType.COMMAND, null);
        }
        return add(level, entity) ? entity.getId() : -1;
    }

    /** The entity with this id, in any level. */
    static synchronized Entity byId(int id) {
        for (Entities121 here : LEVELS.values()) {
            Entity e = here.get(id);
            if (e != null) return e;
        }
        return null;
    }

    /**
     * A level's entities as 1.21.1 saves them (Entity.save: with their type's id), in SNBT, to be
     * kept with Horizon's world; passengers inside their vehicle, as vanilla keeps them.
     */
    static synchronized String[] save(Level level) {
        List<String> out = new ArrayList<>();
        for (Entity e : of(level).entities) {
            if (e.isRemoved() || e.isPassenger()) continue;
            var tag = new net.minecraft.nbt.CompoundTag();
            try {
                if (e.save(tag)) out.add(tag.toString());
            } catch (RuntimeException | LinkageError x) {
                System.out.println("Entities121: a " + BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()) + " failed saving: " + x);
            }
        }
        return out.toArray(new String[0]);
    }

    /** Entities a save kept, back into a level; one whose UUID is already here is left out. How many came back. */
    static int load(Level level, String[] saved) {
        int loaded = 0;
        for (String snbt : saved) {
            try {
                var tag = net.minecraft.nbt.TagParser.parseTag(snbt);
                Entity top = net.minecraft.world.entity.EntityType.loadEntityRecursive(tag, level, e -> {
                    synchronized (Entities121.class) {
                        if (of(level).get(e.getUUID()) != null) return null;
                    }
                    return e;
                });
                if (top == null) continue;
                for (Entity e : top.getSelfAndPassengers().toList()) {
                    if (add(level, e)) loaded++;
                }
            } catch (Exception x) {
                System.out.println("Entities121: a saved entity didn't load: " + x);
            }
        }
        return loaded;
    }

    /** Every level's entities gone: the world they lived in closed. */
    static synchronized void clear() {
        LEVELS.clear();
    }

    /** A tick of a level's entities, as ServerLevel.tick ticks them; the removed ones go after. */
    static void tick(Level level) {
        List<Entity> now;
        synchronized (Entities121.class) {
            now = new ArrayList<>(of(level).entities);
        }
        for (Entity entity : now) {
            if (entity.isRemoved()) continue;
            try {
                entity.setOldPosAndRot();
                entity.tickCount++;
                entity.tick();
            } catch (RuntimeException | LinkageError e) {
                String type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
                if (FAILED.add(type)) {
                    System.out.println("Entities121: a " + type + " failed ticking: " + e);
                    for (StackTraceElement at : e.getStackTrace()) {
                        System.out.println("    at " + at);
                        if (at.getClassName().startsWith("dev.horizonlab")) break;
                    }
                }
            }
        }
        synchronized (Entities121.class) {
            of(level).entities.removeIf(Entity::isRemoved);
        }
    }

    /**
     * What Horizon needs of each of a level's entities, eleven numbers each: id, x, y, z, yaw,
     * pitch, head yaw, body yaw, width, height, health (-1 for one that has none); and the type
     * and mob category, beside.
     */
    static synchronized Object[] snapshot(Level level) {
        List<Entity> all = of(level).entities;
        double[] numbers = new double[all.size() * 11];
        String[] types = new String[all.size()];
        String[] categories = new String[all.size()];
        for (int i = 0; i < all.size(); i++) {
            Entity e = all.get(i);
            int at = i * 11;
            numbers[at] = e.getId();
            numbers[at + 1] = e.getX();
            numbers[at + 2] = e.getY();
            numbers[at + 3] = e.getZ();
            numbers[at + 4] = e.getYRot();
            numbers[at + 5] = e.getXRot();
            numbers[at + 6] = e.getYHeadRot();
            numbers[at + 7] = e instanceof LivingEntity l ? l.yBodyRot : e.getYRot();
            numbers[at + 8] = e.getBbWidth();
            numbers[at + 9] = e.getBbHeight();
            numbers[at + 10] = e instanceof LivingEntity l ? l.getHealth() : -1;
            types[i] = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
            categories[i] = e.getType().getCategory().getName();
        }
        return new Object[] {numbers, types, categories};
    }

    @Override
    public synchronized Entity get(int id) {
        for (Entity e : entities) if (e.getId() == id) return e;
        return null;
    }

    @Override
    public synchronized Entity get(UUID uuid) {
        for (Entity e : entities) if (e.getUUID().equals(uuid)) return e;
        return null;
    }

    @Override
    public synchronized Iterable<Entity> getAll() {
        return new ArrayList<>(entities);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> consumer) {
        for (Entity e : getAll()) {
            U u = test.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) return;
        }
    }

    @Override
    public void get(AABB box, Consumer<Entity> consumer) {
        for (Entity e : getAll()) if (e.getBoundingBox().intersects(box)) consumer.accept(e);
        if (level != null) for (Entity e : HorizonEntities121.in(level, box)) consumer.accept(e);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> consumer) {
        for (Entity e : getAll()) {
            if (!e.getBoundingBox().intersects(box)) continue;
            U u = test.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) return;
        }
        if (level == null) return;
        for (Entity e : HorizonEntities121.in(level, box)) {
            U u = test.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) return;
        }
    }
}
