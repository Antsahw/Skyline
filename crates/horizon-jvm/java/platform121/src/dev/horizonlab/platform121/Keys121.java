package dev.horizonlab.platform121;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.KeyMapping;
import net.minecraft.server.level.ServerPlayer;

/**
 * The 1.21.1 mods' key bindings, and the client tick that reads them (docs/java-bridge-121.md,
 * M6). A mod's key works like this: it registers a KeyMapping (Fabric's KeyBindingHelper); the
 * keyboard handler clicks it when the key goes down; each client tick (ClientTickEvents) the mod
 * asks it consumeClick() and, usually, sends its server half a packet.
 *
 * <p>Here Horizon's player's game sends the keys the mods bind ({@link #modKeys}); each press
 * sets and clicks the mod's mapping as the keyboard handler would ({@link #press}); and once per
 * server tick, for each player with a key down or a click waiting, the headless client stands in
 * for them and runs a client tick ({@link #tick}), where the mods read their keys and send their
 * packets (Packets121 hands those to Horizon's server half).
 */
final class Keys121 {
    private Keys121() {}

    private static final Map<UUID, Set<Integer>> DOWN = new ConcurrentHashMap<>();
    private static final Map<UUID, List<Integer>> CLICKS = new ConcurrentHashMap<>();

    /** The mods' key bindings (Fabric's registry of them), each as the GLFW key it is set to. */
    @SuppressWarnings("unchecked")
    static int[] modKeys() {
        List<KeyMapping> mods;
        try {
            var registry = Class.forName("net.fabricmc.fabric.impl.client.keybinding.KeyBindingRegistryImpl");
            var field = registry.getDeclaredField("MODDED_KEY_BINDINGS");
            field.setAccessible(true);
            mods = (List<KeyMapping>) field.get(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            System.out.println("Keys121: the mods' key bindings can't be listed: " + e);
            return new int[0];
        }
        List<Integer> keys = new ArrayList<>();
        for (KeyMapping mapping : mods) {
            InputConstants.Key key = ((dev.horizonlab.platform121.mixin.KeyMappingAccess) mapping).horizon$key();
            if (key != null && key.getType() == InputConstants.Type.KEYSYM && key.getValue() >= 0
                    && !keys.contains(key.getValue())) {
                keys.add(key.getValue());
            }
        }
        return keys.stream().mapToInt(Integer::intValue).toArray();
    }

    /** `player`'s game says a key (GLFW's code) went down or up while playing. */
    static void press(ServerPlayer player, int key, boolean down) {
        if (down) {
            DOWN.computeIfAbsent(player.getUUID(), u -> ConcurrentHashMap.newKeySet()).add(key);
            CLICKS.computeIfAbsent(player.getUUID(), u -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(key);
        } else {
            var held = DOWN.get(player.getUUID());
            if (held != null) held.remove(key);
        }
    }

    /**
     * One client tick for each player with a key down or a click waiting: their keys set on the
     * mods' mappings (as the keyboard handler leaves them), then Fabric's client tick events with
     * the headless client standing in for them.
     */
    static void tick(Map<UUID, ServerPlayer> players) {
        for (UUID id : new ArrayList<>(players.keySet())) {
            var held = DOWN.getOrDefault(id, Set.of());
            var clicks = CLICKS.remove(id);
            if (held.isEmpty() && (clicks == null || clicks.isEmpty())) continue;
            ServerPlayer player = players.get(id);
            if (player == null) continue;
            var minecraft = Screens121.minecraft();
            var local = Mirror121.clientPlayerLike(player, minecraft.player);
            ((dev.horizonlab.platform121.mixin.MinecraftAccess) minecraft).horizon$setPlayer(local);
            KeyMapping.releaseAll();
            for (int key : held) KeyMapping.set(InputConstants.Type.KEYSYM.getOrCreate(key), true);
            if (clicks != null) {
                for (int key : clicks) KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(key));
            }
            Screens121.clientFor(player);
            try {
                net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.START_CLIENT_TICK.invoker().onStartTick(minecraft);
                net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.invoker().onEndTick(minecraft);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Keys121: a client tick failed: " + e);
            }
            Screens121.clientFor(null);
            KeyMapping.releaseAll();
        }
    }
}
