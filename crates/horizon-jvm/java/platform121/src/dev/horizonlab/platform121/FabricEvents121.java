package dev.horizonlab.platform121;

import java.util.ArrayList;
import java.util.Map;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;

/**
 * Horizon's events as Fabric API's (the same names as {@code NeoEvents121}): the ones Fabric
 * has. Horizon asks which have listeners ({@link #listened}) and tells only those.
 */
final class FabricEvents121 {
    private FabricEvents121() {}

    private static final Map<String, Event<?>[]> EVENTS = Map.ofEntries(
            Map.entry("incomingDamage", new Event<?>[] {ServerLivingEntityEvents.ALLOW_DAMAGE}),
            Map.entry("damagePost", new Event<?>[] {ServerLivingEntityEvents.AFTER_DAMAGE}),
            Map.entry("attackEntity", new Event<?>[] {AttackEntityCallback.EVENT}),
            Map.entry("entityInteract", new Event<?>[] {UseEntityCallback.EVENT}),
            Map.entry("rightClickBlock", new Event<?>[] {UseBlockCallback.EVENT}),
            Map.entry("leftClickBlock", new Event<?>[] {AttackBlockCallback.EVENT}),
            Map.entry("rightClickItem", new Event<?>[] {UseItemCallback.EVENT}),
            Map.entry("respawn", new Event<?>[] {ServerPlayerEvents.AFTER_RESPAWN, ServerPlayerEvents.COPY_FROM}),
            Map.entry("loggedOut", new Event<?>[] {ServerPlayerEvents.LEAVE}),
            Map.entry("changedDimension", new Event<?>[] {ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD}),
            Map.entry("entityJoin", new Event<?>[] {ServerEntityEvents.ENTITY_LOAD}),
            Map.entry("wakeUp", new Event<?>[] {net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents.STOP_SLEEPING}),
            Map.entry("chat", new Event<?>[] {net.fabricmc.fabric.api.message.v1.ServerMessageEvents.ALLOW_CHAT_MESSAGE,
                    net.fabricmc.fabric.api.message.v1.ServerMessageEvents.CHAT_MESSAGE}),
            Map.entry("chunks", new Event<?>[] {net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD,
                    net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_GENERATE,
                    net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_UNLOAD}));

    private static java.lang.reflect.Field handlers;

