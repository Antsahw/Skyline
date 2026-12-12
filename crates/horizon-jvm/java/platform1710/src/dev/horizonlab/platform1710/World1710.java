package dev.horizonlab.platform1710;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * The world the 1.7.10 mods' code runs in (docs/java-bridge-1710.md, phase 3): the game's own
 * integrated server, started without a connected client on a flat world, so every mod sees what
 * it sees in a game: the server instance, FML's server events, tick events, a {@code WorldServer}
 * with real chunks and tile entities. The caller's operations run on the server thread, between
 * its ticks (the queue is drained at the start of each); what the mods' code changed is gathered
 * at the end of each tick and handed over by {@link #tick}. The game's members are SRG names,
 * reached by reflection (no Minecraft class is on the compile path); FML's own are not obfuscated.
 */
final class World1710 {
    private World1710() {}

    private static Object server;
    private static Object world;
    private static Object player;
    private static String playerError;
    private static volatile int serverTicks;
    private static final ConcurrentLinkedQueue<FutureTask<Object>> QUEUE = new ConcurrentLinkedQueue<>();
    private static final List<int[]> DIRTY = new ArrayList<>();
    private static final StringBuilder READY = new StringBuilder();
    /** What each position held when the caller last heard of it ("name|meta"; air when never). */
    private static final Map<String, String> LAST = new HashMap<>();
    private static Method getBlock, getMeta, setBlock, getTile, blockByName, nameOf;
    private static Object blockRegistry;

    static Class<?> type(String name) throws ClassNotFoundException {
        return Content1710.type(name);
    }

    /** The server thread's hooks: the queue before a tick, what changed after. */
    public static final class Ticks {
        @SubscribeEvent
        public void tick(TickEvent.ServerTickEvent event) {
            if (event.phase == TickEvent.Phase.START) {
                serverTicks++;
                for (FutureTask<Object> task; (task = QUEUE.poll()) != null; ) task.run();
            } else if (world != null) {
                try {
                    gather();
                } catch (Throwable t) {
                    System.err.println("[horizon] changes were not gathered: " + t);
                }
            }
        }
    }

    /** Makes `next` the player the actions are made by (server thread only); the one it replaces. */
    static Object takePlayer(Object next) {
        Object was = player;
        player = next;
        return was;
    }

    static Object worldObject() {
        return world;
    }

    static Object blockAt(int x, int y, int z) throws Exception {
        return getBlock.invoke(world, x, y, z);
    }

    static Object serverObject() {
        return server;
    }

    static synchronized void init() throws Exception {
        if (server != null) return;
        Class<?> minecraft = type("net.minecraft.client.Minecraft");
        Class<?> integrated = type("net.minecraft.server.integrated.IntegratedServer");
        Class<?> settings = type("net.minecraft.world.WorldSettings");
        Class<?> gameType = type("net.minecraft.world.WorldSettings$GameType");
        Class<?> worldType = type("net.minecraft.world.WorldType");
        Object flat = null;
        for (Field f : worldType.getDeclaredFields()) {
            if (f.getType() == worldType.arrayType() && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                for (Object t : (Object[]) f.get(null)) {
                    if (t != null && "flat".equalsIgnoreCase(String.valueOf(Content1710.call(Content1710.named(worldType, "func_77127_a"), t)))) flat = t;
                }
            }
        }
        Constructor<?> s = settings.getDeclaredConstructor(long.class, gameType, boolean.class, boolean.class, worldType);
        s.setAccessible(true);
        Object made = s.newInstance(0L, gameType.getEnumConstants()[1], false, false, flat);
        Object game = Content1710.named(minecraft, "func_71410_x").invoke(null);
        // The client finishes starting (its in-game GUI exists) before a server is run beside it:
        // mods reach for it when a server starts.
        Field gui = minecraft.getDeclaredField("field_71456_v");
        gui.setAccessible(true);
        long ready = System.currentTimeMillis() + 120_000;
        while (gui.get(game) == null) {
            if (System.currentTimeMillis() > ready) throw new IllegalStateException("the client did not finish starting");
            Thread.sleep(100);
        }
        Constructor<?> c = integrated.getDeclaredConstructor(minecraft, String.class, String.class, settings);
        c.setAccessible(true);
        Object made1 = c.newInstance(game, "horizon", "horizon", made);
        // FML asks the client for the server it plays: this one.
        Field held = minecraft.getDeclaredField("field_71437_Z");
        held.setAccessible(true);
        held.set(game, made1);
        Object common = type("cpw.mods.fml.common.FMLCommonHandler").getMethod("instance").invoke(null);
        Object bus = common.getClass().getMethod("bus").invoke(common);
        for (Method m : bus.getClass().getMethods()) {
            if (m.getName().equals("register") && m.getParameterTypes().length == 1) m.invoke(bus, new Ticks());
        }
        Thread thread = new Thread((Runnable) made1, "Server thread");
        thread.start();
        long until = System.currentTimeMillis() + 120_000;
        while (serverTicks < 2) {
            if (!thread.isAlive()) throw new IllegalStateException("the server thread ended");
            if (System.currentTimeMillis() > until) throw new IllegalStateException("the server did not start");
            Thread.sleep(50);
        }
        server = made1;
        Class<?> minecraftServer = type("net.minecraft.server.MinecraftServer");
        world = Content1710.named(minecraftServer, "func_71218_a", int.class).invoke(server, 0);
        Class<?> block = type("net.minecraft.block.Block");
        Class<?> w = type("net.minecraft.world.World");
        getBlock = Content1710.named(w, "func_147439_a", int.class, int.class, int.class);
        getMeta = Content1710.named(w, "func_72805_g", int.class, int.class, int.class);
        setBlock = Content1710.named(w, "func_147465_d", int.class, int.class, int.class, block, int.class, int.class);
        getTile = Content1710.named(w, "func_147438_o", int.class, int.class, int.class);
        blockByName = Content1710.named(block, "func_149684_b", String.class);
        Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getBlockRegistry").invoke(null);
        blockRegistry = registry;
        for (Method m : registry.getClass().getMethods()) {
            if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) nameOf = m;
        }
        // The player the clicks are made by: a real server-side player with a connection that goes
        // nowhere (Forge's FakePlayer does not open screens).
        try { onServer(() -> {
            Class<?> profile = Class.forName("com.mojang.authlib.GameProfile", true, w.getClassLoader());
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Class<?> serverWorld = type("net.minecraft.world.WorldServer");
            Class<?> manager = type("net.minecraft.item.ItemStack").getClassLoader() == null ? null : type("net.minecraft.server.management.ItemInWorldManager");
            Class<?> playerClass = type("net.minecraft.entity.player.EntityPlayerMP");
            Constructor<?> mc = manager.getDeclaredConstructor(w);
            mc.setAccessible(true);
            Constructor<?> pc = playerClass.getDeclaredConstructor(serverClass, serverWorld, profile, manager);
            pc.setAccessible(true);
            Object gameProfile = profile.getConstructor(java.util.UUID.class, String.class)
                    .newInstance(java.util.UUID.nameUUIDFromBytes("horizon".getBytes()), "Horizon");
            player = pc.newInstance(server, world, gameProfile, mc.newInstance(world));
            Class<?> network = type("net.minecraft.network.NetworkManager");
            Constructor<?> nc = network.getDeclaredConstructor(boolean.class);
            nc.setAccessible(true);
            Class<?> handler = type("net.minecraft.network.NetHandlerPlayServer");
            Constructor<?> hc = handler.getDeclaredConstructor(serverClass, network, playerClass);
            hc.setAccessible(true);
            Object connection = nc.newInstance(false);
            // A channel that goes nowhere, with FML's dispatcher on it: what FML asks of a player's connection.
            io.netty.channel.embedded.EmbeddedChannel channel = new io.netty.channel.embedded.EmbeddedChannel(new io.netty.channel.ChannelDuplexHandler());
            Field channelField = network.getDeclaredField("field_150746_k");
            channelField.setAccessible(true);
            channelField.set(connection, channel);
            outbound = channel;
            listen();
            Class<?> dispatcher = type("cpw.mods.fml.common.network.handshake.NetworkDispatcher");
            Constructor<?> dc = dispatcher.getDeclaredConstructor(network);
            dc.setAccessible(true);
            Field key = dispatcher.getDeclaredField("FML_DISPATCHER");
            @SuppressWarnings("unchecked")
            io.netty.util.AttributeKey<Object> attribute = (io.netty.util.AttributeKey<Object>) key.get(null);
            channel.attr(attribute).set(dc.newInstance(connection));
            Object handlerInstance = hc.newInstance(server, connection, player);
            Field playerHandler = playerClass.getDeclaredField("field_71135_a");
            playerHandler.setAccessible(true);
            if (playerHandler.get(player) == null) playerHandler.set(player, handlerInstance);
            return null;
        }); } catch (Throwable t) { playerError = String.valueOf(t) + " / " + t.getCause(); System.err.println("[horizon] player: " + playerError); }
        // Which blocks changed: IWorldAccess's block-update method (three ints).
        Class<?> access = type("net.minecraft.world.IWorldAccess");
        Object listener = Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access},
                (InvocationHandler) (proxy, method, args) -> {
                    Class<?>[] types = method.getParameterTypes();
                    boolean ints = types.length == 3;
                    for (Class<?> t : types) ints &= t == int.class;
                    if (ints && method.getName().startsWith("func_1475") && args != null) {
                        synchronized (DIRTY) {
                            DIRTY.add(new int[] {(Integer) args[0], (Integer) args[1], (Integer) args[2]});
                        }
                    }
                    return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                });
        onServer(() -> Content1710.named(w, "func_72954_a", access).invoke(world, listener));
    }

    /** Runs `job` on the server thread (before its next tick) and waits for it; its answer. */
    static Object onServer(Callable<Object> job) throws Exception {
        FutureTask<Object> task = new FutureTask<>(job);
        QUEUE.add(task);
        try {
            return task.get(20, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof java.lang.reflect.InvocationTargetException && cause.getCause() != null) cause = cause.getCause();
            StringBuilder where = new StringBuilder(String.valueOf(cause));
            StackTraceElement[] frames = cause.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, 8); i++) where.append("\n  at ").append(frames[i]);
            throw new RuntimeException(where.toString());
        }
    }

    /** Runs `job` on the server thread, not waited for. */
    static void later(Callable<Object> job) {
        QUEUE.add(new FutureTask<>(job));
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    private static String at(int x, int y, int z) throws Exception {
        Object block = getBlock.invoke(world, x, y, z);
        return nameOf.invoke(blockRegistry, block) + "|" + getMeta.invoke(world, x, y, z);
    }

    /** After a tick (on the server thread): what the marked positions hold now, when not as last told. */
    private static void gather() throws Exception {
        List<int[]> marked;
        synchronized (DIRTY) {
            if (DIRTY.isEmpty()) return;
            marked = new ArrayList<>(DIRTY);
            DIRTY.clear();
        }
        Set<String> done = new HashSet<>();
        synchronized (READY) {
            for (int[] d : marked) {
                String k = key(d[0], d[1], d[2]);
                if (!done.add(k)) continue;
                String now = at(d[0], d[1], d[2]);
                if (now.equals(LAST.getOrDefault(k, "minecraft:air|0"))) continue;
                LAST.put(k, now);
                READY.append(k).append('=').append(now).append(';');
            }
        }
    }

    /** What the mods' code changed since the last call: "x,y,z=name|meta;...". */
    static String tick() {
        synchronized (READY) {
            String out = READY.toString();
            READY.setLength(0);
            return out;
        }
    }

    /** Puts `name` (registry name) with `meta` at the position, unless it is there; later, on the server thread. */
    static void set(int x, int y, int z, String name, int meta) throws Exception {
        init();
        later(() -> {
            Object block = blockByName.invoke(null, name);
            if (block == null) return null;
            String want = name + "|" + meta;
            if (!at(x, y, z).equals(want)) setBlock.invoke(world, x, y, z, block, meta, 3);
            LAST.put(key(x, y, z), at(x, y, z));
            return null;
        });
    }

    static String get(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> at(x, y, z));
    }

    /** The tile entity's class at the position, or "". */
    static String tile(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Object t = getTile.invoke(world, x, y, z);
            return t == null ? "" : t.getClass().getName();
        });
    }

    /** A right click on the block, by the fake player; whether the block used it. */
    static String use(int x, int y, int z, int side) throws Exception {
        init();
        return (String) onServer(() -> {
            Object block = getBlock.invoke(world, x, y, z);
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Field ph = player.getClass().getDeclaredField("field_71135_a");
            ph.setAccessible(true);
            if (ph.get(player) == null) throw new IllegalStateException("player setup: " + playerError + " handler null for " + player.getClass() + " " + System.identityHashCode(player));
            Method activated = Content1710.named(block.getClass(), "func_149727_a", w, int.class, int.class, int.class,
                    entityPlayer, int.class, float.class, float.class, float.class);
            return String.valueOf(activated.invoke(block, world, x, y, z, player, side, 0.5f, 0.5f, 0.5f));
        });
    }

    /**
     * The fake player uses `count` of `item`/`meta` on the block face (`ItemStack.tryPlaceItemIntoWorld`:
     * placing, tools, buckets); the stack's count after, or "false" when nothing happened.
     */
    static String useItem(int x, int y, int z, int side, String item, int meta, int count) throws Exception {
        return useItem(x, y, z, side, item, meta, count, 0.5f, 0.5f, 0.5f, Float.NaN, Float.NaN);
    }

    /**
     * The player uses an item on a block face; (hx, hy, hz) is the click's place on the face (0..1), and a yaw and
     * pitch that are not NaN are the way the player looks (stairs, logs and doors are placed by them).
     */
    static String useItem(int x, int y, int z, int side, String item, int meta, int count, float hx, float hy, float hz, float yaw, float pitch)
            throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Object it = Content1710.named(registry.getClass(), "func_82594_a", String.class).invoke(registry, item);
            if (it == null) return "false";
            Object held = stack.getConstructor(itemType, int.class, int.class).newInstance(it, count, meta);
            if (!Float.isNaN(yaw)) {
                for (String f : new String[] {"field_70177_z", "field_70759_ap", "field_70126_B", "field_70758_at"}) {
                    Field fld = null;
                    for (Class<?> c = player.getClass(); c != null && fld == null; c = c.getSuperclass()) {
                        try { fld = c.getDeclaredField(f); } catch (NoSuchFieldException e) { /* the superclass */ }
                    }
                    if (fld != null) { fld.setAccessible(true); fld.setFloat(player, yaw); }
                }
                for (String f : new String[] {"field_70125_A", "field_70127_C"}) {
                    Field fld = null;
                    for (Class<?> c = player.getClass(); c != null && fld == null; c = c.getSuperclass()) {
                        try { fld = c.getDeclaredField(f); } catch (NoSuchFieldException e) { /* the superclass */ }
                    }
                    if (fld != null) { fld.setAccessible(true); fld.setFloat(player, pitch); }
                }
            }
            Method use = Content1710.named(stack, "func_77943_a", entityPlayer, w, int.class, int.class, int.class, int.class, float.class, float.class, float.class);
            Object done = use.invoke(held, player, world, x, y, z, side, hx, hy, hz);
            return Boolean.TRUE.equals(done) ? String.valueOf(Content1710.field(held, "field_77994_a")) : "false";
        });
    }

    /** The creative-tab variants of an item: "meta:display name;..." (`Item.getSubItems`). */
    static String subItems(String item) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Class<?> tabs = type("net.minecraft.creativetab.CreativeTabs");
            Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Object it = Content1710.named(registry.getClass(), "func_82594_a", String.class).invoke(registry, item);
            if (it == null) return "";
            Method sub = Content1710.named(itemType, "func_150895_a", itemType, tabs, List.class);
            List<Object> list = new java.util.ArrayList<>();
            sub.invoke(it, it, null, list);
            StringBuilder out = new StringBuilder();
            for (Object s : list) {
                out.append(Content1710.call(Content1710.named(stack, "func_77960_j"), s)).append(':')
                        .append(Content1710.call(Content1710.named(stack, "func_82833_r"), s)).append(';');
                if (out.length() > 4000) break;
            }
            return out.toString();
        });
    }

    /** What breaking the block gives: "name,meta,count;..."; the block is removed. */
    static String breakBlock(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Object block = getBlock.invoke(world, x, y, z);
            int meta = (Integer) getMeta.invoke(world, x, y, z);
            Class<?> w = type("net.minecraft.world.World");
            StringBuilder out = new StringBuilder();
            Method drops = Content1710.named(block.getClass(), "getDrops", w, int.class, int.class, int.class, int.class, int.class);
            List<?> list = drops == null ? List.of() : (List<?>) drops.invoke(block, world, x, y, z, meta, 0);
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> item = type("net.minecraft.item.Item");
            Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method itemName = null;
            for (Method m : items.getClass().getMethods()) {
                if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) itemName = m;
            }
            for (Object s : list) {
                Object it = Content1710.call(Content1710.bySignature(stack, item), s);
                Object damage = Content1710.call(Content1710.named(stack, "func_77960_j"), s);
                out.append(itemName.invoke(items, it)).append(',').append(damage).append(',')
                        .append(Content1710.field(s, "field_77994_a")).append(';');
            }
            Object air = blockByName.invoke(null, "minecraft:air");
            setBlock.invoke(world, x, y, z, air, 0, 3);
            return out.toString();
        });
    }

    // ---- Containers: what a block's right click opens, as slots (phase 5, without pixels first).

    private static Object container() throws Exception {
        Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
        Object open = Content1710.field(player, "field_71070_bA");
        Object own = Content1710.field(player, "field_71069_bz");
        return open == own ? null : open;
    }

    private static String stackJson(Object s) throws Exception {
        if (s == null) return "null";
        Class<?> stack = type("net.minecraft.item.ItemStack");
        Class<?> item = type("net.minecraft.item.Item");
        Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
        Method itemName = null;
        for (Method m : items.getClass().getMethods()) {
            if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) itemName = m;
        }
        Object it = Content1710.call(Content1710.bySignature(stack, item), s);
        Object damage = Content1710.call(Content1710.named(stack, "func_77960_j"), s);
        return "[" + Runtime1710.quote(String.valueOf(itemName.invoke(items, it))) + "," + damage + ","
                + Content1710.field(s, "field_77994_a") + "]";
    }

    /**
     * The container the fake player has open, as JSON: its class, window id, and per slot
     * [x, y, stack]; "null" when none is open.
     */
    static String openContainer() throws Exception {
        init();
        return (String) onServer(() -> {
            Object c = container();
            if (c == null) return "null";
            List<?> slots = (List<?>) Content1710.field(c, "field_75151_b");
            Class<?> slotType = type("net.minecraft.inventory.Slot");
            Method getStack = Content1710.named(slotType, "func_75211_c");
            StringBuilder out = new StringBuilder("{\"class\":").append(Runtime1710.quote(c.getClass().getName()))
                    .append(",\"window\":").append(Content1710.field(c, "field_75152_c")).append(",\"slots\":[");
            for (int i = 0; i < slots.size(); i++) {
                Object slot = slots.get(i);
                out.append(i > 0 ? "," : "").append('[').append(Content1710.field(slot, "field_75223_e")).append(',')
                        .append(Content1710.field(slot, "field_75221_f")).append(',').append(stackJson(getStack.invoke(slot))).append(']');
            }
            Object held = Content1710.field(Content1710.field(player, "field_71071_by"), "field_70457_g");
            return out.append("],\"cursor\":").append(stackJson(held)).append('}').toString();
        });
    }

    /** `Container.slotClick(slot, button, mode)` by the fake player; then the container as [openContainer]. */
    static String clickSlot(int slot, int button, int mode) throws Exception {
        init();
        onServer(() -> {
            Object c = container();
            if (c == null) return null;
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Method click = Content1710.named(c.getClass(), "func_75144_a", int.class, int.class, int.class, entityPlayer);
            click.invoke(c, slot, button, mode, player);
            return null;
        });
        return openContainer();
    }

    /** Puts a stack in the fake player's inventory (the slots of an open container show it). */
    static String give(String item, int meta, int count) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Object it = Content1710.named(registry.getClass(), "func_82594_a", String.class).invoke(registry, item);
            if (it == null) return "false";
            Object held = stack.getConstructor(itemType, int.class, int.class).newInstance(it, count, meta);
            Object inventory = Content1710.field(player, "field_71071_by");
            return String.valueOf(Content1710.named(inventory.getClass(), "func_70441_a", stack).invoke(inventory, held));
        });
    }

    /**
     * Runs the mods' world generators (`GameRegistry.generateWorld`) for chunk (cx, cz), as the game
     * does as it populates it, and returns the mods' blocks that are now in the 2x2 chunks it touches:
     * "x,y,z=name|meta;...".
     */
    static String generate(int cx, int cz) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> w = type("net.minecraft.world.World");
            Class<?> provider = type("net.minecraft.world.chunk.IChunkProvider");
            Object chunks = Content1710.field(world, "field_73020_y");
            for (int dx = 0; dx <= 1; dx++) {
                for (int dz = 0; dz <= 1; dz++) {
                    Content1710.named(provider, "func_73158_c", int.class, int.class).invoke(chunks, cx + dx, cz + dz);
                }
            }
            // The runtime's world is flat: a stone base under the chunks, as the generators (ores) expect.
            Object stone = blockByName.invoke(null, "minecraft:stone");
            for (int x = cx * 16; x < cx * 16 + 32; x++) {
                for (int z = cz * 16; z < cz * 16 + 32; z++) {
                    for (int y = 3; y < 60; y++) {
                        if (getBlock.invoke(world, x, y, z) != stone) setBlock.invoke(world, x, y, z, stone, 0, 2);
                    }
                }
            }
            Class<?> registry = type("cpw.mods.fml.common.registry.GameRegistry");
            Method generate = registry.getMethod("generateWorld", int.class, int.class, w, provider, provider);
            // Generators skip flat worlds (Electrical Age's ores): they are run as the default type.
            Object info = Content1710.named(w, "func_72912_H").invoke(world);
            Field kind = info.getClass().getDeclaredField("field_76098_b");
            kind.setAccessible(true);
            Object flatKind = kind.get(info);
            kind.set(info, type("net.minecraft.world.WorldType").getField("field_77137_b").get(null));
            try {
                generate.invoke(null, cx, cz, world, chunks, chunks);
            } finally {
                kind.set(info, flatKind);
            }
            try {
                Field gens = registry.getDeclaredField("worldGenerators");
                gens.setAccessible(true);
                ;
            } catch (Throwable t) {
                System.err.println("[horizon] world generators unknown: " + t);
            }
            StringBuilder out = new StringBuilder();
            for (int x = cx * 16; x < cx * 16 + 32; x++) {
                for (int z = cz * 16; z < cz * 16 + 32; z++) {
                    for (int y = 0; y < 128; y++) {
                        Object block = getBlock.invoke(world, x, y, z);
                        String name = String.valueOf(nameOf.invoke(blockRegistry, block));
                        if (name.startsWith("minecraft:")) continue;
                        out.append(x).append(',').append(y).append(',').append(z).append('=').append(name).append('|')
                                .append(getMeta.invoke(world, x, y, z)).append(';');
                        if (out.length() > 200_000) return out.toString();
                    }
                }
            }
            return out.toString();
        });
    }

    /**
     * The player uses `count` of `item`/`meta` in the air (`Item.onItemRightClick`: bows, pouches,
     * buckets, books): the stack after as "name,meta,count", empty when it is used up.
     */
    static String rightClick(String item, int meta, int count) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Object it = Content1710.named(registry.getClass(), "func_82594_a", String.class).invoke(registry, item);
            if (it == null) return "false";
            Object held = stack.getConstructor(itemType, int.class, int.class).newInstance(it, count, meta);
            Object inventory = Content1710.field(player, "field_71071_by");
            Content1710.named(inventory.getClass(), "func_70299_a", int.class, stack).invoke(inventory, 0, held);
            Field current = inventory.getClass().getDeclaredField("field_70461_c");
            current.setAccessible(true);
            current.set(inventory, 0);
            Object after = Content1710.named(itemType, "func_77659_a", stack, w, entityPlayer).invoke(it, held, world, player);
            Content1710.named(inventory.getClass(), "func_70299_a", int.class, stack).invoke(inventory, 0, null);
            if (after == null || (Integer) Content1710.field(after, "field_77994_a") <= 0) return "";
            Object back = Content1710.call(Content1710.bySignature(stack, itemType), after);
            Method itemName = null;
            for (Method m : registry.getClass().getMethods()) {
                if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) itemName = m;
            }
            return itemName.invoke(registry, back) + "," + Content1710.call(Content1710.named(stack, "func_77960_j"), after) + ","
                    + Content1710.field(after, "field_77994_a");
        });
    }

    private static String tileHex(Object t) throws Exception {
        Class<?> nbt = type("net.minecraft.nbt.NBTTagCompound");
        Object tag = nbt.getConstructor().newInstance();
        Content1710.named(type("net.minecraft.tileentity.TileEntity"), "func_145841_b", nbt).invoke(t, tag);
        byte[] bytes = (byte[]) Content1710.named(type("net.minecraft.nbt.CompressedStreamTools"), "func_74798_a", nbt).invoke(null, tag);
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return hex.toString();
    }

    /** The tile entity at a position as NBT (gzip) in hex, or "" when there is none or it saves nothing. */
    static String tileData(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Object t = getTile.invoke(world, x, y, z);
            return t == null ? "" : tileHex(t);
        });
    }

    /** Every loaded tile entity of the world: `x,y,z=hex;`. */
    static String tiles() throws Exception {
        init();
        return (String) onServer(() -> {
            List<?> all = (List<?>) Content1710.field(world, "field_147482_g");
            StringBuilder out = new StringBuilder();
            for (Object t : new ArrayList<>(all)) {
                Object x = Content1710.field(t, "field_145851_c"), y = Content1710.field(t, "field_145848_d"), z = Content1710.field(t, "field_145849_e");
                if (x == null || y == null || z == null) continue;
                try {
                    out.append(x).append(',').append(y).append(',').append(z).append('=').append(tileHex(t)).append(';');
                } catch (Throwable e) {
                    // a tile that does not save
                }
            }
            return out.toString();
        });
    }

    /** Gives the tile entity at a position the data `tileData` returned (after its block is set). */
    static String setTileData(int x, int y, int z, String hex) throws Exception {
        init();
        return (String) onServer(() -> {
            Object t = getTile.invoke(world, x, y, z);
            if (t == null) return "false";
            byte[] bytes = new byte[hex.length() / 2];
            for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            Class<?> nbt = type("net.minecraft.nbt.NBTTagCompound");
            Object tag = null;
            for (Method m : type("net.minecraft.nbt.CompressedStreamTools").getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers()) || m.getReturnType() != nbt || m.getParameterCount() == 0
                        || m.getParameterTypes()[0] != byte[].class) continue;
                m.setAccessible(true);
                if (m.getParameterCount() == 1) {
                    tag = m.invoke(null, (Object) bytes);
                } else if (m.getParameterCount() == 2) {
                    // 1.7.10: decompress(byte[], NBTSizeTracker); the tracker of no limit.
                    Class<?> tracker = m.getParameterTypes()[1];
                    Object unlimited = tracker.getConstructor(long.class).newInstance(Long.MAX_VALUE);
                    tag = m.invoke(null, bytes, unlimited);
                }
            }
            if (tag == null) return "false";
            // The position the tile was saved at is the one it is now at: its x, y, z keys are the ones it holds.
            for (String key : new String[] {"x", "y", "z"}) {
                Content1710.named(nbt, "func_74768_a", String.class, int.class).invoke(tag, key, key.equals("x") ? x : key.equals("y") ? y : z);
            }
            Content1710.named(type("net.minecraft.tileentity.TileEntity"), "func_145839_a", nbt).invoke(t, tag);
            return "true";
        });
    }

    /**
     * The living entities of the world except the player, as `id,name,x,y,z,yaw,pitch,health,width,height;`
     * (name is FML's entity name: `LOTR.Hobbit`, `Zombie`).
     */
    static String entities() throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> living = type("net.minecraft.entity.EntityLivingBase");
            Class<?> entity = type("net.minecraft.entity.Entity");
            Class<?> players = type("net.minecraft.entity.player.EntityPlayer");
            Method nameOf = Content1710.named(type("net.minecraft.entity.EntityList"), "func_75621_b", entity);
            Method health = Content1710.named(living, "func_110143_aJ");
            List<?> all = (List<?>) Content1710.field(world, "field_72996_f");
            StringBuilder out = new StringBuilder();
            for (Object e : new ArrayList<>(all)) {
                if (!living.isInstance(e) || players.isInstance(e)) continue;
                if (Boolean.TRUE.equals(Content1710.field(e, "field_70128_L"))) continue;
                Object name = nameOf == null ? null : nameOf.invoke(null, e);
                if (name == null) continue;
                out.append(Content1710.field(e, "field_145783_c")).append(',').append(name);
                for (String f : new String[] {"field_70165_t", "field_70163_u", "field_70161_v", "field_70177_z", "field_70125_A"}) {
                    out.append(',').append(String.format(java.util.Locale.ROOT, "%.3f", ((Number) Content1710.field(e, f)).doubleValue()));
                }
                out.append(',').append(String.format(java.util.Locale.ROOT, "%.1f", ((Number) health.invoke(e)).doubleValue()));
                for (String f : new String[] {"field_70130_N", "field_70131_O"}) {
                    Object v = Content1710.field(e, f);
                    out.append(',').append(String.format(java.util.Locale.ROOT, "%.2f", v == null ? 0.6 : ((Number) v).doubleValue()));
                }
                out.append(';');
            }
            return out.toString();
        });
    }


    /**
     * The model a mob's renderer draws, as a static mesh in its default pose: `texture|x,y,z,u,v,nx,ny,nz;...` (four
     * vertices a quad, in render space: facing south, 1 unit a block, feet at 0; the caller turns it by 180 - yaw). Empty when
     * the renderer is not a living one or its model has no boxes.
     */
    static String model(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object manager;
            Class<?> managerType = type("net.minecraft.client.renderer.entity.RenderManager");
            java.lang.reflect.Field instance = managerType.getDeclaredField("field_78727_a");
            instance.setAccessible(true);
            manager = instance.get(null);
            if (manager == null) return "";
            Class<?> render = type("net.minecraft.client.renderer.entity.Render");
            Method find = Content1710.bySignature(managerType, render, entity);
            Object target = null;
            for (Object e : new ArrayList<>((List<?>) Content1710.field(world, "field_72996_f"))) {
                if (((Number) Content1710.field(e, "field_145783_c")).intValue() == id) target = e;
            }
            if (target == null || find == null) return "";
            Object renderer = find.invoke(manager, target);
            Class<?> living = type("net.minecraft.client.renderer.entity.RendererLivingEntity");
            if (renderer == null || !living.isInstance(renderer)) return "";
            Object base = Content1710.field(renderer, "field_77045_g");
            if (base == null) return "";
            Method textureOf = Content1710.named(renderer.getClass(), "func_110775_a", entity);
            Object location = textureOf == null ? null : textureOf.invoke(renderer, target);
            if (location == null) return "";
            String texture = Content1710.field(location, "field_110626_a") + ":" + Content1710.field(location, "field_110625_b");
            List<?> all = (List<?>) Content1710.field(base, "field_78092_r");
            java.util.Set<Object> children = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Object part : all) {
                List<?> kids = (List<?>) Content1710.field(part, "field_78805_m");
                if (kids != null) children.addAll(kids);
            }
            StringBuilder out = new StringBuilder(texture).append('|');
            double[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
            Class<?> baseType = type("net.minecraft.client.model.ModelBase");
            Method pose = Content1710.named(baseType, "func_78087_a", float.class, float.class, float.class, float.class, float.class, float.class, entity);
            Method living2 = Content1710.named(baseType, "func_78086_a", type("net.minecraft.entity.EntityLivingBase"), float.class, float.class, float.class);
            // Frame 0 at rest, then 8 of a walk's stride.
            for (int frame = 0; frame < 9; frame++) {
                float amount = frame == 0 ? 0f : 0.8f;
                float swing = frame == 0 ? 0f : (float) ((frame - 1) / 8.0 * 2 * Math.PI / 0.6662);
                try {
                    if (living2 != null) living2.invoke(base, target, swing, amount, 0f);
                    if (pose != null) pose.invoke(base, swing, amount, 0f, 0f, 0f, 0.0625f, target);
                } catch (Throwable t) {
                    // a model that does not pose: it stays as it is
                }
                if (frame > 0) out.append('#');
                for (Object part : all) {
                    if (!children.contains(part)) modelPart(part, identity, out);
                }
            }
            return out.toString();
        });
    }

    private static double f(Object on, String field) {
        Object v = Content1710.field(on, field);
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0;
    }

    /** Row-major 4x4 product a * b. */
    private static double[] mul(double[] a, double[] b) {
        double[] r = new double[16];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++) {
                double s = 0;
                for (int k = 0; k < 4; k++) s += a[i * 4 + k] * b[k * 4 + j];
                r[i * 4 + j] = s;
            }
        return r;
    }

    private static double[] translation(double x, double y, double z) {
        return new double[] {1, 0, 0, x, 0, 1, 0, y, 0, 0, 1, z, 0, 0, 0, 1};
    }

    private static double[] rotation(char axis, double a) {
        double c = Math.cos(a), s = Math.sin(a);
        switch (axis) {
            case 'x': return new double[] {1, 0, 0, 0, 0, c, -s, 0, 0, s, c, 0, 0, 0, 0, 1};
            case 'y': return new double[] {c, 0, s, 0, 0, 1, 0, 0, -s, 0, c, 0, 0, 0, 0, 1};
            default: return new double[] {c, -s, 0, 0, s, c, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        }
    }

    /** ModelRenderer.render at scale 1/16, into render space (scale(-1,-1,1), translate(0,-1.5078125,0)). */
    private static void modelPart(Object part, double[] parent, StringBuilder out) {
        if (Boolean.TRUE.equals(Content1710.field(part, "field_78807_k")) || Boolean.FALSE.equals(Content1710.field(part, "field_78806_j"))) return;
        double u = 0.0625;
        double[] m = mul(parent, translation(f(part, "field_82906_o") * u, f(part, "field_82908_p") * u, f(part, "field_82907_q") * u));
        m = mul(m, translation(f(part, "field_78800_c") * u, f(part, "field_78797_d") * u, f(part, "field_78798_e") * u));
        m = mul(m, rotation('z', f(part, "field_78808_h")));
        m = mul(m, rotation('y', f(part, "field_78796_g")));
        m = mul(m, rotation('x', f(part, "field_78795_f")));
        List<?> cubes = (List<?>) Content1710.field(part, "field_78804_l");
        if (cubes != null) {
            for (Object box : cubes) {
                Object[] quads = (Object[]) Content1710.field(box, "field_78254_i");
                if (quads == null) continue;
                for (Object quad : quads) {
                    Object[] vertices = (Object[]) Content1710.field(quad, "field_78239_a");
                    if (vertices == null || vertices.length != 4) continue;
                    double[][] p = new double[4][];
                    double[][] uv = new double[4][];
                    for (int i = 0; i < 4; i++) {
                        Object at = Content1710.field(vertices[i], "field_78243_a");
                        double x = f(at, "field_72450_a") * u, y = f(at, "field_72448_b") * u, z = f(at, "field_72449_c") * u;
                        double mx = m[0] * x + m[1] * y + m[2] * z + m[3];
                        double my = m[4] * x + m[5] * y + m[6] * z + m[7];
                        double mz = m[8] * x + m[9] * y + m[10] * z + m[11];
                        p[i] = new double[] {-mx, 1.5078125 - my, mz};
                        uv[i] = new double[] {f(vertices[i], "field_78241_b"), f(vertices[i], "field_78242_c")};
                    }
                    double ax = p[1][0] - p[0][0], ay = p[1][1] - p[0][1], az = p[1][2] - p[0][2];
                    double bx = p[2][0] - p[0][0], by = p[2][1] - p[0][1], bz = p[2][2] - p[0][2];
                    double nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
                    double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
                    if (len > 0) { nx /= len; ny /= len; nz /= len; }
                    // Both faces: the model's culling is not known here.
                    for (int side = 0; side < 2; side++) {
                        for (int k = 0; k < 4; k++) {
                            int i = side == 0 ? k : 3 - k;
                            double sg = side == 0 ? 1 : -1;
                            out.append(String.format(java.util.Locale.ROOT, "%.4f,%.4f,%.4f,%.5f,%.5f,%.3f,%.3f,%.3f;",
                                    p[i][0], p[i][1], p[i][2], uv[i][0], uv[i][1], nx * sg, ny * sg, nz * sg));
                        }
                    }
                }
            }
        }
        List<?> kids = (List<?>) Content1710.field(part, "field_78805_m");
        if (kids != null) for (Object kid : kids) modelPart(kid, m, out);
    }

    /** A texture from the mods' jars as `width,height,base64 of RGBA`, empty when there is none. */
    static String texture(String domain, String path) throws Exception {
        init();
        try (java.io.InputStream in = Runtime1710.class.getClassLoader().getResourceAsStream("assets/" + domain + "/" + path)) {
            if (in == null) return "";
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(in);
            if (image == null) return "";
            int w = image.getWidth(), h = image.getHeight();
            byte[] rgba = new byte[w * h * 4];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    int argb = image.getRGB(x, y), o = (y * w + x) * 4;
                    rgba[o] = (byte) (argb >> 16);
                    rgba[o + 1] = (byte) (argb >> 8);
                    rgba[o + 2] = (byte) argb;
                    rgba[o + 3] = (byte) (argb >>> 24);
                }
            return w + "," + h + "," + java.util.Base64.getEncoder().encodeToString(rgba);
        }
    }

    /**
     * The items lying in the runtime's world (a killed mob's drops, what a machine threw out), `name,meta,count,x,y,z`
     * each, joined by `;`: they are taken out of the runtime, to be dropped in Horizon's world.
     */
    static String drops() throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> entityItem = type("net.minecraft.entity.item.EntityItem");
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> item = type("net.minecraft.item.Item");
            Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method itemName = null;
            for (Method m : items.getClass().getMethods()) {
                if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) itemName = m;
            }
            Method stackOf = Content1710.bySignature(entityItem, stack);
            java.lang.reflect.Field dead = type("net.minecraft.entity.Entity").getDeclaredField("field_70128_L");
            dead.setAccessible(true);
            List<?> all = (List<?>) Content1710.field(world, "field_72996_f");
            StringBuilder out = new StringBuilder();
            for (Object e : new ArrayList<>(all)) {
                if (!entityItem.isInstance(e) || Boolean.TRUE.equals(Content1710.field(e, "field_70128_L"))) continue;
                Object s = stackOf.invoke(e);
                if (s == null) continue;
                Object it = Content1710.call(Content1710.bySignature(stack, item), s);
                if (it == null) continue;
                out.append(itemName.invoke(items, it)).append(',')
                        .append(Content1710.call(Content1710.named(stack, "func_77960_j"), s)).append(',')
                        .append(Content1710.field(s, "field_77994_a"));
                for (String f : new String[] {"field_70165_t", "field_70163_u", "field_70161_v"}) {
                    out.append(',').append(String.format(java.util.Locale.ROOT, "%.3f", ((Number) Content1710.field(e, f)).doubleValue()));
                }
                out.append(';');
                dead.set(e, true);
            }
            return out.toString();
        });
    }

    /** Spawns the entity `name` at a position; its id, or "" when no mod knows the name. */
    static String spawn(String name, double x, double y, double z) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object e = Content1710.named(type("net.minecraft.entity.EntityList"), "func_75620_a", String.class, w).invoke(null, name, world);
            if (e == null) return "";
            Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                    .invoke(e, x, y, z, 0f, 0f);
            Content1710.named(w, "func_72838_d", entity).invoke(world, e);
            return String.valueOf(Content1710.field(e, "field_145783_c"));
        });
    }

    /** Takes entity `id` out of the runtime's world (a mob left far behind). */
    static String despawn(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(world, id);
            if (e == null) return "false";
            java.lang.reflect.Field dead = null;
            for (Class<?> k = e.getClass(); k != null && dead == null; k = k.getSuperclass()) {
                try { dead = k.getDeclaredField("field_70128_L"); } catch (NoSuchFieldException x) { }
            }
            dead.setAccessible(true);
            dead.set(e, true);
            return "true";
        });
    }

    /** The player right-clicks entity `id` (a trader, a pet): whether the mod used the click. */
    static String interact(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(world, id);
            if (e == null) return "false";
            return String.valueOf(Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_70998_m", entity).invoke(player, e));
        });
    }

    /** The player hits entity `id` (a mob's attack): its health after, or "" when there is none. */
    static String attack(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(world, id);
            if (e == null) return "";
            Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_71059_n", entity).invoke(player, e);
            Object h = Content1710.named(type("net.minecraft.entity.EntityLivingBase"), "func_110143_aJ").invoke(e);
            return String.valueOf(h);
        });
    }

    /**
     * The biomes of the 4x4 quart columns from quart (qx, qz) of dimension `dim`, `name|temperature|rainfall`
     * each, x outer and z inner, joined by `;`.
     */
    /** The runtime player's connection: what the mods send to the player (chat lines) is read from it. */
    static io.netty.channel.embedded.EmbeddedChannel outbound;

    /**
     * What the mods said to the player since the last call: the chat lines (`S02PacketChat`), one per line
     * (a probe's reading, a trader's words); every other packet is dropped.
     */
    /**
     * What a biome spawns at a block of dimension `dim`: `c|name|weight;m|name|weight`, c creatures (animals) and m monsters,
     * the names those `spawn` takes.
     */
    static String spawnable(int dim, int x, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            Method at = Content1710.named(type("net.minecraft.world.World"), "func_72807_a", int.class, int.class);
            Object biome = at.invoke(level, x, z);
            Class<?> kind = type("net.minecraft.entity.EnumCreatureType");
            Method list = Content1710.named(type("net.minecraft.world.biome.BiomeGenBase"), "func_76747_a", kind);
            java.util.Map<?, ?> names = (java.util.Map<?, ?>) staticField(type("net.minecraft.entity.EntityList"), "field_75626_c");
            StringBuilder out = new StringBuilder();
            for (String t : new String[] {"creature", "monster"}) {
                Object type = null;
                for (Object c : kind.getEnumConstants()) if (c.toString().equals(t)) type = c;
                for (Object entry : (List<?>) list.invoke(biome, type)) {
                    Object name = names == null ? null : names.get(Content1710.field(entry, "field_76300_b"));
                    if (name == null) continue;
                    if (out.length() > 0) out.append(';');
                    out.append(t.charAt(0)).append('|').append(name).append('|').append(Content1710.field(entry, "field_76292_a"));
                }
            }
            return out.toString();
        });
    }

    private static Object staticField(Class<?> c, String name) throws Exception {
        java.lang.reflect.Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    /** Says `text` to the runtime's player (what the chat capture is tested with). */
    static String say(String text) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> component = type("net.minecraft.util.ChatComponentText");
            Object message = component.getConstructor(String.class).newInstance(text);
            Content1710.named(player.getClass(), "func_145747_a", type("net.minecraft.util.IChatComponent")).invoke(player, message);
            return "true";
        });
    }

    /** Plays a sound in the runtime's world (what a mod's code does with `playSoundEffect`). */
    static String sound(String name, double x, double y, double z) throws Exception {
        init();
        return (String) onServer(() -> {
            Content1710.named(type("net.minecraft.world.World"), "func_72908_a", double.class, double.class, double.class, String.class, float.class, float.class)
                    .invoke(world, x, y, z, name, 1f, 1f);
            return "true";
        });
    }

    /** Hears every sound the world plays (an IWorldAccess), where the player is or not. */
    private static void listen() {
        try {
            Class<?> access = type("net.minecraft.world.IWorldAccess");
            Object ear = java.lang.reflect.Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access}, (proxy, method, args) -> {
                if (method.getName().equals("func_72704_a") && args != null && args.length == 6 && args[0] instanceof String) {
                    synchronized (soundLog) {
                        if (soundLog.length() < 8000) {
                            soundLog.append(String.format(java.util.Locale.ROOT, "%s,%.1f,%.1f,%.1f,%.2f,%.2f;", args[0],
                                    ((Number) args[1]).doubleValue(), ((Number) args[2]).doubleValue(), ((Number) args[3]).doubleValue(),
                                    ((Number) args[4]).doubleValue(), ((Number) args[5]).doubleValue()));
                        }
                    }
                }
                return null;
            });
            Content1710.named(type("net.minecraft.world.World"), "func_72954_a", access).invoke(world, ear);
        } catch (Throwable t) {
            System.err.println("1.7.10 runtime: sounds are not heard: " + t);
        }
    }

    private static final StringBuilder chatLog = new StringBuilder();
    private static final StringBuilder soundLog = new StringBuilder();

    /** Reads what the runtime sent its player: chat lines and sounds. */
    private static void drain() {
        io.netty.channel.embedded.EmbeddedChannel channel = outbound;
        if (channel == null) return;
        synchronized (channel) {
            Object packet;
            while ((packet = channel.readOutbound()) != null) {
                String kind = packet.getClass().getSimpleName();
                try {
                    if (kind.equals("S02PacketChat")) {
                        Object component = Content1710.field(packet, "field_148919_a");
                        Object text = Content1710.named(component.getClass(), "func_150260_c").invoke(component);
                        if (text != null && !String.valueOf(text).isEmpty()) {
                            if (chatLog.length() > 0) chatLog.append('\n');
                            chatLog.append(String.valueOf(text).replaceAll("\u00a7.", ""));
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static String chat() throws Exception {
        init();
        drain();
        String lines = chatLog.toString();
        chatLog.setLength(0);
        return lines;
    }

    /** The sounds the runtime played near its player since the last call: `name,x,y,z,volume,pitch;`. */
    static String sounds() throws Exception {
        init();
        synchronized (soundLog) {
            String lines = soundLog.toString();
            soundLog.setLength(0);
            return lines;
        }
    }

    /**
     * Puts the runtime's player where Horizon's is (the mods' mobs go for it, and what is played near it reaches it) and
     * gives back the damage it took since (its health back to full).
     */
    /** The spawn point of dimension `dim` as "x,y,z", y on the ground there. */
    static String spawnPoint(int dim) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            Class<?> w = type("net.minecraft.world.World");
            Object spawn = Content1710.named(w, "func_72861_E").invoke(level);
            int x = ((Number) Content1710.field(spawn, "field_71574_a")).intValue();
            int z = ((Number) Content1710.field(spawn, "field_71573_c")).intValue();
            Content1710.named(w, "func_72964_e", int.class, int.class).invoke(level, x >> 4, z >> 4);
            int y = ((Number) Content1710.named(w, "func_72825_h", int.class, int.class).invoke(level, x, z)).intValue();
            return x + "," + (y + 1) + "," + z;
        });
    }

    static String player(double x, double y, double z, float yaw, float pitch) throws Exception {
        init();
        return (String) onServer(() -> {
            if (player == null) return "0";
            Class<?> living = type("net.minecraft.entity.EntityLivingBase");
            double hp = ((Number) Content1710.named(living, "func_110143_aJ").invoke(player)).doubleValue();
            Content1710.named(type("net.minecraft.entity.Entity"), "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                    .invoke(player, x, y, z, yaw, pitch);
            Content1710.named(living, "func_70606_j", float.class).invoke(player, 20f);
            Object fall = Content1710.field(player, "field_70143_R");
            if (fall instanceof Float) {
                java.lang.reflect.Field f = type("net.minecraft.entity.Entity").getDeclaredField("field_70143_R");
                f.setAccessible(true);
                f.setFloat(player, 0f);
            }
            return String.format(java.util.Locale.ROOT, "%.1f", Math.max(0, 20 - hp));
        });
    }

    static String biomes(int dim, int qx, int qz) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            Method at = Content1710.named(type("net.minecraft.world.World"), "func_72807_a", int.class, int.class);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 4; j++) {
                    Object biome = at.invoke(level, (qx + i) * 4 + 2, (qz + j) * 4 + 2);
                    if (out.length() > 0) out.append(';');
                    out.append(Content1710.field(biome, "field_76791_y")).append('|')
                        .append(Content1710.field(biome, "field_76750_F")).append('|')
                        .append(Content1710.field(biome, "field_76751_G")).append('|')
                        .append(Content1710.field(biome, "field_76756_M"));
                }
            }
            return out.toString();
        });
    }

    /**
     * The blocks of chunk (cx, cz) of dimension `dim` (its provider generates it: LOTR's Middle-earth is 100),
     * as "palette#columns": the palette is `name|meta;...`, a column is `index:run,...` from y 0 up
     * (x outer, z inner), columns joined by `|`.
     */
    static String chunk(int dim, int cx, int cz) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            Class<?> w = type("net.minecraft.world.World");
            Method chunkAt = Content1710.named(w, "func_72964_e", int.class, int.class);
            chunkAt.invoke(level, cx, cz);
            // The ring around it: a chunk is populated (trees, ores, the mods' structures) once its three
            // south-east neighbours are loaded, and the population of the chunks to the north and west spills
            // into this one, so all of the 3x3 are loaded (a structure is not cut at this chunk's edge).
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx != 0 || dz != 0) chunkAt.invoke(level, cx + dx, cz + dz);
                }
            }
            List<String> palette = new ArrayList<>();
            java.util.Map<String, Integer> index = new java.util.HashMap<>();
            StringBuilder columns = new StringBuilder();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    if (columns.length() > 0) columns.append('|');
                    int last = -1;
                    int run = 0;
                    boolean first = true;
                    for (int y = 0; y < 256; y++) {
                        Object block = getBlock.invoke(level, cx * 16 + x, y, cz * 16 + z);
                        String key = nameOf.invoke(blockRegistry, block) + "|" + getMeta.invoke(level, cx * 16 + x, y, cz * 16 + z);
                        Integer at = index.get(key);
                        if (at == null) {
                            at = palette.size();
                            palette.add(key);
                            index.put(key, at);
                        }
                        if (at == last) {
                            run++;
                        } else {
                            if (run > 0) columns.append(first ? "" : ",").append(last).append(':').append(run);
                            if (run > 0) first = false;
                            last = at;
                            run = 1;
                        }
                    }
                    columns.append(first ? "" : ",").append(last).append(':').append(run);
                }
            }
            return String.join(";", palette) + "#" + columns;
        });
    }

    /** The dimensions the mods register (not 0, -1, 1): "id,name;..." (LOTR's Middle-earth is 100). */
    static String dimensions() throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> manager = type("net.minecraftforge.common.DimensionManager");
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Integer[] ids = (Integer[]) manager.getMethod("getStaticDimensionIDs").invoke(null);
            StringBuilder out = new StringBuilder();
            for (Integer id : ids) {
                if (id == 0 || id == -1 || id == 1) continue;
                Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, id);
                Object provider = Content1710.field(level, "field_73011_w");
                Object name = Content1710.call(Content1710.named(provider.getClass(), "func_80007_l"), provider);
                out.append(id).append(',').append(String.valueOf(name).replace(';', ' ').replace(',', ' ')).append(';');
            }
            return out.toString();
        });
    }

    /** Sets one slot (0-35) of the player's inventory; `count` 0 empties it. */
    static String setSlot(int slot, String item, int meta, int count) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Object inventory = Content1710.field(player, "field_71071_by");
            Object held = null;
            if (count > 0) {
                Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
                Object it = Content1710.named(registry.getClass(), "func_82594_a", String.class).invoke(registry, item);
                if (it == null) return "false";
                held = stack.getConstructor(itemType, int.class, int.class).newInstance(it, count, meta);
            }
            Content1710.named(inventory.getClass(), "func_70299_a", int.class, stack).invoke(inventory, slot, held);
            return "true";
        });
    }

    /** The player's inventory slots 0-35: "slot,name,meta,count;..." (empty slots left out). */
    static String inventory() throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> item = type("net.minecraft.item.Item");
            Object inventory = Content1710.field(player, "field_71071_by");
            Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method itemName = null;
            for (Method m : items.getClass().getMethods()) {
                if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) itemName = m;
            }
            Method at = Content1710.named(inventory.getClass(), "func_70301_a", int.class);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 36; i++) {
                Object s = at.invoke(inventory, i);
                if (s == null) continue;
                Object it = Content1710.call(Content1710.bySignature(stack, item), s);
                out.append(i).append(',').append(itemName.invoke(items, it)).append(',')
                        .append(Content1710.call(Content1710.named(stack, "func_77960_j"), s)).append(',')
                        .append(Content1710.field(s, "field_77994_a")).append(';');
            }
            return out.toString();
        });
    }

    /** Closes the open container (its `onContainerClosed`, as a player closing the screen). */
    static String closeContainer() throws Exception {
        init();
        return (String) onServer(() -> {
            Object c = container();
            if (c == null) return "false";
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Content1710.named(c.getClass(), "func_75134_a", entityPlayer).invoke(c, player);
            Field open = null;
            for (Class<?> k = player.getClass(); k != null && open == null; k = k.getSuperclass()) {
                try {
                    open = k.getDeclaredField("field_71070_bA");
                } catch (NoSuchFieldException e) {
                    // the superclass
                }
            }
            open.setAccessible(true);
            open.set(player, Content1710.field(player, "field_71069_bz"));
            return "true";
        });
    }

    /**
     * The block's bounds at each of the 16 metadata values as the mod sets them for a block in the
     * world: [minX, minY, minZ, maxX, maxY, maxZ] each, null where they could not be read. One
     * round to the server thread for all 16.
     */
    static double[][][] bounds(String name) {
        try {
            init();
            return (double[][][]) onServer(() -> {
                double[][][] all = new double[16][][];
                Object block = blockByName.invoke(null, name);
                if (block == null) return all;
                Class<?> access = type("net.minecraft.world.IBlockAccess");
                Class<?> w = type("net.minecraft.world.World");
                Class<?> aabb = type("net.minecraft.util.AxisAlignedBB");
                Class<?> entity = type("net.minecraft.entity.Entity");
                Method update = Content1710.named(block.getClass(), "func_149719_a", access, int.class, int.class, int.class);
                Method collide = Content1710.named(block.getClass(), "func_149743_a", w, int.class, int.class, int.class, aabb, List.class, entity);
                Method make = Content1710.named(aabb, "func_72330_a", double.class, double.class, double.class, double.class, double.class, double.class);
                String[] fields = {"field_149759_B", "field_149760_C", "field_149754_D", "field_149755_E", "field_149756_F", "field_149757_G"};
                String[] box = {"field_72340_a", "field_72338_b", "field_72339_c", "field_72336_d", "field_72337_e", "field_72334_f"};
                for (int meta = 0; meta < 16; meta++) {
                    try {
                        setBlock.invoke(world, 1000, 70, 1000, block, meta, 3);
                        if (update != null) update.invoke(block, world, 1000, 70, 1000);
                        double[] out = new double[6];
                        for (int i = 0; i < 6; i++) {
                            Object v = Content1710.field(block, fields[i]);
                            if (!(v instanceof Double d)) throw new IllegalStateException("no bounds");
                            out[i] = d;
                        }
                        // The collision boxes (stairs, fences: several), in the block's own space; the one
                        // box of the bounds where there are none.
                        List<double[]> found = new java.util.ArrayList<>();
                        if (collide != null && make != null) {
                            try {
                                List<Object> list = new java.util.ArrayList<>();
                                Object mask = make.invoke(null, 990.0, 60.0, 990.0, 1010.0, 90.0, 1010.0);
                                collide.invoke(block, world, 1000, 70, 1000, mask, list, null);
                                for (Object o : list) {
                                    double[] b = new double[6];
                                    for (int i = 0; i < 6; i++) b[i] = (Double) Content1710.field(o, box[i]) - (i % 3 == 0 ? 1000 : i % 3 == 1 ? 70 : 1000);
                                    boolean ok = true;
                                    for (int i = 0; i < 6; i++) ok &= Double.isFinite(b[i]) && b[i] >= -0.001 && b[i] <= 1.001;
                                    if (ok && b[0] < b[3] && b[1] < b[4] && b[2] < b[5]) found.add(b);
                                    if (found.size() >= 8) break;
                                }
                            } catch (Throwable t) {
                                found.clear();
                            }
                        }
                        all[meta] = found.isEmpty() ? new double[][] {out} : found.toArray(new double[0][]);
                    } catch (Throwable t) {
                        all[meta] = null;
                    }
                }
                setBlock.invoke(world, 1000, 70, 1000, blockByName.invoke(null, "minecraft:air"), 0, 3);
                LAST.put(key(1000, 70, 1000), "minecraft:air|0");
                return all;
            });
        } catch (Throwable t) {
            return new double[16][][];
        }
    }
}
