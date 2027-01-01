package dev.horizonlab.platform120;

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
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Horizon's own entities (its mobs and dropped items) as the mods' code finds them in a box
 * (a vacuum hopper's items, a mob grinder's mobs): stand-ins kept by Horizon's id, at their
 * place with their health or stack. What the mods' code did to them in the call (an item
 * taken or shrunk, a mob hurt, an entity removed or moved) is told back when it ends.
 */
final class HorizonEntities120 {
    private HorizonEntities120() {}

    /** A stand-in as it was given: what is compared at the end of the call. */
    private record Seen(int id, float health, String stack, double x, double y, double z) {}

    private static final Map<Entity, Seen> TOUCHED = new IdentityHashMap<>();

    /** While a command is run over the mods' own entities alone. */
    static boolean hidden;

    /** The stand-ins of Horizon's entities in `box` of `level`. */
    static synchronized List<Entity> in(Level level, AABB box) {
        // A client's block entity (a fan on both sides) would move them a second time.
        if (Mirror120.clientHalf || hidden) return List.of();
        var call = Mirror120.call;
        if (call == null || !(level instanceof ServerLevel server)) return List.of();
        if (cells == null) return asked(call, server, box);
        int x0 = (int) Math.floor(box.minX / CELL), x1 = (int) Math.floor(box.maxX / CELL);
        int z0 = (int) Math.floor(box.minZ / CELL), z1 = (int) Math.floor(box.maxZ / CELL);
        if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) > 36) return asked(call, server, box);
        var there = cells.computeIfAbsent(server, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>());
        var out = new ArrayList<Entity>();
        // (One across an edge is in both.)
        var twice = x0 == x1 && z0 == z1 ? null : java.util.Collections.newSetFromMap(new IdentityHashMap<Entity, Boolean>());
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                long key = net.minecraft.world.level.ChunkPos.asLong(x, z);
                var all = there.get(key);
                if (all == null) {
                    // (The level's whole height: they are all about the ground, and each step up was another question.)
                    all = asked(call, server, new AABB(x * (double) CELL, server.getMinBuildHeight() - 256, z * (double) CELL,
                            (x + 1) * (double) CELL, server.getMaxBuildHeight() + 1024, (z + 1) * (double) CELL));
                    there.put(key, all);
                }
                for (Entity entity : all) {
                    if (!entity.isRemoved() && entity.getBoundingBox().intersects(box) && (twice == null || twice.add(entity))) out.add(entity);
                }
            }
        }
        return out;
    }

    private static final int CELL = 32;
    /**
     * What stood around while the mods' mobs tick, by the 32-block columns asked for: each of them looks for others
     * several times a tick, and Horizon's stay where they are until the call ends. Null outside that.
     */
    private static Map<Level, it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<List<Entity>>> cells;

    /** Whether the mods' mobs are ticking, whose reads are kept from one tick to the next. */
    static boolean mobsTicking() {
        return cells != null;
    }

    static synchronized void cells(boolean keep) {
        cells = keep ? new IdentityHashMap<>() : null;
    }

    private static List<Entity> asked(java.util.function.BiFunction<String, Object[], Object[]> call, ServerLevel server, AABB box) {
        Object[] answer;
        try {
            answer = call.apply("entitiesIn", new Object[] {Mirror120.dimension(server), box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ});
        } catch (RuntimeException e) {
            return List.of();
        }
        if (answer == null || answer.length < 4 || !(answer[0] instanceof int[] ids) || !(answer[1] instanceof String[] kinds)
                || !(answer[2] instanceof double[] numbers) || !(answer[3] instanceof String[] stacks)) return List.of();
        var out = new ArrayList<Entity>();
        for (int i = 0; i < ids.length; i++) {
            try {
                Entity entity = stand(server, ids[i], kinds[i], numbers[i * 4], numbers[i * 4 + 1], numbers[i * 4 + 2],
                        (float) numbers[i * 4 + 3], stacks[i]);
                if (entity == null) continue;
                out.add(entity);
            } catch (Exception | LinkageError e) {
                // one that can't be made is left out
            }
        }
        return out;
    }

    /** An item a mod's code put into the world, with what it noted on it: Horizon's item has no room for that. */
    private record Born(ItemEntity item, long when) {}

    private static final java.util.ArrayDeque<Born> BORN = new java.util.ArrayDeque<>();
    /** Horizon's items seen before: only a new one is one of {@link #BORN}. */
    private static final java.util.Set<Integer> SEEN_ITEMS = new java.util.LinkedHashSet<>();

    static synchronized void born(ItemEntity item) {
        if (BORN.size() >= 256) BORN.removeFirst();
        BORN.addLast(new Born(item, System.nanoTime()));
    }

    /** What the mod noted on the item it dropped goes to its stand-in: Create's wheels don't take back what they gave out. */
    private static void remember(int id, ItemEntity stand) {
        if (!SEEN_ITEMS.add(id)) return;
        if (SEEN_ITEMS.size() > 4096) SEEN_ITEMS.remove(SEEN_ITEMS.iterator().next());
        long now = System.nanoTime();
        BORN.removeIf(b -> now - b.when() > 2_000_000_000L);
        for (var born : BORN) {
            if (born.item().getItem().getItem() != stand.getItem().getItem() || born.item().distanceToSqr(stand) > 4) continue;
            BORN.remove(born);
            Loader120.get().keepNotes(born.item(), stand);
            return;
        }
    }

    /** Horizon's entity `id` as it is now, watched for what the call does to it. */
    private static Entity stand(ServerLevel server, int id, String kind, double x, double y, double z, float health, String stack)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        Entity entity = standIn(server, id, kind);
        if (entity == null) return null;
        entity.setPos(x, y, z);
        entity.setDeltaMovement(entity instanceof AbstractMinecart ? rolling(id, new Vec3(x, y, z)) : Vec3.ZERO);
        if (entity instanceof LivingEntity living) living.setHealth(health);
        if (entity instanceof AbstractMinecart cart) taken(cart, stack.equals(TAKEN));
        if (entity instanceof ItemEntity item) {
            item.setItem(stack.isEmpty() ? ItemStack.EMPTY
                    : ItemStack.of(net.minecraft.nbt.TagParser.parseTag(stack)));
            stack = save(item.getItem());
            remember(id, item);
        }
        if (!TOUCHED.containsKey(entity)) TOUCHED.put(entity, new Seen(id, health, stack, x, y, z));
        return entity;
    }

    /** The word for a cart that carries something: a player, a mob, a chest's things. */
    private static final String TAKEN = "taken";

    /**
     * A cart with something on it says so (`isVehicle`): a mod's rail pushes or stops it, and doesn't put blocks on
     * it, whose rider or things this stand-in doesn't have.
     */
    private static void taken(AbstractMinecart cart, boolean taken) {
        if (cart.getPassengers().stream().anyMatch(Entities120::modded)) return;
        var on = taken ? com.google.common.collect.ImmutableList.<Entity>of(new net.minecraft.world.entity.Marker(
                net.minecraft.world.entity.EntityType.MARKER, cart.level())) : com.google.common.collect.ImmutableList.<Entity>of();
        if (taken && !cart.getPassengers().isEmpty()) return;
        for (var field : Entity.class.getDeclaredFields()) {
            if (field.getType() != com.google.common.collect.ImmutableList.class) continue;
            Allocate.unsafe().putObject(cart, Allocate.unsafe().objectFieldOffset(field), on);
        }
    }

    private record Rolled(Vec3 at, Vec3 by, long when) {}

    /** Where Horizon's carts were when last seen: how fast one goes is how far it came since. */
    private static final Map<Integer, Rolled> ROLLED = new java.util.HashMap<>();

    private static Vec3 rolling(int id, Vec3 at) {
        long now = System.nanoTime();
        var last = ROLLED.get(id);
        if (last != null && last.at().equals(at) && now - last.when() < 40_000_000L) return last.by();
        var by = last == null || now - last.when() > 200_000_000L ? Vec3.ZERO : at.subtract(last.at());
        if (by.lengthSqr() > 4) by = Vec3.ZERO;
        if (ROLLED.size() > 1024) ROLLED.clear();
        ROLLED.put(id, new Rolled(at, by, now));
        return by;
    }

    /**
     * Vanilla's cart carrying a mod's entity (Create's blocks on wheels) lives on this side from now
     * on, where that entity can ride it, and is Horizon's again once it carries none ({@link #released}).
     */
    private static boolean kept(Entity entity, int id) {
        if (!(entity instanceof AbstractMinecart) || entity.getPassengers().stream().noneMatch(Entities120::modded)) return false;
        Mirror120.emit("entityRemoved", new Object[] {Mirror120.dimension(entity.level()), id});
        STAND_INS.remove(id);
        ROLLED.remove(id);
        Entities120.add(entity.level(), entity);
        return true;
    }

    /** A cart of {@link #kept} with nothing of the mods' on it any more: Horizon's own, as it stands. */
    static boolean released(Entity entity) {
        // (A mod's own cart is theirs for good: Horizon has none of its kind.)
        if (!(entity instanceof AbstractMinecart) || Entities120.modded(entity) || !entity.getPassengers().isEmpty()) return false;
        var tag = new net.minecraft.nbt.CompoundTag();
        if (!entity.save(tag)) return false;
        Mirror120.emit("spawnEntity", new Object[] {Mirror120.dimension(entity.level()), tag.toString()});
        entity.discard();
        return true;
    }

    private static final java.util.Set<String> FAILED = new java.util.HashSet<>();

    /**
     * Horizon's entities in or on the mods' blocks this tick (`numbers`: x, y, z, health and 1 for
     * one on the ground, each): the blocks are told as Entity.move tells them. A basin takes the
     * item that landed in it, a belt what lies on it, a crushing wheel who fell between.
     */
    static synchronized void touch(ServerLevel level, int[] ids, String[] kinds, double[] numbers, String[] stacks,
            List<net.minecraft.server.level.ServerPlayer> players) {
        CARRIED.clear();
        for (var player : players) {
            if (player.isPassenger()) continue;
            WATCHED.put(player, player.position());
            CARRIED.add(player);
            told(level, player, player.onGround());
        }
        for (var player : Mirror120.present(level)) let(level, player, players.contains(player));
        for (int i = 0; i < ids.length; i++) {
            Entity entity;
            boolean ground = numbers[i * 5 + 4] != 0;
            try {
                entity = stand(level, ids[i], kinds[i], numbers[i * 5], numbers[i * 5 + 1], numbers[i * 5 + 2], (float) numbers[i * 5 + 3], stacks[i]);
            } catch (Exception | LinkageError e) {
                continue;
            }
            if (entity == null) continue;
            CARRIED.add(entity);
            entity.setOnGround(ground);
            told(level, entity, ground);
        }
    }

    /** Those on the mods' blocks this tick: a block may move them in its own tick, after (a belt does). */
    private static final List<Entity> CARRIED = new ArrayList<>();
    /** The mirror's players and where Horizon has them, watched for being moved. */
    private static final Map<net.minecraft.server.level.ServerPlayer, net.minecraft.world.phys.Vec3> WATCHED = new IdentityHashMap<>();

    /** The mods' blocks are about to tick: what they do to those {@link #CARRIED} counts too. */
    static synchronized void ticking(ServerLevel level) {
        PUSHED.clear();
        long now = System.nanoTime();
        late = Math.max(1, Math.min(6, Math.round((now - tickedAt) / 5.0e7)));
        tickedAt = now;
        for (var player : Mirror120.present(level)) {
            if (player.level() != level || player.isPassenger()) continue;
            // How it moves: from where it was, by its own game's ticks (twenty a second, however late this side is).
            var last = LAST.put(player, new At(player.position(), now));
            var moving = Vec3.ZERO;
            if (last != null && now - last.when() < 1_000_000_000L) {
                moving = player.position().subtract(last.pos()).scale(1.0 / Math.max(1, Math.round((now - last.when()) / 5.0e7)));
                // (Farther than anyone falls or flies in a tick: teleported.)
                if (moving.lengthSqr() > 1) moving = Vec3.ZERO;
            }
            player.setDeltaMovement(moving);
            PUSHED.put(player, moving);
        }
        for (Entity entity : CARRIED) {
            if (entity.isRemoved()) continue;
            if (entity instanceof net.minecraft.server.level.ServerPlayer player) {
                WATCHED.put(player, player.position());
            } else {
                Integer id = idOf(entity);
                if (id == null) continue;
                if (!(entity instanceof AbstractMinecart)) entity.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                TOUCHED.putIfAbsent(entity, new Seen(id, entity instanceof LivingEntity living ? living.getHealth() : 0,
                        entity instanceof ItemEntity item ? save(item.getItem()) : entity instanceof AbstractMinecart && entity.isVehicle() ? TAKEN : "", entity.getX(), entity.getY(), entity.getZ()));
            }
        }
        CARRIED.clear();
    }

    /** What was added to a motion, one block a tick at most; nothing where it was only taken away. */
    private static double gained(double was, double now) {
        if (Math.abs(now) < 1.0e-4 || now * was > 0 && Math.abs(now) < Math.abs(was)) return 0;
        return net.minecraft.util.Mth.clamp(now - was, -1.0, 1.0);
    }

    /** How many ticks of a player's game went by since the machines ticked before, and when they did. */
    private static long late = 1, tickedAt;

    /** Where a player was, and when. */
    private record At(Vec3 pos, long when) {}

    private static final Map<net.minecraft.server.level.ServerPlayer, At> LAST = new java.util.WeakHashMap<>();
    /** The players' motion as the machines' tick began: what those change of it (a fan) is a push, in Java done by the client's half. */
    private static final Map<net.minecraft.server.level.ServerPlayer, Vec3> PUSHED = new IdentityHashMap<>();

    /** How far the call moved the players, told to Horizon. */
    private static void players() {
        for (var entry : WATCHED.entrySet()) {
            var player = entry.getKey();
            var by = player.position().subtract(entry.getValue());
            if (by.lengthSqr() < 1.0e-10) continue;
            Mirror120.emit("playerCarried", new Object[] {player.getUUID().toString(), by.x, by.y, by.z});
        }
        WATCHED.clear();
        for (var entry : PUSHED.entrySet()) {
            var player = entry.getKey();
            // What it only stopped (a belt, the fall of who lands on it) is no push the other way: the player's own game has
            // them stand there already.
            Vec3 now = player.getDeltaMovement(), was = entry.getValue();
            // Pulled in by the block that lets them through, and held in it: that much of the pull is what they move, as the
            // ground takes of their speed what it takes (a crushing wheel's 0.5, a twentieth of it).
            var held = LET.getOrDefault(player, "").isEmpty() ? Vec3.ZERO : ((dev.horizonlab.platform120.mixin.EntityStuckAccess) player).horizon$stuck();
            if (held.lengthSqr() > 1.0e-7) {
                now = now.multiply(held);
                was = was.scale(0.546);
            }
            var by = new Vec3(gained(was.x, now.x), gained(was.y, now.y), gained(was.z, now.z));
            if (player.hurtMarked || by.lengthSqr() < 1.0e-10) continue;
            by = by.scale(Math.min(late, 3));
            Mirror120.emit("playerChanged", new Object[] {player.getUUID().toString(), "{\"push\":[" + by.x + "," + by.y + "," + by.z + "]}"});
        }
        PUSHED.clear();
    }

    /** The mods' blocks under and around `entity` told of it. */
    private static void told(ServerLevel level, Entity entity, boolean ground) {
        if (entity instanceof AbstractMinecart cart) {
            var on = cart.blockPosition();
            if (modded(level.getBlockState(on))) told(level.getBlockState(on), "rolling over", () -> Loader120.get().cartPassed(level, on, cart));
        }
        if (ground) {
            var under = net.minecraft.core.BlockPos.containing(entity.getX(), entity.getY() - 0.2, entity.getZ());
            // Low in a hollow block, whose floor the mod has higher for this entity (a basin's
            // for items) than Horizon, which keeps one shape for all: it landed on that one.
            var feet = entity.blockPosition();
            var in = level.getBlockState(feet);
            // (Above the block's edge it can only lie on something in it, whatever is under: a basin on a blaze burner.)
            boolean inside = entity.getY() - feet.getY() > 0.01;
            var on = (inside || !modded(level.getBlockState(under))) && modded(in)
                    && !in.getCollisionShape(level, feet, net.minecraft.world.phys.shapes.CollisionContext.of(entity)).isEmpty() ? feet : under;
            var state = level.getBlockState(on);
            if (modded(state)) {
                told(state, "landing on", () -> {
                    state.getBlock().updateEntityAfterFallOn(level, entity);
                    if (!entity.isRemoved()) state.getBlock().stepOn(level, on, state, entity);
                });
            }
        }
        var box = entity.getBoundingBox().deflate(1.0e-7);
        for (var at : net.minecraft.core.BlockPos.betweenClosed(net.minecraft.core.BlockPos.containing(box.minX, box.minY, box.minZ),
                net.minecraft.core.BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            if (entity.isRemoved()) break;
            var state = level.getBlockState(at);
            if (modded(state)) told(state, "being in", () -> state.entityInside(level, at.immutable(), entity));
        }
    }

    /**
     * The machines about to tick, those that let a player through last: what they set of that player's motion stands, where
     * a belt under them, ticking after, moved the player and took it away.
     */
    static synchronized int[] inOrder(int[] positions) {
        var open = new java.util.HashSet<Long>();
        for (String let : LET.values()) {
            if (let.isEmpty()) continue;
            var at = let.split(",");
            for (int i = 0; i + 2 < at.length; i += 3) {
                open.add(net.minecraft.core.BlockPos.asLong(Integer.parseInt(at[i]), Integer.parseInt(at[i + 1]), Integer.parseInt(at[i + 2])));
            }
        }
        if (open.isEmpty()) return positions;
        int[] out = new int[positions.length], last = new int[positions.length];
        int n = 0, m = 0;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            boolean lets = open.contains(net.minecraft.core.BlockPos.asLong(positions[i], positions[i + 1], positions[i + 2]));
            for (int k = 0; k < 3; k++) {
                if (lets) last[m++] = positions[i + k];
                else out[n++] = positions[i + k];
            }
        }
        System.arraycopy(last, 0, out, n, m);
        return out;
    }

    /** The blocks each player was last said to be let through, as told to Horizon. */
    private static final Map<net.minecraft.server.level.ServerPlayer, String> LET = new java.util.WeakHashMap<>();

    /**
     * The mods' blocks that stop others and not `player`, now: the block between crushing wheels, for whom they pull in.
     * Horizon keeps one shape of a block for all, and opens these for this player alone.
     */
    private static void let(ServerLevel level, net.minecraft.server.level.ServerPlayer player, boolean touching) {
        var open = new StringBuilder();
        if (touching) {
            var box = player.getBoundingBox().inflate(0.5);
            for (var at : net.minecraft.core.BlockPos.betweenClosed(net.minecraft.core.BlockPos.containing(box.minX, box.minY, box.minZ),
                    net.minecraft.core.BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
                var state = level.getBlockState(at);
                if (!modded(state)) continue;
                try {
                    if (state.getCollisionShape(level, at, net.minecraft.world.phys.shapes.CollisionContext.empty()).isEmpty()
                            || !state.getCollisionShape(level, at, net.minecraft.world.phys.shapes.CollisionContext.of(player)).isEmpty()) continue;
                } catch (RuntimeException | LinkageError e) {
                    continue;
                }
                open.append(open.isEmpty() ? "" : ",").append(at.getX()).append(',').append(at.getY()).append(',').append(at.getZ());
            }
        }
        String now = open.toString();
        if (now.equals(LET.getOrDefault(player, ""))) return;
        LET.put(player, now);
        Mirror120.emit("playerChanged", new Object[] {player.getUUID().toString(), "{\"through\":[" + now + "]}"});
    }

    /**
     * Whether the mods' blocks let `entity` through where it is sent, though they stop others: a
     * block between crushing wheels, for what they pull in. Horizon keeps one shape of a block for
     * all and would hold it there.
     */
    private static boolean onlyHorizonStops(Entity entity, net.minecraft.world.phys.Vec3 motion) {
        var level = entity.level();
        var way = entity.getBoundingBox().expandTowards(motion);
        boolean stops = false;
        for (var at : net.minecraft.core.BlockPos.betweenClosed(net.minecraft.core.BlockPos.containing(way.minX, way.minY - 0.5, way.minZ),
                net.minecraft.core.BlockPos.containing(way.maxX, way.maxY, way.maxZ))) {
            var state = level.getBlockState(at);
            var here = way.move(-at.getX(), -at.getY(), -at.getZ());
            for (var box : state.getCollisionShape(level, at, net.minecraft.world.phys.shapes.CollisionContext.of(entity)).toAabbs()) {
                if (box.intersects(here)) return false;
            }
            if (!modded(state)) continue;
            for (var box : state.getCollisionShape(level, at, net.minecraft.world.phys.shapes.CollisionContext.empty()).toAabbs()) {
                stops |= box.intersects(here);
            }
        }
        return stops;
    }

    private static boolean modded(net.minecraft.world.level.block.state.BlockState state) {
        return !"minecraft".equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace());
    }

    private static void told(net.minecraft.world.level.block.state.BlockState state, String what, Runnable then) {
        try {
            then.run();
        } catch (RuntimeException | LinkageError e) {
            if (!FAILED.add(what + state.getBlock())) return;
            System.out.println("HorizonEntities120: an entity " + what + " " + state.getBlock() + " failed: " + e);
            var at = e.getStackTrace();
            for (int i = 0; i < Math.min(at.length, 5); i++) System.out.println("    at " + at[i]);
        }
    }

    private static String save(ItemStack stack) {
        return stack.isEmpty() ? "" : stack.save(new net.minecraft.nbt.CompoundTag()).toString();
    }

    /** What the mods' code did to the stand-ins this call, told to Horizon; then forgotten. */
    static synchronized void flush() {
        players();
        if (TOUCHED.isEmpty()) return;
        for (var entry : TOUCHED.entrySet()) {
            Entity entity = entry.getKey();
            Seen seen = entry.getValue();
            String dimension = Mirror120.dimension(entity.level());
            try {
                if (entity.isRemoved()) {
                    // One with things in it that this side doesn't have stays, rather than go with them.
                    if (entity instanceof AbstractMinecart && seen.stack().equals(TAKEN)) {
                        STAND_INS.remove(seen.id());
                        continue;
                    }
                    Mirror120.emit("entityRemoved", new Object[] {dimension, seen.id()});
                    STAND_INS.remove(seen.id());
                    continue;
                }
                if (kept(entity, seen.id())) continue;
                if (entity instanceof ItemEntity item) {
                    String now = save(item.getItem());
                    if (!now.equals(seen.stack())) {
                        Mirror120.emit("entityItem", new Object[] {dimension, seen.id(), now});
                        if (now.isEmpty()) continue;
                    }
                }
                if (entity instanceof LivingEntity living && living.getHealth() < seen.health()) {
                    var source = living.getLastDamageSource();
                    String type = source == null ? "minecraft:generic"
                            : source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("minecraft:generic");
                    Mirror120.emit("entityHurt", new Object[] {dimension, seen.id(), (double) (seen.health() - living.getHealth()), type});
                }
                var motion = entity.getDeltaMovement();
                // Horizon rolls its carts itself: only what the mod changed counts.
                if (entity instanceof AbstractMinecart) {
                    var rolled = ROLLED.get(seen.id());
                    if (rolled != null && motion.equals(rolled.by())) motion = Vec3.ZERO;
                }
                if (motion.lengthSqr() > 1.0e-8 && onlyHorizonStops(entity, motion)) entity.setPos(entity.position().add(motion));
                if (Math.abs(entity.getX() - seen.x()) + Math.abs(entity.getY() - seen.y()) + Math.abs(entity.getZ() - seen.z()) > 1.0e-4
                        || motion.lengthSqr() > 1.0e-8) {
                    Mirror120.emit("entityMoved", new Object[] {dimension, seen.id(), entity.getX(), entity.getY(), entity.getZ(), motion.x, motion.y, motion.z});
                }
            } catch (RuntimeException | LinkageError e) {
                // a stand-in that can't say keeps Horizon's entity as it was
            }
        }
        TOUCHED.clear();
    }

    /** Horizon's entities as this side's own, by Horizon's id. */
    private static final Map<Integer, Entity> STAND_INS = new java.util.HashMap<>();

    static Entity standIn(ServerLevel level, int id, String type) {
        var kept = STAND_INS.get(id);
        var registry = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE;
        if (kept != null && kept.level() == level && registry.getKey(kept.getType()).toString().equals(type)) return kept;
        var kind = registry.getOptional(new net.minecraft.resources.ResourceLocation(type)).orElse(null);
        Entity made = kind == null ? null : kind.create(level);
        if (made == null) return null;
        if (STAND_INS.size() > 4096) STAND_INS.clear();
        STAND_INS.put(id, made);
        return made;
    }

    private static Integer idOf(Entity entity) {
        for (var kept : STAND_INS.entrySet()) if (kept.getValue() == entity) return kept.getKey();
        return null;
    }
}