    /** How many handlers a Fabric event has: -1 when it can't say. */
    static int handlers(Event<?> event) {
        try {
            if (handlers == null) {
                handlers = Class.forName("net.fabricmc.fabric.impl.base.event.ArrayBackedEvent").getDeclaredField("handlers");
                handlers.setAccessible(true);
            }
            return ((Object[]) handlers.get(event)).length;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    /**
     * Each of an event's handlers in turn, one failing not keeping the others from hearing it
     * (a handler that reads what the mirror's level never made).
     */
    @SuppressWarnings("unchecked")
    static <T> void each(Event<T> event, java.util.function.Consumer<T> call) {
        Object[] all;
        try {
            handlers(event);
            all = handlers == null ? null : (Object[]) handlers.get(event);
        } catch (ReflectiveOperationException | RuntimeException e) {
            all = null;
        }
        if (all == null) {
            call.accept(event.invoker());
            return;
        }
        for (Object handler : all) {
            try {
                call.accept((T) handler);
            } catch (RuntimeException | LinkageError | AssertionError e) {
                if (FAILED.add(handler.getClass().getName()))
                    System.err.println("FabricEvents121: " + handler.getClass().getName() + " failed: " + e);
            }
        }
    }

    private static final java.util.Set<String> FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static String[] listened(String[] names) {
        var out = new ArrayList<String>();
        for (String name : names) {
            var events = EVENTS.get(name);
            if (events == null) continue;
            for (var event : events) {
                if (handlers(event) != 0) {
                    out.add(name);
                    break;
                }
            }
        }
        return out.toArray(new String[0]);
    }

    private static void result(Event121 e, InteractionResult result) {
        if (result != InteractionResult.PASS) {
            e.cancel(true);
            e.set("result", result.name());
        }
    }

    static void event(String name, Event121 e) {
        switch (name) {
            case "incomingDamage" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                e.cancel(!ServerLivingEntityEvents.ALLOW_DAMAGE.invoker().allowDamage(living, e.source(), e.f("amount")));
            }
            case "damagePost" -> {
                LivingEntity living = e.living();
                if (living == null) return;
                ServerLivingEntityEvents.AFTER_DAMAGE.invoker().afterDamage(living, e.source(), e.f("original"), e.f("amount"), false);
            }
            case "attackEntity" -> {
                var target = e.target();
                if (target == null) return;
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, net.minecraft.world.InteractionHand.MAIN_HAND, e.stack());
                result(e, AttackEntityCallback.EVENT.invoker().interact(player, e.level, net.minecraft.world.InteractionHand.MAIN_HAND, target, null));
            }
            case "entityInteract" -> {
                var target = e.target();
                if (target == null) return;
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, e.hand(), e.stack());
                result(e, UseEntityCallback.EVENT.invoker().interact(player, e.level, e.hand(), target, null));
            }
            case "rightClickBlock" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, e.hand(), e.stack());
                var pos = e.pos();
                var hit = new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos), e.face(), pos, false);
                result(e, UseBlockCallback.EVENT.invoker().interact(player, e.level, e.hand(), hit));
            }
            case "leftClickBlock" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, net.minecraft.world.InteractionHand.MAIN_HAND, e.stack());
                result(e, AttackBlockCallback.EVENT.invoker().interact(player, e.level, net.minecraft.world.InteractionHand.MAIN_HAND, e.pos(), e.face()));
            }
            case "rightClickItem" -> {
                var player = e.playerOrThrow();
                PlayerWatch121.holds(player, e.hand(), e.stack());
                result(e, UseItemCallback.EVENT.invoker().interact(player, e.level, e.hand()).getResult());
            }
            case "respawn" -> {
                var player = e.playerOrThrow();
                // (One player all along here: what a mod copies over from the dead one is there already, and what it does
                // beside that it does now.)
                each(ServerPlayerEvents.COPY_FROM, h -> h.copyFromPlayer(player, player, e.flag("conquered")));
                ServerPlayerEvents.AFTER_RESPAWN.invoker().afterRespawn(player, player, !e.flag("conquered"));
            }
            case "wakeUp" -> {
                var player = e.playerOrThrow();
                each(net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents.STOP_SLEEPING, h -> h.onStopSleeping(player, player.blockPosition()));
            }
            case "chat" -> {
                var player = e.playerOrThrow();
                var message = net.minecraft.network.chat.PlayerChatMessage.unsigned(player.getUUID(), e.str("text"));
                var bound = net.minecraft.network.chat.ChatType.bind(net.minecraft.network.chat.ChatType.CHAT, player);
                if (net.fabricmc.fabric.api.message.v1.ServerMessageEvents.ALLOW_CHAT_MESSAGE.invoker().allowChatMessage(message, player, bound))
                    each(net.fabricmc.fabric.api.message.v1.ServerMessageEvents.CHAT_MESSAGE, h -> h.onChatMessage(message, player, bound));
                else e.cancel(true);
            }
            case "loggedOut" -> ServerPlayerEvents.LEAVE.invoker().onLeave(e.playerOrThrow());
            case "changedDimension" -> {
                var server = e.level.getServer();
                var from = server.getLevel(e.dimension("from"));
                var to = server.getLevel(e.dimension("to"));
                if (from != null && to != null)
                    ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.invoker().afterChangeWorld(e.playerOrThrow(), from, to);
            }
            case "entityJoin" -> {
                var entity = e.entity();
                if (entity != null) ServerEntityEvents.ENTITY_LOAD.invoker().onLoad(entity, e.level);
            }
            case "chunks" -> {
                for (var c : e.in.getAsJsonArray("chunks")) {
                    var chunk = c.getAsJsonArray();
                    var level = new net.minecraft.world.level.chunk.LevelChunk(e.level,
                            new net.minecraft.world.level.ChunkPos(chunk.get(0).getAsInt(), chunk.get(1).getAsInt()));
                    if (chunk.get(2).getAsString().equals("unload"))
                        each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_UNLOAD, h -> h.onChunkUnload(e.level, level));
                    else if (chunk.get(2).getAsString().equals("new")) {
                        // (Loaded, then made: the order Fabric tells it in.)
                        each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD, h -> h.onChunkLoad(e.level, level));
                        each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_GENERATE, h -> h.onChunkGenerate(e.level, level));
                    } else
                        each(net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD, h -> h.onChunkLoad(e.level, level));
                }
            }
            default -> {}
        }
    }
}
