package dev.horizonlab.platform120;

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
 * The 1.20.1 mods' own entities (phase 6d): a Friends & Foes moobloom, a copper golem. They
 * live here, in the mirror level they were made in, and tick here with their mod's code: their
 * goals, their paths and their physics against Horizon's blocks (the mirror's reads). Vanilla's
 * entities are Horizon's, and never come here.
 *
 * <p>Each level's are its {@link LevelEntityGetter}, which is what vanilla asks for the entities
 * around (a mob looking for food, a golem for a target), so they see each other. Ids come from a
 * range of their own, away from Horizon's ({@link #FIRST_ID}), so Horizon can tell whose an
 * entity it is told about is.
 */
public final class Entities120 implements LevelEntityGetter<Entity> {
    /** Where the mods' entities' ids start: Horizon's own are below. */
    public static final int FIRST_ID = 0x7b00_0000;

    /**
     * Where the Forge runtime's start: the range's upper half, so Horizon tells the two
     * runtimes' mobs apart by id and sends a call about one to its own runtime (Horizon's
     * `java_mods_120::FORGE_IDS` is the same number).
     */
    public static final int FORGE_FIRST_ID = FIRST_ID + 0x0100_0000;

    private static final Map<Level, Entities120> LEVELS = new HashMap<>();
    private static int nextId = Loader120.get().firstEntityId();

    private final List<Entity> entities = new ArrayList<>();

    /** A level's entities of the mods, as they are now. */
    static synchronized List<Entity> all(Level level) {
        return new ArrayList<>(of(level).entities);
    }

    private final Level level;

    private Entities120(Level level) {
        this.level = level;
    }

    private Level level() {
        return level;
    }

    /** A level's entities, made empty the first time it is asked for. */
    public static synchronized Entities120 of(Level level) {
        return LEVELS.computeIfAbsent(level, Entities120::new);
    }

