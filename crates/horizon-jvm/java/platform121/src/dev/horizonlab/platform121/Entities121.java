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
    static final int FIRST_ID = 0x7d00_0000;

    private static final Map<Level, Entities121> LEVELS = new HashMap<>();
    private static int nextId = FIRST_ID;
    private static final Set<String> FAILED = new HashSet<>();

    private final List<Entity> entities = new ArrayList<>();
    /** Its level: Horizon's own entities in it are asked for by box. */
    private final Level level;

    private static final int GRID = 8;
    /**
     * While they tick: those that aren't large, by the eight-block cell they were in as the tick began. Each looks around it
     * several times a tick, and went through all of the level's for it.
     */
    private it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<List<Entity>> grid;
    /** The large ones, and those that came during the tick. */
    private final List<Entity> anywhere = new ArrayList<>();

    private Entities121(Level level) {
        this.level = level;
    }

    /** A level's entities of the mods, as they are now. */
    static synchronized List<Entity> all(Level level) {
        return new ArrayList<>(of(level).entities);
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
        // (This very one: entities are equal by their ids, and a new one's, until it gets its own below, may be that of
        // one that is here.)
        for (Entity e : here.entities) if (e == entity) return false;
        entity.setId(nextId++);
        here.entities.add(entity);
        if (here.grid != null) here.anywhere.add(entity);
        return true;
    }

    /**
     * Makes one of the mods' entities of `type` at a place, as /summon does (a mob gets its
     * spawn, as a command spawn); its id, or -1 when the type is unknown or won't be summoned.
     */
    static int spawn(Level level, String type, double x, double y, double z, double yaw) {
        var entityType = net.minecraft.world.entity.EntityType.byString(type).orElse(null);
        if (entityType == null) return refused(type, "no such type in this runtime");
        if (!entityType.canSummon()) return refused(type, "it can't be summoned");
        Entity entity = entityType.create(level);
        if (entity == null) return refused(type, entityType.isEnabled(level.enabledFeatures()) ? "its type made none" : "it is of a feature that is off");
        entity.moveTo(x, y, z, (float) yaw, 0.0f);
        if (entity instanceof net.minecraft.world.entity.Mob mob && level instanceof net.minecraft.server.level.ServerLevel server) {
            mob.finalizeSpawn(server, new net.minecraft.world.DifficultyInstance(net.minecraft.world.Difficulty.NORMAL, level.getDayTime(), 0L, 0.0f),
                    net.minecraft.world.entity.MobSpawnType.COMMAND, null);
        }
        // (One that added itself as it was made is there already.)
        return add(level, entity) || of(level).entities.contains(entity) ? entity.getId() : refused(type, "it wasn't added");
    }

    private static int refused(String type, String why) {
        System.out.println("Entities121: no " + type + ": " + why);
        return -1;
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

    private static void ticked(Entity entity, boolean rides) {
        entity.setOldPosAndRot();
        entity.tickCount++;
        long began = Lag121.on ? System.nanoTime() : 0;
        if (rides) entity.rideTick();
        else entity.tick();
        if (began != 0) Lag121.spentOn(entity, began);
    }

    private static boolean noTicking;

    /**
     * Those of `entities` that are where entities tick (`ServerLevel.isPositionEntityTicking`), asked anew each tick: one left
     * behind far from every player stays as it is, as vanilla's, and doesn't fall out of a world that isn't loaded under it.
     */
    private static List<Entity> ticking(Level level, List<Entity> entities) {
        if (noTicking || Mirror121.standalone || Mirror121.call == null || entities.isEmpty()) return entities;
        var chunks = new it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap();
        chunks.defaultReturnValue(-1);
        for (Entity entity : entities) chunks.putIfAbsent(entity.chunkPosition().toLong(), chunks.size());
        int[] asked = new int[chunks.size() * 2];
        for (var e : chunks.long2IntEntrySet()) {
            asked[e.getIntValue() * 2] = net.minecraft.world.level.ChunkPos.getX(e.getLongKey());
            asked[e.getIntValue() * 2 + 1] = net.minecraft.world.level.ChunkPos.getZ(e.getLongKey());
        }
        Object[] answer;
        try {
            answer = Mirror121.call.apply("entitiesTick", new Object[] {Mirror121.dimension(level), asked});
        } catch (RuntimeException e) {
            // A game older than this question.
            noTicking = true;
            return entities;
        }
        if (answer == null || answer.length == 0 || !(answer[0] instanceof int[] said) || said.length != chunks.size()) return entities;
        var out = new ArrayList<Entity>(entities.size());
        for (Entity entity : entities) if (said[chunks.get(entity.chunkPosition().toLong())] != 0) out.add(entity);
        return out;
    }

    /** When a level's entities ticked last, and the time between two ticks of late, in nanoseconds. */
    private static final java.util.Map<Level, long[]> PACE = new java.util.WeakHashMap<>();

    /** Whether the server doesn't keep up: under some eighteen ticks a second of late. */
    private static boolean behind(Level level) {
        long now = System.nanoTime();
        var pace = PACE.computeIfAbsent(level, l -> new long[] {now, 50_000_000L});
        pace[1] += (Math.min(now - pace[0], 500_000_000L) - pace[1]) / 32;
        pace[0] = now;
        return pace[1] > 55_000_000L;
    }

    /** Farther than 32 blocks from every player: there a creature's thoughts can wait a tick while the server is behind. */
    private static boolean far(Level level, Entity entity) {
        for (var player : Mirror121.present(level)) if (player.distanceToSqr(entity) < 32 * 32) return false;
        return true;
    }

    /** A tick of a level's entities, as ServerLevel.tick ticks them; the removed ones go after. */
    static void tick(Level level) {
        List<Entity> now;
        synchronized (Entities121.class) {
            now = new ArrayList<>(of(level).entities);
        }
        of(level).sorted(now);
        boolean behind = behind(level);
        long time = level.getGameTime();
        // ServerLevel.tick: every mob is asked first, those out of simulation too: one far from every player may go, and
        // one near a player goes on moving about (Mob.checkDespawn starts its count of idle ticks over).
        for (Entity entity : now) {
            if (entity.isRemoved()) continue;
            try {
                entity.checkDespawn();
            } catch (RuntimeException | LinkageError e) {
                String type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
                if (FAILED.add(type)) System.out.println("Entities121: a " + type + " failed deciding whether to go: " + e);
            }
        }
        now = ticking(level, now);
        for (Entity entity : now) {
            if (entity.isRemoved()) continue;
            // One riding another ticks after it, in its place on it (ServerLevel.tickPassenger).
            if (behind && (entity.getId() + time & 1) == 0 && entity instanceof net.minecraft.world.entity.Mob && far(level, entity)) continue;
            boolean rides = entity.getVehicle() != null && now.contains(entity.getVehicle());
            if (rides) continue;
            try {
                if (HorizonEntities121.released(entity)) continue;
                ticked(entity, false);
                for (Entity rider : entity.getIndirectPassengers()) if (now.contains(rider) && !rider.isRemoved()) ticked(rider, true);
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
        of(level).sorted(null);
        synchronized (Entities121.class) {
            of(level).entities.removeIf(Entity::isRemoved);
        }
    }

    /**
     * What Horizon needs of each of a level's entities, eleven numbers each: id, x, y, z, yaw,
     * pitch, head yaw, body yaw, width, height, health (-1 for one that has none); and the type
     * and mob category (`:mob` after a mob's, `:kept` after that of one that never despawns), beside.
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
            // A mob, which the mob caps count unless it stays for good.
            if (e instanceof net.minecraft.world.entity.Mob mob) {
                categories[i] += mob.isPersistenceRequired() || mob.requiresCustomPersistence() ? ":kept" : ":mob";
            }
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

    private synchronized void sorted(List<Entity> now) {
        anywhere.clear();
        grid = null;
        if (now == null) return;
        var by = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<List<Entity>>();
        for (Entity e : now) {
            var box = e.getBoundingBox();
            if (Math.max(Math.max(box.getXsize(), box.getYsize()), box.getZsize()) > 4) {
                anywhere.add(e);
                continue;
            }
            long key = net.minecraft.core.BlockPos.asLong(e.getBlockX() >> 3, e.getBlockY() >> 3, e.getBlockZ() >> 3);
            by.computeIfAbsent(key, k -> new ArrayList<>()).add(e);
        }
        grid = by;
    }

    /** Those that may be in `box`: of the cells around it, as far as one reaches and moves in a tick. */
    private synchronized Iterable<Entity> near(AABB box) {
        if (grid == null) return getAll();
        final double reach = 6;
        int x0 = (int) Math.floor(box.minX - reach) >> 3, x1 = (int) Math.floor(box.maxX + reach) >> 3;
        int y0 = (int) Math.floor(box.minY - reach) >> 3, y1 = (int) Math.floor(box.maxY + reach) >> 3;
        int z0 = (int) Math.floor(box.minZ - reach) >> 3, z1 = (int) Math.floor(box.maxZ + reach) >> 3;
        if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 512) return getAll();
        var out = new ArrayList<>(anywhere);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    var there = grid.get(net.minecraft.core.BlockPos.asLong(x, y, z));
                    if (there != null) out.addAll(there);
                }
            }
        }
        return out;
    }

    /** Horizon's entities in `box`, its players too: a fan blows them, a machine sees who stands before it. */
    private List<Entity> around(AABB box) {
        var out = new ArrayList<>(HorizonEntities121.in(level, box));
        if (Mirror121.clientHalf || HorizonEntities121.hidden) return out;
        for (var player : Mirror121.present(level)) {
            if (player.level() == level && !player.isRemoved() && !player.isSpectator() && player.getBoundingBox().intersects(box) && !entities.contains(player)) {
                out.add(player);
            }
        }
        return out;
    }

    @Override
    public void get(AABB box, Consumer<Entity> consumer) {
        for (Entity e : near(box)) if (e.getBoundingBox().intersects(box)) consumer.accept(e);
        if (level != null) for (Entity e : around(box)) consumer.accept(e);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> consumer) {
        for (Entity e : near(box)) {
            if (!e.getBoundingBox().intersects(box)) continue;
            U u = test.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) return;
        }
        if (level == null) return;
        for (Entity e : around(box)) {
            U u = test.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) return;
        }
    }
}
