package dev.horizonlab.platform120;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;

/**
 * The 1.20.1 mods' key bindings, and the client tick that reads them (phase 5). A mod's key
 * works like this in 1.20.1: it registers a KeyMapping (Fabric's KeyBindingHelper); the
 * keyboard handler clicks it when the key goes down; each client tick (ClientTickEvents) the
 * mod asks it consumeClick() and, usually, sends its server half a packet.
 *
 * <p>Here Horizon's player's game sends the keys the mods bind ({@link #modKeys}); each press
 * sets and clicks the mod's mapping as the keyboard handler would ({@link #press}); and once
 * per server tick, for each player with a key down or a click waiting, the headless client
 * stands in for them and runs a client tick ({@link #tick}), where the mods read their keys
 * and send their packets (Packets120 hands those to the server half).
 */
final class Keys120 {
    private Keys120() {}

    /** A mouse button among the keys: this less GLFW's number (left 0, right 1, middle 2). */
    static final int MOUSE = -100;
    /** The wheel among the keys. */
    static final int WHEEL = -200;

    private static InputConstants.Key key(int code) {
        return code <= MOUSE ? InputConstants.Type.MOUSE.getOrCreate(MOUSE - code) : InputConstants.Type.KEYSYM.getOrCreate(code);
    }

    private static final Map<UUID, Set<Integer>> DOWN = new ConcurrentHashMap<>();
    private static final Map<UUID, List<Integer>> CLICKS = new ConcurrentHashMap<>();

    /** The mods' key bindings (the loader's registry of them), each as the GLFW key it is set to. */
    static int[] modKeys() {
        List<KeyMapping> mods = Loader120.get().modKeyMappings();
        List<Integer> keys = new ArrayList<>();
        for (KeyMapping mapping : mods) {
            InputConstants.Key key = ((dev.horizonlab.platform120.mixin.KeyMappingAccess) mapping).horizon$key();
            if (key != null && key.getType() == InputConstants.Type.KEYSYM && key.getValue() >= 0
                    && !keys.contains(key.getValue())) {
                keys.add(key.getValue());
            }
        }
        for (int code : Loader120.get().clientInputs()) if (!keys.contains(code)) keys.add(code);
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
     * The mods' mappings as the player's keys leave them now (held ones down), for what reads
     * them outside a client tick of keys (Hud120's frame: a zoom mod's key while held).
     */
    static void holdFor(UUID player) {
        chosen(player);
        KeyMapping.releaseAll();
        var held = DOWN.getOrDefault(player, Set.of());
        if (held.isEmpty()) return;
        var options = Minecraft.getInstance().options;
        if (options == null) return;
        // Every mapping bound to a held key, not only the one 1.20.1's key map keeps per key
        // (a mod's zoom on C shares it with vanilla's toolbar key, which would win).
        for (var mapping : options.keyMappings) {
            var key = ((dev.horizonlab.platform120.mixin.KeyMappingAccess) mapping).horizon$key();
            int code = key.getType() == InputConstants.Type.MOUSE ? MOUSE - key.getValue() : key.getValue();
            if (key.getType() != InputConstants.Type.SCANCODE && held.contains(code)) mapping.setDown(true);
        }
    }

    /** The movement keys each player holds: 1 forward, 2 back, 4 left, 8 right, 16 jump, 32 sneak, 64 sprint. */
    private static final Map<UUID, Integer> INPUT = new ConcurrentHashMap<>();
    /** The keys down in the client tick that runs now (InputConstants.isKeyDown asks). */
    private static final Set<Integer> HELD = new java.util.HashSet<>();

    static void input(UUID player, int keys) {
        INPUT.put(player, keys);
    }

    static boolean down(int key) {
        return HELD.contains(key);
    }

    static void ticked() {
        HELD.clear();
    }

    /** One key down and no other, until {@link #release}. */
    static void holding(int code) {
        release();
        KeyMapping.set(key(code), true);
        HELD.add(code);
    }

    static void release() {
        HELD.clear();
        KeyMapping.releaseAll();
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
        LetGo120.done();
        var options = Minecraft.getInstance().options;
        if (options == null) return 0;
        var moving = moving(options);
        int gone = 0;
        for (int i = 0; i < moving.length; i++) {
            if (LetGo120.gone(moving[i])) gone |= 1 << i;
        }
        return gone;
    }

    /** {@link #holdFor} for a client tick, which takes the presses waiting too. */
    static void holdForTick(UUID player) {
        holdFor(player);
        HELD.clear();
        HELD.addAll(DOWN.getOrDefault(player, Set.of()));
        // Moving is Horizon's: its keys, wherever the player has them, are the game's own mappings here.
        var options = Minecraft.getInstance().options;
        int input = INPUT.getOrDefault(player, 0);
        if (options != null && input != 0) {
            var moving = moving(options);
            for (int i = 0; i < moving.length; i++) {
                if ((input >> i & 1) == 0) continue;
                moving[i].setDown(true);
                HELD.add(((dev.horizonlab.platform120.mixin.KeyMappingAccess) moving[i]).horizon$key().getValue());
            }
        }
        var clicks = CLICKS.remove(player);
        if (clicks != null) for (int code : clicks) KeyMapping.click(key(code));
    }

    /** The player's keys held now. */
    static Set<Integer> held(UUID player) {
        return DOWN.getOrDefault(player, Set.of());
    }

    static void forget(UUID player) {
        DOWN.remove(player);
        INPUT.remove(player);
        CLICKS.remove(player);
    }

    /**
     * One client tick for each player with a key down or a click waiting: their keys set on
     * the mods' mappings (as the keyboard handler leaves them), then the loader's client tick
     * start and end with the headless client standing in for them.
     */
    static void tick(Map<UUID, ServerPlayer> players) {
        boolean listening = Loader120.get().clientTickListeners();
        for (UUID id : new ArrayList<>(players.keySet())) {
            // Their HUD's client tick reads the keys: a second would run every timer of the mods' double.
            if (Hud120.tickedLately(id)) continue;
            var held = DOWN.getOrDefault(id, Set.of());
            var clicks = CLICKS.remove(id);
            if (held.isEmpty() && (clicks == null || clicks.isEmpty())) continue;
            ServerPlayer player = players.get(id);
            if (player == null || !listening) continue;
            Screens120.clientPlayer(player);
            chosen(id);
            KeyMapping.releaseAll();
            for (int key : held) KeyMapping.set(key(key), true);
            if (clicks != null) {
                for (int key : clicks) KeyMapping.click(key(key));
            }
            Minecraft minecraft = Minecraft.getInstance();
            Render120.client();
            var screenBefore = minecraft.screen;
            minecraft.screen = null;
            try {
                Loader120.get().clientTick(minecraft);
            } finally {
                minecraft.screen = screenBefore;
            }
            KeyMapping.releaseAll();
        }
    }

    /**
     * The mods' key bindings for the players' Controls, as JSON: name, category, the key it is on and
     * its default (as options.txt names keys), and both names in the client's language.
     */
    static String list() {
        var out = new com.google.gson.JsonArray();
        for (KeyMapping mapping : Loader120.get().modKeyMappings()) {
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
        for (KeyMapping mapping : Loader120.get().modKeyMappings()) {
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
