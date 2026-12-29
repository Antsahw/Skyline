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
 * packets (the loader's payloads hand those to Horizon's server half).
 */
final class Keys121 {
    private Keys121() {}

    /** A mouse button among the keys: this less GLFW's number (left 0, right 1, middle 2). */
    static final int MOUSE = -100;
    /** The wheel among the keys. */
    static final int WHEEL = -200;

    private static InputConstants.Key key(int code) {
        return code <= MOUSE ? InputConstants.Type.MOUSE.getOrCreate(MOUSE - code) : InputConstants.Type.KEYSYM.getOrCreate(code);
    }

    /** Whether `player` holds the button that uses things: a screen opened now sees it let go. */
    static boolean using(UUID player) {
        var use = ((dev.horizonlab.platform121.mixin.KeyMappingAccess) Screens121.minecraft().options.keyUse).horizon$key();
        for (int code : DOWN.getOrDefault(player, Set.of())) if (key(code).equals(use)) return true;
        return false;
    }

    private static final Map<UUID, Set<Integer>> DOWN = new ConcurrentHashMap<>();
    private static final Map<UUID, List<Integer>> CLICKS = new ConcurrentHashMap<>();

    /** The mods' key bindings (Fabric's registry of them), each as the GLFW key it is set to. */
    @SuppressWarnings("unchecked")
    static int[] modKeys() {
        List<KeyMapping> mods = Loader121.get().modKeyMappings();
        List<Integer> keys = new ArrayList<>();
        for (KeyMapping mapping : mods) {
            InputConstants.Key key = ((dev.horizonlab.platform121.mixin.KeyMappingAccess) mapping).horizon$key();
            if (key == null || key.getValue() < 0) continue;
            int code = key.getType() == InputConstants.Type.KEYSYM ? key.getValue()
                    : key.getType() == InputConstants.Type.MOUSE ? MOUSE - key.getValue() : 0;
            if (code != 0 && !keys.contains(code)) keys.add(code);
        }
        for (int code : Loader121.get().clientInputs()) if (!keys.contains(code)) keys.add(code);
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
            // Their HUD's client tick reads the keys (Client121.tick).
            if (Client121.tickedLately(id)) continue;
            var held = DOWN.getOrDefault(id, Set.of());
            var clicks = CLICKS.get(id);
            if (held.isEmpty() && (clicks == null || clicks.isEmpty())) continue;
            ServerPlayer player = players.get(id);
            if (player == null) continue;
            var minecraft = Screens121.minecraft();
            var local = Mirror121.clientPlayerLike(player, minecraft.player);
            ((dev.horizonlab.platform121.mixin.MinecraftAccess) minecraft).horizon$setPlayer(local);
            hold(id);
            Screens121.clientFor(player);
            try {
                Loader121.get().clientTick(minecraft);
            } catch (RuntimeException | LinkageError e) {
                System.out.println("Keys121: a client tick failed: " + e);
            }
            Screens121.clientFor(null);
            release();
        }
    }

    /** `player`'s keys on the mappings, as the keyboard handler leaves them: those down, and those pressed since the last tick. */
    static void hold(UUID player) {
        hold(player, true);
    }

    /** `clicks`: take the presses waiting too (a client tick does; an input between ticks leaves them for it). */
    static void hold(UUID player, boolean takeClicks) {
        chosen(player);
        KeyMapping.releaseAll();
        HELD.clear();
        for (int code : DOWN.getOrDefault(player, Set.of())) {
            down(key(code));
            HELD.add(code);
        }
        // Moving is Horizon's: its keys as the player set them there are the game's own mappings here.
        moving(Screens121.minecraft().options, player);
        if (!takeClicks) return;
        var clicks = CLICKS.remove(player);
        if (clicks != null) {
            for (int code : clicks) {
                boolean held = HELD.contains(code);
                var passedOver = down(key(code));
                if (passedOver == null) {
                    KeyMapping.click(key(code));
                } else {
                    var mapping = (dev.horizonlab.platform121.mixin.KeyMappingAccess) passedOver;
                    mapping.horizon$setClicks(mapping.horizon$clicks() + 1);
                }
                if (held) continue;
                KeyMapping.set(key(code), false);
                if (passedOver != null) passedOver.setDown(false);
            }
        }
    }

    /**
     * `key` goes down on its mapping. Fabric's game has one mapping for a key, and where that is one of the game's own (C saves
     * a hotbar), which does nothing here, the mod's on the same key never heard of it (Zoomify's): it has it then, and is what
     * this answers.
     */
    private static KeyMapping down(InputConstants.Key key) {
        KeyMapping.set(key, true);
        KeyMapping last = null;
        for (KeyMapping mapping : Loader121.get().modKeyMappings()) {
            if (!((dev.horizonlab.platform121.mixin.KeyMappingAccess) mapping).horizon$key().equals(key)) continue;
            if (mapping.isDown()) return null;
            last = mapping;
        }
        // (NeoForge's gives a key to every mapping it is for; one that is still up wants a modifier.)
        if (last == null || Loader121.get().everyMapping()) return null;
        last.setDown(true);
        return last;
    }

    private static KeyMapping[] moving(net.minecraft.client.Options options) {
        return new KeyMapping[] {options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump,
            options.keyShift, options.keySprint};
    }

    /**
     * The movement keys (bits as in `input`) the mods let go of in this client tick
     * (`KeyMapping.setDown(false)`: a remote control takes them), so that they don't walk.
     */
    static int letGo() {
        LetGo121.done();
        var options = Screens121.minecraft().options;
        if (options == null) return 0;
        var moving = moving(options);
        int gone = 0;
        for (int i = 0; i < moving.length; i++) {
            if (LetGo121.gone(moving[i])) gone |= 1 << i;
        }
        return gone;
    }

    private static void moving(net.minecraft.client.Options options, UUID player) {
        KeyMapping[] moving = moving(options);
        int input = Client121.input(player);
        for (int i = 0; i < moving.length; i++) {
            if ((input >> i & 1) == 0) continue;
            moving[i].setDown(true);
            HELD.add(((dev.horizonlab.platform121.mixin.KeyMappingAccess) moving[i]).horizon$key().getValue());
        }
    }

    /** The keys down for the player whose client stands in now (InputConstants.isKeyDown asks). */
    private static final Set<Integer> HELD = new java.util.HashSet<>();

    static boolean held(int key) {
        return HELD.contains(key);
    }

    /** Only `code` down (a key held over a stack in a screen). */
    static void holding(int code) {
        release();
        KeyMapping.set(key(code), true);
        HELD.add(code);
    }

    static void release() {
        HELD.clear();
        KeyMapping.releaseAll();
    }

    /**
     * The mods' key bindings for the players' Controls, as JSON: name, category, the key it is on and
     * its default (as options.txt names keys), and both names in the client's language.
     */
    static String list() {
        var out = new com.google.gson.JsonArray();
        for (KeyMapping mapping : Loader121.get().modKeyMappings()) {
            var row = new com.google.gson.JsonObject();
            row.addProperty("name", mapping.getName());
            row.addProperty("category", mapping.getCategory());
            row.addProperty("default", mapping.getDefaultKey().getName());
            row.addProperty("label", net.minecraft.network.chat.Component.translatable(mapping.getName()).getString());
            row.addProperty("categoryLabel", net.minecraft.network.chat.Component.translatable(mapping.getCategory()).getString());
            out.add(row);
        }
        return out.toString();
    }

    /** The keys each player's Controls set the mods' bindings to, by the bindings' names. */
    private static final Map<UUID, Map<String, String>> CHOSEN = new ConcurrentHashMap<>();
    private static Map<String, String> applied = Map.of();

    static void choose(UUID player, String json) {
        var chosen = new java.util.HashMap<String, String>();
        for (var entry : com.google.gson.JsonParser.parseString(json).getAsJsonObject().entrySet()) {
            chosen.put(entry.getKey(), entry.getValue().getAsString());
        }
        CHOSEN.put(player, chosen);
    }

    /** The mods' bindings on `player`'s own keys: one client stands in for them all. */
    private static void chosen(UUID player) {
        var keys = CHOSEN.getOrDefault(player, Map.of());
        if (keys.equals(applied)) return;
        applied = keys;
        for (KeyMapping mapping : Loader121.get().modKeyMappings()) {
            var name = keys.get(mapping.getName());
            try {
                mapping.setKey(name == null ? mapping.getDefaultKey() : InputConstants.getKey(name));
            } catch (IllegalArgumentException e) {
                // a key this version has no name for: it stays where it is
            }
        }
        KeyMapping.resetMapping();
    }
}
