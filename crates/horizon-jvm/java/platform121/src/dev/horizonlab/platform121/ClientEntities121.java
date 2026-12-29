package dev.horizonlab.platform121;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * The client's own copies of the mods' entities, as {@link ClientBlockEntities121} keeps them of
 * their block entities: made from the packet the server would send, told what changed in the synced
 * data and where the entity is, ticked in the client level. For the entities that send more than
 * vanilla's packet has (Create's contraptions: the client half looks for them to click a control or
 * a seat on one), and for those the server's own object of draws nothing, as only the client's tick
 * makes them ready (a train's carriage).
 */
final class ClientEntities121 {
    private ClientEntities121() {}

    /** Drawn empty this many times, an entity is tried from a copy; without one, given up after as many as the second. */
    private static final int EMPTY = 3, GIVE_UP = 100;

    private static final class Copy {
        final Entity entity;
        /** Drawn in place of the server's object. */
        boolean drawn;

        Copy(Entity entity) {
            this.entity = entity;
        }
    }

    private static final Map<Level, Map<Entity, Copy>> COPIES = new IdentityHashMap<>();
    private static final Map<Entity, Integer> EMPTIED = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final Set<String> FAILED = new HashSet<>();

    /** The copy of the entity with this id a client level has; null: none is kept. */
    static synchronized Entity byId(ServerLevel level, int id) {
        for (Copy copy : COPIES.getOrDefault(level, Map.of()).values()) if (copy.entity.getId() == id) return copy.entity;
        return null;
    }

    /** What to draw for `entity`: itself, or its copy. */
    static synchronized Entity drawn(Entity entity) {
        var copy = COPIES.getOrDefault(entity.level(), Map.of()).get(entity);
        return copy != null && copy.drawn ? copy.entity : entity;
    }

    /** `entity` was drawn, and whether that drew anything. */
    static synchronized void drew(Entity entity, boolean something) {
        if (something) {
            EMPTIED.remove(entity);
            return;
        }
        int times = EMPTIED.merge(entity, 1, Integer::sum);
        var copy = COPIES.getOrDefault(entity.level(), Map.of()).get(entity);
        // The one and the other in turns, for ever: a contraption draws nothing until its level is there, which may take
        // longer than any number of tries. The one that draws stays.
        if (copy != null) copy.drawn = times / EMPTY % 2 == 1;
    }

    /** After the entities' tick: their copies hear of it and tick, in the client of one of the players here. */
    static synchronized void tick(ServerLevel level, List<ServerPlayer> players) {
        if (players.isEmpty() || Screens121.minecraft().player == null) return;
        var copies = COPIES.computeIfAbsent(level, l -> new IdentityHashMap<>());
        Set<Entity> here = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        here.addAll(Entities121.all(level));
        Client121.inLevel(players.getFirst(), () -> {
            boolean half = Mirror121.clientHalf;
            Mirror121.half(true);
            Input121.quiet = true;
            try {
                copies.entrySet().removeIf(e -> {
                    if (here.contains(e.getKey()) && !e.getKey().isRemoved()) return false;
                    attempt(e.getValue().entity, "leaving", () -> {
                        e.getValue().entity.setRemoved(Entity.RemovalReason.DISCARDED);
                        Loader121.get().clientEntityLeft(e.getValue().entity);
                    });
                    return true;
                });
                for (Entity server : here) {
                    var copy = copies.get(server);
                    if (copy == null) {
                        int empty = EMPTIED.getOrDefault(server, 0);
                        if (!Loader121.get().sendsSpawnData(server) && (empty < EMPTY || empty >= GIVE_UP)) continue;
                        if (FAILED.contains("making" + type(server))) continue;
                        attempt(server, "making", () -> {
                            Entity made = make(server);
                            if (made != null) copies.put(server, new Copy(made));
                        });
                        copy = copies.get(server);
                        if (copy == null) continue;
                    }
                    Entity client = copy.entity;
                    attempt(client, "ticking", () -> {
                        var changed = server.getEntityData().packDirty();
                        if (changed != null) client.getEntityData().assignValues(changed);
                        client.setOldPosAndRot();
                        client.lerpTo(server.getX(), server.getY(), server.getZ(), server.getYRot(), server.getXRot(), 1);
                        client.setDeltaMovement(server.getDeltaMovement());
                        client.tickCount++;
                        client.tick();
                    });
                }
            } finally {
                Input121.quiet = false;
                Mirror121.half(half);
            }
            return null;
        });
    }

    private static Entity make(Entity server) {
        var level = Client121.level((ServerLevel) server.level());
        Entity made = server.getType().create(level);
        if (made == null) return null;
        made.recreateFromPacket(new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(server, 0, server.blockPosition()));
        Loader121.get().spawnData(server, made);
        var data = server.getEntityData().getNonDefaultValues();
        if (data != null) made.getEntityData().assignValues(data);
        Loader121.get().clientEntityJoined(made, level);
        return made;
    }

    private static String type(Entity entity) {
        return String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
    }

    private static void attempt(Entity entity, String what, Runnable then) {
        try {
            then.run();
        } catch (RuntimeException | LinkageError e) {
            if (!FAILED.add(what + type(entity))) return;
            System.out.println("ClientEntities121: " + what + " a client's " + type(entity) + " failed: " + e);
            var at = e.getStackTrace();
            for (int i = 0; i < Math.min(at.length, 6); i++) System.out.println("    at " + at[i]);
        }
    }
}
