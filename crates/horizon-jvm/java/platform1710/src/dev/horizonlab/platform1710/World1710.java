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
    static Object player;
    private static String playerError;
    private static volatile int serverTicks;
    /** What Horizon asked of the server thread. Blocking: the thread waiting between ticks wakes the moment a request
     *  comes (a 1 ms sleep-and-look cost every request a millisecond or more, a dozen and more a Horizon tick). */
    private static final java.util.concurrent.LinkedBlockingQueue<FutureTask<Object>> QUEUE = new java.util.concurrent.LinkedBlockingQueue<>();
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
                tickStartedAt = System.nanoTime();
                serverTicks++;
                for (FutureTask<Object> task; (task = QUEUE.poll()) != null; ) task.run();
            } else if (world == null) {
                tickStartedAt = 0;
            } else {
                tickStartedAt = 0;
                // What came during the tick is answered now, not after the next one's start.
                for (FutureTask<Object> task; (task = QUEUE.poll()) != null; ) task.run();
                tickPlayer();
                Tiles1710.tick();
                entitiesAtTickEnd();
                looksAtTickEnd();
                Particles1710.tick();
                dropsAtTickEnd();
                changesAtTickEnd();
                Machines1710.tickEnd();
                Popups1710.handOn();
                if (serverTicks % 200 == 20) Dropped1710.listenToEvents();
                Dropped1710.tick();
                sight();
                arriving();
                letGo();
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
        gameMode = -1;
        return was;
    }

    static Object worldObject() {
        return world;
    }

    /** The level the player is in (Middle-earth's, say): where the mobs a click is meant for stand. */
    /** The runtime's player (Horizon's player's stand-in). */
    static Object playerObject() {
        return player;
    }

    static Object playerLevel() throws Exception {
        return player != null ? Content1710.field(player, "field_70170_p") : world;
    }

    static Object blockAt(int x, int y, int z) throws Exception {
        return getBlock.invoke(world, x, y, z);
    }

    /** Damage the player took that would have killed it (its health is put back; Horizon's player takes it). */
    private static double pendingDamage;
    private static String lastTickError;

    /** The bridge's player's update (as the network handler runs it for a joined player), each server tick. */
    private static void tickPlayer() {
        if (player == null) return;
        try {
            Class<?> living = type("net.minecraft.entity.EntityLivingBase");
            // Where Horizon's player is stays where it is: the mods' world's own physics do not move it (only a mod's code
            // taking it to another dimension does).
            double px = f(player, "field_70165_t"), py = f(player, "field_70163_u"), pz = f(player, "field_70161_v");
            int dim = ((Number) Content1710.field(player, "field_71093_bK")).intValue();
            Content1710.named(player.getClass(), "func_71127_g").invoke(player);
            if (((Number) Content1710.field(player, "field_71093_bK")).intValue() == dim) {
                Content1710.named(type("net.minecraft.entity.Entity"), "func_70107_b", double.class, double.class, double.class).invoke(player, px, py, pz);
                for (String m : new String[] {"field_70159_w", "field_70181_x", "field_70179_y"}) setField(player, m, 0.0);
                setField(player, "field_70143_R", 0f);
            }
            double hp = ((Number) Content1710.named(living, "func_110143_aJ").invoke(player)).doubleValue();
            if (hp < 4) {
                pendingDamage += 20 - hp;
                Content1710.named(living, "func_70606_j", float.class).invoke(player, 20f);
            }
        } catch (Throwable t) {
            // a mod's player tick that failed: the next tick tries again (said once)
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            if (!String.valueOf(c).equals(lastTickError)) {
                lastTickError = String.valueOf(c);
                StackTraceElement[] at = c.getStackTrace();
                System.err.println("[horizon] player tick: " + c + (at.length > 0 ? " at " + at[0] + (at.length > 1 ? " / " + at[1] : "") : ""));
            }
        }
        applyItems();
        if (serverTicks % 20 == 0) listenToAllWorlds();
    }

    // ---- What the mods' code changes in the worlds of their own dimensions (Middle-earth): Horizon's levels of them. ----

    private static int diagged;
    private static final List<Object[]> OTHER_DIRTY = new ArrayList<>();
    /** The chunks of those worlds Horizon has (`chunk` gave them): later changes there are its to hear of. */
    private static final java.util.Set<String> SENT_CHUNKS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<Object> HEARD_WORLDS = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * Within the player's sight in its dimension: Horizon has those chunks (from its own save too, which the runtime
     * never sent: a gate opened, a pie eaten, a plant broken there is Horizon's to hear of).
     */
    private static volatile int sightDim = Integer.MIN_VALUE, sightX, sightZ;

    static int sightDim() {
        return sightDim;
    }

    /** A journey the mods' code took the player on since the last call ("dim|x|y|z"). */
    private static volatile String travel = "";

    /**
     * The mods' code puts a player of theirs somewhere (`EntityPlayerMP.setPositionAndUpdate`: a map's fast travel, a staff's
     * jump): the screens' player's or the bridge's own, Horizon's player is to make the journey. Told of by that call alone:
     * their places compared, a player here teleported, back to life or in another level was taken for one that had travelled,
     * and sent back to where it had just been.
     */
    static void sentTo(Object who, double x, double y, double z) {
        if (who == null || who != player && who != Gui1710.viewer) return;
        double[] at = look;
        // (Off a mount, out of a bed: a step.)
        if (at == null || Math.abs(x - at[0]) + Math.abs(y - at[1]) + Math.abs(z - at[2]) <= 8) return;
        try {
            travel = ((Number) Content1710.field(who, "field_71093_bK")).intValue() + "|" + x + "|" + y + "|" + z;
        } catch (Throwable t) {
            // it stays
        }
    }

    static String travel() {
        String t = travel;
        travel = "";
        return t;
    }

    private static boolean nearPlayer(int dim, int x, int z) {
        return dim == sightDim && Math.abs((x >> 4) - sightX) <= 12 && Math.abs((z >> 4) - sightZ) <= 12;
    }

    /** Where the player is (each tick), for `nearPlayer`. */
    private static void sight() {
        Object p = player;
        if (p == null) return;
        try {
            sightX = (int) Math.floor(((Number) Content1710.field(p, "field_70165_t")).doubleValue()) >> 4;
            sightZ = (int) Math.floor(((Number) Content1710.field(p, "field_70161_v")).doubleValue()) >> 4;
            sightDim = ((Number) Content1710.field(p, "field_71093_bK")).intValue();
            // The runtime's own overworld is a flat stand-in: a monster of its own there (a flat world's slime) is no one's.
            if (sightDim == 0 && world != null && serverTicks % 20 == 0) {
                Class<?> monster = type("net.minecraft.entity.monster.IMob");
                Method dead = Content1710.named(type("net.minecraft.entity.Entity"), "func_70106_y");
                for (Object e : new ArrayList<>((List<?>) Content1710.field(world, "field_72996_f"))) {
                    if (monster.isInstance(e) && e.getClass().getName().startsWith("net.minecraft.") && !GHOST_SET.contains(e)) dead.invoke(e);
                }
            }
        } catch (Throwable t) {
            // as it was
        }
    }

    /** How far around the player their world is kept loaded (chunks), now and once all of it is made. */
    private static int near = -1, wantedNear = 8;
    private static long landed;
    private static Method chunkThere, loadChunk;

    /**
     * The player goes to a dimension of theirs: only the few chunks at its feet are loaded there at once. All seventeen by
     * seventeen, never seen before, were made in that one tick: their server answered nothing for ten to twenty seconds.
     */
    private static void arrive(Object list) {
        try {
            Object options = Content1710.field(Content1710.named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null), "field_71474_y");
            if (near < 0) wantedNear = Math.max(4, Math.min(10, ((Number) Content1710.field(options, "field_151451_c")).intValue()));
            landed = System.nanoTime();
            nearby(list, 1);
        } catch (Throwable t) {
            System.err.println("[horizon] all their land at once: " + t);
        }
    }

    /** Their view distance: the server's, and the hidden client's, which the server takes over each tick. */
    private static void nearby(Object list, int distance) throws Exception {
        Object options = Content1710.field(Content1710.named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null), "field_71474_y");
        Content1710.setField(options, "field_151451_c", distance);
        Content1710.named(list.getClass(), "func_152611_a", int.class).invoke(list, distance);
        near = distance;
    }

    /** One more ring of chunks around the player once all of it is made; its missing ones asked for, made between ticks (each tick). */
    private static void arriving() {
        if (near < 0 || player == null) return;
        try {
            int dim = ((Number) Content1710.field(player, "field_71093_bK")).intValue();
            // At its full size: the ring beyond, now and then, for the player walking on.
            boolean full = near >= wantedNear;
            if (full && serverTicks % 5 != 0) return;
            Object level = Content1710.field(player, "field_70170_p");
            Object chunks = Content1710.field(level, "field_73020_y");
            there();
            int px = sightX, pz = sightZ, r = near + 1, missing = 0;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = px + dx, z = pz + dz;
                    if (Boolean.TRUE.equals(chunkThere.invoke(chunks, x, z))) continue;
                    missing++;
                    if (dim == 0 || CHUNK_WORK.size() > 6) continue;
                    if (!AHEAD.add(dim + ":" + x + "," + z)) continue;
                    laterChunk(() -> {
                        AHEAD.remove(dim + ":" + x + "," + z);
                        if (!Boolean.TRUE.equals(chunkThere.invoke(chunks, x, z))) loadChunk.invoke(chunks, x, z);
                        return null;
                    });
                }
            }
            if (!full && (missing == 0 || dim == 0)) {
                nearby(Content1710.named(type("net.minecraft.server.MinecraftServer"), "func_71203_ab").invoke(server), near + 1);
            }
            if (!full && near >= wantedNear && dim != 0) {
                System.err.println("[horizon] the land around the player is made, " + (System.nanoTime() - landed) / 1_000_000 + " ms after it came");
            }
        } catch (Throwable t) {
            if (near < wantedNear) System.err.println("[horizon] the land around the player: " + t);
            near = wantedNear;
        }
    }

    private static final Set<String> AHEAD = new java.util.HashSet<>();

    private static void listenToAllWorlds() {
        try {
            Object[] all = (Object[]) type("net.minecraftforge.common.DimensionManager").getMethod("getWorlds").invoke(null);
            Class<?> access = type("net.minecraft.world.IWorldAccess");
            Class<?> w = type("net.minecraft.world.World");
            for (Object level : all) {
                if (level == null || level == world || !HEARD_WORLDS.add(level)) continue;
                int dim = ((Number) Content1710.field(Content1710.field(level, "field_73011_w"), "field_76574_g")).intValue();
                Object ear = Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access}, (InvocationHandler) (proxy, method, args) -> {
                    Class<?>[] types = method.getParameterTypes();
                    boolean ints = types.length == 3;
                    for (Class<?> t : types) ints &= t == int.class;
                    if (ints && !groundWriting && method.getName().startsWith("func_1475") && args != null
                            && (SENT_CHUNKS.contains(dim + ":" + (((Integer) args[0]) >> 4) + "," + (((Integer) args[2]) >> 4))
                                || nearPlayer(dim, (Integer) args[0], (Integer) args[2]))) {
                        synchronized (OTHER_DIRTY) {
                            if (OTHER_DIRTY.size() < 400_000) OTHER_DIRTY.add(new Object[] {level, dim, args[0], args[1], args[2]});
                        }
                    }
                    return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                });
                Content1710.named(w, "func_72954_a", access).invoke(level, ear);
            }
        } catch (Throwable t) {
            // the next time
        }
    }

    /** What changed in the other dimensions' worlds since the last call: "dim:x,y,z=name|meta;..." (server thread). */
    /** What changed in the dimensions of theirs (`changes`). Made at each tick's end of theirs while Horizon reads it, and kept until read: read at once, never
     *  waiting for their tick (a call to the server thread mid-tick waited for its end). */
    private static final StringBuilder CHANGES_READY = new StringBuilder();
    private static volatile long changesWanted;

    static String changes() throws Exception {
        init();
        boolean kept = System.nanoTime() - changesWanted < 2_000_000_000L;
        changesWanted = System.nanoTime();
        if (!kept) return (String) onServer(World1710::changesNow);
        synchronized (CHANGES_READY) {
            String out = CHANGES_READY.toString();
            CHANGES_READY.setLength(0);
            return out;
        }
    }

    private static void changesAtTickEnd() {
        if (System.nanoTime() - changesWanted > 2_000_000_000L) return;
        try {
            String now = changesNow();
            synchronized (CHANGES_READY) {
                CHANGES_READY.append(now);
            }
        } catch (Throwable t) {
            // the next tick's
        }
    }

    /** How bright a block is that is nothing but light (a mod's lamps put one in the air before them), else 0. */
    private static int lightOnly(Object block, Object world, int x, int y, int z) {
        try {
            if (!Tiles1710.drawnByTile(block) || !Boolean.TRUE.equals(Content1710.named(type("net.minecraft.block.Block"), "isAir",
                    type("net.minecraft.world.IBlockAccess"), int.class, int.class, int.class).invoke(block, world, x, y, z))
                    && !block.getClass().getSimpleName().equals("LightBlock")) return 0;
            Object light = Content1710.named(type("net.minecraft.block.Block"), "getLightValue",
                    type("net.minecraft.world.IBlockAccess"), int.class, int.class, int.class).invoke(block, world, x, y, z);
            return Math.max(0, Math.min(15, ((Number) light).intValue()));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** An exception's own words, without what wrapped it, and where it was. */
    static String causeOf(Throwable t) {
        while (t.getCause() != null) t = t.getCause();
        StackTraceElement[] at = t.getStackTrace();
        return t + (at.length > 0 ? " at " + at[0] : "");
    }

    /** A renderer that failed halfway left the Tessellator drawing: finished, or the client's next frame fails on it. */
    static void endTessellator() {
        try {
            Class<?> tess = type("net.minecraft.client.renderer.Tessellator");
            Object t = tess.getField("field_78398_a").get(null);
            if (Boolean.TRUE.equals(Content1710.field(t, "field_78415_z"))) Content1710.named(tess, "func_78381_a").invoke(t);
        } catch (Throwable ignored) {
            // as it is
        }
    }

    private static String changesNow() throws Exception {
        List<Object[]> marked;
        synchronized (OTHER_DIRTY) {
            marked = new ArrayList<>(OTHER_DIRTY);
            OTHER_DIRTY.clear();
        }
        StringBuilder out = new StringBuilder();
        Set<String> done = new HashSet<>();
        for (Object[] d : marked) {
            int x = (Integer) d[2], y = (Integer) d[3], z = (Integer) d[4];
            String k = d[1] + ":" + key(x, y, z);
            if (!done.add(k)) continue;
            Object block = getBlock.invoke(d[0], x, y, z);
            if ("minecraft:air".equals(String.valueOf(nameOf.invoke(blockRegistry, block))) && y >= 55 && diagged < 300 && diagged++ >= 0) {
                // Said for a log: what a mod's code took away, and what was under it and how bright it was.
                try {
                    Object under = getBlock.invoke(d[0], x, y - 1, z);
                    Object light = Content1710.named(type("net.minecraft.world.World"), "func_72957_l", int.class, int.class, int.class).invoke(d[0], x, y, z);
                    Object sky = Content1710.named(type("net.minecraft.world.World"), "func_72937_j", int.class, int.class, int.class).invoke(d[0], x, y, z);
                    System.err.println("[bridge] block removed in dim " + d[1] + " at " + x + "," + y + "," + z + ": below " + nameOf.invoke(blockRegistry, under) + ", light " + light + ", sky " + sky);
                } catch (Throwable t) {
                    // not said
                }
            }
            int light = lightOnly(block, d[0], x, y, z);
            String potted = potted(getTile.invoke(d[0], x, y, z));
            if (potted != null) out.append(k).append('=').append(potted).append(';');
            else if (light > 0) out.append(k).append("=minecraft:light[level=").append(light).append("]|0;");
            else out.append(k).append('=').append(nameOf.invoke(blockRegistry, block)).append('|').append(getMeta.invoke(d[0], x, y, z)).append(';');
        }
        return out.toString();
    }

    // ---- Horizon's dropped items in the mods' world: their code sees them (and may take them). ----

    private static final Map<Integer, Object> ITEMS = new HashMap<>();
    private static volatile String itemSpec;
    private static final List<Integer> TAKEN = new ArrayList<>();
    /** Items the mods' code took, not made again while Horizon still tells of them (until it hears). */
    private static final java.util.Set<Integer> GONE = new java.util.HashSet<>();

    /**
     * Horizon's dropped items near its player, `id,name,meta,count,x,y,z,burning;...`: each is an item entity in the
     * world the player is in, kept where Horizon's is (never picked up by the bridge's player). Not waited for; the
     * answer is the ids of those the mods' code took (dead) since the last call, `,`-joined.
     */
    static String items(String spec) {
        itemSpec = spec;
        synchronized (TAKEN) {
            StringBuilder out = new StringBuilder();
            for (Integer id : TAKEN) out.append(out.length() > 0 ? "," : "").append(id);
            TAKEN.clear();
            return out.toString();
        }
    }

    private static void applyItems() {
        String spec = itemSpec;
        if (spec == null) return;
        itemSpec = null;
        try {
            Class<?> entity = type("net.minecraft.entity.Entity");
            Class<?> w = type("net.minecraft.world.World");
            Class<?> stackType = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Class<?> itemEntity = type("net.minecraft.entity.item.EntityItem");
            Object level = Content1710.field(player, "field_70170_p");
            Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method byName = Content1710.named(registry.getClass(), "func_82594_a", String.class);
            Method setPos = Content1710.named(entity, "func_70107_b", double.class, double.class, double.class);
            Method setFire = Content1710.named(entity, "func_70015_d", int.class);
            Method extinguish = Content1710.named(entity, "func_70066_B");
            java.util.Set<Integer> wanted = new java.util.HashSet<>();
            for (String entry : spec.split(";")) {
                String[] f = entry.split(",");
                if (f.length < 8) continue;
                int id = Integer.parseInt(f[0]);
                double x = Double.parseDouble(f[4]), y = Double.parseDouble(f[5]), z = Double.parseDouble(f[6]);
                boolean burning = f[7].equals("1");
                Object e = ITEMS.get(id);
                if (GONE.contains(id)) {
                    wanted.add(id);
                    continue;
                }
                if (e != null && (Boolean.TRUE.equals(Content1710.field(e, "field_70128_L")) || Content1710.field(e, "field_70170_p") != level)) {
                    if (Boolean.TRUE.equals(Content1710.field(e, "field_70128_L"))) {
                        synchronized (TAKEN) {
                            TAKEN.add(id);
                        }
                        ITEMS.remove(id);
                        GONE.add(id);
                        wanted.add(id);
                        continue;
                    }
                    Content1710.named(entity, "func_70106_y").invoke(e);
                    ITEMS.remove(id);
                    e = null;
                }
                if (e == null) {
                    Object it = byName.invoke(registry, f[1]);
                    if (it == null) continue;
                    Object stack = stackType.getConstructor(itemType, int.class, int.class).newInstance(it, Integer.parseInt(f[3]), Integer.parseInt(f[2]));
                    Content1710.named(w, "func_72964_e", int.class, int.class).invoke(level, (int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
                    e = itemEntity.getConstructor(w, double.class, double.class, double.class, stackType).newInstance(level, x, y, z, stack);
                    setField(e, "field_145804_b", 32767);
                    Content1710.named(w, "func_72838_d", entity).invoke(level, e);
                    ITEMS.put(id, e);
                }
                wanted.add(id);
                setPos.invoke(e, x, y, z);
                for (String m : new String[] {"field_70159_w", "field_70181_x", "field_70179_y"}) setField(e, m, 0.0);
                setField(e, "field_70292_b", 0);
                setField(e, "field_145804_b", 32767);
                setField(e, "field_70145_X", true);
                if (burning) setFire.invoke(e, 2);
                else if (extinguish != null) extinguish.invoke(e);
            }
            GONE.retainAll(wanted);
            for (java.util.Iterator<Map.Entry<Integer, Object>> i = ITEMS.entrySet().iterator(); i.hasNext(); ) {
                Map.Entry<Integer, Object> en = i.next();
                if (wanted.contains(en.getKey())) continue;
                if (Boolean.TRUE.equals(Content1710.field(en.getValue(), "field_70128_L"))) {
                    synchronized (TAKEN) {
                        TAKEN.add(en.getKey());
                    }
                    GONE.add(en.getKey());
                } else {
                    Content1710.named(entity, "func_70106_y").invoke(en.getValue());
                }
                i.remove();
            }
        } catch (Throwable t) {
            System.err.println("[horizon] items: " + t);
        }
    }

    /** The screens' player (`viewer`) put where the runtime's player is: its dimension and place (a map shows Middle-earth there). */
    static void follow(Object viewer) throws Exception {
        if (viewer == null || player == null) return;
        onServer(() -> {
            // It only looks: nothing there hurts it (a zombie by the place would kill it).
            Object caps = Content1710.field(viewer, "field_71075_bZ");
            if (caps != null) {
                Content1710.setField(caps, "field_75102_a", true);
                // It stays where it is put (it would fall from the block it uses and the screen close as it went).
                Content1710.setField(caps, "field_75101_c", true);
                Content1710.setField(caps, "field_75100_b", true);
                Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_71016_p").invoke(viewer);
            }
            int dim = ((Number) Content1710.field(player, "field_71093_bK")).intValue();
            int now = ((Number) Content1710.field(viewer, "field_71093_bK")).intValue();
            if (dim != now) {
                Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
                Object list = Content1710.named(serverClass, "func_71203_ab").invoke(server);
                Hooks1710.quietTeleport = true;
                try {
                    Content1710.named(list.getClass(), "func_72356_a", viewer.getClass(), int.class).invoke(list, viewer, dim);
                } finally {
                    Hooks1710.quietTeleport = false;
                }
            }
            double x = ((Number) Content1710.field(player, "field_70165_t")).doubleValue();
            double y = ((Number) Content1710.field(player, "field_70163_u")).doubleValue();
            double z = ((Number) Content1710.field(player, "field_70161_v")).doubleValue();
            Object net = Content1710.field(viewer, "field_71135_a");
            double vx = ((Number) Content1710.field(viewer, "field_70165_t")).doubleValue();
            double vy = ((Number) Content1710.field(viewer, "field_70163_u")).doubleValue();
            double vz = ((Number) Content1710.field(viewer, "field_70161_v")).doubleValue();
            // Moved only when it is not there already (a teleport waits for the client to say it arrived).
            if (net != null && (dim != now || Math.abs(vx - x) + Math.abs(vy - y) + Math.abs(vz - z) > 1.0)) {
                Content1710.named(net.getClass(), "func_147364_a", double.class, double.class, double.class, float.class, float.class).invoke(net, x, y, z, 0f, 0f);
            }
            return null;
        });
    }

    static Object serverObject() {
        return server;
    }

    /** The save the runtime's server plays: one per Horizon world (`openWorld`), "horizon" before any. */
    private static String worldName = "horizon";
    private static Thread serverThread;
    private static boolean ticksRegistered;

    /**
     * The runtime's world becomes the save `name` (one per Horizon world): the server playing another is stopped (and
     * saved) and one is started on `name`, as the game's client does going from one single-player world to another.
     * To the mods it is another world, with its own data (what they keep per world). "same" when it already plays it.
     */
    static synchronized String openWorld(String name) throws Exception {
        if (!name.matches("[A-Za-z0-9_.-]{1,64}")) throw new IllegalArgumentException("not a save name: " + name);
        if (server != null && name.equals(worldName)) return "same";
        if (server != null) {
            // The client the screens were shown in leaves the old world first: it would draw a world the stopping
            // server takes away under it ("Already tesselating!").
            Gui1710.leave();
            stopServer();
        }
        worldName = name;
        init();
        return "opened " + name;
    }

    /** Stops the server (it saves its world on the way) and forgets what belonged to its world. */
    private static void stopServer() throws Exception {
        Object was = server;
        // Nothing reaches the stopping server any more.
        server = null;
        Content1710.named(type("net.minecraft.server.MinecraftServer"), "func_71263_m").invoke(was);
        if (serverThread != null) serverThread.join(120_000);
        // As the game's client leaving a world: back to the main menu (a new one), where the mods' client code forgets
        // the world it was in (LOTR's level data is loaded again for the next).
        // A world being left shows another screen first (the game's "saving" one), then the menu: what the mods' client
        // code watches for is that change.
        try {
            for (String screen : new String[] {"net.minecraft.client.gui.GuiScreen", "net.minecraft.client.gui.GuiMainMenu"}) {
                Gui1710.onRender(() -> {
                    Class<?> mcClass = type("net.minecraft.client.Minecraft");
                    Object mc = Content1710.named(mcClass, "func_71410_x").invoke(null);
                    Object shown = type(screen).getDeclaredConstructor().newInstance();
                    Content1710.named(mcClass, "func_147108_a", type("net.minecraft.client.gui.GuiScreen")).invoke(mc, shown);
                    return null;
                });
                Thread.sleep(400);
            }
        } catch (Throwable t) {
            System.err.println("[horizon] back to the menu: " + t);
        }
        world = null;
        player = null;
        gameMode = -1;
        outbound = null;
        serverTicks = 0;
        TILES_GIVEN.clear();
        expectedDim = 0;
        pendingDamage = 0;
        itemSpec = null;
        for (FutureTask<Object> task; (task = QUEUE.poll()) != null; ) task.cancel(false);
        for (FutureTask<Object> task; (task = CHUNK_WORK.poll()) != null; ) task.cancel(false);
        for (FutureTask<Object> task; (task = CHUNK_GUESSES.poll()) != null; ) task.cancel(false);
        GUESSED.clear();
        LEAVING.clear();
        COPIED.clear();
        CHUNKS_ASKED.clear();
        synchronized (DIRTY) { DIRTY.clear(); }
        synchronized (READY) { READY.setLength(0); }
        synchronized (TAKEN) { TAKEN.clear(); }
        synchronized (OTHER_DIRTY) { OTHER_DIRTY.clear(); }
        LAST.clear();
        ITEMS.clear();
        GONE.clear();
        SENT_CHUNKS.clear();
        PREFETCHED.clear();
        BIOMES_AHEAD.clear();
        HEARD_WORLDS.clear();
    }

    static synchronized void init() throws Exception {
        if (server != null) return;
        // Its hooks from the start (no stand-in picks up items lying in their world).
        try {
            Gui1710.register();
        } catch (Throwable t) {
            System.err.println("[horizon] hooks: " + t);
        }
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
        Object made1 = c.newInstance(game, worldName, worldName, made);
        // FML asks the client for the server it plays: this one.
        Field held = minecraft.getDeclaredField("field_71437_Z");
        held.setAccessible(true);
        held.set(game, made1);
        // The client plays this server as a game of one (`isSingleplayer`: mods' client code hands things to the server
        // only then), and the server is "open to LAN" so the menu the hidden client shows does not pause it.
        Field running = minecraft.getDeclaredField("field_71455_al");
        running.setAccessible(true);
        running.setBoolean(game, true);
        Method isPublic = Content1710.named(type("net.minecraft.server.MinecraftServer"), "func_71344_c");
        for (Class<?> k = integrated; k != null && isPublic != null; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (f.getType() != boolean.class || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                boolean was = f.getBoolean(made1);
                if (was) continue;
                f.setBoolean(made1, true);
                if (Boolean.TRUE.equals(isPublic.invoke(made1))) {
                    k = null;
                    break;
                }
                f.setBoolean(made1, false);
            }
            if (k == null) break;
        }
        Object common = type("cpw.mods.fml.common.FMLCommonHandler").getMethod("instance").invoke(null);
        Object bus = common.getClass().getMethod("bus").invoke(common);
        if (!ticksRegistered) {
            for (Method m : bus.getClass().getMethods()) {
                if (m.getName().equals("register") && m.getParameterTypes().length == 1) m.invoke(bus, new Ticks());
            }
            ticksRegistered = true;
        }
        Thread thread = new Thread((Runnable) made1, "Server thread");
        serverThread = thread;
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
        // The runtime's own overworld is a flat stand-in under Horizon's: no mob of its own spawns there (slimes of a flat
        // world heard and hitting the player in a Horizon world that is not the mods'). Horizon spawns what it wants.
        try {
            Content1710.named(w, "func_72891_a", boolean.class, boolean.class).invoke(world, false, false);
        } catch (Throwable t) {
            System.err.println("[horizon] overworld spawning stays: " + t);
        }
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
            gameMode = -1;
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
            // A player of the server like any other: in its list and its world, its chunks loaded around it, ticked each
            // tick (the mods' per-player code runs for it: player ticks, what they look for near players).
            Object list = Content1710.named(serverClass, "func_71203_ab").invoke(server);
            Content1710.named(list.getClass(), "func_72377_c", playerClass).invoke(list, player);
            return null;
        }); } catch (Throwable t) { playerError = String.valueOf(t) + " / " + t.getCause(); System.err.println("[horizon] player: " + playerError); }
        // Which blocks changed: IWorldAccess's block-update method (three ints).
        Class<?> access = type("net.minecraft.world.IWorldAccess");
        Object listener = Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access},
                (InvocationHandler) (proxy, method, args) -> {
                    Class<?>[] types = method.getParameterTypes();
                    boolean ints = types.length == 3;
                    for (Class<?> t : types) ints &= t == int.class;
                    if (ints && !groundWriting && method.getName().startsWith("func_1475") && args != null) {
                        synchronized (DIRTY) {
                            DIRTY.add(new int[] {(Integer) args[0], (Integer) args[1], (Integer) args[2]});
                        }
                    }
                    return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                });
        onServer(() -> Content1710.named(w, "func_72954_a", access).invoke(world, listener));
    }

    /** When their server thread's tick began (0 between ticks). */
    static volatile long tickStartedAt;

    /**
     * Calls Horizon makes every few ticks to poll (their drops, chat, spawns, changes, the ground under their mobs):
     * when their server thread is in a long tick (a row of Middle-earth chunks made as their player walks: seconds),
     * they are not waited for but answered "busy", and asked again at their next turn. Each waited on that tick, and
     * Horizon's turn with it (the slow turns' "spawning 8577 ms", "chat, drops, loot 929 ms").
     */
    static final ThreadLocal<Boolean> MAY_SKIP = new ThreadLocal<>();

    /** Their server thread is in a long tick: the call was not made. */
    static final class Busy extends RuntimeException {
        Busy() {
            super("busy: their server thread is in a long tick", null, false, false);
        }
    }

    /** A tick of their server that took this long (ns) is not waited for any more. */
    private static final long STUCK = 2_000_000_000L;

    /** Runs `job` on the server thread (before its next tick) and waits for it; its answer. */
    static Object onServer(Callable<Object> job) throws Exception {
        boolean skippable = Boolean.TRUE.equals(MAY_SKIP.get());
        if (skippable) {
            long started = tickStartedAt;
            if (started != 0 && System.nanoTime() - started > 30_000_000L) throw new Busy();
        }
        FutureTask<Object> task = new FutureTask<>(job);
        QUEUE.add(task);
        try {
            if (skippable) {
                try {
                    return task.get(40, TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    // Not begun: taken back (the queue skips a cancelled task). Begun: its answer, as any call's.
                    if (task.cancel(false)) throw new Busy();
                }
            }
            // Not waited for through a tick of theirs that stands still (`STUCK`): the job stays in the queue and is done after it,
            // as one that waited its whole time out was. Each of a turn's calls waited twenty seconds for such a tick.
            long until = System.nanoTime() + 20_000_000_000L;
            while (true) {
                try {
                    return task.get(100, TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    long now = System.nanoTime(), started = tickStartedAt;
                    if (now >= until || started != 0 && now - started > STUCK) throw e;
                }
            }
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof java.lang.reflect.InvocationTargetException && cause.getCause() != null) cause = cause.getCause();
            StringBuilder where = new StringBuilder(String.valueOf(cause));
            StackTraceElement[] frames = cause.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, 8); i++) where.append("\n  at ").append(frames[i]);
            throw new RuntimeException(where.toString());
        }
    }

    /** Horizon's ticks theirs has not made yet. */
    private static final java.util.concurrent.atomic.AtomicInteger STEPS = new java.util.concurrent.atomic.AtomicInteger();
    private static long stepBegan;

    /**
     * Horizon ticked: their server makes one tick now. Both kept twenty a second by clocks of their own before, and one of
     * six of Horizon's ticks found their mobs where they were, the next two steps on: they stood and jumped.
     */
    static void step() {
        Hooks1710.horizonTick = System.nanoTime();
        STEPS.updateAndGet(n -> Math.min(n + 1, 3));
        // (Wakes its wait.)
        QUEUE.add(new FutureTask<>(() -> null));
        // Its client draws the HUD (as the player looks now) for the next time it is asked for.
        Gui1710.wake();
    }

    static Object tileAt(Object level, int x, int y, int z) throws Exception {
        return getTile.invoke(level, x, y, z);
    }

    /** How far apart two entities are, along the farthest axis. */
    static double apart(Object a, Object b) {
        double most = 0;
        for (String f : new String[] {"field_70165_t", "field_70163_u", "field_70161_v"}) most = Math.max(most, Math.abs(f(a, f) - f(b, f)));
        return most;
    }

    static int ticks() {
        return serverTicks;
    }

    static boolean onServerThread() {
        return Thread.currentThread() == serverThread;
    }

    private static final long TICK = 50_000_000L;

    /** The server thread's wait for its next tick, spent on what is asked of it (the queue): until Horizon ticks, or while its
     *  game does not (paused, loading), a tick's time after the last began. */
    static void pump() {
        while (true) {
            boolean driven = Hooks1710.driven();
            long now = System.nanoTime();
            if (driven) {
                if (STEPS.getAndUpdate(n -> Math.max(0, n - 1)) > 0) break;
            } else {
                STEPS.set(0);
                if (now - stepBegan >= TICK) break;
            }
            FutureTask<Object> task = QUEUE.poll();
            if (task != null) {
                task.run();
                continue;
            }
            // Nothing asked: chunks of theirs made in the time left, a step of it at a time (`chunkSteps`). Their next tick may
            // wait for the end of one: a few milliseconds of the fifty until Horizon looks at what it did.
            long left = (driven ? Hooks1710.horizonTick : stepBegan) + TICK - now;
            FutureTask<Object> chunk = null;
            if (left > stepCost / 2 || left < -10_000_000L || now - lastChunkRun > 500_000_000L) {
                chunk = CHUNK_WORK.poll();
                if (chunk == null) chunk = CHUNK_GUESSES.poll();
            }
            if (chunk != null) {
                chunk.run();
                lastChunkRun = System.nanoTime();
                stepCost += (Math.min(lastChunkRun - now, 40_000_000L) - stepCost) / 16;
                continue;
            }
            try {
                task = QUEUE.poll(Math.max(1_000_000L, Math.min(left, TICK)), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (task != null) task.run();
        }
        stepBegan = System.nanoTime();
    }

    /** Runs `job` on the server thread, not waited for. */
    static void later(Callable<Object> job) {
        QUEUE.add(new FutureTask<>(job));
    }

    /**
     * Their chunks being made (`chunkAsk`), apart from what Horizon asks of the server thread: made only in its time
     * between ticks, after every request (a run of chunks in the requests' queue held up every request behind it, a
     * save among them, for seconds).
     */
    private static final java.util.concurrent.LinkedBlockingDeque<FutureTask<Object>> CHUNK_WORK = new java.util.concurrent.LinkedBlockingDeque<>();
    /** Those Horizon has not asked for yet but is likely to (`GUESSED`: their keys), made when nothing asked for is left. */
    private static final java.util.concurrent.LinkedBlockingDeque<FutureTask<Object>> CHUNK_GUESSES = new java.util.concurrent.LinkedBlockingDeque<>();
    private static final Set<String> GUESSED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile long lastChunkRun;
    /** What a step of it has been taking (ns). */
    private static long stepCost = 10_000_000L;
    /** The chunks around one asked for, nearest first (`convertChunk` has them all loaded). */
    private static final int[][] AROUND = new int[49][];

    static {
        for (int i = 0; i < 49; i++) AROUND[i] = new int[] {i / 7 - 3, i % 7 - 3};
        java.util.Arrays.sort(AROUND, java.util.Comparator.comparingInt(a -> a[0] * a[0] + a[1] * a[1]));
    }

    /**
     * Makes chunk (cx, cz) of dimension `dim` and those around it, one of them a step, then its text in `PREFETCHED` ("" when
     * it could not be): a chunk in new land took the twenty-five around it, half a second in one go, with their tick and
     * every request waiting behind it.
     */
    private static void chunkSteps(int dim, int cx, int cz, java.util.concurrent.LinkedBlockingDeque<FutureTask<Object>> queue) {
        String key = dim + ":" + cx + "," + cz;
        if (PREFETCHED.containsKey(key)) return;
        try {
            Object level = Content1710.named(type("net.minecraft.server.MinecraftServer"), "func_71218_a", int.class).invoke(server, dim);
            there();
            Object chunks = Content1710.field(level, "field_73020_y");
            for (int[] d : AROUND) USED_AT.put(place(cx + d[0], cz + d[1]), serverTicks);
            for (int[] d : AROUND) {
                if (Boolean.TRUE.equals(chunkThere.invoke(chunks, cx + d[0], cz + d[1]))) continue;
                // (Without drops: `convertChunk`.)
                boolean quiet = Content1710.setField(level, "restoringBlockSnapshots", true);
                try {
                    loadChunk.invoke(chunks, cx + d[0], cz + d[1]);
                } finally {
                    if (quiet) Content1710.setField(level, "restoringBlockSnapshots", false);
                }
                queue.addFirst(new FutureTask<>(() -> {
                    chunkSteps(dim, cx, cz, queue);
                    return null;
                }));
                return;
            }
            // (Three chunks to each side: what is built from one reaches two or three over, a hobbit's hill is forty blocks wide.)
            String made = convertChunk(level, cx, cz);
            COPIED.add(copy(dim, cx, cz));
            PREFETCHED.put(key, made);
        } catch (Throwable t) {
            PREFETCHED.put(key, "");
        }
    }

    /** When each chunk was last made or read for Horizon (ticks), by place; and those to be let go. */
    private static final Map<Long, Integer> USED_AT = new HashMap<>();
    private static final java.util.ArrayDeque<Object[]> LEAVING = new java.util.ArrayDeque<>();
    private static final int KEPT = 1200, APART = 6;
    private static Method letChunkGo;

    /**
     * The chunks the player left behind are let go, saved, a few a tick: those made for Horizon are watched by no player of
     * theirs, so their server kept every one for good. Not near the player, nor used in the last minute (server thread, each tick).
     */
    private static void letGo() {
        try {
            if (LEAVING.isEmpty() && serverTicks % 100 == 0) {
                Object mine = player == null ? null : Content1710.field(player, "field_70170_p");
                for (Object level : (Object[]) type("net.minecraftforge.common.DimensionManager").getMethod("getWorlds").invoke(null)) {
                    // (Their overworld is a flat stand-in, loaded round the player only.)
                    if (level == null || level == world) continue;
                    Object chunks = Content1710.field(level, "field_73020_y");
                    for (Object chunk : (List<?>) Content1710.field(chunks, "field_73245_g")) {
                        int x = ((Number) Content1710.field(chunk, "field_76635_g")).intValue(), z = ((Number) Content1710.field(chunk, "field_76647_h")).intValue();
                        if (leaves(level == mine, x, z)) LEAVING.add(new Object[] {level, chunks, x, z});
                    }
                }
                if (LEAVING.isEmpty()) USED_AT.values().removeIf(t -> serverTicks - t > KEPT);
            }
            Object mine = LEAVING.isEmpty() || player == null ? null : Content1710.field(player, "field_70170_p");
            for (int n = 0; n < 3 && !LEAVING.isEmpty(); ) {
                Object[] c = LEAVING.poll();
                int x = (Integer) c[2], z = (Integer) c[3];
                if (!leaves(c[0] == mine, x, z)) continue;
                if (letChunkGo == null) letChunkGo = Content1710.named(c[1].getClass(), "func_73241_b", int.class, int.class);
                letChunkGo.invoke(c[1], x, z);
                USED_AT.remove(place(x, z));
                n++;
            }
        } catch (Throwable t) {
            LEAVING.clear();
            if (serverTicks % 1200 == 0) System.err.println("[horizon] chunks left behind: " + t);
        }
    }

    /** The chunks Horizon has a copy of, or one is ready for (`copy`). */
    private static final Set<Long> COPIED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static java.lang.reflect.Field chunkX, chunkZ, chunkWorld;
    private static Method told;

    private static long copy(int dim, int cx, int cz) {
        return place(cx, cz) * 31 + dim;
    }

    /**
     * A block set in a chunk of theirs that Horizon has a copy of: a neighbour being decorated builds across its edge (half a
     * hobbit's hill), and their game says nothing of it for a chunk no player of theirs has been near, so the hill was not
     * there in Horizon and its people walked on air. A copy not handed over yet is made again; else the change is told.
     */
    static void placed(Object chunk, int x, int y, int z) {
        if (COPIED.isEmpty() || groundWriting || Thread.currentThread() != serverThread) return;
        try {
            if (chunkX == null) {
                Class<?> c = type("net.minecraft.world.chunk.Chunk");
                told = Content1710.named(c, "func_150802_k");
                chunkWorld = c.getField("field_76637_e");
                chunkZ = c.getField("field_76647_h");
                chunkX = c.getField("field_76635_g");
            }
            int cx = chunkX.getInt(chunk), cz = chunkZ.getInt(chunk);
            Object level = chunkWorld.get(chunk);
            if (level == world) return;
            int dim = ((Number) Content1710.field(Content1710.field(level, "field_73011_w"), "field_76574_g")).intValue();
            if (!COPIED.contains(copy(dim, cx, cz))) return;
            String key = dim + ":" + cx + "," + cz;
            if (PREFETCHED.remove(key) != null) {
                COPIED.remove(copy(dim, cx, cz));
                GUESSED.remove(key);
                CHUNKS_ASKED.remove(key);
                return;
            }
            // (Once a player has been near, their game says it itself: `listenToAllWorlds`.)
            if (Boolean.TRUE.equals(told.invoke(chunk))) return;
            synchronized (OTHER_DIRTY) {
                if (OTHER_DIRTY.size() < 400_000) OTHER_DIRTY.add(new Object[] {level, dim, cx * 16 + x, y, cz * 16 + z});
            }
        } catch (Throwable t) {
            if (failedPlaced++ < 3) System.err.println("[horizon] a block set: " + t);
        }
    }

    private static int failedPlaced;

    /** How many chunks each of their worlds has loaded ("dim:n;..."). */
    static String chunksLoaded() throws Exception {
        return (String) onServer(() -> {
            StringBuilder out = new StringBuilder();
            for (Object level : (Object[]) type("net.minecraftforge.common.DimensionManager").getMethod("getWorlds").invoke(null)) {
                out.append(Content1710.field(Content1710.field(level, "field_73011_w"), "field_76574_g")).append(':')
                        .append(((List<?>) Content1710.field(Content1710.field(level, "field_73020_y"), "field_73245_g")).size()).append(';');
            }
            return out.toString();
        });
    }

    private static boolean leaves(boolean mine, int x, int z) {
        if (mine && Math.max(Math.abs(x - sightX), Math.abs(z - sightZ)) <= Math.max(wantedNear, near) + APART) return false;
        Integer used = USED_AT.get(place(x, z));
        // Never used since this began: from now.
        if (used == null) USED_AT.put(place(x, z), used = serverTicks);
        return serverTicks - used > KEPT;
    }

    private static long place(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    private static void there() throws Exception {
        if (chunkThere != null) return;
        Class<?> provider = type("net.minecraft.world.chunk.IChunkProvider");
        loadChunk = Content1710.named(provider, "func_73158_c", int.class, int.class);
        chunkThere = Content1710.named(provider, "func_73149_a", int.class, int.class);
    }

    private static void laterChunk(Callable<Object> job) {
        CHUNK_WORK.add(new FutureTask<>(job));
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    /** The blocks at world positions "x,y,z;..." of dimension `dim` as "name|meta;..." (the chunk edges' neighbours). */
    static String blocksAt(int dim, String list) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            Class<?> w = type("net.minecraft.world.World");
            Method chunkLoaded = Content1710.named(w, "func_72899_e", int.class, int.class, int.class);
            StringBuilder out = new StringBuilder();
            String[] all = list.split(";");
            for (int n = 0; n < all.length; n++) {
                String[] c = all[n].split(",");
                if (n > 0) out.append(';');
                int x = Integer.parseInt(c[0]), y = Integer.parseInt(c[1]), z = Integer.parseInt(c[2]);
                if (!((Boolean) chunkLoaded.invoke(level, x, y, z))) continue;
                Object block = getBlock.invoke(level, x, y, z);
                out.append(nameOf.invoke(blockRegistry, block)).append('|').append(getMeta.invoke(level, x, y, z));
            }
            return out.toString();
        });
    }

    /** The world the player is in (Middle-earth when there): where its clicks, placing and breaking happen. */
    static Object here() {
        Object p = player;
        if (p != null) {
            Object level = Content1710.field(p, "field_70170_p");
            if (level != null) return level;
        }
        return world;
    }

    static String atIn(Object level, int x, int y, int z) throws Exception {
        Object block = getBlock.invoke(level, x, y, z);
        return nameOf.invoke(blockRegistry, block) + "|" + getMeta.invoke(level, x, y, z);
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
                Object block = getBlock.invoke(world, d[0], d[1], d[2]);
                int light = lightOnly(block, world, d[0], d[1], d[2]);
                String now = light > 0 ? "minecraft:light|" + light
                        : block.getClass().getSimpleName().equals("LightBlock") ? "minecraft:air|0" : at(d[0], d[1], d[2]);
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
    /** The ground Horizon has (stone standing in for it) where this world has none: what this world has is never replaced (its
     *  plants stand on their own grass), and only what was put here is taken away again. */
    private static final java.util.Set<String> GROUND_PUT = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Where Horizon's lava was put, to take it away when it is gone. */
    private static final java.util.Set<String> LAVA_PUT = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The bridge is putting (or taking away) a block of ground for Horizon's: not a change their code made, so not
     *  told back to Horizon (it became a stone block in Horizon's world, among its leaves). */
    private static volatile boolean groundWriting;

    static void ground(int x, int y, int z, boolean solid, String as) throws Exception {
        init();
        later(() -> {
            String k = key(x, y, z);
            Object here = getBlock.invoke(here(), x, y, z);
            String name = String.valueOf(nameOf.invoke(blockRegistry, here));
            if (solid) {
                boolean open = "minecraft:air".equals(name);
                if (!open) {
                    Object material = Content1710.named(type("net.minecraft.block.Block"), "func_149688_o").invoke(here);
                    open = Boolean.TRUE.equals(Content1710.named(type("net.minecraft.block.material.Material"), "func_76222_j").invoke(material))
                        && !Boolean.TRUE.equals(Content1710.named(type("net.minecraft.block.material.Material"), "func_76224_d").invoke(material));
                    // A plant of this world is not open ground (tall grass is replaceable, but a mod's plant stands there).
                    if (open && !name.startsWith("minecraft:")) open = false;
                }
                // What was put here for Horizon's ground, which is another kind of ground now (grass a sapling wants, where stone was).
                if (!open && as != null && !as.isEmpty() && GROUND_PUT.contains(k) && !name.equals(as)) open = true;
                if (open) {
                    Object put = blockByName.invoke(null, as == null || as.isEmpty() ? "minecraft:stone" : as);
                    if (put == null) put = blockByName.invoke(null, "minecraft:stone");
                    groundWriting = true;
                    try {
                        setBlock.invoke(here(), x, y, z, put, 0, 2);
                    } finally {
                        groundWriting = false;
                    }
                    GROUND_PUT.add(k);
                    LAST.put(k, at(x, y, z));
                }
            } else if ("minecraft:lava".equals(as)) {
                // Still lava, its neighbours not told (it flows in Horizon, not here).
                if (name.startsWith("minecraft:") && !"minecraft:lava".equals(name)) {
                    groundWriting = true;
                    try {
                        setBlock.invoke(here(), x, y, z, blockByName.invoke(null, "minecraft:lava"), 0, 2);
                    } finally {
                        groundWriting = false;
                    }
                    LAVA_PUT.add(k);
                    LAST.put(k, at(x, y, z));
                }
            } else if (as != null && as.startsWith("minecraft:water|")) {
                // Water beside a machine (a turbine asks how it flows), still as the lava is: with its level, told to nobody.
                int level = Integer.parseInt(as.substring(16));
                if (name.startsWith("minecraft:") && !solidHere(here) && !at(x, y, z).equals(as)) {
                    groundWriting = true;
                    try {
                        setBlock.invoke(here(), x, y, z, blockByName.invoke(null, "minecraft:water"), level, 2);
                    } finally {
                        groundWriting = false;
                    }
                    LAVA_PUT.add(k);
                    LAST.put(k, at(x, y, z));
                }
            } else if (LAVA_PUT.remove(k) && (name.endsWith("lava") || name.endsWith("water")) && name.startsWith("minecraft:")) {
                groundWriting = true;
                try {
                    setBlock.invoke(here(), x, y, z, blockByName.invoke(null, "minecraft:air"), 0, 2);
                } finally {
                    groundWriting = false;
                }
                LAST.put(k, at(x, y, z));
            } else if ((GROUND_PUT.remove(k) || solidHere(here)) && !"minecraft:air".equals(name) && name.startsWith("minecraft:")) {
                // Open in Horizon (a block broken there, a cave Horizon's terrain has and this one does not): open here too,
                // or a mob in it suffocates and paths around it. Only this world's own vanilla blocks: the mods' are kept in
                // step by themselves, and water, plants and the like are no wall.
                groundWriting = true;
                try {
                    setBlock.invoke(here(), x, y, z, blockByName.invoke(null, "minecraft:air"), 0, 2);
                } finally {
                    groundWriting = false;
                }
                LAST.put(k, at(x, y, z));
            }
            return null;
        });
    }

    /** Many `ground` at once: `x,y,z,solid,as` entries split by `;` (a mob's surroundings in one call). */
    static void grounds(String entries) throws Exception {
        for (String entry : entries.split(";")) {
            String[] p = entry.split(",", 5);
            if (p.length < 4) continue;
            ground(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), "1".equals(p[3]), p.length > 4 ? p[4] : "");
        }
    }

    /** Whether `block` is a wall to a mob (its material is solid: not air, a fluid or a plant). */
    private static boolean solidHere(Object block) throws Exception {
        Object material = Content1710.named(type("net.minecraft.block.Block"), "func_149688_o").invoke(block);
        return Boolean.TRUE.equals(Content1710.named(type("net.minecraft.block.material.Material"), "func_76220_a").invoke(material));
    }

    static void set(int x, int y, int z, String name, int meta) throws Exception {
        set(x, y, z, name, meta, "");
    }

    /** `alike`: its metadata Horizon shows as one with this (a sapling's stages), `,`-joined: one there already is left as it is. */
    static void set(int x, int y, int z, String name, int meta, String alike) throws Exception {
        init();
        later(() -> {
            Object block = blockByName.invoke(null, name);
            if (block == null) return null;
            String want = name + "|" + meta;
            Object lvl = here();
            // The same block in another of its metadata that Horizon has as one with this (a machine, a lamp's brightness, a
            // machine's ghost blocks): what is here is right. Set again, 1.7.10 breaks the one there first, and it dropped as an item.
            boolean same = getBlock.invoke(lvl, x, y, z) == block && (List.of(alike.split(",")).contains(String.valueOf(getMeta.invoke(lvl, x, y, z))) || getTile.invoke(lvl, x, y, z) != null || Tiles1710.drawnByTile(block));
            if (!same && !atIn(lvl, x, y, z).equals(want)) {
                setBlock.invoke(lvl, x, y, z, block, meta, 3);
                TILES_GIVEN.remove(tileKey(x, y, z));
            }
            if (lvl == world) LAST.put(key(x, y, z), at(x, y, z));
            return null;
        });
    }

    static String get(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            String potted = potted(getTile.invoke(here(), x, y, z));
            return potted != null ? potted : atIn(here(), x, y, z);
        });
    }

    /** The tile entity's class at the position, or "". */
    static String tile(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Object t = getTile.invoke(here(), x, y, z);
            return t == null ? "" : t.getClass().getName();
        });
    }

    /** A right click on the block, by the fake player; whether the block used it. */
    /** A screen of a mod's was asked for (`player.openGui`) since this was last cleared. */
    private static volatile boolean guiAsked, guiWatched;

    /**
     * Every mod's gui handler, watched for being asked: a screen with no container (Electrical Age's sources) leaves
     * nothing on the server to tell that the click opened it.
     */
    private static void watchGuis() {
        if (guiWatched) return;
        try {
            Class<?> registry = type("cpw.mods.fml.common.network.NetworkRegistry"), handler = type("cpw.mods.fml.common.network.IGuiHandler");
            Object all = registry.getField("INSTANCE").get(null);
            Field f = registry.getDeclaredField("serverGuiHandlers");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<Object, Object> handlers = (Map<Object, Object>) f.get(all);
            for (Map.Entry<Object, Object> e : handlers.entrySet()) {
                Object real = e.getValue();
                e.setValue(java.lang.reflect.Proxy.newProxyInstance(handler.getClassLoader(), new Class<?>[] {handler}, (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class)
                        return method.getName().equals("equals") ? proxy == args[0] : method.getName().equals("hashCode") ? System.identityHashCode(proxy) : real.toString();
                    if (method.getName().equals("getServerGuiElement")) guiAsked = true;
                    try {
                        return method.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException x) {
                        throw x.getCause();
                    }
                }));
            }
            guiWatched = true;
        } catch (Throwable t) {
            guiWatched = true;
            System.err.println("[horizon] watching the mods' screens: " + causeOf(t));
        }
    }

    /**
     * The face a click on a mod's block lands on and where on it, as its own ray trace has it for the way `who` looks:
     * {side, x, y, z within the block}. A block with a shape of its own (Electrical Age's parts, each on one face of its
     * cell) is told apart by that, not by the face of the whole cube Horizon clicked. A look that passes it by takes the
     * part it finds from the cell's middle; a block that traces as any other keeps `side`.
     */
    static float[] aim(Object level, Object block, Object who, int x, int y, int z, int side) {
        float[] as = {side, 0.5f, 0.5f, 0.5f};
        try {
            Class<?> w = type("net.minecraft.world.World"), vec = type("net.minecraft.util.Vec3");
            Method trace = Content1710.named(block.getClass(), "func_149731_a", w, int.class, int.class, int.class, vec, vec);
            if (who == null || trace.getDeclaringClass().getName().startsWith("net.minecraft.")) return as;
            Method of = Content1710.named(vec, "func_72443_a", double.class, double.class, double.class);
            double px = ((Number) Content1710.field(who, "field_70165_t")).doubleValue();
            double py = ((Number) Content1710.field(who, "field_70163_u")).doubleValue() + 1.62;
            double pz = ((Number) Content1710.field(who, "field_70161_v")).doubleValue();
            double yaw = Math.toRadians(((Number) Content1710.field(who, "field_70177_z")).doubleValue());
            double pitch = Math.toRadians(((Number) Content1710.field(who, "field_70125_A")).doubleValue());
            double dx = -Math.sin(yaw) * Math.cos(pitch), dy = -Math.sin(pitch), dz = Math.cos(yaw) * Math.cos(pitch);
            Object hit = trace.invoke(block, level, x, y, z, of.invoke(null, px, py, pz), of.invoke(null, px + dx * 6, py + dy * 6, pz + dz * 6));
            double cx = x + 0.5, cy = y + 0.5, cz = z + 0.5;
            for (int[] way : new int[][] {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}}) {
                if (hit != null) break;
                hit = trace.invoke(block, level, x, y, z, of.invoke(null, cx, cy, cz), of.invoke(null, cx + way[0] * 0.6, cy + way[1] * 0.6, cz + way[2] * 0.6));
            }
            if (hit == null) return as;
            Object at = Content1710.field(hit, "field_72307_f");
            as[0] = ((Number) Content1710.field(hit, "field_72310_e")).intValue();
            as[1] = (float) (((Number) Content1710.field(at, "field_72450_a")).doubleValue() - x);
            as[2] = (float) (((Number) Content1710.field(at, "field_72448_b")).doubleValue() - y);
            as[3] = (float) (((Number) Content1710.field(at, "field_72449_c")).doubleValue() - z);
        } catch (Throwable t) {
            System.err.println("[horizon] ray trace of " + block.getClass().getName() + ": " + causeOf(t));
        }
        return as;
    }

    /** The player's right click on a block of the mods': "gui" when it asked for one of their screens. */
    static String use(int x, int y, int z, int side, int hand) throws Exception {
        init();
        return (String) onServer(() -> {
            Object block = getBlock.invoke(here(), x, y, z);
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Field ph = player.getClass().getDeclaredField("field_71135_a");
            ph.setAccessible(true);
            if (ph.get(player) == null) throw new IllegalStateException("player setup: " + playerError + " handler null for " + player.getClass() + " " + System.identityHashCode(player));
            Method activated = Content1710.named(block.getClass(), "func_149727_a", w, int.class, int.class, int.class,
                    entityPlayer, int.class, float.class, float.class, float.class);
            // What is in the hand (a meter, a wrench): the hotbar slot Horizon's player holds.
            if (hand >= 0 && hand < 9) {
                Object inventory = Content1710.field(player, "field_71071_by");
                Content1710.setField(inventory, "field_70461_c", hand);
            }
            watchGuis();
            guiAsked = false;
            float[] on = aim(here(), block, player, x, y, z, side);
            Object result = activated.invoke(block, here(), x, y, z, player, (int) on[0], on[1], on[2], on[3]);
            if (System.getenv("HORIZON_1710_DEBUG_USE") != null) {
                System.err.println("[horizon] use " + block.getClass().getName() + " -> " + result + ", open " + Content1710.field(player, "field_71070_bA") + ", window " + Content1710.field(player, "field_71139_cq") + ", player at " + Content1710.field(player, "field_70165_t") + "," + Content1710.field(player, "field_70163_u") + "," + Content1710.field(player, "field_70161_v") + " dim " + Content1710.field(player, "field_71093_bK")
                        + ", side " + side + " aimed " + java.util.Arrays.toString(on) + ", holding " + Content1710.named(player.getClass(), "func_71045_bC").invoke(player) + ", said [" + chatLog + "]");
            }
            return guiAsked && Boolean.TRUE.equals(result) ? "gui" : String.valueOf(result);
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
            Object done = use.invoke(held, player, here(), x, y, z, side, hx, hy, hz);
            // One placed that cannot be saved is taken away again, the stack kept (as used: Horizon places none).
            if (Boolean.TRUE.equals(done) && removeUnsavable(x, y, z, side)) return String.valueOf(count);
            return Boolean.TRUE.equals(done) ? String.valueOf(Content1710.field(held, "field_77994_a")) : "false";
        });
    }

    /**
     * A tile of theirs just placed that throws as it is saved would end their game as it is next sent to the player
     * (LOTR's spawner of no creature: its empty name). Looked for where a click on that face places; whether one was.
     */
    private static boolean removeUnsavable(int x, int y, int z, int side) throws Exception {
        int[][] faces = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
        Class<?> w = type("net.minecraft.world.World"), tag = type("net.minecraft.nbt.NBTTagCompound");
        boolean removed = false;
        for (int[] o : new int[][] {{0, 0, 0}, faces[Math.floorMod(side, 6)]}) {
            int bx = x + o[0], by = y + o[1], bz = z + o[2];
            Object tile = Content1710.named(w, "func_147438_o", int.class, int.class, int.class).invoke(here(), bx, by, bz);
            if (tile == null) continue;
            try {
                Content1710.named(tile.getClass(), "func_145841_b", tag).invoke(tile, tag.getConstructor().newInstance());
            } catch (java.lang.reflect.InvocationTargetException e) {
                System.err.println("[horizon] a block of theirs that cannot be saved, taken away at " + bx + "," + by + "," + bz + ": " + causeOf(e));
                Content1710.named(w, "func_147468_f", int.class, int.class, int.class).invoke(here(), bx, by, bz);
                removed = true;
            }
        }
        return removed;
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
    /**
     * Whether a mod's machine takes a player's break into its own hands (a tile entity's block with its own
     * `Block.removedByPlayer`, Forge's). A plant or a log with one of its own drops as any block does.
     */
    static boolean breaksItself(Object block, int meta) {
        try {
            Method tiled = Content1710.named(block.getClass(), "hasTileEntity", int.class);
            if (tiled == null || !Boolean.TRUE.equals(tiled.invoke(block, meta))) return false;
            Method removed = Content1710.named(block.getClass(), "removedByPlayer", type("net.minecraft.world.World"),
                    type("net.minecraft.entity.player.EntityPlayer"), int.class, int.class, int.class, boolean.class);
            return removed != null && !removed.getDeclaringClass().getName().startsWith("net.minecraft.");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * A player's break: what the block gives, "name,meta,count,data;..." (what its own code drops lies in the world,
     * `drops`). A leading "+" when its code left a block there (one part of several was taken, or none).
     */
    static String breakBlock(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Object block = getBlock.invoke(here(), x, y, z);
            int meta = (Integer) getMeta.invoke(here(), x, y, z);
            Class<?> w = type("net.minecraft.world.World");
            StringBuilder out = new StringBuilder();
            Method drops = Content1710.named(block.getClass(), "getDrops", w, int.class, int.class, int.class, int.class, int.class);
            List<?> list = drops == null ? List.of() : (List<?>) drops.invoke(block, here(), x, y, z, meta, 0);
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
                        .append(Content1710.field(s, "field_77994_a")).append(',').append(itemData(s)).append(';');
            }
            if (player != null && breaksItself(block, meta)) {
                Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
                // Which part: the one looked at; a look that passes them by is turned to the one `aim` finds.
                float[] on = aim(here(), block, player, x, y, z, 1);
                float yaw = ((Number) Content1710.field(player, "field_70177_z")).floatValue();
                float pitch = ((Number) Content1710.field(player, "field_70125_A")).floatValue();
                double dx = x + on[1] - ((Number) Content1710.field(player, "field_70165_t")).doubleValue();
                double dy = y + on[2] - ((Number) Content1710.field(player, "field_70163_u")).doubleValue() - 1.62;
                double dz = z + on[3] - ((Number) Content1710.field(player, "field_70161_v")).doubleValue();
                Object removed;
                try {
                    Content1710.setField(player, "field_70177_z", (float) Math.toDegrees(Math.atan2(-dx, dz)));
                    Content1710.setField(player, "field_70125_A", (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
                    removed = Content1710.named(block.getClass(), "removedByPlayer", w, entityPlayer, int.class, int.class, int.class, boolean.class)
                            .invoke(block, here(), player, x, y, z, true);
                } finally {
                    Content1710.setField(player, "field_70177_z", yaw);
                    Content1710.setField(player, "field_70125_A", pitch);
                }
                boolean there = getBlock.invoke(here(), x, y, z) == block;
                // Its code left it there on purpose: kept. ("true" with the block still there: gone at the harvest.)
                if (there && !Boolean.TRUE.equals(removed)) return "+";
                if (there) setBlock.invoke(here(), x, y, z, blockByName.invoke(null, "minecraft:air"), 0, 3);
                return out.toString();
            }
            Object air = blockByName.invoke(null, "minecraft:air");
            setBlock.invoke(here(), x, y, z, air, 0, 3);
            return out.toString();
        });
    }

    /**
     * What breaking the block at x, y, z gives now (`Block.getDrops` with `fortune`, rolled by the world's random: a leaf's
     * sapling, a crop's seeds by its age), "name,meta,count;..."; the block stays (Horizon removes it, then tells the runtime).
     * "-" when the block there is not `name` (another dimension's, or not in step): Horizon's own loot table decides then.
     */
    static String blockDrops(int x, int y, int z, String name, int fortune) throws Exception {
        init();
        return (String) onServer(() -> {
            Object block = getBlock.invoke(here(), x, y, z);
            if (!name.equals(String.valueOf(nameOf.invoke(blockRegistry, block)))) return "-";
            int meta = (Integer) getMeta.invoke(here(), x, y, z);
            Class<?> w = type("net.minecraft.world.World");
            Method drops = Content1710.named(block.getClass(), "getDrops", w, int.class, int.class, int.class, int.class, int.class);
            if (drops == null) return "-";
            List<?> list = (List<?>) drops.invoke(block, here(), x, y, z, meta, fortune);
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> item = type("net.minecraft.item.Item");
            Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method itemName = Content1710.named(items.getClass(), "func_148750_c", Object.class);
            StringBuilder out = new StringBuilder();
            for (Object s : list) {
                if (s == null) continue;
                Object it = Content1710.call(Content1710.bySignature(stack, item), s);
                if (it == null) continue;
                Object damage = Content1710.call(Content1710.named(stack, "func_77960_j"), s);
                out.append(itemName.invoke(items, it)).append(',').append(damage).append(',')
                        .append(Content1710.field(s, "field_77994_a")).append(',').append(itemData(s)).append(';');
            }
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
                + Content1710.field(s, "field_77994_a") + "," + Runtime1710.quote(itemData(s)) + "]";
    }

    /**
     * The container the fake player has open, as JSON: its class, window id, and per slot
     * [x, y, stack]; "null" when none is open.
     */
    static String openContainer() throws Exception {
        init();
        return (String) onServer(() -> {
            Object c = container();
            if (System.getenv("HORIZON_1710_DEBUG_USE") != null) {
                System.err.println("[horizon] container " + c + ", open " + Content1710.field(player, "field_71070_bA") + ", player at " + Content1710.field(player, "field_70165_t") + "," + Content1710.field(player, "field_70163_u") + "," + Content1710.field(player, "field_70161_v"));
            }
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
            // What it changes is its answer: the stone base laid here is not told as changes (thousands).
            int marked;
            synchronized (DIRTY) { marked = DIRTY.size(); }
            // The runtime's world is flat: a stone base under the chunks, as the generators (ores) expect.
            Object stone = blockByName.invoke(null, "minecraft:stone");
            for (int x = cx * 16; x < cx * 16 + 32; x++) {
                for (int z = cz * 16; z < cz * 16 + 32; z++) {
                    for (int y = 3; y < 60; y++) {
                        if (getBlock.invoke(world, x, y, z) != stone) setBlock.invoke(world, x, y, z, stone, 0, 2);
                    }
                }
            }
            synchronized (DIRTY) {
                if (DIRTY.size() > marked) DIRTY.subList(marked, DIRTY.size()).clear();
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
            Object after = Content1710.named(itemType, "func_77659_a", stack, w, entityPlayer).invoke(it, held, here(), player);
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

    /**
     * Horizon's player let go of a mod's bow or crossbow `weapon` drawn `charge` ticks with `ammo`: the weapon's own code
     * shoots, as their player holding it with the ammo by it (`onPlayerStoppedUsing`; a crossbow that it left loaded is
     * fired by `onItemRightClick`). Its own projectile (LOTR's bolt, poisoned or not) goes from where Horizon's player
     * looks. Their player's inventory is as it was after. "true" when the weapon shot.
     */
    static String fire(String weapon, int weaponMeta, String ammo, int ammoMeta, int charge, String weaponData, String ammoData) throws Exception {
        init();
        return (String) onServer(() -> {
            if (player == null) return "false";
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method byName = Content1710.named(registry.getClass(), "func_82594_a", String.class);
            Object weaponItem = byName.invoke(registry, weapon), ammoItem = byName.invoke(registry, ammo);
            if (weaponItem == null || ammoItem == null) return "false";
            Object held = stack.getConstructor(itemType, int.class, int.class).newInstance(weaponItem, 1, weaponMeta);
            Object arrows = stack.getConstructor(itemType, int.class, int.class).newInstance(ammoItem, 64, ammoMeta);
            withData(held, weaponData);
            withData(arrows, ammoData);
            Object inventory = Content1710.field(player, "field_71071_by");
            Object[] main = (Object[]) Content1710.field(inventory, "field_70462_a");
            Object[] saved = main.clone();
            Field current = inventory.getClass().getDeclaredField("field_70461_c");
            current.setAccessible(true);
            int was = current.getInt(inventory);
            int before = ((java.util.List<?>) Content1710.field(here(), "field_72996_f")).size();
            try {
                java.util.Arrays.fill(main, null);
                main[0] = held;
                main[1] = arrows;
                current.setInt(inventory, 0);
                int max = (Integer) Content1710.named(itemType, "func_77626_a", stack).invoke(weaponItem, held);
                Object tagBefore = Content1710.named(stack, "func_77978_p").invoke(held);
                Content1710.named(itemType, "func_77615_a", stack, w, entityPlayer, int.class)
                        .invoke(weaponItem, held, here(), player, Math.max(0, max - Math.max(0, charge)));
                // Left loaded (a crossbow keeps its bolt until the next use): that use shoots.
                Object tagAfter = Content1710.named(stack, "func_77978_p").invoke(held);
                if (tagAfter != null && tagBefore == null) {
                    Content1710.named(itemType, "func_77659_a", stack, w, entityPlayer).invoke(weaponItem, held, here(), player);
                }
                Content1710.named(entityPlayer, "func_71041_bz").invoke(player);
            } finally {
                System.arraycopy(saved, 0, main, 0, main.length);
                current.setInt(inventory, was);
            }
            int after = ((java.util.List<?>) Content1710.field(here(), "field_72996_f")).size();
            return after > before ? "true" : "false";
        });
    }

    /** The slot of the item the bridge's player holds in use (a bow drawn), -1 for none; the server tick it began. */
    private static int useSlot = -1;
    private static int useBegan;

    /**
     * Horizon's player starts using its item in slot `slot` (its inventory put in first): `onItemRightClick` as the
     * game's right click. "using" when the item went into use (a bow drawn: `useStop` lets it go), else what
     * `rightClick` answers (the stack after, or "").
     */
    static String useStart(int slot) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Object inventory = Content1710.field(player, "field_71071_by");
            Field current = inventory.getClass().getDeclaredField("field_70461_c");
            current.setAccessible(true);
            current.set(inventory, slot);
            Object held = Content1710.named(inventory.getClass(), "func_70301_a", int.class).invoke(inventory, slot);
            if (held == null) return "";
            Object it = Content1710.call(Content1710.bySignature(stack, itemType), held);
            Object after = Content1710.named(itemType, "func_77659_a", stack, w, entityPlayer).invoke(it, held, here(), player);
            Content1710.named(inventory.getClass(), "func_70299_a", int.class, stack).invoke(inventory, slot, after);
            if (Content1710.field(player, "field_71074_e") != null) {
                useSlot = slot;
                useBegan = serverTicks;
                return "using";
            }
            if (after == null || (Integer) Content1710.field(after, "field_77994_a") <= 0) return "";
            Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Object back = Content1710.call(Content1710.bySignature(stack, itemType), after);
            return Content1710.named(registry.getClass(), "func_148750_c", Object.class).invoke(registry, back) + ","
                    + Content1710.call(Content1710.named(stack, "func_77960_j"), after) + "," + Content1710.field(after, "field_77994_a");
        });
    }

    /** The item in use is let go (the use key released): `onPlayerStoppedUsing` with the ticks left (a bow fires). */
    static String useStop() throws Exception {
        init();
        return (String) onServer(() -> {
            if (useSlot < 0) return "";
            int slot = useSlot;
            useSlot = -1;
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entityPlayer = type("net.minecraft.entity.player.EntityPlayer");
            Object inventory = Content1710.field(player, "field_71071_by");
            Object held = Content1710.named(inventory.getClass(), "func_70301_a", int.class).invoke(inventory, slot);
            Content1710.named(entityPlayer, "func_71041_bz").invoke(player);
            if (held == null) return "";
            Object it = Content1710.call(Content1710.bySignature(stack, itemType), held);
            int max = (Integer) Content1710.named(itemType, "func_77626_a", stack).invoke(it, held);
            int left = Math.max(0, max - (serverTicks - useBegan));
            Content1710.named(itemType, "func_77615_a", stack, w, entityPlayer, int.class).invoke(it, held, here(), player, left);
            if ((Integer) Content1710.field(held, "field_77994_a") <= 0) {
                Content1710.named(inventory.getClass(), "func_70299_a", int.class, stack).invoke(inventory, slot, (Object) null);
            }
            return "let go";
        });
    }

    private static String tileHex(Object t) throws Exception {
        Class<?> nbt = type("net.minecraft.nbt.NBTTagCompound");
        Object tag = nbt.getConstructor().newInstance();
        Content1710.named(type("net.minecraft.tileentity.TileEntity"), "func_145841_b", nbt).invoke(t, tag);
        return hexOf(tag);
    }

    private static String hexOf(Object tag) throws Exception {
        Class<?> nbt = type("net.minecraft.nbt.NBTTagCompound");
        byte[] bytes = (byte[]) Content1710.named(type("net.minecraft.nbt.CompressedStreamTools"), "func_74798_a", nbt).invoke(null, tag);
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return hex.toString();
    }

    /** The tile entity at a position as NBT (gzip) in hex, or "" when there is none or it saves nothing. */
    static String tileData(int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Object t = getTile.invoke(here(), x, y, z);
            return t == null ? "" : tileHex(t);
        });
    }

    /** Every loaded tile entity of the world: `x,y,z=hex;`. */
    /** What {@link #sides} said last of each place. */
    private static final Map<String, String> SIDES = new java.util.HashMap<>();
    private static int sidesAsked;

    /**
     * The faces that have a part in the blocks made of up to six (Electrical Age's six nodes), as their node
     * says: `x,y,z=faces;` for those that changed, every one now and then (a chunk that came since). A face is its
     * first letter; `v`: whatever is on the floor fills the block. After a comma how bright it is, in four steps.
     */
    static String sides() throws Exception {
        init();
        return (String) onServer(() -> {
            boolean all = ++sidesAsked % 20 == 0;
            StringBuilder out = new StringBuilder();
            java.util.Set<String> here = new java.util.HashSet<>();
            for (Object t : new ArrayList<>((List<?>) Content1710.field(world, "field_147482_g"))) {
                if (!t.getClass().getSimpleName().startsWith("SixNode")) continue;
                int x = ((Number) Content1710.field(t, "field_145851_c")).intValue(), y = ((Number) Content1710.field(t, "field_145848_d")).intValue(),
                        z = ((Number) Content1710.field(t, "field_145849_e")).intValue();
                String faces;
                try {
                    Object block = getBlock.invoke(world, x, y, z);
                    int light = ((Number) Content1710.named(type("net.minecraft.block.Block"), "getLightValue",
                            type("net.minecraft.world.IBlockAccess"), int.class, int.class, int.class).invoke(block, world, x, y, z)).intValue();
                    faces = faces(t) + "," + (light <= 2 ? 0 : light <= 7 ? 5 : light <= 12 ? 10 : 15);
                } catch (Throwable e) {
                    continue;
                }
                String at = x + "," + y + "," + z;
                here.add(at);
                if (!faces.equals(SIDES.put(at, faces)) || all) out.append(at).append('=').append(faces).append(';');
            }
            SIDES.keySet().retainAll(here);
            return out.toString();
        });
    }

    /** The faces of a six node with a part: `getNode()`, and of it `getSideEnable(Direction)`. */
    private static String faces(Object tile) throws Exception {
        Object node = tile.getClass().getMethod("getNode").invoke(tile);
        if (node == null) return "";
        StringBuilder out = new StringBuilder();
        java.lang.reflect.Method enabled = null;
        for (java.lang.reflect.Method m : node.getClass().getMethods()) if (m.getName().equals("getSideEnable") && m.getParameterCount() == 1) enabled = m;
        if (enabled == null) return "";
        String[][] letters = {{"YN", "d"}, {"XP", "e"}, {"ZN", "n"}, {"ZP", "s"}, {"YP", "u"}, {"XN", "w"}};
        for (String[] letter : letters) {
            Object face = enabled.getParameterTypes()[0].getField(letter[0]).get(null);
            if (Boolean.TRUE.equals(enabled.invoke(node, face))) out.append(letter[1]);
        }
        try {
            if (Boolean.TRUE.equals(node.getClass().getMethod("hasVolume").invoke(node))) out.append('v');
        } catch (NoSuchMethodException e) {
            // Every part of its is flat.
        }
        return out.toString();
    }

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
                    // Horizon's copy is of this one: never given back to it.
                    TILES_GIVEN.add("0:" + key(((Number) x).intValue(), ((Number) y).intValue(), ((Number) z).intValue()));
                } catch (Throwable e) {
                    // a tile that does not save
                }
            }
            return out.toString();
        });
    }

    /** What a chest or other inventory tile of dimension `dim` holds (the loot its structure's code put in): `slot,item,meta,count;...`. */
    static String contents(int dim, int x, int y, int z) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            Object t = getTile.invoke(level, x, y, z);
            Class<?> inventory = type("net.minecraft.inventory.IInventory");
            if (t == null) return "";
            // A sign: its four lines ("sign:" then the lines between unit separators).
            if (type("net.minecraft.tileentity.TileEntitySign").isInstance(t)) {
                Object lines = Content1710.field(t, "field_145915_a");
                StringBuilder text = new StringBuilder("sign:");
                if (lines instanceof String[] l) {
                    for (int i = 0; i < l.length; i++) text.append(i == 0 ? "" : "\u001f").append(l[i] == null ? "" : l[i]);
                }
                return text.toString();
            }
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Class<?> item = type("net.minecraft.item.Item");
            Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method itemName = null;
            for (Method m : items.getClass().getMethods()) {
                if (m.getName().equals("func_148750_c") && m.getParameterTypes().length == 1) itemName = m;
            }
            // A tile that is not an inventory but holds stacks of its own (a plate's food): its stack fields are its slots.
            java.util.List<Object> held = new ArrayList<>();
            int size;
            Method at = null;
            if (inventory.isInstance(t)) {
                size = (Integer) Content1710.named(inventory, "func_70302_i_").invoke(t);
                at = Content1710.named(inventory, "func_70301_a", int.class);
            } else {
                for (Class<?> k = t.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                    for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                        if (f.getType() != stack || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        f.setAccessible(true);
                        held.add(f.get(t));
                    }
                }
                size = held.size();
            }
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < size; i++) {
                Object st = at != null ? at.invoke(t, i) : held.get(i);
                if (st == null) continue;
                Object it = Content1710.call(Content1710.bySignature(stack, item), st);
                if (it == null) continue;
                out.append(i).append(',').append(itemName.invoke(items, it)).append(',')
                        .append(Content1710.call(Content1710.named(stack, "func_77960_j"), st)).append(',')
                        .append(Content1710.field(st, "field_77994_a")).append(',').append(itemData(st)).append(';');
            }
            return out.toString();
        });
    }

    /** Gives the tile entity at a position the data `tileData` returned (after its block is set). */
    static String setTileData(int x, int y, int z, String hex) throws Exception {
        init();
        return (String) onServer(() -> tileDataNow(x, y, z, hex));
    }

    /** `setTileData` after what was asked before it (the block it is of), not waited for. */
    static void setTileDataLater(int x, int y, int z, String hex) throws Exception {
        init();
        // Horizon's copy is some seconds old: only for a tile just made, or not given its data since the world was opened. One at
        // work was turned back by it at each click (what had just been put in came back, and what was taken out).
        // (Horizon keeps the overworld's only.)
        later(() -> here() == world && TILES_GIVEN.add(tileKey(x, y, z)) ? tileDataNow(x, y, z, hex) : "kept");
    }

    /** The places whose tiles were given Horizon's copy of their data in this save (server thread). */
    private static final Set<String> TILES_GIVEN = new java.util.HashSet<>();

    private static String tileKey(int x, int y, int z) throws Exception {
        return Content1710.field(Content1710.field(here(), "field_73011_w"), "field_76574_g") + ":" + key(x, y, z);
    }

    private static Object tagFrom(String hex) throws Exception {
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
            return tag;
    }

    /** A stack's own data (a LOTR modifier, what a pouch holds) as `hexOf`, "" for none. */
    static String itemData(Object stack) throws Exception {
        Object tag = Content1710.named(type("net.minecraft.item.ItemStack"), "func_77978_p").invoke(stack);
        return tag == null ? "" : hexOf(tag);
    }

    static void withData(Object stack, String hex) throws Exception {
        if (stack == null || hex == null || hex.isEmpty()) return;
        Object tag = tagFrom(hex);
        if (tag != null) {
            Content1710.named(type("net.minecraft.item.ItemStack"), "func_77982_d", type("net.minecraft.nbt.NBTTagCompound")).invoke(stack, tag);
        }
    }

    private static String tileDataNow(int x, int y, int z, String hex) throws Exception {
            Object t = getTile.invoke(here(), x, y, z);
            if (t == null) return "false";
            Class<?> nbt = type("net.minecraft.nbt.NBTTagCompound");
            Object tag = tagFrom(hex);
            if (tag == null) return "false";
            // The position the tile was saved at is the one it is now at: its x, y, z keys are the ones it holds.
            for (String key : new String[] {"x", "y", "z"}) {
                Content1710.named(nbt, "func_74768_a", String.class, int.class).invoke(tag, key, key.equals("x") ? x : key.equals("y") ? y : z);
            }
            Content1710.named(type("net.minecraft.tileentity.TileEntity"), "func_145839_a", nbt).invoke(t, tag);
            // Told to their client, which draws it (an armour stand's armour was not on it after the world was loaded).
            Content1710.named(type("net.minecraft.world.World"), "func_147471_g", int.class, int.class, int.class).invoke(here(), x, y, z);
            return "true";
    }

    /**
     * The living entities of the world except the player, as `id,name,x,y,z,yaw,pitch,health,width,height;`
     * (name is FML's entity name: `LOTR.Hobbit`, `Zombie`).
     */
    /** Their world's entities as each server tick left them, when Horizon asks for them (`entities`): read then at once,
     *  never waiting for a tick of theirs to end (every call to the server thread waited for its tick, a Horizon tick's
     *  worth now and then). */
    private static volatile String entitiesReady;
    private static volatile long entitiesWanted;

    static String entities() throws Exception {
        init();
        entitiesWanted = System.nanoTime();
        String ready = entitiesReady;
        if (ready != null) return ready;
        return (String) onServer(World1710::entitiesNow);
    }

    /** `entities` made now, on the server thread: kept at a tick's end while Horizon reads them. */
    private static void entitiesAtTickEnd() {
        if (System.nanoTime() - entitiesWanted > 2_000_000_000L) {
            entitiesReady = null;
            return;
        }
        try {
            entitiesReady = entitiesNow();
        } catch (Throwable t) {
            entitiesReady = null;
        }
    }

    private static String entitiesNow() throws Exception {
        Class<?> living = type("net.minecraft.entity.EntityLivingBase");
        Class<?> entity = type("net.minecraft.entity.Entity");
        Class<?> players = type("net.minecraft.entity.player.EntityPlayer");
        Method nameOf = Content1710.named(type("net.minecraft.entity.EntityList"), "func_75621_b", entity);
        Method health = Content1710.named(living, "func_110143_aJ");
        Class<?> items = type("net.minecraft.entity.item.EntityItem");
        Class<?> orbs = type("net.minecraft.entity.item.EntityXPOrb");
        Object level = player != null ? Content1710.field(player, "field_70170_p") : world;
        List<?> all = (List<?>) Content1710.field(level, "field_72996_f");
        StringBuilder out = new StringBuilder();
        double px = player != null ? ((Number) Content1710.field(player, "field_70165_t")).doubleValue() : 0;
        double pz = player != null ? ((Number) Content1710.field(player, "field_70161_v")).doubleValue() : 0;
        for (Object e : new ArrayList<>(all)) {
            // Every entity of the mods' world but players and loose items and orbs (Horizon has its own).
            if (players.isInstance(e) || items.isInstance(e) || orbs.isInstance(e) || GHOST_SET.contains(e)) continue;
            // Only those near the player: Horizon shows no farther, and hundreds of far ones made every turn slow.
            if (player != null && (Math.abs(((Number) Content1710.field(e, "field_70165_t")).doubleValue() - px) > 96
                    || Math.abs(((Number) Content1710.field(e, "field_70161_v")).doubleValue() - pz) > 96)) continue;
            if (Boolean.TRUE.equals(Content1710.field(e, "field_70128_L"))) continue;
            Object name = nameOf == null ? null : nameOf.invoke(null, e);
            if (name == null) continue;
            // A vanilla horse's kind (donkey, mule, undead): Horizon has a mob for each (a mod's own horse stays the mod's).
            if ("EntityHorse".equals(String.valueOf(name))) {
                try {
                    Object kind = Content1710.named(e.getClass(), "func_110265_bP").invoke(e);
                    name = switch (kind instanceof Integer k ? k : 0) { case 1 -> "EntityHorse.Donkey"; case 2 -> "EntityHorse.Mule"; case 3 -> "EntityHorse.Zombie"; case 4 -> "EntityHorse.Skeleton"; default -> name; };
                } catch (Throwable t) {
                    // a plain horse
                }
            }
            out.append(Content1710.field(e, "field_145783_c")).append(',').append(name);
            // A projectile's yaw is its flight's `atan2(x, z)`, the other way round from a mob's facing (its renderer
            // turns by yaw - 90, a mob's by 180 - yaw): told as a mob's, so its model turns the way it flies.
            boolean projectile = !living.isInstance(e) && type("net.minecraft.entity.IProjectile").isInstance(e);
            for (String f : new String[] {"field_70165_t", "field_70163_u", "field_70161_v", "field_70177_z", "field_70125_A"}) {
                double value = ((Number) Content1710.field(e, f)).doubleValue();
                if (projectile && f.equals("field_70177_z")) value = -value;
                out.append(',');
                fixed(out, value, 1000);
            }
            out.append(',');
            fixed(out, living.isInstance(e) ? ((Number) health.invoke(e)).doubleValue() : 0.0, 10);
            for (String f : new String[] {"field_70130_N", "field_70131_O"}) {
                Object v = Content1710.field(e, f);
                out.append(',');
                fixed(out, v == null ? 0.6 : ((Number) v).doubleValue(), 100);
            }
            out.append(',').append(living.isInstance(e) ? 1 : 0);
            // Its body's and head's turn (`renderYawOffset`, `rotationYawHead`: the body turns slowly after the head).
            if (living.isInstance(e)) {
                for (String f : new String[] {"field_70761_aq", "field_70759_as"}) {
                    Object v = Content1710.field(e, f);
                    out.append(',');
                    fixed(out, v == null ? 0.0 : ((Number) v).doubleValue(), 100);
                }
                // Whether it is swinging its arm (`isSwingInProgress`).
                out.append(',').append(Boolean.TRUE.equals(Content1710.field(e, "field_82175_bq")) ? 1 : 0);
                // Its own id, the same after its world is loaded again (`getUniqueID`).
                out.append(',').append(Content1710.named(entity, "func_110124_au").invoke(e));
            } else {
                // A thing's own box, from where it is (a banner on a wall hangs below it, flat to the wall), and whether the
                // crosshair meets it (`canBeCollidedWith`: a banner, not an arrow).
                Object box = Content1710.field(e, "field_70121_D");
                String[] at = {"field_70165_t", "field_70163_u", "field_70161_v"};
                String[] sides = {"field_72340_a", "field_72338_b", "field_72339_c", "field_72336_d", "field_72337_e", "field_72334_f"};
                for (int i = 0; i < 6; i++) {
                    out.append(',');
                    fixed(out, ((Number) Content1710.field(box, sides[i])).doubleValue() - ((Number) Content1710.field(e, at[i % 3])).doubleValue(), 1000);
                }
                out.append(',').append(Boolean.TRUE.equals(Content1710.named(entity, "func_70067_L").invoke(e)) ? 1 : 0);
            }
            out.append(';');
        }
        Popups1710.list(out);
        Tiles1710.list(out);
        Particles1710.list(out);
        return out.toString();
    }


    /** `value` to the decimals of `scale` (10, 100, 1000), as `%.Nf` writes it but without a Formatter each (the
     *  entities' snapshot wrote thousands a tick on the server thread; docs/bridge-performance.md S7). */
    static void fixed(StringBuilder out, double value, int scale) {
        if (!Double.isFinite(value)) {
            out.append('0');
            return;
        }
        long r = Math.round(value * scale);
        if (r < 0) {
            out.append('-');
            r = -r;
        }
        out.append(r / scale).append('.');
        long frac = r % scale;
        for (int digit = scale / 10; digit > 1 && frac < digit; digit /= 10) out.append('0');
        out.append(frac);
    }

    /**
     * The model a mob's renderer draws, as a static mesh in its default pose: `texture|x,y,z,u,v,nx,ny,nz;...` (four
     * vertices a quad, in render space: facing south, 1 unit a block, feet at 0; the caller turns it by 180 - yaw). Empty when
     * the renderer is not a living one or its model has no boxes.
     */
    static String model(int id) throws Exception {
        init();
        // Through the entity's own renderer, as the game draws it (any renderer, living or not); else from the model's boxes.
        Object target = onServer(() -> entityById(id));
        if (target != null && !renderStalled) {
            try {
                String drawn = (String) Gui1710.onRender(() -> drawnModel(target));
                if (drawn != null && !drawn.isEmpty()) return drawn;
            } catch (Throwable t) {
                // A render thread that does not answer is not waited for again.
                if (t instanceof java.util.concurrent.TimeoutException) renderStalled = true;
                Throwable c = t;
                while (c.getCause() != null) c = c.getCause();
                StackTraceElement[] at = c.getStackTrace();
                System.err.println("[horizon] model by renderer: " + c + (at.length > 0 ? " at " + at[0] + (at.length > 1 ? " / " + at[1] : "") : ""));
            }
        }
        return boxModel(id);
    }

    private static volatile boolean renderStalled;

    /** Models drawn off the call (`modelAsk`): their game's render thread draws at its next frame, which a caller would
     *  wait for (a frame of the hidden client, and the server's tick before it: tens of milliseconds, more when it is
     *  busy); Horizon's tick asked for it and waited, one model at a time. */
    private static final Map<Integer, String> MODELS_READY = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<Integer> MODELS_ASKED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.ExecutorService MODELLER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Horizon models");
        t.setDaemon(true);
        return t;
    });

    private static final Map<String, String> TEXTURES_READY = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> TEXTURES_READ = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Entity `id`'s model as `model` answers it, once drawn; "?" while it is being drawn (ask again later). */
    static String modelAsk(int id) {
        if (id == Particles1710.ID) return Particles1710.model();
        if (Popups1710.is(id)) return Popups1710.model(id);
        if (Tiles1710.is(id)) return Tiles1710.model(id);
        String ready = MODELS_READY.remove(id);
        if (ready != null) {
            MODELS_ASKED.remove(id);
            return ready;
        }
        if (!MODELS_ASKED.add(id)) return "?";
        // Asked for and never collected (the entity went): forgotten.
        if (MODELS_ASKED.size() > 1024) {
            MODELS_ASKED.clear();
            MODELS_READY.clear();
            MODELS_ASKED.add(id);
        }
        MODELLER.execute(() -> {
            String made;
            try {
                made = model(id);
            } catch (Throwable t) {
                made = "";
            }
            // The pictures it is drawn with, read now: Horizon asks for one it has not had right after, and waited for it (a
            // whole atlas read back from the driver, for the first mob with something in its hand: tens of milliseconds).
            if (made != null) {
                for (String layer : made.split("\u001e")) {
                    int bar = layer.indexOf('|'), colon = layer.indexOf(':');
                    if (colon < 1 || bar < colon || !TEXTURES_READ.add(layer.substring(0, bar))) continue;
                    try {
                        TEXTURES_READY.put(layer.substring(0, bar), textureNow(layer.substring(0, colon), layer.substring(colon + 1, bar)));
                    } catch (Throwable t) {
                        // read when asked for
                    }
                }
            }
            MODELS_READY.put(id, made == null ? "" : made);
        });
        return "?";
    }

    /**
     * Saves now what the 1.7.10 server keeps (its players' data, every world's chunks; `WorldEvent.Save`, on which LOTR writes
     * its alignment, fast travel and quests), as Horizon saves its own world: a quit or crash right after loses nothing.
     */
    static String saveNow() throws Exception {
        init();
        if (server == null) return "none";
        return (String) onServer(() -> {
            Object players = Content1710.call(Content1710.named(server.getClass(), "func_71203_ab"), server);
            if (players != null) Content1710.call(Content1710.named(players.getClass(), "func_72389_g"), players);
            java.util.Set<Object> worlds = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            Object[] vanilla = (Object[]) Content1710.field(server, "field_71305_c");
            if (vanilla != null) for (Object w : vanilla) if (w != null) worlds.add(w);
            try {
                for (Object w : (Object[]) type("net.minecraftforge.common.DimensionManager").getMethod("getWorlds").invoke(null)) if (w != null) worlds.add(w);
            } catch (Throwable t) {
                // the vanilla three
            }
            // A mod's player data shared under the viewer's ids (LOTR's): every id's file written, not only the first one's
            // (its "changed" mark is cleared by the first, and the others' files would stay as they were).
            try {
                Class<?> levelData = type("lotr.common.LOTRLevelData");
                Method saveData = levelData.getMethod("saveData", java.util.UUID.class);
                java.util.Set<java.util.UUID> ids = new java.util.HashSet<>(viewerIds(java.util.UUID.nameUUIDFromBytes("horizon-viewer".getBytes())));
                if (player != null) ids.add((java.util.UUID) Content1710.named(type("net.minecraft.entity.Entity"), "func_110124_au").invoke(player));
                for (java.util.UUID id : ids) saveData.invoke(null, id);
            } catch (ClassNotFoundException e) {
                // no LOTR
            } catch (Throwable t) {
                System.err.println("[horizon] saving the shared player data: " + t);
            }
            Class<?> progress = type("net.minecraft.util.IProgressUpdate");
            int saved = 0;
            for (Object w : worlds) {
                try {
                    Content1710.named(w.getClass(), "func_73044_a", boolean.class, progress).invoke(w, true, null);
                    saved++;
                } catch (Throwable t) {
                    System.err.println("[horizon] saving a world: " + t);
                }
            }
            return "saved " + saved;
        });
    }

    /**
     * Whether the mods cancel a hit of kind `kind` (Horizon's damage type, `arrow`, `in_fire`...) on Horizon's player
     * wearing `worn` (`name|meta` per armour slot, boots first; empty for none): that armour is put on the bridge's
     * player for the moment, and Forge's `LivingAttackEvent` is fired with the hit as 1.7.10 has it. Nothing is hurt.
     * "canceled" or "".
     */
    static String armorAttack(String kind, double amount, String worn) throws Exception {
        init();
        if (player == null) return "";
        return (String) onServer(() -> {
            Class<?> stackType = type("net.minecraft.item.ItemStack");
            Class<?> itemType = type("net.minecraft.item.Item");
            Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method byName = Content1710.named(items.getClass(), "func_82594_a", String.class);
            Object inventory = Content1710.field(player, "field_71071_by");
            Object[] armor = (Object[]) Content1710.field(inventory, "field_70460_b");
            Object[] was = armor.clone();
            String[] slots = worn.split(";", -1);
            try {
                for (int i = 0; i < armor.length; i++) {
                    armor[i] = null;
                    if (i >= slots.length || slots[i].isEmpty()) continue;
                    String[] p = slots[i].split("\\|", -1);
                    Object item = byName.invoke(items, p[0]);
                    int meta = p.length < 2 ? 0 : Integer.parseInt(p[1]);
                    if (item != null) {
                        armor[i] = stackType.getConstructor(itemType, int.class, int.class).newInstance(item, 1, meta);
                        if (p.length > 2) withData(armor[i], p[2]);
                    }
                }
                Object source = damageSource(kind);
                Class<?> living = type("net.minecraft.entity.EntityLivingBase");
                Class<?> event = type("net.minecraftforge.event.entity.living.LivingAttackEvent");
                Object fired = event.getConstructor(living, type("net.minecraft.util.DamageSource"), float.class).newInstance(player, source, (float) amount);
                Object bus = type("net.minecraftforge.common.MinecraftForge").getField("EVENT_BUS").get(null);
                boolean canceled = (Boolean) bus.getClass().getMethod("post", type("cpw.mods.fml.common.eventhandler.Event")).invoke(bus, fired);
                return canceled ? "canceled" : "";
            } finally {
                System.arraycopy(was, 0, armor, 0, armor.length);
            }
        });
    }

    /** Horizon's damage type as a 1.7.10 `DamageSource` (a projectile's with an arrow as what hit, an attack's, fire...). */
    static Object damageSource(String kind) throws Exception {
        Class<?> sourceType = type("net.minecraft.util.DamageSource");
        java.util.function.Function<String, Object> named = f -> {
            try {
                return sourceType.getField(f).get(null);
            } catch (Exception e) {
                return null;
            }
        };
        Object fixed = switch (kind) {
            case "in_fire", "campfire" -> named.apply("field_76372_a");
            case "on_fire" -> named.apply("field_76370_b");
            case "lava", "hot_floor" -> named.apply("field_76371_c");
            case "in_wall" -> named.apply("field_76368_d");
            case "drown" -> named.apply("field_76369_e");
            case "starve" -> named.apply("field_76366_f");
            case "cactus", "sweet_berry_bush" -> named.apply("field_76367_g");
            case "fall", "fly_into_wall", "stalagmite" -> named.apply("field_76379_h");
            case "out_of_world", "outside_border" -> named.apply("field_76380_i");
            case "magic", "indirect_magic" -> named.apply("field_76376_m");
            case "wither" -> named.apply("field_82727_n");
            case "falling_anvil", "falling_block" -> named.apply("field_82728_o");
            default -> null;
        };
        if (fixed != null) return fixed;
        Class<?> entity = type("net.minecraft.entity.Entity");
        boolean projectile = switch (kind) {
            case "arrow", "trident", "thrown", "mob_projectile", "fireball", "unattributed_fireball", "wither_skull", "spit", "wind_charge" -> true;
            default -> false;
        };
        if (projectile) {
            // What hit is an arrow (not in a world), who shot it not known: an indirect, projectile source as 1.7.10's arrows make.
            Object world = Content1710.field(player, "field_70170_p");
            Object arrow = type("net.minecraft.entity.projectile.EntityArrow").getConstructor(type("net.minecraft.world.World")).newInstance(world);
            Object source = type("net.minecraft.util.EntityDamageSourceIndirect").getConstructor(String.class, entity, entity)
                    .newInstance(kind.contains("fireball") ? "fireball" : "arrow", arrow, null);
            Content1710.named(sourceType, "func_76349_b").invoke(source);
            if (kind.contains("fireball")) Content1710.named(sourceType, "func_76361_j").invoke(source);
            return source;
        }
        if (kind.contains("explosion")) {
            Object source = sourceType.getConstructor(String.class).newInstance("explosion");
            Content1710.named(sourceType, "func_94540_d").invoke(source);
            return source;
        }
        if (kind.endsWith("_attack") || kind.equals("sting")) {
            return type("net.minecraft.util.EntityDamageSource").getConstructor(String.class, entity).newInstance("mob", null);
        }
        return named.apply("field_76377_j");
    }

    /** The client's copy of entity `id` (with what only the client keeps: LOTR's quest offer mark), or null. */
    static Object clientEntity(int id) {
        try {
            Object mc = Content1710.named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object level = mc == null ? null : Content1710.field(mc, "field_71441_e");
            return level == null ? null : Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(level, id);
        } catch (Throwable t) {
            return null;
        }
    }

    /** The public `client...` fields of an entity's parts (its fields' objects of a mod's class: LOTR's `questInfo`). */
    private static List<Object[]> clientParts(Object entity) {
        List<Object[]> out = new ArrayList<>();
        for (Class<?> c = entity.getClass(); c != null && !c.getName().startsWith("net.minecraft."); c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || f.getType().getName().startsWith("java.")) continue;
                try {
                    f.setAccessible(true);
                    Object part = f.get(entity);
                    if (part == null) continue;
                    for (Field g : part.getClass().getFields()) {
                        int m = g.getModifiers();
                        if (g.getName().startsWith("client") && !java.lang.reflect.Modifier.isStatic(m) && !java.lang.reflect.Modifier.isFinal(m)) {
                            out.add(new Object[] {f, g});
                        }
                    }
                } catch (Throwable t) {
                    // a field that can't be read
                }
            }
        }
        return out;
    }

    /** The client's state of entity `id` put on `target` (to be drawn as the client sees it); what to put back after. */
    static List<Object[]> lendClientState(Object target, int id) {
        List<Object[]> undo = new ArrayList<>();
        Object client = clientEntity(id);
        if (client == null || client.getClass() != target.getClass()) return undo;
        for (Object[] p : clientParts(target)) {
            try {
                Field f = (Field) p[0], g = (Field) p[1];
                Object to = f.get(target), from = f.get(client);
                if (to == null || from == null || to.getClass() != from.getClass()) continue;
                undo.add(new Object[] {g, to, g.get(to)});
                g.set(to, g.get(from));
            } catch (Throwable t) {
                // left as it is
            }
        }
        return undo;
    }

    static void putBack(List<Object[]> undo) {
        for (Object[] u : undo) {
            try {
                ((Field) u[0]).set(u[1], u[2]);
            } catch (Throwable t) {
                // as it is
            }
        }
    }

    /** Whether LOTR's renderer draws its quest book over `target` now (LOTRNPCRendering.renderQuestBook's condition): the
     *  client's player has a quest from it, it isn't speaking, and it is near. */
    private static boolean questBook(Object target) {
        try {
            Class<?> npc = type("lotr.common.entity.npc.LOTREntityNPC");
            if (!npc.isInstance(target)) return false;
            Object mc = Content1710.named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object player = Content1710.field(mc, "field_71439_g"), viewer = Content1710.field(mc, "field_71451_h");
            if (player == null || viewer == null) return false;
            float away = ((Number) Content1710.named(type("net.minecraft.entity.Entity"), "func_70032_d", type("net.minecraft.entity.Entity"))
                    .invoke(viewer, target)).floatValue();
            Field range = type("lotr.common.quest.LOTRMiniQuest").getField("RENDER_HEAD_DISTANCE");
            if (away > range.getDouble(null)) return false;
            if (Boolean.TRUE.equals(type("lotr.client.LOTRSpeechClient").getMethod("hasSpeech", npc).invoke(null, target))) return false;
            Object data = type("lotr.common.LOTRLevelData").getMethod("getData", type("net.minecraft.entity.player.EntityPlayer")).invoke(null, player);
            Object quests = data.getClass().getMethod("getMiniQuestsForEntity", npc, boolean.class).invoke(data, target, true);
            return quests instanceof List<?> list && !list.isEmpty();
        } catch (ClassNotFoundException e) {
            return false;
        } catch (Throwable t) {
            if (!questBookFailed) System.err.println("[horizon] quest book: " + t);
            questBookFailed = true;
            return false;
        }
    }

    private static boolean questBookFailed;

    /** The client's state of entity `id` as text, for its look's key. */
    private static String clientStateKey(int id) {
        Object client = clientEntity(id);
        if (client == null) return "";
        StringBuilder key = new StringBuilder();
        for (Object[] p : clientParts(client)) {
            try {
                Object part = ((Field) p[0]).get(client);
                key.append(((Field) p[1]).getName()).append('=').append(((Field) p[1]).get(part)).append(' ');
            } catch (Throwable t) {
                // left out
            }
        }
        return key.toString();
    }

    /** Entity `id` in any of the server's worlds. */
    static Object entityById(int id) throws Exception {
        Object[] worlds = (Object[]) Content1710.field(server, "field_71305_c");
        if (worlds == null) return null;
        for (Object level : worlds) {
            if (level == null) continue;
            for (Object e : new ArrayList<>((List<?>) Content1710.field(level, "field_72996_f"))) {
                if (((Number) Content1710.field(e, "field_145783_c")).intValue() == id) return e;
            }
        }
        // The dimensions Forge keeps besides the vanilla three.
        try {
            Object[] all = (Object[]) type("net.minecraftforge.common.DimensionManager").getMethod("getWorlds").invoke(null);
            for (Object level : all) {
                for (Object e : new ArrayList<>((List<?>) Content1710.field(level, "field_72996_f"))) {
                    if (((Number) Content1710.field(e, "field_145783_c")).intValue() == id) return e;
                }
            }
        } catch (Throwable t) {
            // none
        }
        return null;
    }

    static void setField(Object on, String name, Object value) {
        // The field found once for its class (`Content1710.fieldOf`), not looked for up the classes each time.
        Content1710.setField(on, name, value);
    }

    private static boolean renderInfoFailed;

    /**
     * What `EntityRenderer.renderWorld` tells the entity and block entity renderers each frame (render thread), the
     * client's world, viewer, textures, font and options: that method is skipped in the hidden client (it draws no world),
     * and without them `RenderManager` drew no entity at all in a screen (LOTR's NPC talk screen, its shields screen) and
     * a renderer's name tag failed on the missing font.
     */
    static void renderInfo() {
        try {
            Class<?> mcType = type("net.minecraft.client.Minecraft");
            Object mc = Content1710.named(mcType, "func_71410_x").invoke(null);
            if (mc == null) return;
            Object world = Content1710.field(mc, "field_71441_e");
            Object viewer = Content1710.field(mc, "field_71451_h");
            if (viewer == null) viewer = Content1710.field(mc, "field_71439_g");
            Object textures = Content1710.call(Content1710.named(mcType, "func_110434_K"), mc);
            Object font = Content1710.field(mc, "field_71466_p");
            Object options = Content1710.field(mc, "field_71474_y");
            Object pointed = Content1710.field(mc, "field_147125_j");
            Object timer = Content1710.field(mc, "field_71428_T");
            float partial = timer == null ? 0f : ((Number) Content1710.field(timer, "field_74281_c")).floatValue();
            Class<?> managerType = type("net.minecraft.client.renderer.entity.RenderManager");
            Field instance = managerType.getDeclaredField("field_78727_a");
            instance.setAccessible(true);
            Object manager = instance.get(null);
            if (manager == null) return;
            Class<?> worldType = type("net.minecraft.world.World");
            Class<?> texturesType = type("net.minecraft.client.renderer.texture.TextureManager");
            Class<?> fontType = type("net.minecraft.client.gui.FontRenderer");
            Class<?> livingType = type("net.minecraft.entity.EntityLivingBase");
            Class<?> optionsType = type("net.minecraft.client.settings.GameSettings");
            Method cache = world == null || viewer == null ? null
                    : Content1710.named(managerType, "func_147938_a", worldType, texturesType, fontType, livingType, type("net.minecraft.entity.Entity"), optionsType, float.class);
            if (cache != null) {
                cache.invoke(manager, world, textures, font, viewer, pointed, options, partial);
                Class<?> tileType = type("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher");
                Object tiles = tileType.getField("field_147556_a").get(null);
                Method tileCache = Content1710.named(tileType, "func_147542_a", worldType, texturesType, fontType, livingType, float.class);
                if (tiles != null && tileCache != null) tileCache.invoke(tiles, world, textures, font, viewer, partial);
                return;
            }
            // No world on their client yet (or no such method): what can be told is.
            if (textures != null) setField(manager, "field_78724_e", textures);
            if (font != null) setField(manager, "field_78736_p", font);
            if (options != null) setField(manager, "field_78733_k", options);
            if (world != null) setField(manager, "field_78722_g", world);
            if (viewer != null) setField(manager, "field_78734_h", viewer);
        } catch (Throwable t) {
            if (!renderInfoFailed) {
                renderInfoFailed = true;
                System.err.println("[horizon] the renderers' frame info was not set: " + t);
            }
        }
    }

    /**
     * The entity drawn by its renderer at the origin (render thread): every model part it renders is recorded under the
     * renderer's own transforms (Hooks1710.part), in render space facing south. 9 frames: at rest, then a walk's stride.
     */
    private static String drawnModel(Object target) throws Exception {
        Class<?> entity = type("net.minecraft.entity.Entity");
        Class<?> managerType = type("net.minecraft.client.renderer.entity.RenderManager");
        Field instance = managerType.getDeclaredField("field_78727_a");
        instance.setAccessible(true);
        Object manager = instance.get(null);
        if (manager == null) return "";
        Object mc = Content1710.named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
        // The client's world, viewer and font, as a frame of theirs has them (a name tag needs the font).
        renderInfo();
        if (Content1710.field(manager, "field_78736_p") == null) setField(manager, "field_78736_p", Content1710.field(mc, "field_71466_p"));
        if (Content1710.field(manager, "field_78724_e") == null) setField(manager, "field_78724_e", Content1710.call(Content1710.named(mc.getClass(), "func_110434_K"), mc));
        if (Content1710.field(manager, "field_78733_k") == null) setField(manager, "field_78733_k", Content1710.field(mc, "field_71474_y"));
        if (Content1710.field(manager, "field_78722_g") == null) setField(manager, "field_78722_g", Content1710.field(target, "field_70170_p"));
        if (Content1710.field(manager, "field_78734_h") == null && player != null) setField(manager, "field_78734_h", player);
        Class<?> render = type("net.minecraft.client.renderer.entity.Render");
        Object renderer = Content1710.bySignature(managerType, render, entity).invoke(manager, target);
        if (renderer == null) return "";
        Method textureOf = Content1710.named(renderer.getClass(), "func_110775_a", entity);
        Object location = textureOf == null ? null : textureOf.invoke(renderer, target);
        if (location == null) return "";
        String texture = Content1710.field(location, "field_110626_a") + ":" + Content1710.field(location, "field_110625_b");
        Method draw = Content1710.named(renderer.getClass(), "func_76986_a", entity, double.class, double.class, double.class, float.class, float.class);
        if (draw == null) return "";
        boolean living = type("net.minecraft.entity.EntityLivingBase").isInstance(target);
        String[] turns = {"field_70761_aq", "field_70760_ar", "field_70759_as", "field_70758_at", "field_70177_z", "field_70126_B"};
        String[] limbs = {"field_70754_ba", "field_70722_aY", "field_70721_aZ"};
        java.util.Map<String, Object> was = new java.util.HashMap<>();
        for (String f : turns) was.put(f, Content1710.field(target, f));
        for (String f : limbs) was.put(f, Content1710.field(target, f));
        if (living) for (String f : new String[] {"field_70733_aJ", "field_70732_aI"}) was.put(f, Content1710.field(target, f));
        // Not hurt or dying while drawn: their renderer draws a red pass over the model then, which is not its look.
        for (String f : new String[] {"field_70737_aN", "field_70725_aQ"}) {
            if (living) {
                was.put(f, Content1710.field(target, f));
                setField(target, f, 0);
            }
        }
        List<java.util.LinkedHashMap<String, StringBuilder>> frames = new ArrayList<>();
        boolean any = false;
        // Drawn as the client sees it (LOTR's quest offer mark over an NPC is the client's state).
        Object targetId = Content1710.field(target, "field_145783_c");
        List<Object[]> lent = targetId instanceof Number num ? lendClientState(target, num.intValue()) : List.of();
        // What a renderer turns to the viewer (LOTR's quest offer mark) is turned to the model's front, level (not to where
        // the player happens to look): Horizon turns it to its camera.
        Object viewY = Content1710.field(manager, "field_78735_i"), viewX = Content1710.field(manager, "field_78732_j");
        setField(manager, "field_78735_i", 180f);
        setField(manager, "field_78732_j", 0f);
        // LOTR's quest book over an NPC turns with its age: drawn as at age 0, so it is caught face on.
        Object age = questBook(target) ? Content1710.field(target, "field_70173_aa") : null;
        if (age != null) setField(target, "field_70173_aa", 0);
        try {
            // Living: at rest (0), a stride (1-8), at rest with the head turned a quarter (9, which tells Horizon what
            // turns with the head) and an arm swing (10-12).
            // Drawn once first and dropped (-1): some renderers draw a part only the first time.
            for (int frame = living ? -1 : 0; frame < (living ? 13 : 1); frame++) {
                // Facing south: the renderers turn by 180 - yaw.
                for (String f : turns) if (Content1710.field(target, f) instanceof Float) setField(target, f, 180f);
                if (living) {
                    boolean stride = frame >= 1 && frame <= 8;
                    float amount = stride ? 0.8f : 0f;
                    float swing = stride ? (float) ((frame - 1) / 8.0 * 2 * Math.PI / 0.6662) : 0f;
                    if (frame == 9) for (String f : new String[] {"field_70759_as", "field_70758_at"}) setField(target, f, 270f);
                    float arm = frame >= 10 ? (frame - 9) / 4f : 0f;
                    for (String f : new String[] {"field_70733_aJ", "field_70732_aI"}) setField(target, f, arm);
                    setField(target, "field_70754_ba", swing);
                    setField(target, "field_70722_aY", amount);
                    setField(target, "field_70721_aZ", amount);
                }
                java.util.LinkedHashMap<String, StringBuilder> one = new java.util.LinkedHashMap<>();
                org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
                org.lwjgl.opengl.GL11.glPushMatrix();
                org.lwjgl.opengl.GL11.glLoadIdentity();
                Hooks1710.layers = one;
                Hooks1710.texture = texture;
                Hooks1710.capturing = true;
                // Not what was drawn last: white, until the renderer says otherwise.
                org.lwjgl.opengl.GL11.glColor4f(1f, 1f, 1f, 1f);
                try {
                    draw.invoke(renderer, target, 0.0, 0.0, 0.0, 180f, 0f);
                } catch (Throwable t) {
                    // what was drawn before it failed is kept
                    Throwable c = t;
                    while (c.getCause() != null) c = c.getCause();
                    if (frame == 0) System.err.println("[horizon] drawing " + target.getClass().getName() + ": " + c + (c.getStackTrace().length > 0 ? " at " + c.getStackTrace()[0] : ""));
                } finally {
                    Hooks1710.capturing = false;
                    Hooks1710.layers = null;
                    org.lwjgl.opengl.GL11.glPopMatrix();
                    // A renderer that failed halfway left the Tessellator drawing: finished here, or the client's next
                    // frame fails on it ("Already tesselating!") and the runtime stops.
                    try {
                        Class<?> tess = type("net.minecraft.client.renderer.Tessellator");
                        Object t = tess.getField("field_78398_a").get(null);
                        if (Boolean.TRUE.equals(Content1710.field(t, "field_78415_z"))) Content1710.named(tess, "func_78381_a").invoke(t);
                    } catch (Throwable ignored) {
                        // as it is
                    }
                }
                // An enchantment's glint is a shine added over the model, not a layer of it.
                one.keySet().removeIf(t -> t.endsWith("enchanted_item_glint.png"));
                one.values().removeIf(b -> b.length() == 0);
                if (!one.isEmpty()) any = true;
                if (frame >= 0) frames.add(one);
            }
        } finally {
            for (java.util.Map.Entry<String, Object> e : was.entrySet()) if (e.getValue() != null) setField(target, e.getKey(), e.getValue());
            if (age != null) setField(target, "field_70173_aa", age);
            if (viewY != null) setField(manager, "field_78735_i", viewY);
            if (viewX != null) setField(manager, "field_78732_j", viewX);
            putBack(lent);
        }
        if (!any) return "";
        // One layer a texture ("texture|frame#frame...", layers joined by \u001e); a frame without a layer has its first.
        java.util.LinkedHashSet<String> textures = new java.util.LinkedHashSet<>();
        for (java.util.Map<String, StringBuilder> f : frames) textures.addAll(f.keySet());
        StringBuilder all = new StringBuilder();
        for (String tex : textures) {
            String first = "";
            for (java.util.Map<String, StringBuilder> f : frames) if (f.containsKey(tex)) { first = f.get(tex).toString(); break; }
            if (all.length() > 0) all.append('\u001e');
            all.append(tex).append('|');
            for (int i = 0; i < frames.size(); i++) {
                if (i > 0) all.append('#');
                StringBuilder b = frames.get(i).get(tex);
                all.append(b == null ? first : b);
            }
        }
        return all.toString();
    }

    /** The model of a living mob's renderer from its boxes (the renderer not drawn). */
    private static String boxModel(int id) throws Exception {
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
            for (Object e : new ArrayList<>((List<?>) Content1710.field(here(), "field_72996_f"))) {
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
        modelPart(part, parent, out, 0.0625, false);
    }

    /** As above at `u` a model unit; `raw`: `parent` is the whole transform (the renderer's own, read from GL). */
    static void modelPart(Object part, double[] parent, StringBuilder out, double u, boolean raw) {
        if (Boolean.TRUE.equals(Content1710.field(part, "field_78807_k")) || Boolean.FALSE.equals(Content1710.field(part, "field_78806_j"))) return;
        double[] m = mul(parent, translation(f(part, "field_82906_o") * u, f(part, "field_82908_p") * u, f(part, "field_82907_q") * u));
        m = mul(m, translation(f(part, "field_78800_c") * u, f(part, "field_78797_d") * u, f(part, "field_78798_e") * u));
        m = mul(m, rotation('z', f(part, "field_78808_h")));
        m = mul(m, rotation('y', f(part, "field_78796_g")));
        m = mul(m, rotation('x', f(part, "field_78795_f")));
        List<?> cubes = (List<?>) Content1710.field(part, "field_78804_l");
        if (cubes != null) {
            // What the renderer set GL's colour to (a dye, a hair colour); read only while it draws (`raw`).
            long colour = raw ? Hooks1710.colour() : WHITE;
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
                        p[i] = raw ? new double[] {mx, my, mz} : new double[] {-mx, 1.5078125 - my, mz};
                        uv[i] = new double[] {f(vertices[i], "field_78241_b"), f(vertices[i], "field_78242_c")};
                    }
                    quad(p, uv, colour, out);
                }
            }
        }
        List<?> kids = (List<?>) Content1710.field(part, "field_78805_m");
        if (kids != null) for (Object kid : kids) modelPart(kid, m, out, u, raw);
    }

    /** A vertex colour that changes nothing, as ABGR. */
    static final long WHITE = 0xFFFFFFFFL;

    /** One quad, both faces (a model's culling is not known here), as `x,y,z,u,v,nx,ny,nz[,abgr];` x4 each, the colour
     *  only when it is not white. */
    static void quad(double[][] p, double[][] uv, long colour, StringBuilder out) {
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
                double[] all = {p[i][0], p[i][1], p[i][2], uv[i][0], uv[i][1], nx * sg, ny * sg, nz * sg};
                for (int n = 0; n < 8; n++) {
                    fixed(out, all[n], n < 3 ? 10000 : n < 5 ? 100000 : 1000);
                    if (n < 7) out.append(',');
                }
                if (colour != WHITE) out.append(',').append(colour);
                out.append(';');
            }
        }
    }

    /** A texture from the mods' jars as `width,height,base64 of RGBA`, empty when there is none. */
    static String texture(String domain, String path) throws Exception {
        String ready = TEXTURES_READY.remove(domain + ":" + path);
        return ready != null && !ready.isEmpty() ? ready : textureNow(domain, path);
    }

    private static String textureNow(String domain, String path) throws Exception {
        init();
        // An atlas (a held item's icon, a block a mob carries): stitched in the client, read back from its GL texture.
        if (path.startsWith("textures/atlas/")) return atlas(domain, path);
        if (path.equals(Popups1710.FONT_PATH)) return Popups1710.font();
        if (path.startsWith(Tiles1710.Sheets1710.PATH)) return Tiles1710.SHEETS.texture(path);
        try (java.io.InputStream in = Runtime1710.class.getClassLoader().getResourceAsStream("assets/" + domain + "/" + path)) {
            // No file: one the game put together (a horse's coat, markings and armour in layers), read back as the atlases are.
            if (in == null) return atlas(domain, path);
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

    /** A texture the client made (an atlas) as `width,height,base64 of RGBA`, read back from GL; empty when there is none. */
    private static String atlas(String domain, String path) throws Exception {
        if (renderStalled) return "";
        return (String) Gui1710.onRender(() -> {
            Object mc = Content1710.named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object textures = Content1710.call(Content1710.named(mc.getClass(), "func_110434_K"), mc);
            Class<?> locationType = type("net.minecraft.util.ResourceLocation");
            Object location = locationType.getConstructor(String.class, String.class).newInstance(domain, path);
            Object texture = Content1710.call(Content1710.named(textures.getClass(), "func_110581_b", locationType), textures, location);
            if (texture == null) return "";
            int id = ((Number) Content1710.call(Content1710.named(texture.getClass(), "func_110552_b"), texture)).intValue();
            Class<?> gl = org.lwjgl.opengl.GL11.class;
            Method levelParameter = null, image = null;
            for (Method m : gl.getMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("glGetTexLevelParameteri") && p.length == 3 && p[2] == int.class && m.getReturnType() == int.class) levelParameter = m;
                if (m.getName().equals("glGetTexImage") && p.length == 5 && p[4] == java.nio.ByteBuffer.class) image = m;
            }
            if (levelParameter == null || image == null) return "";
            int was = org.lwjgl.opengl.GL11.glGetInteger(0x8069);
            org.lwjgl.opengl.GL11.glBindTexture(0x0DE1, id);
            try {
                int w = (Integer) levelParameter.invoke(null, 0x0DE1, 0, 0x1000);
                int h = (Integer) levelParameter.invoke(null, 0x0DE1, 0, 0x1001);
                if (w <= 0 || h <= 0 || (long) w * h > 2048L * 2048L) return "";
                java.nio.ByteBuffer pixels = java.nio.ByteBuffer.allocateDirect(w * h * 4).order(java.nio.ByteOrder.nativeOrder());
                image.invoke(null, 0x0DE1, 0, 0x1908, 0x1401, pixels);
                byte[] rgba = new byte[w * h * 4];
                pixels.get(rgba);
                return w + "," + h + "," + java.util.Base64.getEncoder().encodeToString(rgba);
            } finally {
                org.lwjgl.opengl.GL11.glBindTexture(0x0DE1, was);
            }
        });
    }

    /**
     * What a mob looks like now, as a key: its renderer's texture (a hobbit's own skin of the several) and what it wears
     * and holds. Two mobs of a kind with the same key look the same; a new key is a new model to read.
     */
    /** Each mob's look as the last tick of theirs left it, for those Horizon asks of (`lookOf`): read at once, made again
     *  at each tick's end, not each time on the server thread (a wait for its tick, each a mob's look). */
    private static final Map<Integer, String> LOOKS_SEEN = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<Integer> LOOKS_WANTED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static String lookOf(int id) throws Exception {
        init();
        LOOKS_WANTED.add(id);
        String seen = LOOKS_SEEN.get(id);
        // Not seen yet: made at their tick's end; "?" until then (Horizon asks again).
        return seen != null ? seen : "?";
    }

    /** The looks asked of since the last tick, made again (server thread, at a tick's end). */
    private static void looksAtTickEnd() {
        if (LOOKS_WANTED.isEmpty()) return;
        List<Integer> ids = new ArrayList<>(LOOKS_WANTED);
        LOOKS_WANTED.clear();
        if (LOOKS_SEEN.size() > 2048) LOOKS_SEEN.clear();
        // By their game's render thread, at its next frame: a renderer asked for a mob's texture may make it there and then
        // (a horse's, of its coat, markings and armour), and OpenGL on any other thread ends the whole runtime.
        Gui1710.later(() -> {
            for (Integer id : ids) {
                try {
                    LOOKS_SEEN.put(id, lookNow(id));
                } catch (Throwable t) {
                    LOOKS_SEEN.remove(id);
                }
            }
            return null;
        });
    }

    private static String lookNow(int id) throws Exception {
        Object target = entityById(id);
        if (target == null) return "";
        StringBuilder key = new StringBuilder();
        try {
            Class<?> managerType = type("net.minecraft.client.renderer.entity.RenderManager");
            Field instance = managerType.getDeclaredField("field_78727_a");
            instance.setAccessible(true);
            Object manager = instance.get(null);
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object renderer = manager == null ? null : Content1710.bySignature(managerType, type("net.minecraft.client.renderer.entity.Render"), entity).invoke(manager, target);
            Method textureOf = renderer == null ? null : Content1710.named(renderer.getClass(), "func_110775_a", entity);
            Object location = textureOf == null ? null : textureOf.invoke(renderer, target);
            if (location != null) key.append(Content1710.field(location, "field_110626_a")).append(':').append(Content1710.field(location, "field_110625_b"));
        } catch (Throwable t) {
            // its kind's look
        }
        key.append('/').append(clientStateKey(id));
        if (questBook(target)) key.append("/quest");
        Class<?> living = type("net.minecraft.entity.EntityLivingBase");
        if (living.isInstance(target)) {
            Method slot = Content1710.named(living, "func_71124_b", int.class);
            Class<?> stack = type("net.minecraft.item.ItemStack");
            Method itemOf = Content1710.bySignature(stack, type("net.minecraft.item.Item"));
            Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
            Method itemName = Content1710.named(items.getClass(), "func_148750_c", Object.class);
            for (int i = 0; i < 5; i++) {
                Object s = slot == null ? null : slot.invoke(target, i);
                key.append('/');
                if (s == null) continue;
                Object it = Content1710.call(itemOf, s);
                if (it != null) key.append(itemName.invoke(items, it)).append('@').append(Content1710.call(Content1710.named(stack, "func_77960_j"), s));
            }
        }
        return key.toString();
    }

    /**
     * The items lying in the runtime's world (a killed mob's drops, what a machine threw out), `name,meta,count,x,y,z`
     * each, joined by `;`: they are taken out of the runtime, to be dropped in Horizon's world.
     */
    /** When the player last did something in their world (`Runtime1710`). */
    static volatile long actedAt;
    /** The items fallen in their world that are Horizon's to drop: a dead mob's, and what fell just after the player did
     *  something. Not what their world lets fall by itself (a flower off a block Horizon put down without its ground yet,
     *  a structure's leftovers): those stay there. */
    static final java.util.Set<Object> FELL = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    /** The items lying there that their code dropped (`drops`). Made at each tick's end of theirs while Horizon reads it, and kept until read: read at once, never
     *  waiting for their tick (a call to the server thread mid-tick waited for its end). */
    private static final StringBuilder DROPS_READY = new StringBuilder();
    private static volatile long dropsWanted;

    static String drops() throws Exception {
        init();
        boolean kept = System.nanoTime() - dropsWanted < 2_000_000_000L;
        dropsWanted = System.nanoTime();
        if (!kept) return (String) onServer(World1710::dropsNow);
        synchronized (DROPS_READY) {
            String out = DROPS_READY.toString();
            DROPS_READY.setLength(0);
            return out;
        }
    }

    private static void dropsAtTickEnd() {
        if (System.nanoTime() - dropsWanted > 2_000_000_000L) return;
        try {
            String now = dropsNow();
            synchronized (DROPS_READY) {
                DROPS_READY.append(now);
            }
        } catch (Throwable t) {
            // the next tick's
        }
    }

    private static String dropsNow() throws Exception {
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
        List<?> all = (List<?>) Content1710.field(here(), "field_72996_f");
        StringBuilder out = new StringBuilder();
        for (Object e : new ArrayList<>(all)) {
            if (!entityItem.isInstance(e) || Boolean.TRUE.equals(Content1710.field(e, "field_70128_L"))) continue;
            // Horizon's own items shown to the mods are Horizon's already.
            if (ITEMS.containsValue(e)) continue;
            if (!FELL.contains(e)) continue;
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
            out.append(',').append(itemData(s)).append(';');
            dead.set(e, true);
        }
        return out.toString();
    }

    /** Spawns the entity `name` at a position; its id, or "" when no mod knows the name. */
    static String spawn(String name, double x, double y, double z, String data) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> w = type("net.minecraft.world.World");
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object level = player != null ? Content1710.field(player, "field_70170_p") : world;
            Object e = Content1710.named(type("net.minecraft.entity.EntityList"), "func_75620_a", String.class, w).invoke(null, name, level);
            if (e != null && !data.isEmpty()) {
                // As 1.7.10's own /summon: made from the data (its number arrays, which 1.7.10 can't read, aside).
                try {
                    Class<?> compound = type("net.minecraft.nbt.NBTTagCompound");
                    Object tag = Content1710.named(type("net.minecraft.nbt.JsonToNBT"), "func_150315_a", String.class).invoke(null, data);
                    Content1710.named(compound, "func_74778_a", String.class, String.class).invoke(tag, "id", name);
                    Object made = Content1710.named(type("net.minecraft.entity.EntityList"), "func_75615_a", compound, w).invoke(null, tag, level);
                    if (made != null) e = made;
                } catch (java.lang.reflect.InvocationTargetException bad) {
                    System.err.println("[horizon] " + name + " summoned without its data: " + bad.getCause());
                }
            }
            if (e == null) return "";
            // A hanging thing (a painting, a frame) made from its name has no wall nor picture: tracking one crashes the server.
            if (type("net.minecraft.entity.EntityHanging").isInstance(e)) return "";
            Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                    .invoke(e, x, y, z, 0f, 0f);
            // As 1.7.10's own /summon and eggs do: given what it comes with (a soldier's armour and weapon, a horse's coat).
            Class<?> alive = type("net.minecraft.entity.EntityLiving");
            if (data.isEmpty() && alive.isInstance(e)) {
                try {
                    Content1710.named(alive, "func_110161_a", type("net.minecraft.entity.IEntityLivingData")).invoke(e, (Object) null);
                } catch (java.lang.reflect.InvocationTargetException bad) {
                    System.err.println("[horizon] " + name + " summoned without what it comes with: " + bad.getCause());
                }
            }
            Content1710.named(w, "func_72838_d", entity).invoke(level, e);
            return String.valueOf(Content1710.field(e, "field_145783_c"));
        });
    }

    /**
     * What the mod's own block renderer draws for `name` with metadata `meta`: the quads its Tessellator gets, `x,y,z,u,v,color`
     * per vertex (four a quad) joined by `;`, then the block class's static icons as `icon|field|minU|minV|maxU|maxV`.
     */
    static String quads(String name, int meta) throws Exception {
        init();
        Object block = onServer(() -> {
            Object b = blockByName.invoke(null, name);
            if (b != null) setBlock.invoke(world, 7, 120, 7, b, meta, 2);
            return b;
        });
        if (block == null) return "";
        // Drawn on the client's thread: the Tessellator is the client's, and the server's thread drawing with it while the
        // client draws its frame stops the client ("Already tesselating!").
        Gui1710.register();
        String drawn = (String) Gui1710.onRender(() -> {
            int x = 7, y = 120, z = 7;
            Class<?> rbClass = type("net.minecraft.client.renderer.RenderBlocks");
            Object rb = rbClass.getConstructor(type("net.minecraft.world.IBlockAccess")).newInstance(world);
            Class<?> tessClass = type("net.minecraft.client.renderer.Tessellator");
            Object t = tessClass.getField("field_78398_a").get(null);
            Content1710.named(tessClass, "func_78382_b").invoke(t);
            Content1710.named(rbClass, "func_147805_b", type("net.minecraft.block.Block"), int.class, int.class, int.class).invoke(rb, block, x, y, z);
            java.lang.reflect.Field raw = null;
            java.util.List<java.lang.reflect.Field> ints = new ArrayList<>();
            java.lang.reflect.Field drawing = null;
            for (java.lang.reflect.Field f : tessClass.getDeclaredFields()) {
                f.setAccessible(true);
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == int[].class) raw = f;
                else if (f.getType() == int.class) ints.add(f);
                else if (f.getType() == boolean.class && f.getBoolean(t)) drawing = f;
            }
            int[] buffer = (int[]) raw.get(t);
            int index = 0;
            for (java.lang.reflect.Field f : ints) {
                int v = f.getInt(t);
                if (v > 0 && v % 8 == 0) {
                    for (java.lang.reflect.Field g : ints) if (g != f && g.getInt(t) == v / 8) index = Math.max(index, v);
                }
            }
            StringBuilder out = new StringBuilder();
            for (int i = 0; i + 7 < index; i += 8) {
                if (out.length() > 0) out.append(';');
                out.append(Float.intBitsToFloat(buffer[i]) - x).append(',').append(Float.intBitsToFloat(buffer[i + 1]) - y).append(',')
                    .append(Float.intBitsToFloat(buffer[i + 2]) - z).append(',').append(Float.intBitsToFloat(buffer[i + 3])).append(',')
                    .append(Float.intBitsToFloat(buffer[i + 4])).append(',').append(Integer.toHexString(buffer[i + 5]));
            }
            for (java.lang.reflect.Field f : ints) {
                int v = f.getInt(t);
                if (v == index || v == index / 8) f.setInt(t, 0);
            }
            if (drawing != null) drawing.setBoolean(t, false);
            return out.toString();
        });
        return (String) onServer(() -> {
            StringBuilder out = new StringBuilder(drawn == null ? "" : drawn);
            setBlock.invoke(world, 7, 120, 7, type("net.minecraft.init.Blocks").getField("field_150350_a").get(null), 0, 2);
            Class<?> icon = type("net.minecraft.util.IIcon");
            for (Class<?> k = block.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) || !icon.isAssignableFrom(f.getType())) continue;
                    f.setAccessible(true);
                    Object ic = f.get(null);
                    if (ic == null) continue;
                    out.append(";icon|").append(f.getName()).append('|')
                        .append(Content1710.named(icon, "func_94209_e").invoke(ic)).append('|').append(Content1710.named(icon, "func_94206_g").invoke(ic)).append('|')
                        .append(Content1710.named(icon, "func_94212_f").invoke(ic)).append('|').append(Content1710.named(icon, "func_94210_h").invoke(ic));
                }
            }
            return out.toString();
        });
    }

    /** Takes entity `id` out of the runtime's world (a mob left far behind). */
    /**
     * An item frame or a painting (`id`): "frame|x|y|z|direction|item|meta|count|rotation" or "painting|x|y|z|direction|motive",
     * its block and the way it hangs (0 south, 1 west, 2 north, 3 east); "" for anything else.
     */
    static String hanging(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Object level = player != null ? Content1710.field(player, "field_70170_p") : world;
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(level, id);
            if (e == null) return "";
            String at = Content1710.field(e, "field_146063_b") + "|" + Content1710.field(e, "field_146064_c") + "|" + Content1710.field(e, "field_146062_d") + "|"
                + Content1710.field(e, "field_82332_a");
            if (type("net.minecraft.entity.item.EntityItemFrame").isInstance(e)) {
                Object stack = Content1710.named(e.getClass(), "func_82335_i").invoke(e);
                String item = "", meta = "0", count = "0";
                if (stack != null) {
                    Object it = Content1710.named(type("net.minecraft.item.ItemStack"), "func_77973_b").invoke(stack);
                    Object registry = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
                    item = String.valueOf(Content1710.named(registry.getClass(), "func_148750_c", Object.class).invoke(registry, it));
                    meta = String.valueOf(Content1710.named(type("net.minecraft.item.ItemStack"), "func_77960_j").invoke(stack));
                    count = String.valueOf(Content1710.field(stack, "field_77994_a"));
                }
                return "frame|" + at + "|" + item + "|" + meta + "|" + count + "|" + Content1710.named(e.getClass(), "func_82333_j").invoke(e);
            }
            if (type("net.minecraft.entity.item.EntityPainting").isInstance(e)) {
                Object art = Content1710.field(e, "field_70522_e");
                return "painting|" + at + "|" + (art == null ? "" : Content1710.field(art, "field_75702_A"));
            }
            return "";
        });
    }

    /** The runtime's player's hunger set (a level of 0 and up) and read: "level|saturation". */
    static String food(int level, double saturation) throws Exception {
        init();
        return (String) onServer(() -> {
            if (player == null) return "";
            Object stats = Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_71024_bL").invoke(player);
            if (stats == null) return "";
            if (level >= 0) {
                setField(stats, "field_75127_a", level);
                setField(stats, "field_75125_b", (float) saturation);
            }
            return Content1710.field(stats, "field_75127_a") + "|" + Content1710.field(stats, "field_75125_b");
        });
    }

    static String despawn(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Object level = player != null ? Content1710.field(player, "field_70170_p") : world;
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(level, id);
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
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(playerLevel(), id);
            if (e == null) return "false";
            return String.valueOf(Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_70998_m", entity).invoke(player, e));
        });
    }

    /** Horizon's own mobs near the player, there as ghosts (by Horizon's id): their world's mobs see them (an orc
     *  attacks a Horizon villager, a wolf of theirs a Horizon sheep), and what they do to one is told back. */
    static final Map<Integer, Object> GHOSTS = new HashMap<>();
    static final java.util.Set<Object> GHOST_SET = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    static final List<String> GHOST_HURTS = new ArrayList<>();

    /** The ghosts as `hid,name,x,y,z,yaw,health;` lists them (made, moved, or gone); the hits they took since, as
     *  `hid,amount,x,y,z;` (where the hitter stood). */
    static String ghosts(String spec) throws Exception {
        init();
        return (String) onServer(() -> {
            ghostsApply(spec);
            return ghostHurts();
        });
    }

    /** `ghosts`, not waited for: the ghosts are moved when the server thread next serves; the answer is the hits they took
     *  until now. */
    static String ghostsLater(String spec) throws Exception {
        init();
        later(() -> {
            ghostsApply(spec);
            return null;
        });
        return ghostHurts();
    }

    private static String ghostHurts() {
        synchronized (GHOST_HURTS) {
            String hurts = String.join(";", GHOST_HURTS);
            GHOST_HURTS.clear();
            return hurts;
        }
    }

    private static void ghostsApply(String spec) throws Exception {
        Object level = playerLevel();
        Class<?> entity = type("net.minecraft.entity.Entity");
        Class<?> living = type("net.minecraft.entity.EntityLiving");
        java.util.Set<Integer> listed = new java.util.HashSet<>();
        for (String entry : spec.split(";")) {
            String[] f = entry.split(",");
            if (f.length < 7 || level == null) continue;
            int hid = Integer.parseInt(f[0]);
            double x = Double.parseDouble(f[2]), y = Double.parseDouble(f[3]), z = Double.parseDouble(f[4]);
            float yaw = Float.parseFloat(f[5]), health = Float.parseFloat(f[6]);
            listed.add(hid);
            Object g = GHOSTS.get(hid);
            if (g != null && (Boolean.TRUE.equals(Content1710.field(g, "field_70128_L")) || Content1710.field(g, "field_70170_p") != level)) {
                Content1710.named(entity, "func_70106_y").invoke(g);
                GHOST_SET.remove(g);
                GHOSTS.remove(hid);
                g = null;
            }
            if (g == null) {
                g = Content1710.named(type("net.minecraft.entity.EntityList"), "func_75620_a", String.class, type("net.minecraft.world.World"))
                        .invoke(null, f[1], level);
                if (g == null || !living.isInstance(g)) continue;
                // No ways of its own: Horizon's mob is the one that moves; this one only is where it is.
                for (String tasks : new String[] {"field_70714_bg", "field_70715_bh"}) {
                    Object t = Content1710.field(g, tasks);
                    Object entries = t == null ? null : Content1710.field(t, "field_75782_a");
                    if (entries instanceof List<?> l) l.clear();
                }
                try {
                    Content1710.named(living, "func_110163_bv").invoke(g);
                } catch (Throwable t) {
                    // despawns as its kind does
                }
                Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class).invoke(g, x, y, z, yaw, 0f);
                GHOST_SET.add(g);
                GHOSTS.put(hid, g);
                Content1710.named(type("net.minecraft.world.World"), "func_72838_d", entity).invoke(level, g);
            }
            Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class).invoke(g, x, y, z, yaw, 0f);
            setField(g, "field_70159_w", 0.0);
            setField(g, "field_70181_x", 0.0);
            setField(g, "field_70179_y", 0.0);
            try {
                Content1710.named(type("net.minecraft.entity.EntityLivingBase"), "func_70606_j", float.class).invoke(g, Math.max(0.5f, health));
            } catch (Throwable t) {
                // its own health
            }
        }
        for (java.util.Iterator<Map.Entry<Integer, Object>> it = GHOSTS.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, Object> e = it.next();
            if (!listed.contains(e.getKey())) {
                Content1710.named(entity, "func_70106_y").invoke(e.getValue());
                GHOST_SET.remove(e.getValue());
                it.remove();
            }
        }
    }

    /** When each player ghost was last hit: a blow counts once in half a second, as it does a player. */
    private static final Map<String, Long> GHOST_HIT_AT = new java.util.concurrent.ConcurrentHashMap<>();

    /** Another player's ghost is attacked by an entity of their world: told to Horizon (`p` and its UUID), for that
     *  player to take the blow by Horizon's own rules (armour, creative). */
    static void playerGhostAttacked(Object ghost, Object attacker, float amount) {
        if (attacker == null) return;
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Object> e : PLAYER_GHOSTS.entrySet()) {
            if (e.getValue() != ghost) continue;
            Long was = GHOST_HIT_AT.get(e.getKey());
            if (was != null && now - was < 500) return;
            GHOST_HIT_AT.put(e.getKey(), now);
            synchronized (GHOST_HURTS) {
                GHOST_HURTS.add("p" + e.getKey() + "," + amount + ",0,0,0");
            }
        }
    }

    /** A ghost is attacked by an entity of their world: told to Horizon's mob, and not taken by the ghost. */
    static boolean ghostAttacked(Object ghost, Object attacker, float amount) {
        if (!GHOST_SET.contains(ghost) || attacker == null) return false;
        for (Map.Entry<Integer, Object> e : GHOSTS.entrySet()) {
            if (e.getValue() != ghost) continue;
            try {
                String at = String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f", ((Number) Content1710.field(attacker, "field_70165_t")).doubleValue(),
                        ((Number) Content1710.field(attacker, "field_70163_u")).doubleValue(), ((Number) Content1710.field(attacker, "field_70161_v")).doubleValue());
                synchronized (GHOST_HURTS) {
                    GHOST_HURTS.add(e.getKey() + "," + amount + "," + at);
                }
            } catch (Throwable t) {
                // not told
            }
        }
        return true;
    }

    /** Entity `id` put at a place, as a command does (Horizon's `/tp` of its stand-in). */
    static String place(int id, double x, double y, double z) throws Exception {
        init();
        return (String) onServer(() -> {
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(playerLevel(), id);
            if (e == null) return "";
            Class<?> entity = type("net.minecraft.entity.Entity");
            Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                    .invoke(e, x, y, z, Content1710.field(e, "field_70177_z"), Content1710.field(e, "field_70125_A"));
            Content1710.setField(e, "field_70143_R", 0f);
            return "1";
        });
    }

    /** Entity `id`'s lead: "p" the player holds it, "k,x,y,z" a fence's knot there, "" none (let go, nothing dropped). */
    static String leash(int id, String lead) throws Exception {
        init();
        return (String) onServer(() -> {
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(playerLevel(), id);
            Class<?> living = type("net.minecraft.entity.EntityLiving");
            if (e == null || !living.isInstance(e)) return "";
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object holder = null;
            if (lead.equals("p")) {
                holder = player;
            } else if (lead.startsWith("k,")) {
                String[] p = lead.split(",");
                int x = Integer.parseInt(p[1]), y = Integer.parseInt(p[2]), z = Integer.parseInt(p[3]);
                Class<?> knot = type("net.minecraft.entity.EntityLeashKnot");
                Object level = playerLevel();
                holder = Content1710.named(knot, "func_110130_b", type("net.minecraft.world.World"), int.class, int.class, int.class).invoke(null, level, x, y, z);
                if (holder == null) {
                    holder = Content1710.named(knot, "func_110129_a", type("net.minecraft.world.World"), int.class, int.class, int.class).invoke(null, level, x, y, z);
                }
            }
            if (holder != null) {
                Content1710.named(living, "func_110162_b", entity, boolean.class).invoke(e, holder, true);
            } else {
                // `clearLeashed(sendPacket, dropLead)`: the lead is Horizon's item, none drops there.
                for (Method m : living.getDeclaredMethods()) {
                    if (m.getName().equals("func_110160_a") && m.getParameterTypes().length == 2 && m.getParameterTypes()[0] == boolean.class) {
                        m.setAccessible(true);
                        m.invoke(e, true, false);
                    }
                }
            }
            return "true";
        });
    }

    /** Entity `id`'s name (a name tag's): set, and it stays (not despawned, as a named mob). */
    static String name(int id, String name) throws Exception {
        init();
        return (String) onServer(() -> {
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(playerLevel(), id);
            if (e == null) return "";
            Class<?> living = type("net.minecraft.entity.EntityLiving");
            if (!living.isInstance(e)) return "";
            Content1710.named(living, "func_94058_c", String.class).invoke(e, name);
            try {
                Content1710.named(living, "func_110163_bv").invoke(e);
            } catch (Throwable t) {
                // its own way of staying
            }
            return "true";
        });
    }

    /** The entity the player rides in their world (its id), or "" when it rides none. */
    static String riding() throws Exception {
        init();
        return (String) onServer(() -> {
            if (player == null) return "";
            Object mount = Content1710.field(player, "field_70154_o");
            return mount == null ? "" : String.valueOf(Content1710.named(type("net.minecraft.entity.Entity"), "func_145782_y").invoke(mount));
        });
    }

    /** The player gets off what it rides there. */
    static String unride() throws Exception {
        init();
        return (String) onServer(() -> {
            if (player != null && Content1710.field(player, "field_70154_o") != null) {
                Content1710.named(type("net.minecraft.entity.Entity"), "func_70078_a", type("net.minecraft.entity.Entity")).invoke(player, (Object) null);
            }
            return "";
        });
    }

    /** The player gets on entity `id` there (its mount, as a click on it would seat it). */
    static String ride(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(playerLevel(), id);
            if (player == null || e == null) return "false";
            Content1710.named(type("net.minecraft.entity.Entity"), "func_70078_a", type("net.minecraft.entity.Entity")).invoke(player, e);
            return String.valueOf(Content1710.field(player, "field_70154_o") == e);
        });
    }

    /** The rider's keys and look this tick, as its mount reads them (`moveForward`, `moveStrafing`, the yaw; a horse's
     *  jump with the power the bar charged, 0..1). */
    static String steer(double forward, double strafe, float yaw, float pitch, double jump) throws Exception {
        init();
        return (String) onServer(() -> {
            if (player == null) return "";
            Object mount = Content1710.field(player, "field_70154_o");
            if (mount == null) return "";
            setField(player, "field_70701_bs", (float) forward);
            setField(player, "field_70702_br", (float) strafe);
            setField(player, "field_70177_z", yaw);
            setField(player, "field_70126_B", yaw);
            setField(player, "field_70759_as", yaw);
            setField(player, "field_70125_A", pitch);
            if (jump > 0) {
                try {
                    Content1710.named(type("net.minecraft.entity.passive.EntityHorse"), "func_110206_u", int.class).invoke(mount, (int) Math.round(jump * 100));
                } catch (Throwable t) {
                    // not a horse's kind of jump
                }
            }
            return "";
        });
    }

    /** Entity `id` takes damage Horizon dealt it (an arrow, a wolf's bite, an explosion): as the player's when the
     *  player dealt it, else generic; `kill` as /kill does (out of the world). Its health after, or "". */
    static String hurt(int id, double amount, boolean byPlayer, boolean kill) throws Exception {
        init();
        return (String) onServer(() -> {
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(playerLevel(), id);
            if (e == null) return "";
            Class<?> sources = type("net.minecraft.util.DamageSource");
            Object source = kill ? sources.getField("field_76380_i").get(null)
                    : byPlayer && player != null ? Content1710.named(sources, "func_76365_a", type("net.minecraft.entity.player.EntityPlayer")).invoke(null, player)
                    : sources.getField("field_76377_j").get(null);
            Content1710.named(type("net.minecraft.entity.Entity"), "func_70097_a", sources, float.class).invoke(e, source, kill ? Float.MAX_VALUE : (float) amount);
            Class<?> living = type("net.minecraft.entity.EntityLivingBase");
            // `/kill` gets past what refuses all damage (26.3's generic_kill bypasses invulnerability; LOTR's Gandalf
            // turns every hit away): still standing after it, it is taken out of the world.
            if (kill && !((Boolean) Content1710.field(e, "field_70128_L"))
                    && (!living.isInstance(e) || ((Number) Content1710.named(living, "func_110143_aJ").invoke(e)).floatValue() > 0)) {
                Content1710.named(type("net.minecraft.entity.Entity"), "func_70106_y").invoke(e);
                return "0.0";
            }
            return living.isInstance(e) ? String.valueOf(Content1710.named(living, "func_110143_aJ").invoke(e)) : "";
        });
    }

    /** The player hits entity `id` (a mob's attack): its health after, or "" when there is none. */
    static String attack(int id) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> entity = type("net.minecraft.entity.Entity");
            Object e = Content1710.named(type("net.minecraft.world.World"), "func_73045_a", int.class).invoke(playerLevel(), id);
            if (e == null) return "";
            Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_71059_n", entity).invoke(player, e);
            Class<?> living = type("net.minecraft.entity.EntityLivingBase");
            if (living.isInstance(e)) {
                // The hit's own knockback did not move it (a mob that resists, or the player stood on it): pushed away from the player.
                double mx = ((Number) Content1710.field(e, "field_70159_w")).doubleValue(), mz = ((Number) Content1710.field(e, "field_70179_y")).doubleValue();
                if (Math.abs(mx) + Math.abs(mz) < 0.02) {
                    double dx = ((Number) Content1710.field(e, "field_70165_t")).doubleValue() - ((Number) Content1710.field(player, "field_70165_t")).doubleValue();
                    double dz = ((Number) Content1710.field(e, "field_70161_v")).doubleValue() - ((Number) Content1710.field(player, "field_70161_v")).doubleValue();
                    double len = Math.max(0.01, Math.sqrt(dx * dx + dz * dz));
                    Content1710.named(entity, "func_70024_g", double.class, double.class, double.class).invoke(e, dx / len * 0.4, 0.36, dz / len * 0.4);
                }
            }
            if (!living.isInstance(e)) {
                // Not a living thing (a banner, a painting): left or taken down by the hit.
                return String.valueOf(Content1710.field(e, "field_70128_L").equals(Boolean.TRUE) ? "0" : "1");
            }
            Object h = Content1710.named(living, "func_110143_aJ").invoke(e);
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
                    .invoke(here(), x, y, z, name, 1f, 1f);
            return "true";
        });
    }

    /** Hears every sound the world plays (an IWorldAccess), where the player is or not. */
    private static void listen() {
        try {
            Class<?> access = type("net.minecraft.world.IWorldAccess");
            Object ear = java.lang.reflect.Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access}, (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    // (A world compares its listeners when one goes: these have to answer.)
                    if (method.getName().equals("equals")) return proxy == args[0];
                    if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
                    return "Horizon's ear";
                }
                if (args != null && args.length == 7 && args[0] instanceof String name) {
                    // spawnParticle: its velocity goes as a packet of none does (count 0, speed 1).
                    particle(name, number(args[1]), number(args[2]), number(args[3]), number(args[4]), number(args[5]), number(args[6]), 1, 0);
                }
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
            HEARD.add(world);
            theEar = ear;
        } catch (Throwable t) {
            System.err.println("1.7.10 runtime: sounds are not heard: " + t);
        }
    }

    private static volatile Object theEar;
    /** The worlds the ear is in: the overworld from the start, a mod's dimension once the player is there. */
    private static final Set<Object> HEARD = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private static final StringBuilder particleLog = new StringBuilder();
    private static final java.util.Random SHOWN = new java.util.Random();

    private static double number(Object o) {
        return ((Number) o).doubleValue();
    }

    private static void particle(String name, double x, double y, double z, double ox, double oy, double oz, double speed, int count) {
        if (name == null || name.indexOf(';') >= 0 || name.indexOf(',') >= 0) return;
        double[] at = look;
        if (at != null && (Math.abs(x - at[0]) > 32 || Math.abs(z - at[2]) > 32)) return;
        synchronized (particleLog) {
            if (particleLog.length() < 16000) {
                particleLog.append(String.format(java.util.Locale.ROOT, "%s,%.3f,%.3f,%.3f,%.4f,%.4f,%.4f,%.4f,%d;", name, x, y, z, ox, oy, oz, speed, count));
            }
        }
    }

    /** The particles since the last call (`name,x,y,z,ox,oy,oz,speed,count;`); the mods' blocks about the player are
     *  then given their turn to show some more (`randomDisplayTick`, which vanilla's client calls). */
    static String particles() throws Exception {
        init();
        later(() -> {
            if (player == null || theEar == null) return null;
            Object level = here();
            if (HEARD.add(level)) {
                Class<?> access = type("net.minecraft.world.IWorldAccess");
                Content1710.named(type("net.minecraft.world.World"), "func_72954_a", access).invoke(level, theEar);
            }
            displayTicks(level);
            return null;
        });
        synchronized (particleLog) {
            String lines = particleLog.toString();
            particleLog.setLength(0);
            return lines;
        }
    }

    private static Method displayTick;

    private static void displayTicks(Object level) throws Exception {
        double[] at = look;
        if (at == null) return;
        if (displayTick == null) {
            displayTick = Content1710.named(type("net.minecraft.block.Block"), "func_149734_b", type("net.minecraft.world.World"), int.class, int.class,
                    int.class, java.util.Random.class);
        }
        int bx = (int) Math.floor(at[0]), by = (int) Math.floor(at[1]), bz = (int) Math.floor(at[2]);
        // Each block about 4 in 100 calls, as often as vanilla's client gives it one in a tick.
        for (int n = 0; n < 200; n++) {
            int x = bx + SHOWN.nextInt(9) - SHOWN.nextInt(9), y = by + SHOWN.nextInt(9) - SHOWN.nextInt(9), z = bz + SHOWN.nextInt(9) - SHOWN.nextInt(9);
            Object block = getBlock.invoke(level, x, y, z);
            // Vanilla's own are Horizon's to show.
            if (String.valueOf(nameOf.invoke(blockRegistry, block)).startsWith("minecraft:")) continue;
            try {
                displayTick.invoke(block, level, x, y, z, SHOWN);
            } catch (Throwable t) {
                // a block that wants a client's world: it shows none
            }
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
                        say(component);
                    } else {
                        // (A mod's own is noted by its message: `Popups1710.sent`.)
                        Dropped1710.note(Dropped1710.Kind.EXPECTED, "packet to the player " + kind, "vanilla's own, or noted by its message");
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Whether a line is a player's to read: not one about the screens' own client coming and going. */
    private static boolean forPlayers(String line) {
        return !line.isEmpty() && !line.contains("HorizonView");
    }

    /** A chat line for the runtime's player (`EntityPlayerMP.addChatMessage`). */
    static void said(Object to, Object component) {
        // (Or to the hidden client's, who clicks and travels for them.)
        if (to == null || to != player && to != Gui1710.viewer || component == null) return;
        try {
            say(component);
        } catch (Throwable t) {
            // not said
        }
    }

    /** A line their client wrote in its own chat (LOTR's people speaking: their words go to the client, which writes them),
     *  while it handles a message for the bridge's player, or right after a click of the player's. */
    static void clientSaid(Object component) {
        if (component == null || !Popups1710.handling && System.currentTimeMillis() - actedAt > 3000) return;
        try {
            say(component);
        } catch (Throwable t) {
            // not said
        }
    }

    /** What was said lately, and when: the same words come by more than one way (the player told, its packet, the client). */
    private static final Map<String, Long> SAID = new HashMap<>();

    private static void say(Object component) throws Exception {
        // With its colours (`getFormattedText`).
        Object text = Content1710.named(component.getClass(), "func_150254_d").invoke(component);
        String line = text == null ? "" : String.valueOf(text).replace("\u00a7r", "\u00a7f").replaceAll("(\u00a7f)+$", "").replaceAll("^(\u00a7f)+", "");
        // The hidden client's player is Horizon's to whoever speaks to it.
        if (!line.replaceAll("\u00a7.", "").matches("HorizonView (joined|left) the game")) line = line.replace("HorizonView", playerName);
        String plain = line.replaceAll("\u00a7.", "");
        // Nor what a command of theirs told the other operators, one of whom the hidden client's player is.
        if (!forPlayers(plain) || plain.startsWith("[" + playerName + ": ")) return;
        long now = System.currentTimeMillis();
        synchronized (chatLog) {
            SAID.values().removeIf(at -> now - at > 1500);
            if (SAID.putIfAbsent(plain, now) != null) return;
            if (chatLog.length() > 0) chatLog.append('\n');
            chatLog.append(line);
        }
    }

    static String chat() throws Exception {
        init();
        drain();
        synchronized (chatLog) {
            String lines = chatLog.toString();
            chatLog.setLength(0);
            return lines;
        }
    }

    /** The names of the mods' commands (`;` between): vanilla's own are 1.7.10's, which Horizon has as its version does. */
    static String commands() throws Exception {
        init();
        return (String) onServer(() -> {
            Object manager = Content1710.named(type("net.minecraft.server.MinecraftServer"), "func_71187_D").invoke(server);
            Map<?, ?> all = (Map<?, ?>) Content1710.named(manager.getClass(), "func_71555_a").invoke(manager);
            StringBuilder out = new StringBuilder();
            for (Map.Entry<?, ?> e : all.entrySet()) {
                if (!e.getValue().getClass().getName().startsWith("net.minecraft") && String.valueOf(e.getKey()).matches("[\\w.:+-]+")) {
                    out.append(e.getKey()).append(';');
                }
            }
            return out.toString();
        });
    }

    /** `line` (no slash) run by the bridge's player, who is an operator there from Horizon's permission level 2 on. */
    static String command(String line, int permission) throws Exception {
        init();
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object manager = Content1710.named(serverClass, "func_71187_D").invoke(server);
            Object players = Content1710.named(serverClass, "func_71203_ab").invoke(server);
            // `ServerConfigurationManager.commandsAllowedForAll`, for this one line.
            Object was = Content1710.field(players, "field_72407_n");
            setField(players, "field_72407_n", permission >= 2);
            try {
                return String.valueOf(Content1710.named(manager.getClass(), "func_71556_a", type("net.minecraft.command.ICommandSender"), String.class)
                        .invoke(manager, player, line));
            } finally {
                setField(players, "field_72407_n", was);
            }
        });
    }

    private static volatile String playerName = "Horizon";

    /** The bridge's player goes by the name of Horizon's (what the mods' lines call it); its UUID, which its data is kept
     *  under, stays. */
    static String named(String name) throws Exception {
        init();
        if (name.isEmpty() || name.equals("HorizonView")) return "";
        return (String) onServer(() -> {
            if (player == null) return "";
            Object profile = Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_146103_bH").invoke(player);
            Field field = profile.getClass().getDeclaredField("name");
            field.setAccessible(true);
            field.set(profile, name);
            playerName = name;
            // Forge keeps the shown name once made.
            type("net.minecraft.entity.player.EntityPlayer").getMethod("refreshDisplayName").invoke(player);
            return name;
        });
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
        return player(x, y, z, yaw, pitch, Integer.MIN_VALUE);
    }

    /** The dimension the bridge last put its player in (a different one means a mod's code moved it). */
    private static int expectedDim;

    /**
     * The bridge's player takes Horizon's place and look in dimension `dim` (MIN_VALUE: wherever it is): moved there
     * when Horizon's player changed level. `damage|dim|x|y|z|moved`: the damage it took since, and, when a mod's code
     * moved it to another dimension (a portal), `moved` 1 and where it is, for Horizon's player to follow.
     */
    static String player(double x, double y, double z, float yaw, float pitch, int dim) throws Exception {
        init();
        return (String) onServer(() -> playerNow(x, y, z, yaw, pitch, dim));
    }

    /** What `playerLater`'s moves came to, merged until Horizon reads it: the damage summed, the place the last. */
    private static double laterDamage;
    private static String laterRest = "0|0|0|0|-1";
    private static boolean laterMoved;
    private static String laterEffects = "";

    /**
     * `player`, not waited for: the move is made on the server thread when it next serves (at once between its ticks),
     * and the answer is what the moves made since the last call came to. Horizon's tick never waits for theirs here.
     */
    static String playerLater(double x, double y, double z, float yaw, float pitch, int dim) throws Exception {
        init();
        later(() -> {
            String[] f = playerNow(x, y, z, yaw, pitch, dim).split("\\|");
            if (f.length < 7) return null;
            synchronized (World1710.class) {
                laterDamage += Double.parseDouble(f[0]);
                laterMoved |= f[5].equals("1");
                String by = f[6].equals("-1") && laterRest.split("\\|").length > 4 ? laterRest.split("\\|")[4] : f[6];
                laterRest = f[1] + "|" + f[2] + "|" + f[3] + "|" + f[4] + "|" + by;
                if (f.length > 7) laterEffects += f[7] + ",";
            }
            return null;
        });
        synchronized (World1710.class) {
            String[] r = laterRest.split("\\|");
            String out = String.format(java.util.Locale.ROOT, "%.1f|%s|%s|%s|%s|%d|%s|%s", laterDamage, r[0], r[1], r[2], r[3], laterMoved ? 1 : 0, r[4], laterEffects);
            laterEffects = "";
            laterDamage = 0;
            laterMoved = false;
            laterRest = r[0] + "|" + r[1] + "|" + r[2] + "|" + r[3] + "|-1";
            return out;
        }
    }

    private static String playerNow(double x, double y, double z, float yaw, float pitch, int dim) throws Exception {
        if (player == null) return "0|0|0|0|0|0";
        Class<?> living = type("net.minecraft.entity.EntityLivingBase");
        Class<?> entity = type("net.minecraft.entity.Entity");
        int now = ((Number) Content1710.field(player, "field_71093_bK")).intValue();
        boolean moved = false;
        if (now != expectedDim) {
            moved = true;
            expectedDim = now;
        } else if (dim != Integer.MIN_VALUE && dim != now) {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object target = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            if (target != null) {
                Object list = Content1710.named(serverClass, "func_71203_ab").invoke(server);
                if (dim != 0) arrive(list);
                Hooks1710.quietTeleport = true;
                try {
                    Content1710.named(list.getClass(), "func_72356_a", player.getClass(), int.class).invoke(list, player, dim);
                } finally {
                    Hooks1710.quietTeleport = false;
                }
                now = ((Number) Content1710.field(player, "field_71093_bK")).intValue();
                expectedDim = now;
            }
        }
        double hp = ((Number) Content1710.named(living, "func_110143_aJ").invoke(player)).doubleValue();
        double damage = Math.max(0, 20 - hp) + pendingDamage;
        pendingDamage = 0;
        // Riding their mob (a horse): the mount carries it; Horizon's player sits on the mob's stand-in.
        boolean riding = Content1710.field(player, "field_70154_o") != null;
        if (!moved && !riding) {
            Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                    .invoke(player, x, y, z, yaw, pitch);
            // The chunks around it load as they would around a player walking there.
            try {
                Object level = Content1710.field(player, "field_70170_p");
                Object chunks = Content1710.named(level.getClass(), "func_73040_p").invoke(level);
                Content1710.named(chunks.getClass(), "func_72685_d", player.getClass()).invoke(chunks, player);
            } catch (Throwable t) {
                // the next move tries again
            }
        }
        Content1710.named(living, "func_70606_j", float.class).invoke(player, 20f);
        setField(player, "field_70143_R", 0f);
        shareWithViewer();
        int by = lastAttacker;
        lastAttacker = -1;
        return String.format(java.util.Locale.ROOT, "%.1f|%d|%.3f|%.3f|%.3f|%d|%d|%s", damage, now,
                f(player, "field_70165_t"), f(player, "field_70163_u"), f(player, "field_70161_v"), moved ? 1 : 0, by, takeEffects(living));
    }

    /** The potion effects their code gave the player (a drink, a poisoned blade), as `id:ticks:amplifier,...`, taken off
     *  here: Horizon's player has them, and its own rules run them. */
    private static String takeEffects(Class<?> living) throws Exception {
        java.util.Collection<?> active = (java.util.Collection<?>) Content1710.named(living, "func_70651_bq").invoke(player);
        if (active.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (Object effect : active) {
            Class<?> c = effect.getClass();
            if (out.length() > 0) out.append(',');
            out.append(Content1710.named(c, "func_76456_a").invoke(effect)).append(':')
                    .append(Content1710.named(c, "func_76459_b").invoke(effect)).append(':')
                    .append(Content1710.named(c, "func_76458_c").invoke(effect));
        }
        Content1710.named(living, "func_70674_bp").invoke(player);
        return out.toString();
    }

    // ---- Horizon's other players: ghosts in the mods' world, so their code sees them. ----

    /** The ghost of each other player (by Horizon's UUID as 32 hex digits) and its channel that goes nowhere. */
    private static final Map<String, Object> PLAYER_GHOSTS = new HashMap<>();
    private static final Map<String, io.netty.channel.embedded.EmbeddedChannel> PLAYER_GHOST_CHANNELS = new HashMap<>();
    /** The server the ghosts are players of (another world's server has none of them). */
    private static Object ghostServer;

    /**
     * Horizon's other players, `uuid,name,dim,x,y,z,yaw,pitch;...`: each is a player of the server (its own UUID and name,
     * so a mod keeps its own data for it: LOTR's alignment), where it stands; one not listed any more logs out. Their mobs
     * see them, chase them, trade with them; nothing they do there is sent anywhere. The number of ghosts.
     */
    static String others(String list) throws Exception {
        init();
        if (server == null) return "0";
        return (String) onServer(() -> {
            if (ghostServer != server) {
                PLAYER_GHOSTS.clear();
                for (io.netty.channel.embedded.EmbeddedChannel c : PLAYER_GHOST_CHANNELS.values()) c.close();
                PLAYER_GHOST_CHANNELS.clear();
                ghostServer = server;
            }
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object players = Content1710.named(serverClass, "func_71203_ab").invoke(server);
            Set<String> seen = new HashSet<>();
            for (String entry : list.split(";")) {
                String[] f = entry.split(",");
                if (f.length != 8 || f[0].length() != 32) continue;
                try {
                    String hex = f[0];
                    int dim = Integer.parseInt(f[2]);
                    double x = Double.parseDouble(f[3]), y = Double.parseDouble(f[4]), z = Double.parseDouble(f[5]);
                    float yaw = Float.parseFloat(f[6]), pitch = Float.parseFloat(f[7]);
                    seen.add(hex);
                    Object ghost = PLAYER_GHOSTS.get(hex);
                    if (ghost == null) {
                        java.util.UUID id = new java.util.UUID(Long.parseUnsignedLong(hex.substring(0, 16), 16), Long.parseUnsignedLong(hex.substring(16), 16));
                        ghost = newGhost(hex, id, f[1], x, y, z, yaw, pitch);
                        PLAYER_GHOSTS.put(hex, ghost);
                    }
                    placeGhost(players, ghost, dim, x, y, z, yaw, pitch);
                } catch (Throwable t) {
                    System.err.println("[horizon] other player " + f[1] + ": " + t);
                }
            }
            for (java.util.Iterator<Map.Entry<String, Object>> it = PLAYER_GHOSTS.entrySet().iterator(); it.hasNext();) {
                Map.Entry<String, Object> e = it.next();
                if (seen.contains(e.getKey())) continue;
                try {
                    Content1710.named(players.getClass(), "func_72367_e", type("net.minecraft.entity.player.EntityPlayerMP")).invoke(players, e.getValue());
                } catch (Throwable t) {
                    System.err.println("[horizon] other player left: " + t);
                }
                io.netty.channel.embedded.EmbeddedChannel c = PLAYER_GHOST_CHANNELS.remove(e.getKey());
                if (c != null) c.close();
                it.remove();
            }
            // What the server sent them goes nowhere (and is not kept).
            for (io.netty.channel.embedded.EmbeddedChannel c : PLAYER_GHOST_CHANNELS.values()) while (c.readOutbound() != null) { }
            return String.valueOf(PLAYER_GHOSTS.size());
        });
    }

    /** A player of the server for one of Horizon's other players, as the bridge's own is made (a connection to nowhere). */
    private static Object newGhost(String key, java.util.UUID id, String name, double x, double y, double z, float yaw, float pitch) throws Exception {
        Class<?> w = type("net.minecraft.world.World");
        Class<?> profile = Class.forName("com.mojang.authlib.GameProfile", true, w.getClassLoader());
        Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
        Class<?> serverWorld = type("net.minecraft.world.WorldServer");
        Class<?> manager = type("net.minecraft.server.management.ItemInWorldManager");
        Class<?> playerClass = type("net.minecraft.entity.player.EntityPlayerMP");
        Constructor<?> mc = manager.getDeclaredConstructor(w);
        mc.setAccessible(true);
        Constructor<?> pc = playerClass.getDeclaredConstructor(serverClass, serverWorld, profile, manager);
        pc.setAccessible(true);
        Object gameProfile = profile.getConstructor(java.util.UUID.class, String.class).newInstance(id, name.isEmpty() ? "Player" : name);
        Object ghost = pc.newInstance(server, world, gameProfile, mc.newInstance(world));
        Class<?> network = type("net.minecraft.network.NetworkManager");
        Constructor<?> nc = network.getDeclaredConstructor(boolean.class);
        nc.setAccessible(true);
        Object connection = nc.newInstance(false);
        io.netty.channel.embedded.EmbeddedChannel channel = new io.netty.channel.embedded.EmbeddedChannel(new io.netty.channel.ChannelDuplexHandler());
        Field channelField = network.getDeclaredField("field_150746_k");
        channelField.setAccessible(true);
        channelField.set(connection, channel);
        PLAYER_GHOST_CHANNELS.put(key, channel);
        Class<?> dispatcher = type("cpw.mods.fml.common.network.handshake.NetworkDispatcher");
        Constructor<?> dc = dispatcher.getDeclaredConstructor(network);
        dc.setAccessible(true);
        Field fmlKey = dispatcher.getDeclaredField("FML_DISPATCHER");
        @SuppressWarnings("unchecked")
        io.netty.util.AttributeKey<Object> attribute = (io.netty.util.AttributeKey<Object>) fmlKey.get(null);
        channel.attr(attribute).set(dc.newInstance(connection));
        Class<?> handler = type("net.minecraft.network.NetHandlerPlayServer");
        Constructor<?> hc = handler.getDeclaredConstructor(serverClass, network, playerClass);
        hc.setAccessible(true);
        Object handlerInstance = hc.newInstance(server, connection, ghost);
        Field playerHandler = playerClass.getDeclaredField("field_71135_a");
        playerHandler.setAccessible(true);
        if (playerHandler.get(ghost) == null) playerHandler.set(ghost, handlerInstance);
        Content1710.named(type("net.minecraft.entity.Entity"), "func_70012_b", double.class, double.class, double.class, float.class, float.class)
                .invoke(ghost, x, y, z, yaw, pitch);
        Object players = Content1710.named(serverClass, "func_71203_ab").invoke(server);
        Content1710.named(players.getClass(), "func_72377_c", playerClass).invoke(players, ghost);
        return ghost;
    }

    /** A ghost to its player's dimension, place and look; never hurt to death (Horizon's player is the one hurt). */
    private static void placeGhost(Object players, Object ghost, int dim, double x, double y, double z, float yaw, float pitch) throws Exception {
        Class<?> entity = type("net.minecraft.entity.Entity");
        int now = ((Number) Content1710.field(ghost, "field_71093_bK")).intValue();
        if (now != dim) {
            Object target = Content1710.named(type("net.minecraft.server.MinecraftServer"), "func_71218_a", int.class).invoke(server, dim);
            if (target == null) return;
            Hooks1710.quietTeleport = true;
            try {
                Content1710.named(players.getClass(), "func_72356_a", ghost.getClass(), int.class).invoke(players, ghost, dim);
            } finally {
                Hooks1710.quietTeleport = false;
            }
        }
        Content1710.named(entity, "func_70012_b", double.class, double.class, double.class, float.class, float.class).invoke(ghost, x, y, z, yaw, pitch);
        try {
            Object level = Content1710.field(ghost, "field_70170_p");
            Object chunks = Content1710.named(level.getClass(), "func_73040_p").invoke(level);
            Content1710.named(chunks.getClass(), "func_72685_d", ghost.getClass()).invoke(chunks, ghost);
        } catch (Throwable t) {
            // the next move tries again
        }
        Content1710.named(type("net.minecraft.entity.EntityLivingBase"), "func_70606_j", float.class).invoke(ghost, 20f);
        setField(ghost, "field_70143_R", 0f);
    }

    /** Horizon's player's place and look, told every tick (`look`): x, y, z, yaw, pitch. */
    static volatile double[] look;

    static String look(double x, double y, double z, float yaw, float pitch) {
        look = new double[] {x, y, z, yaw, pitch};
        return "ok";
    }

    /** The runtime id of what last attacked the bridge's player (-1: nothing since it was told), for Horizon to name. */
    private static volatile int lastAttacker = -1;

    static void attackedBy(Object attacker) {
        Object id = Content1710.field(attacker, "field_145783_c");
        if (id instanceof Number n) lastAttacker = n.intValue();
    }

    /** One of Horizon's other players' ghosts (never hurt there). */
    static boolean isPlayerGhost(Object entity) {
        return entity != null && PLAYER_GHOSTS.containsValue(entity);
    }

    /** The bridge's player (Horizon's), for the screens' client to stand where it stands. */
    static Object bridgePlayer() {
        return player;
    }

    /** The game mode Horizon's player is in, as the runtime's player has it (0 survival, 1 creative): -1 not set yet. */
    private static int gameMode = -1;

    /** The runtime's player takes Horizon's game mode: in creative their mobs let it alone and nothing hurts it. */
    static void gameMode(int mode) throws Exception {
        if (mode == gameMode || player == null) return;
        onServer(() -> {
            if (player == null) return null;
            Class<?> gameType = type("net.minecraft.world.WorldSettings$GameType");
            Object type = Content1710.named(gameType, "func_77146_a", int.class).invoke(null, mode);
            Content1710.named(player.getClass(), "func_71033_a", gameType).invoke(player, type);
            gameMode = mode;
            return null;
        });
    }

    /** A stand-in player its world would have killed: whole again; Horizon's player takes a lethal blow if it was its own. */
    static void standInSurvived(Object who) throws Exception {
        Class<?> living = type("net.minecraft.entity.EntityLivingBase");
        if (who == player) pendingDamage += 20;
        Content1710.named(living, "func_70606_j", float.class).invoke(who, 20f);
        setField(who, "field_70128_L", false);
    }

    /**
     * The screens' client's player (HorizonView, a viewer of its own) has the bridge player's mods' data: a mod's player
     * data kept by UUID in a map (LOTR's alignment, fast travel, titles) is the same object under the viewer's UUID, so its
     * HUD and screens show Horizon's player's. On the server thread; a mod without such a map is left alone.
     */
    private static void shareWithViewer() {
        java.util.UUID viewer = java.util.UUID.nameUUIDFromBytes("horizon-viewer".getBytes());
        // Any mod's HUD is the viewer's: it is where the bridge player is, in its dimension.
        bringViewer(viewer);
        if (sharingNone) return;
        try {
            java.util.UUID own = (java.util.UUID) Content1710.named(type("net.minecraft.entity.Entity"), "func_110124_au").invoke(player);
            if (own == null || own.equals(viewer)) return;
            Class<?> levelData = type("lotr.common.LOTRLevelData");
            if (dataMap == null) {
                java.lang.reflect.Field f = levelData.getDeclaredField("playerDataMap");
                f.setAccessible(true);
                dataMap = f;
            }
            @SuppressWarnings("unchecked")
            java.util.Map<Object, Object> map = (java.util.Map<Object, Object>) dataMap.get(null);
            Object data = Content1710.named(levelData, "getData", java.util.UUID.class).invoke(null, own);
            // Every id the viewer goes by: the one it logged in with, the server's for its name (an offline server makes
            // one from it), and its client player's (the session's): LOTR keys its data by whichever it has at hand.
            java.util.Set<java.util.UUID> ids = viewerIds(viewer);
            // The first time in this server's run: of the copies saved under each id (a run where they were apart left
            // the quest in one, the faction in another), the newest is the one kept for all of them.
            if (sharedOn != server) {
                sharedOn = server;
                try {
                    Method fileOf = levelData.getDeclaredMethod("getLOTRPlayerDat", java.util.UUID.class);
                    fileOf.setAccessible(true);
                    java.util.UUID newest = own;
                    long best = -1;
                    java.util.Set<java.util.UUID> all = new java.util.HashSet<>(ids);
                    all.add(own);
                    for (java.util.UUID id : all) {
                        java.io.File file = (java.io.File) fileOf.invoke(null, id);
                        if (file != null && file.exists() && file.lastModified() > best) {
                            best = file.lastModified();
                            newest = id;
                        }
                    }
                    if (!newest.equals(own)) {
                        Object latest = Content1710.named(levelData, "getData", java.util.UUID.class).invoke(null, newest);
                        if (latest != null) {
                            map.put(own, latest);
                            data = latest;
                        }
                        System.err.println("[horizon] the player's mod data taken from " + newest + " (saved last)");
                    }
                } catch (Throwable t) {
                    System.err.println("[horizon] the newest player data: " + t);
                }
            }
            if (!ids.equals(sharedIds)) {
                sharedIds = ids;
                System.err.println("[horizon] the viewer's ids " + ids + " share the data of " + own);
            }
            for (java.util.UUID id : ids) {
                if (!id.equals(own) && data != null && map.get(id) != data) map.put(id, data);
            }

        } catch (ClassNotFoundException e) {
            sharingNone = true;
        } catch (Throwable t) {
            if (!sharingFailed) System.err.println("[horizon] the viewer's mod data: " + t);
            sharingFailed = true;
        }
    }

    /** The viewer's ids: its server player's (found by name too) and its client player's. */
    private static java.util.Set<java.util.UUID> viewerIds(java.util.UUID viewer) {
        java.util.Set<java.util.UUID> ids = new java.util.HashSet<>();
        ids.add(viewer);
        try {
            Class<?> entity = type("net.minecraft.entity.Entity");
            Method uuid = Content1710.named(entity, "func_110124_au");
            Object viewerPlayer = viewerPlayer(viewer);
            if (viewerPlayer != null) ids.add((java.util.UUID) uuid.invoke(viewerPlayer));
            Object mc = Content1710.named(type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object client = mc == null ? null : Content1710.field(mc, "field_71439_g");
            if (client != null) ids.add((java.util.UUID) uuid.invoke(client));
            // The client session's id, before its player exists: shared before the viewer logs in, so what its client
            // tells the server then (LOTR's ClientInfo: the faction it views) is already the bridge player's.
            Object session = mc == null ? null : Content1710.call(Content1710.named(mc.getClass(), "func_110432_I"), mc);
            Object profile = session == null ? null : Content1710.call(Content1710.named(session.getClass(), "func_148256_e"), session);
            Object sessionId = profile == null ? null : profile.getClass().getMethod("getId").invoke(profile);
            ids.add(sessionId instanceof java.util.UUID u ? u : new java.util.UUID(0L, 0L));
        } catch (Throwable t) {
            // the one it logged in with
        }
        return ids;
    }

    /** The viewer's server player: by its id, else by its name. */
    private static Object viewerPlayer(java.util.UUID viewer) throws Exception {
        Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
        Object list = Content1710.named(serverClass, "func_71203_ab").invoke(server);
        Object players = Content1710.field(list, "field_72404_b");
        if (!(players instanceof List<?> all)) return null;
        Class<?> entity = type("net.minecraft.entity.Entity");
        Method uuid = Content1710.named(entity, "func_110124_au");
        Method name = Content1710.named(type("net.minecraft.entity.player.EntityPlayer"), "func_70005_c_");
        for (Object p : all) if (viewer.equals(uuid.invoke(p))) return p;
        for (Object p : all) if ("HorizonView".equals(String.valueOf(name.invoke(p)))) return p;
        return null;
    }

    /** The viewer (its server player) into the bridge player's dimension and place, when it is in another (a new save puts it at the spawn). */
    private static void bringViewer(java.util.UUID viewer) {
        try {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object list = Content1710.named(serverClass, "func_71203_ab").invoke(server);
            Object found = viewerPlayer(viewer);
            if (found == null) return;
            int at = ((Number) Content1710.field(found, "field_71093_bK")).intValue();
            int want = ((Number) Content1710.field(player, "field_71093_bK")).intValue();
            if (at == want) {
                // Its client moves it with Horizon's player; a move of more than 10 blocks the server refuses ("moved too
                // quickly"), and then every one after it. Far behind: put where the bridge player is.
                double dx = f(found, "field_70165_t") - f(player, "field_70165_t");
                double dy = f(found, "field_70163_u") - f(player, "field_70163_u");
                double dz = f(found, "field_70161_v") - f(player, "field_70161_v");
                if (dx * dx + dy * dy + dz * dz < 64) return;
                Object net = Content1710.field(found, "field_71135_a");
                if (net != null) {
                    Content1710.named(net.getClass(), "func_147364_a", double.class, double.class, double.class, float.class, float.class).invoke(net,
                            f(player, "field_70165_t"), f(player, "field_70163_u"), f(player, "field_70161_v"), (float) f(player, "field_70177_z"), (float) f(player, "field_70125_A"));
                }
                return;
            }
            Hooks1710.quietTeleport = true;
            try {
                Content1710.named(list.getClass(), "func_72356_a", found.getClass(), int.class).invoke(list, found, want);
            } finally {
                Hooks1710.quietTeleport = false;
            }
            Object net = Content1710.field(found, "field_71135_a");
            if (net != null) {
                Content1710.named(net.getClass(), "func_147364_a", double.class, double.class, double.class, float.class, float.class).invoke(net,
                        f(player, "field_70165_t"), f(player, "field_70163_u"), f(player, "field_70161_v"), 0f, 0f);
            }
        } catch (Throwable t) {
            if (!viewerMoveFailed) System.err.println("[horizon] the viewer's dimension: " + t);
            viewerMoveFailed = true;
        }
    }

    private static boolean viewerMoveFailed;
    private static java.util.Set<java.util.UUID> sharedIds;
    /** The server the player data was last joined on (each run joins it once). */
    private static Object sharedOn;
    private static java.lang.reflect.Field dataMap;
    private static boolean sharingFailed, sharingNone;

    /** The biomes of the cells around those asked for, made together (the game asks for the next one next). */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> BIOMES_AHEAD = new java.util.concurrent.ConcurrentHashMap<>();

    /** What a biome says of itself (name, temperature, rainfall, id), read once. */
    private static final java.util.concurrent.ConcurrentHashMap<Object, String> BIOME_TEXT = new java.util.concurrent.ConcurrentHashMap<>();

    static String biomes(int dim, int qx, int qz) throws Exception {
        init();
        String key = dim + ":" + qx + "," + qz;
        String ahead = BIOMES_AHEAD.get(key);
        if (ahead != null) return ahead;
        return (String) onServer(() -> {
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            Method at = Content1710.named(type("net.minecraft.world.World"), "func_72807_a", int.class, int.class);
            if (BIOMES_AHEAD.size() > 200000) BIOMES_AHEAD.clear();
            String mine = null;
            // The cells round it too (a /locate biome sweeps wide): one trip to the server thread answers a 17x17 of them.
            for (int cx = -8; cx <= 8; cx++) {
                for (int cz = -8; cz <= 8; cz++) {
                    int ox = qx + cx * 4, oz = qz + cz * 4;
                    String k = dim + ":" + ox + "," + oz;
                    String cell = BIOMES_AHEAD.get(k);
                    if (cell == null) {
                        StringBuilder out = new StringBuilder();
                        for (int i = 0; i < 4; i++) {
                            for (int j = 0; j < 4; j++) {
                                Object biome = at.invoke(level, (ox + i) * 4 + 2, (oz + j) * 4 + 2);
                                if (out.length() > 0) out.append(';');
                                String text = BIOME_TEXT.get(biome);
                                if (text == null) {
                                    text = Content1710.field(biome, "field_76791_y") + "|" + Content1710.field(biome, "field_76750_F") + "|"
                                        + Content1710.field(biome, "field_76751_G") + "|" + Content1710.field(biome, "field_76756_M");
                                    BIOME_TEXT.put(biome, text);
                                }
                                out.append(text);
                            }
                        }
                        cell = out.toString();
                        BIOMES_AHEAD.put(k, cell);
                    }
                    if (cx == 0 && cz == 0) mine = cell;
                }
            }
            return mine;
        });
    }

    /**
     * The blocks of chunk (cx, cz) of dimension `dim` (its provider generates it: LOTR's Middle-earth is 100),
     * as "palette#columns": the palette is `name|meta;...`, a column is `index:run,...` from y 0 up
     * (x outer, z inner), columns joined by `|`.
     */
    static String chunk(int dim, int cx, int cz) throws Exception {
        init();
        String key = dim + ":" + cx + "," + cz;
        // Made ahead (with the one before it): handed over without a trip to the server thread, which a tick away.
        String ahead = PREFETCHED.remove(key);
        if (ahead != null) {
            SENT_CHUNKS.add(key);
            return ahead;
        }
        return (String) onServer(() -> {
            SENT_CHUNKS.add(key);
            Class<?> serverClass = type("net.minecraft.server.MinecraftServer");
            Object level = Content1710.named(serverClass, "func_71218_a", int.class).invoke(server, dim);
            String mine = convertChunk(level, cx, cz);
            // The time left of this call goes to the chunks next to it, as the game asks for them next.
            long until = System.nanoTime() + 120_000_000L;
            if (PREFETCHED.size() > 400) {
                PREFETCHED.clear();
            }
            int[][] ring = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}};
            for (int[] d : ring) {
                if (System.nanoTime() > until) break;
                String k = dim + ":" + (cx + d[0]) + "," + (cz + d[1]);
                if (PREFETCHED.containsKey(k) || SENT_CHUNKS.contains(k)) continue;
                try {
                    PREFETCHED.put(k, convertChunk(level, cx + d[0], cz + d[1]));
                } catch (Throwable t) {
                    break;
                }
            }
            return mine;
        });
    }

    /** `openWorld` being made off the call: the save's name and its answer once there ("!" and the failure). */
    private static final Map<String, String> OPENED_READY = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<String> OPENING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.ExecutorService OPENER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Horizon world opening");
        t.setDaemon(true);
        return t;
    });

    /** `openWorld`, not waited for: "?" while their save opens (seconds), then its answer once. */
    static String openWorldAsk(String name) {
        String ready = OPENED_READY.remove(name);
        if (ready != null) {
            OPENING.remove(name);
            return ready;
        }
        if (!OPENING.add(name)) return "?";
        OPENER.execute(() -> {
            String answer;
            try {
                answer = openWorld(name);
            } catch (Throwable t) {
                answer = "!" + t;
            }
            OPENED_READY.put(name, answer == null ? "" : answer);
        });
        return "?";
    }

    /** Chunks asked for with `chunkAsk` and being made. */
    private static final java.util.Set<String> CHUNKS_ASKED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * `chunk`, not waited for: the chunk is made on the server thread when it next serves (between its ticks, a chunk at
     * a time, so their tick is not held up), and its neighbours after it, each on its own; "?" until it is made (ask
     * again). Horizon's worker asking does not hold the runtime's connection while their server makes it.
     */
    static String chunkAsk(int dim, int cx, int cz) throws Exception {
        init();
        // Their save being opened (another world's, `openWorldAsk`): asked again once it is.
        if (!OPENING.isEmpty()) return "?";
        String key = dim + ":" + cx + "," + cz;
        // (Sent before it is taken: a change meanwhile is told, `listenToAllWorlds`.)
        if (PREFETCHED.containsKey(key)) SENT_CHUNKS.add(key);
        String ready = PREFETCHED.remove(key);
        if (ready != null) {
            CHUNKS_ASKED.remove(key);
            GUESSED.remove(key);
            SENT_CHUNKS.add(key);
            return ready;
        }
        // Asked for the first time, or only guessed until now: before the guesses.
        if (!CHUNKS_ASKED.add(key) && !GUESSED.remove(key)) return "?";
        laterChunk(() -> {
            chunkSteps(dim, cx, cz, CHUNK_WORK);
            // Its neighbours next, each a task of its own (served between ticks as time allows), and the chunks beyond it away
            // from the player: the land the player walks towards is asked for next.
            int ox = 0, oz = 0;
            try {
                if (player != null) {
                    ox = Integer.signum(cx - (((Number) Content1710.field(player, "field_70165_t")).intValue() >> 4));
                    oz = Integer.signum(cz - (((Number) Content1710.field(player, "field_70161_v")).intValue() >> 4));
                }
            } catch (Throwable t) {
                // the ring only
            }
            int[][] ring = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}, {ox, oz}, {2 * ox, 2 * oz}};
            for (int[] d : ring) {
                if (d[0] == 0 && d[1] == 0) continue;
                String k = dim + ":" + (cx + d[0]) + "," + (cz + d[1]);
                if (PREFETCHED.size() > 400 || CHUNK_GUESSES.size() > 24 || PREFETCHED.containsKey(k) || SENT_CHUNKS.contains(k) || !CHUNKS_ASKED.add(k)) continue;
                int nx = cx + d[0], nz = cz + d[1];
                GUESSED.add(k);
                CHUNK_GUESSES.add(new FutureTask<>(() -> {
                    // (Asked for meanwhile: made as such.)
                    if (GUESSED.contains(k)) chunkSteps(dim, nx, nz, CHUNK_GUESSES);
                    return null;
                }));
            }
            return null;
        });
        return "?";
    }

    /** Chunks converted ahead of being asked for ("dim:x,z" to the text `chunk` answers), and the tick they were made in. */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> PREFETCHED = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean fastChunks = true;
    private static final java.util.Map<Integer, String> BLOCK_NAMES = new java.util.concurrent.ConcurrentHashMap<>();

    /** One chunk's blocks, once its 3x3 are loaded: read from the chunk's own storage, else block by block. */
    private static String convertChunk(Object level, int cx, int cz) throws Exception {
        Class<?> w = type("net.minecraft.world.World");
        Method chunkAt = Content1710.named(w, "func_72964_e", int.class, int.class);
        // Made and decorated without drops (Forge's `restoringBlockSnapshots`, as when it puts blocks back): a goblet or a
        // plant a structure sets before what holds it breaks as it is set, and drops its item at the new place.
        boolean quiet = Content1710.setField(level, "restoringBlockSnapshots", true);
        Object chunk;
        try {
            chunk = chunkAt.invoke(level, cx, cz);
            // The ring around it: a chunk is populated (trees, ores, the mods' structures) once its three
            // south-east neighbours are loaded, and the population of the chunks to the north and west spills
            // into this one, so all of the 3x3 are loaded (a structure is not cut at this chunk's edge).
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx != 0 || dz != 0) chunkAt.invoke(level, cx + dx, cz + dz);
                }
            }
        } finally {
            if (quiet) Content1710.setField(level, "restoringBlockSnapshots", false);
        }
        if (fastChunks) {
            try {
                return fromStorage(chunk);
            } catch (Throwable t) {
                fastChunks = false;
                System.err.println("[horizon] chunks are read block by block: " + t);
            }
        }
        return convertSlow(level, cx, cz);
    }

    /** A flower pot by its tile, as the chunks and changes name it: `horizon.potted/<plant>|meta` (the plant is the tile's),
     *  the game's own empty pot when nothing is in it; null for anything else. */
    private static String potted(Object tile) throws Exception {
        if (tile == null || !tile.getClass().getName().endsWith("TileEntityFlowerPot")) return null;
        boolean own = !tile.getClass().getName().startsWith("net.minecraft.");
        Object plant = own ? Content1710.field(tile, "item") : Content1710.named(tile.getClass(), "func_145965_a").invoke(tile);
        Object meta = own ? Content1710.field(tile, "meta") : Content1710.named(tile.getClass(), "func_145966_b").invoke(tile);
        Object items = type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
        Object name = plant == null ? null : nameOf.invoke(items, plant);
        return name == null ? "minecraft:flower_pot|0" : "horizon.potted/" + name + "|" + meta;
    }

    /** The chunk's columns from its sections' arrays: ids (LSB bytes and MSB nibbles) and metadata nibbles. */
    private static String fromStorage(Object chunk) throws Exception {
        Class<?> chunkClass = type("net.minecraft.world.chunk.Chunk");
        Class<?> storage = type("net.minecraft.world.chunk.storage.ExtendedBlockStorage");
        Class<?> nibble = type("net.minecraft.world.chunk.NibbleArray");
        Object[] sections = (Object[]) Content1710.named(chunkClass, "func_76587_i").invoke(chunk);
        Method lsbOf = Content1710.named(storage, "func_76658_g"), msbOf = Content1710.named(storage, "func_76660_i"), metaOf = Content1710.named(storage, "func_76669_j");
        java.lang.reflect.Field dataField = nibble.getDeclaredField("field_76585_a");
        dataField.setAccessible(true);
        byte[][] lsb = new byte[16][], msb = new byte[16][], meta = new byte[16][];
        for (int s = 0; s < 16 && s < sections.length; s++) {
            if (sections[s] == null) continue;
            lsb[s] = (byte[]) lsbOf.invoke(sections[s]);
            Object m = msbOf.invoke(sections[s]);
            msb[s] = m == null ? null : (byte[]) dataField.get(m);
            meta[s] = (byte[]) dataField.get(metaOf.invoke(sections[s]));
        }
        Class<?> blockClass = type("net.minecraft.block.Block");
        Method byId = Content1710.named(blockClass, "func_149729_e", int.class);
        Map<Integer, String> pots = new HashMap<>();
        for (Object tile : ((Map<?, ?>) Content1710.field(chunk, "field_150816_i")).values()) {
            String pot = potted(tile);
            if (pot != null) pots.put(((Integer) Content1710.field(tile, "field_145848_d")) << 8 | (((Integer) Content1710.field(tile, "field_145849_e")) & 15) << 4 | ((Integer) Content1710.field(tile, "field_145851_c")) & 15, pot);
        }
        List<String> palette = new ArrayList<>();
        int[] slot = new int[4096 * 16];
        java.util.Arrays.fill(slot, -1);
        StringBuilder columns = new StringBuilder(8192);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if (x + z > 0) columns.append('|');
                int last = -1, run = 0;
                boolean first = true;
                for (int y = 0; y < 256; y++) {
                    int s = y >> 4, i = ((y & 15) << 8) | (z << 4) | x;
                    int id = 0, m = 0;
                    if (lsb[s] != null) {
                        id = lsb[s][i] & 255;
                        if (msb[s] != null) id |= ((i & 1) == 0 ? msb[s][i >> 1] & 15 : (msb[s][i >> 1] >> 4) & 15) << 8;
                        m = (i & 1) == 0 ? meta[s][i >> 1] & 15 : (meta[s][i >> 1] >> 4) & 15;
                    }
                    int k = (id << 4) | m;
                    int at = slot[k];
                    if (at < 0) {
                        String name = BLOCK_NAMES.get(id);
                        if (name == null) {
                            Object block = byId.invoke(null, id);
                            name = String.valueOf(nameOf.invoke(blockRegistry, block));
                            BLOCK_NAMES.put(id, name);
                        }
                        at = palette.size();
                        palette.add(name + "|" + m);
                        slot[k] = at;
                    }
                    String pot = pots.isEmpty() ? null : pots.get(y << 8 | z << 4 | x);
                    if (pot != null) {
                        at = palette.indexOf(pot);
                        if (at < 0) {
                            at = palette.size();
                            palette.add(pot);
                        }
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
    }

    /** The same, a block at a time through the world (when the storage's names are not the game's). */
    private static String convertSlow(Object level, int cx, int cz) throws Exception {
            Class<?> w = type("net.minecraft.world.World");
            Method chunkAt = Content1710.named(w, "func_72964_e", int.class, int.class);
            chunkAt.invoke(level, cx, cz);
            // The ring around it: a chunk is populated (trees, ores, the mods' structures) once its three
            // south-east neighbours are loaded, and the population of the chunks to the north and west spills
            // into this one, so all of the 3x3 are loaded (a structure is not cut at this chunk's edge).
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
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
    static String setSlot(int slot, String item, int meta, int count, String data) throws Exception {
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
                withData(held, data);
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
                        .append(Content1710.field(s, "field_77994_a")).append(',').append(itemData(s)).append(';');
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
    /// The metadata values of a block (by name) that have no collision box where the block's other values have one (an open gate).
    static final java.util.Map<String, boolean[]> PASSABLE = new java.util.concurrent.ConcurrentHashMap<>();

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
                boolean[] empty = new boolean[16];
                boolean[] solid = new boolean[16];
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
                        boolean failed = false;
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
                                failed = true;
                            }
                        }
                        if (collide != null && make != null && !failed) {
                            if (found.isEmpty()) empty[meta] = true; else solid[meta] = true;
                        }
                        all[meta] = found.isEmpty() ? new double[][] {out} : found.toArray(new double[0][]);
                    } catch (Throwable t) {
                        all[meta] = null;
                    }
                }
                setBlock.invoke(world, 1000, 70, 1000, blockByName.invoke(null, "minecraft:air"), 0, 3);
                LAST.put(key(1000, 70, 1000), "minecraft:air|0");
                boolean any = false;
                for (boolean b : empty) any |= b;
                // The values with no collision box (a gate open, litter on the ground, leaves' fallen ones) are passable, in a
                // block solid in some values and in one solid in none alike.
                if (any) PASSABLE.put(name, empty); else PASSABLE.remove(name);
                return all;
            });
        } catch (Throwable t) {
            return new double[16][][];
        }
    }
}