    /** Whether `entity` is a mod's: not vanilla's (Horizon's) and not a player. */
    public static boolean modded(Entity entity) {
        if (entity instanceof net.minecraft.world.entity.player.Player) return false;
        return !"minecraft".equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getNamespace());
    }

    /** Level.addFreshEntity for a mod's entity: it lives here from now on. */
    public static synchronized boolean add(Level level, Entity entity) {
        Entities120 here = of(level);
        // (This very one: entities are equal by their ids, and a new one's, until it gets its own below, may be that of
        // one that is here.)
        for (Entity e : here.entities) if (e == entity) return false;
        entity.setId(nextId++);
        here.entities.add(entity);
        return true;
    }

    /** The entity with this id, in any level. */
    public static synchronized Entity byId(int id) {
        for (Entities120 here : LEVELS.values()) {
            Entity e = here.get(id);
            if (e != null) return e;
        }
        return null;
    }

    private static final Set<String> FAILED = new HashSet<>();

    /**
     * A tick of a level's entities, as ServerLevel.tick ticks them: each alive one ticks (its
     * mod's code), and those removed since (killed, despawned, picked up) are gone after.
     */
    public static void tick(Level level) {
        List<Entity> now;
        synchronized (Entities120.class) {
            now = new ArrayList<>(of(level).entities);
        }
        // Those in chunks Horizon hasn't loaded wait, as vanilla's do in chunks that don't
        // tick: else they'd fall through the air an unloaded chunk reads as.
        long[] chunks = now.stream().mapToLong(e -> net.minecraft.world.level.ChunkPos.asLong(e.blockPosition())).distinct().toArray();
        Set<Long> loaded = Mirror120.loadedChunks(level, chunks);
        // Only those within the simulation distance of a player here, as vanilla ticks only the
        // entities of its entity-ticking chunks: those farther wait where they are.
        List<int[]> players = new ArrayList<>();
        for (var player : level.players()) players.add(new int[] {player.chunkPosition().x, player.chunkPosition().z});
        for (Entity entity : now) {
            if (entity.isRemoved()) continue;
            // One riding another ticks after it, in its place on it (ServerLevel.tickPassenger).
            if (entity.getVehicle() != null && now.contains(entity.getVehicle())) continue;
            if (!loaded.contains(net.minecraft.world.level.ChunkPos.asLong(entity.blockPosition()))) continue;
            try {
                // ServerLevel.tick: a mob far from every player may go (Mob.checkDespawn), asked
                // of those out of simulation too, as vanilla asks it.
                entity.checkDespawn();
                if (entity.isRemoved()) continue;
                if (!players.isEmpty() && !simulated(entity, players)) continue;
                entity.setOldPosAndRot();
                entity.tickCount++;
                if (HorizonEntities120.released(entity)) continue;
                long began = Lag120.on ? System.nanoTime() : 0;
                entity.tick();
                if (began != 0) Lag120.spentOn(entity, began);
                for (Entity rider : entity.getIndirectPassengers()) {
                    if (!now.contains(rider) || rider.isRemoved()) continue;
                    rider.setOldPosAndRot();
                    rider.tickCount++;
                    began = Lag120.on ? System.nanoTime() : 0;
                    rider.rideTick();
                    if (began != 0) Lag120.spentOn(rider, began);
                }
            } catch (RuntimeException | LinkageError e) {
                String type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
                if (FAILED.add(type)) {
                    Mirror120.log("a " + type + " failed ticking: " + e);
                    for (StackTraceElement at : e.getStackTrace()) Mirror120.log("    at " + at);
                }
            }
        }
        synchronized (Entities120.class) {
            of(level).entities.removeIf(Entity::isRemoved);
        }
    }

    /** Vanilla's default simulation distance, in chunks (HORIZON_120_SIMULATION to change). */
    private static final int SIMULATION = Integer.getInteger("horizon.120.simulation",
            System.getenv("HORIZON_120_SIMULATION") != null ? Integer.parseInt(System.getenv("HORIZON_120_SIMULATION")) : 10);

    /** Whether `entity` stands within the simulation distance of one of `players` (chunk x, z). */
    private static boolean simulated(Entity entity, List<int[]> players) {
        var chunk = entity.chunkPosition();
        for (int[] p : players) {
            if (Math.max(Math.abs(chunk.x - p[0]), Math.abs(chunk.z - p[1])) < SIMULATION) return true;
        }
        return false;
    }

    /**
     * What Horizon needs of each of a level's entities, twelve numbers each: id, x, y, z, yaw,
     * pitch, head yaw, body yaw, width, height, health (-1 for one that has none), how the mob
     * caps count it; and its type and mob category, beside.
     */
    public static synchronized Object[] snapshot(Level level) {
        List<Entity> all = of(level).entities;
        double[] numbers = new double[all.size() * 12];
        String[] types = new String[all.size()];
        String[] categories = new String[all.size()];
        for (int i = 0; i < all.size(); i++) {
            Entity e = all.get(i);
            int at = i * 12;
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
            // How the mob caps count it (NaturalSpawner.createState): 0 not a mob, 1 a mob
            // that may despawn, 2 a persistent one (named, picked up an item...).
            numbers[at + 11] = !(e instanceof net.minecraft.world.entity.Mob m) ? 0
                    : m.isPersistenceRequired() || m.requiresCustomPersistence() ? 2 : 1;
            types[i] = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
            categories[i] = e.getType().getCategory().getName();
        }
        return new Object[] {numbers, types, categories};
    }

    /**
     * A level's entities as 1.20.1 saves them (Entity.save: with their type's id), in SNBT, to
     * be kept with Horizon's world; passengers inside their vehicle, as vanilla keeps them.
     */
    public static synchronized String[] save(Level level) {
        List<String> out = new ArrayList<>();
        for (Entity e : of(level).entities) {
            if (e.isRemoved() || e.isPassenger()) continue;
            var tag = new net.minecraft.nbt.CompoundTag();
            try {
                if (e.save(tag)) out.add(tag.toString());
            } catch (RuntimeException | LinkageError x) {
                Mirror120.log("a " + BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()) + " failed saving: " + x);
            }
        }
        return out.toArray(new String[0]);
    }

    /**
     * Entities a save kept, back into a level (EntityType.loadEntityRecursive, as a chunk's
     * entities load); one whose UUID is already here is left out. How many came back.
     */
    public static int load(Level level, String[] saved) {
        int loaded = 0;
        for (String snbt : saved) {
            try {
                var tag = net.minecraft.nbt.TagParser.parseTag(snbt);
                Entity top = net.minecraft.world.entity.EntityType.loadEntityRecursive(tag, level, e -> {
                    synchronized (Entities120.class) {
                        if (of(level).get(e.getUUID()) != null) return null;
                    }
                    return e;
                });
                if (top == null) continue;
                for (Entity e : top.getSelfAndPassengers().toList()) {
                    if (add(level, e)) loaded++;
                }
            } catch (Exception x) {
                Mirror120.log("a saved entity didn't load: " + x);
            }
        }
        return loaded;
    }

    /** Every level's entities gone: the world they lived in closed. */
    public static synchronized void clear() {
        LEVELS.clear();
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

    /** Horizon's entities in `box`, its players too: a fan blows them, a machine sees who stands before it. */
    private List<Entity> around(AABB box) {
        var level = level();
        var out = new ArrayList<>(HorizonEntities120.in(level, box));
        if (level == null || Mirror120.clientHalf || HorizonEntities120.hidden) return out;
        for (var player : Mirror120.present(level)) {
            if (player.level() == level && !player.isRemoved() && !player.isSpectator() && player.getBoundingBox().intersects(box)
                    && !entities.contains(player)) out.add(player);
        }
        return out;
    }

    @Override
    public void get(AABB box, Consumer<Entity> consumer) {
        for (Entity e : getAll()) if (e.getBoundingBox().intersects(box)) consumer.accept(e);
        for (Entity e : around(box)) consumer.accept(e);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> consumer) {
        for (Entity e : getAll()) {
            if (!e.getBoundingBox().intersects(box)) continue;
            U u = test.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) return;
        }
        for (Entity e : around(box)) {
            U u = test.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) return;
        }
    }
}
