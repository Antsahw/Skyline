package dev.horizonlab.platform120;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/**
 * Players on the mods' entities (a seat, a train's carriage, a mount): the entity lives here, so
 * it carries the mirror's player, steered by the keys Horizon's player holds, and Horizon is told
 * the seat each tick, or where they got off.
 */
final class Riders120 {
    private Riders120() {}

    private static final Set<UUID> RIDING = new HashSet<>();

    /** After the entities' tick: `{player: {id, p, jump, hp} | {off: [x, y, z]}}` for those riding, or just off. */
    static String tick(List<ServerPlayer> players, int[] keys) {
        var out = new JsonObject();
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer player = players.get(i);
            var id = player.getUUID();
            int input = keys[i];
            var vehicle = player.getVehicle();
            if (vehicle != null && (vehicle.isRemoved() || (input & 32) != 0)) {
                player.stopRiding();
                vehicle = null;
            }
            if (vehicle == null) {
                if (RIDING.remove(id)) {
                    var off = new JsonObject();
                    off.add("off", place(player));
                    out.add(id.toString(), off);
                }
                continue;
            }
            RIDING.add(id);
            // LivingEntity's own travel input, which a mount that is steered reads.
            player.zza = ((input & 1) != 0 ? 1f : 0f) - ((input & 2) != 0 ? 1f : 0f);
            player.xxa = ((input & 4) != 0 ? 1f : 0f) - ((input & 8) != 0 ? 1f : 0f);
            player.setJumping((input & 16) != 0);
            try {
                vehicle.positionRider(player);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Riders120: " + vehicle + " can't seat its rider: " + e);
                player.stopRiding();
                continue;
            }
            var ride = new JsonObject();
            ride.addProperty("id", vehicle.getId());
            ride.add("p", place(player));
            ride.addProperty("jump", vehicle instanceof net.minecraft.world.entity.PlayerRideableJumping);
            if (vehicle instanceof LivingEntity living) {
                var hp = new JsonArray();
                hp.add(living.getHealth());
                hp.add(living.getMaxHealth());
                ride.add("hp", hp);
            }
            out.add(id.toString(), ride);
        }
        return out.toString();
    }

    private static JsonArray place(ServerPlayer player) {
        var at = new JsonArray();
        at.add(player.getX());
        at.add(player.getY());
        at.add(player.getZ());
        return at;
    }
}
