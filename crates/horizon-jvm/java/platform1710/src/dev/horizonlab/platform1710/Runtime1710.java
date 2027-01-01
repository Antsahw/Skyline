package dev.horizonlab.platform1710;

import dev.horizonlab.bridge.remote.Peer;
import dev.horizonlab.bridge.remote.RemoteRuntime;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Horizon's calls in a Forge 1.7.10 game (docs/java-bridge-1710.md). Phase 1: `ping`, and
 * `start`/`report`, which waits for every mod to load and tells what they brought: mods, blocks
 * and items (registry name and numeric id), biomes, entities.
 *
 * Reflection throughout: FML's own classes keep their names, Minecraft's have MCP class names
 * and SRG member names at run time (`func_`/`field_`), and the jars are obfuscated.
 */
final class Runtime1710 implements RemoteRuntime {
    /** How long `start` waits for the mods to load. */
    private static final long LOAD_WAIT_MS = 15 * 60 * 1000;
    /** Where `async` calls are made, one after another (in the order Horizon made them). */
    private static final java.util.concurrent.ExecutorService ASYNC = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Horizon calls");
        t.setDaemon(true);
        return t;
    });

    /** Polls Horizon makes every few ticks, answered "busy" while their server thread is in a long tick (World1710.MAY_SKIP). */
    private static final java.util.Set<String> SKIPPABLE = java.util.Set.of(
            "grounds", "spawnable", "contents", "changes", "tiles", "chat", "drops", "hanging");

    @Override
    public Object[] call(Peer peer, String method, Object[] args) throws Exception {
        if (!SKIPPABLE.contains(method)) return call0(peer, method, args);
        Boolean before = World1710.MAY_SKIP.get();
        World1710.MAY_SKIP.set(Boolean.TRUE);
        try {
            return call0(peer, method, args);
        } finally {
            World1710.MAY_SKIP.set(before);
        }
    }

    private Object[] call0(Peer peer, String method, Object[] args) throws Exception {
        // What the player does in their world: the items it lets fall (a broken block's, one thrown from a screen) are
        // Horizon's to drop.
        switch (method) {
            case "use", "useItem", "rightClick", "click", "interact", "attack", "break", "guiMouse", "guiKey", "press", "pressBinding", "releaseBinding", "guiClose", "guiEntity", "hurt", "bonemeal" ->
                World1710.actedAt = System.currentTimeMillis();
            default -> { }
        }
        switch (method) {
            // Several calls in one round trip: `name, count, args..., name, count, args...`; each one's first answer (its
            // failure as "!" and the message), in order.
            case "batch": {
                java.util.List<Object> answers = new java.util.ArrayList<>();
                for (int at = 0; at + 1 < args.length; ) {
                    String name = String.valueOf(args[at]);
                    int count = ((Number) args[at + 1]).intValue();
                    Object[] own = java.util.Arrays.copyOfRange(args, at + 2, at + 2 + count);
                    at += 2 + count;
                    try {
                        Object[] r = call(peer, name, own);
                        answers.add(r != null && r.length > 0 && r[0] != null ? r[0] : "");
                    } catch (Throwable t) {
                        answers.add("!" + t);
                    }
                }
                return answers.toArray();
            }
            // A call whose answer is not wanted, made on a thread of its own: `name, args...`. Horizon's tick goes on
            // while it waits for their server thread (the other players' ghosts, every few ticks).
            case "async": {
                String name = String.valueOf(args[0]);
                Object[] own = java.util.Arrays.copyOfRange(args, 1, args.length);
                ASYNC.execute(() -> {
                    try {
                        call(peer, name, own);
                    } catch (Throwable t) {
                        System.err.println("[horizon] " + name + " (not waited for): " + t);
                    }
                });
                return new Object[] {"queued"};
            }
            case "chunkAsk":
                return new Object[] {World1710.chunkAsk(i(args, 0), i(args, 1), i(args, 2))};
            case "chunksLoaded":
                return new Object[] {World1710.chunksLoaded()};
            case "roadsCheck":
                return new Object[] {Roads1710.check(i(args, 0))};
            case "ping":
                return new Object[] {"pong"};
            case "gpu":
                return new Object[] {Gui1710.gpu()};
            case "start":
            case "report":
                waitLoaded();
                return new Object[] {report()};
            case "content":
                waitLoaded();
                return new Object[] {Content1710.content()};
            case "itemModels":
                return new Object[] {Items1710.models(String.valueOf(args[0]))};
            case "world":
                waitLoaded();
                World1710.init();
                return new Object[] {"ok"};
            case "fire":
                return new Object[] {World1710.fire(String.valueOf(args[0]), i(args, 1), String.valueOf(args[2]), i(args, 3), i(args, 4),
                        args.length > 5 ? String.valueOf(args[5]) : "", args.length > 6 ? String.valueOf(args[6]) : "")};
            case "grounds":
                World1710.grounds(String.valueOf(args[0]));
                return new Object[] {"true"};
            case "ground":
                World1710.ground(i(args, 0), i(args, 1), i(args, 2), i(args, 3) != 0, args.length > 4 ? String.valueOf(args[4]) : "");
                return new Object[] {"true"};
            case "set":
                World1710.set(i(args, 0), i(args, 1), i(args, 2), (String) args[3], i(args, 4), args.length > 5 ? (String) args[5] : "");
                return new Object[] {"true"};
            case "quads":
                return new Object[] {World1710.quads((String) args[0], i(args, 1))};
            case "get":
                return new Object[] {World1710.get(i(args, 0), i(args, 1), i(args, 2))};
            case "tile":
                return new Object[] {World1710.tile(i(args, 0), i(args, 1), i(args, 2))};
            case "tick":
                World1710.step();
                return new Object[] {World1710.tick()};
            case "use":
                return new Object[] {World1710.use(i(args, 0), i(args, 1), i(args, 2), i(args, 3), args.length > 4 ? i(args, 4) : -1)};
            case "useItem":
                if (args.length >= 12) {
                    return new Object[] {World1710.useItem(i(args, 0), i(args, 1), i(args, 2), i(args, 3), (String) args[4], i(args, 5), i(args, 6),
                            (float) d(args, 7), (float) d(args, 8), (float) d(args, 9), (float) d(args, 10), (float) d(args, 11))};
                }
                return new Object[] {World1710.useItem(i(args, 0), i(args, 1), i(args, 2), i(args, 3), (String) args[4], i(args, 5), i(args, 6))};
            case "powers":
                Machines1710.powers(i(args, 0), (String) args[1]);
                return new Object[] {""};
            case "listened":
                return new Object[] {Events1710.listened((String) args[0])};
            case "event":
                return new Object[] {Events1710.event((String) args[0], (String) args[1])};
            case "sky":
                Machines1710.sky(i(args, 0), i(args, 1) != 0, i(args, 2) != 0);
                return new Object[] {""};
            case "redstoneBlocks":
                return new Object[] {Machines1710.redstoneBlocks()};
            case "watch":
                Machines1710.watch((String) args[0]);
                return new Object[] {""};
            case "signals":
                return new Object[] {Machines1710.signals()};
            case "hopperInsert":
                return new Object[] {Machines1710.hopperInsert(i(args, 0), i(args, 1), i(args, 2), i(args, 3), (String) args[4])};
            case "hopperExtract":
                return new Object[] {Machines1710.hopperExtract(i(args, 0), i(args, 1), i(args, 2), i(args, 3), i(args, 4) != 0, (String) args[5])};
            case "bonemeal":
                return new Object[] {Machines1710.bonemeal(i(args, 0), i(args, 1), i(args, 2))};
            case "tooltip":
                return new Object[] {Machines1710.tooltip((String) args[0], i(args, 1), i(args, 2), (String) args[3], i(args, 4))};
            case "subItems":
                return new Object[] {World1710.subItems((String) args[0])};
            case "container":
                return new Object[] {World1710.openContainer()};
            case "click":
                return new Object[] {World1710.clickSlot(i(args, 0), i(args, 1), i(args, 2))};
            case "give":
                return new Object[] {World1710.give((String) args[0], i(args, 1), i(args, 2))};
            case "rightClick":
                return new Object[] {World1710.rightClick((String) args[0], i(args, 1), i(args, 2))};
            case "dimensions":
                return new Object[] {World1710.dimensions()};
            case "chunk":
                return new Object[] {World1710.chunk(i(args, 0), i(args, 1), i(args, 2))};
            case "spawnable":
                return new Object[] {World1710.spawnable(i(args, 0), i(args, 1), i(args, 2))};
            case "hanging":
                return new Object[] {World1710.hanging(i(args, 0))};
            case "food":
                return new Object[] {World1710.food(i(args, 0), d(args, 1))};
            case "despawn":
                return new Object[] {World1710.despawn(i(args, 0))};
            case "sound":
                return new Object[] {World1710.sound(String.valueOf(args[0]), d(args, 1), d(args, 2), d(args, 3))};
            case "particles":
                return new Object[] {World1710.particles()};
            case "sounds":
                return new Object[] {World1710.sounds()};
            case "look":
                return new Object[] {World1710.look(d(args, 0), d(args, 1), d(args, 2), (float) d(args, 3), (float) d(args, 4))};
            case "playerLater":
                Hooks1710.horizonTick = System.nanoTime();
                if (args.length > 6) World1710.gameMode(i(args, 6));
                return new Object[] {World1710.playerLater(d(args, 0), d(args, 1), d(args, 2), (float) d(args, 3), (float) d(args, 4), i(args, 5))};
            case "player":
                Hooks1710.horizonTick = System.nanoTime();
                if (args.length > 6) World1710.gameMode(i(args, 6));
                return new Object[] {args.length > 5
                        ? World1710.player(d(args, 0), d(args, 1), d(args, 2), (float) d(args, 3), (float) d(args, 4), i(args, 5))
                        : World1710.player(d(args, 0), d(args, 1), d(args, 2), (float) d(args, 3), (float) d(args, 4))};
            case "commands":
                return new Object[] {World1710.commands()};
            case "command":
                return new Object[] {World1710.command(String.valueOf(args[0]), i(args, 1))};
            case "named":
                return new Object[] {World1710.named(String.valueOf(args[0]))};
            case "others":
                return new Object[] {World1710.others(String.valueOf(args[0]))};
            case "armorAttack":
                return new Object[] {World1710.armorAttack(String.valueOf(args[0]), d(args, 1), String.valueOf(args[2]))};
            case "useStart":
                return new Object[] {World1710.useStart(i(args, 0))};
            case "useStop":
                return new Object[] {World1710.useStop()};
            case "saveNow":
                return new Object[] {World1710.saveNow()};
            case "openWorldAsk":
                return new Object[] {World1710.openWorldAsk(String.valueOf(args[0]))};
            case "openWorld":
                return new Object[] {World1710.openWorld(String.valueOf(args[0]))};
            case "changes":
                return new Object[] {World1710.changes()};
            case "items":
                return new Object[] {World1710.items(String.valueOf(args[0]))};
            case "spawnpoint":
                return new Object[] {World1710.spawnPoint(i(args, 0))};
            case "gui":
                return new Object[] {Gui1710.open(String.valueOf(args[0]))};
            case "joined":
                return new Object[] {Gui1710.joined()};
            case "join":
                World1710.init();
                return new Object[] {Gui1710.join()};
            case "guiItem":
                return new Object[] {Gui1710.useItem(String.valueOf(args[0]), i(args, 1))};
            case "guiUse":
                return new Object[] {Gui1710.useBlock(i(args, 0), i(args, 1), i(args, 2), i(args, 3))};
            case "guiEntity":
                return new Object[] {Gui1710.openEntity(i(args, 0))};
            case "guiLatest":
                return new Object[] {Gui1710.latest()};
            case "hudLatest":
                return new Object[] {Gui1710.hudLatest()};
            case "guiScreen":
                return new Object[] {Gui1710.screen()};
            case "guiMouse":
                return new Object[] {Gui1710.mouse(String.valueOf(args[0]), d(args, 1), d(args, 2), i(args, 3))};
            case "keyList":
                return new Object[] {Gui1710.keyList()};
            case "releaseBinding":
                return new Object[] {Gui1710.releaseBinding(String.valueOf(args[0]))};
            case "pressBinding":
                return new Object[] {Gui1710.pressBinding(String.valueOf(args[0]))};
            case "guiKey":
                return new Object[] {Gui1710.key(i(args, 0), i(args, 1))};
            case "travel":
                return new Object[] {World1710.travel()};
            case "guiSize":
                return new Object[] {Gui1710.size(i(args, 0), i(args, 1), i(args, 2))};
            case "guiBlock":
                return new Object[] {Gui1710.openBlock(i(args, 0), i(args, 1), i(args, 2), i(args, 3))};
            case "guiClose":
                return new Object[] {Gui1710.close()};
            case "guiFrame":
                return new Object[] {Gui1710.capture()};
            case "modelAsk":
                return new Object[] {World1710.modelAsk(i(args, 0))};
            case "model":
                return new Object[] {World1710.model(i(args, 0))};
            case "lookOf":
                return new Object[] {World1710.lookOf(i(args, 0))};
            case "texture":
                return new Object[] {World1710.texture(String.valueOf(args[0]), String.valueOf(args[1]))};
            case "drops":
                return new Object[] {World1710.drops()};
            case "say":
                return new Object[] {World1710.say(String.valueOf(args[0]))};
            case "chat":
                return new Object[] {World1710.chat()};
            case "biomes":
                return new Object[] {World1710.biomes(i(args, 0), i(args, 1), i(args, 2))};
            case "blocksAt":
                return new Object[] {World1710.blocksAt(i(args, 0), String.valueOf(args[1]))};
            case "generate":
                return new Object[] {World1710.generate(i(args, 0), i(args, 1))};
            case "setSlot":
                return new Object[] {World1710.setSlot(i(args, 0), (String) args[1], i(args, 2), i(args, 3), args.length > 4 ? String.valueOf(args[4]) : "")};
            case "inventory":
                return new Object[] {World1710.inventory()};
            case "closeContainer":
                return new Object[] {World1710.closeContainer()};
            case "tileData":
                return new Object[] {World1710.tileData(i(args, 0), i(args, 1), i(args, 2))};
            case "sides":
                return new Object[] {World1710.sides()};
            case "tiles":
                return new Object[] {World1710.tiles()};
            case "contents":
                return new Object[] {World1710.contents(i(args, 0), i(args, 1), i(args, 2), i(args, 3))};
            // Its answer not wanted: on entering a dimension of theirs the server thread makes chunks for up to 20 seconds.
            case "setTileDataLater": {
                int x = i(args, 0), y = i(args, 1), z = i(args, 2);
                String data = (String) args[3];
                World1710.setTileDataLater(x, y, z, data);
                return new Object[] {"queued"};
            }
            case "setTileData":
                return new Object[] {World1710.setTileData(i(args, 0), i(args, 1), i(args, 2), (String) args[3])};
            case "entities":
                return new Object[] {World1710.entities()};
            case "spawn":
                return new Object[] {World1710.spawn((String) args[0], d(args, 1), d(args, 2), d(args, 3), args.length > 4 ? (String) args[4] : "")};
            case "interact":
                return new Object[] {World1710.interact(i(args, 0))};
            case "ghostsLater":
                return new Object[] {World1710.ghostsLater(String.valueOf(args[0]))};
            case "ghosts":
                return new Object[] {World1710.ghosts(String.valueOf(args[0]))};
            case "place":
                return new Object[] {World1710.place(i(args, 0), d(args, 1), d(args, 2), d(args, 3))};
            case "leash":
                return new Object[] {World1710.leash(i(args, 0), String.valueOf(args[1]))};
            case "name":
                return new Object[] {World1710.name(i(args, 0), String.valueOf(args[1]))};
            case "riding":
                return new Object[] {World1710.riding()};
            case "unride":
                return new Object[] {World1710.unride()};
            case "ride":
                return new Object[] {World1710.ride(i(args, 0))};
            case "steer":
                return new Object[] {World1710.steer(d(args, 0), d(args, 1), (float) d(args, 2), (float) d(args, 3), d(args, 4))};
            case "hurt":
                return new Object[] {World1710.hurt(i(args, 0), d(args, 1), i(args, 2) != 0, i(args, 3) != 0)};
            case "attack":
                return new Object[] {World1710.attack(i(args, 0))};
            case "break":
            case "breakBlock":
                return new Object[] {World1710.breakBlock(i(args, 0), i(args, 1), i(args, 2))};
            case "blockDrops":
                return new Object[] {World1710.blockDrops(i(args, 0), i(args, 1), i(args, 2), String.valueOf(args[3]), i(args, 4))};
            default:
                throw new IllegalArgumentException("no " + method + " in the 1.7.10 runtime yet");
        }
    }

    private static int i(Object[] args, int at) {
        return ((Number) args[at]).intValue();
    }

    private static double d(Object[] args, int at) {
        return ((Number) args[at]).doubleValue();
    }

    private static ClassLoader loader() {
        return Runtime1710.class.getClassLoader();
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, true, loader());
    }

    /**
     * Waits until FML's loader reached AVAILABLE (every mod's post-init done). The conversation
     * starts in the coremod's constructor, before FML has made its Loader: asking for it then
     * would make it too early (without the game's versions) and break FML, so this first waits
     * until FML has loaded the class and set its instance, touching neither.
     */
    private static void waitLoaded() throws Exception {
        long until = System.currentTimeMillis() + LOAD_WAIT_MS;
        Method findLoaded = ClassLoader.class.getDeclaredMethod("findLoadedClass", String.class);
        findLoaded.setAccessible(true);
        Class<?> loaderClass;
        while ((loaderClass = (Class<?>) findLoaded.invoke(loader(), "cpw.mods.fml.common.Loader")) == null) {
            if (System.currentTimeMillis() > until) throw new IllegalStateException("FML never made its loader");
            Thread.sleep(100);
        }
        Field made = field(loaderClass, "instance");
        while (made.get(null) == null) {
            if (System.currentTimeMillis() > until) throw new IllegalStateException("FML never made its loader");
            Thread.sleep(100);
        }
        Class<?> stateClass = type("cpw.mods.fml.common.LoaderState");
        Object available = enumConstant(stateClass, "AVAILABLE");
        Object instance = made.get(null);
        Method reached = loaderClass.getMethod("hasReachedState", stateClass);
        while (!(Boolean) reached.invoke(instance, available)) {
            if (System.currentTimeMillis() > until) throw new IllegalStateException("the mods didn't finish loading");
            Thread.sleep(100);
        }
    }

    private static Object enumConstant(Class<?> type, String name) {
        for (Object c : type.getEnumConstants()) {
            if (((Enum<?>) c).name().equals(name)) return c;
        }
        throw new IllegalArgumentException(type + " has no " + name);
    }

    static String report() throws Exception {
        StringBuilder out = new StringBuilder("{\"loader\":\"forge-1.7.10\"");
        out.append(",\"mods\":{");
        Object loaderInstance = type("cpw.mods.fml.common.Loader").getMethod("instance").invoke(null);
        List<?> mods = (List<?>) loaderInstance.getClass().getMethod("getActiveModList").invoke(loaderInstance);
        boolean first = true;
        for (Object mod : mods) {
            if (!first) out.append(',');
            first = false;
            Class<?> c = type("cpw.mods.fml.common.ModContainer");
            out.append(quote((String) c.getMethod("getModId").invoke(mod))).append(":{\"version\":")
                    .append(quote(String.valueOf(c.getMethod("getVersion").invoke(mod))))
                    .append(",\"name\":").append(quote(String.valueOf(c.getMethod("getName").invoke(mod)))).append('}');
        }
        out.append('}');
        out.append(",\"blocks\":").append(registry("getBlockRegistry"));
        out.append(",\"items\":").append(registry("getItemRegistry"));
        out.append(",\"biomes\":").append(biomes());
        out.append(",\"entities\":").append(entities());
        return out.append('}').toString();
    }

    /** A registry of GameData's: [[id, "modid:name"], ...]. */
    private static String registry(String getter) throws Exception {
        Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod(getter).invoke(null);
        Iterable<?> all = (Iterable<?>) registry.getClass().getMethod("typeSafeIterable").invoke(registry);
        Method getId = null, nameOf = null;
        for (Method m : registry.getClass().getMethods()) {
            if (m.getName().equals("getId") && m.getParameterTypes().length == 1
                    && m.getParameterTypes()[0] == Object.class) getId = m;
            // RegistryNamespaced.getNameForObject.
            if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) nameOf = m;
        }
        StringBuilder out = new StringBuilder("[");
        boolean first = true;
        for (Object entry : all) {
            Object name = nameOf == null ? null : nameOf.invoke(registry, entry);
            int id = getId == null ? -1 : (Integer) getId.invoke(registry, entry);
            if (!first) out.append(',');
            first = false;
            out.append('[').append(id).append(',').append(quote(String.valueOf(name))).append(']');
        }
        return out.append(']').toString();
    }

    /** BiomeGenBase.biomeList: [[id, "name"], ...]. */
    private static String biomes() throws Exception {
        Class<?> biome = type("net.minecraft.world.biome.BiomeGenBase");
        Object[] list = (Object[]) field(biome, "field_76773_a").get(null);
        Field name = field(biome, "field_76791_y"), id = field(biome, "field_76756_M");
        StringBuilder out = new StringBuilder("[");
        boolean first = true;
        for (Object b : list) {
            if (b == null) continue;
            if (!first) out.append(',');
            first = false;
            out.append('[').append(id.getInt(b)).append(',').append(quote(String.valueOf(name.get(b)))).append(']');
        }
        return out.append(']').toString();
    }

    /** EntityList.stringToClassMapping: ["name", ...]. */
    private static String entities() throws Exception {
        Map<?, ?> byName = (Map<?, ?>) field(type("net.minecraft.entity.EntityList"), "field_75625_b").get(null);
        List<String> names = new ArrayList<>();
        for (Object k : byName.keySet()) names.add(String.valueOf(k));
        names.sort(null);
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) out.append(',');
            out.append(quote(names.get(i)));
        }
        return out.append(']').toString();
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    static String quote(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }
}
