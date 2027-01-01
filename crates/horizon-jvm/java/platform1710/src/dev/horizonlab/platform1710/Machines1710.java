package dev.horizonlab.platform1710;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What goes between Horizon's blocks and the mods' beside them: redstone both ways, a hopper's items, bone meal; and what
 * an item says of itself. All by 1.7.10's own code (the hopper's, `ItemDye`'s), which the mods' blocks are made for.
 */
final class Machines1710 {
    private Machines1710() {}

    /** What Horizon's blocks give the mods' ones: by the place of the block that gives and the side asked (`at`), 1 to 15. */
    private static final Map<Long, Integer> POWER = new ConcurrentHashMap<>();
    /** The world those are in, and its dimension. */
    private static volatile Object powered;
    private static int poweredDim = Integer.MIN_VALUE;

    private static long at(int x, int y, int z, int side) {
        return ((long) x & 0x3FFFFFF) << 37 | ((long) z & 0x3FFFFFF) << 11 | (long) (y & 0xFF) << 3 | side & 7;
    }

    private static final int[][] SIDES = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};

    /** `World.getIndirectPowerLevelTo`, whose own answer is `own`: what Horizon's block there gives, if that is more. */
    public static int power(int own, Object world, int x, int y, int z, int side) {
        if (world != powered || own >= 15 || POWER.isEmpty()) return own;
        Integer given = POWER.get(at(x, y, z, side));
        return given == null ? own : Math.max(own, given);
    }

    /**
     * Horizon's redstone round the mods' blocks in dimension `dim`: `x,y,z,` and six hex digits, what comes from each side
     * (down, up, north, south, west, east), `;`-joined, those that changed. Each such block is told, as by a wire beside it.
     */
    static void powers(int dim, String spec) {
        World1710.later(() -> {
            Object level = World1710.here();
            if (dim != poweredDim || powered != level) {
                POWER.clear();
                poweredDim = dim;
                powered = level;
            }
            Object wire = Content1710.named(World1710.type("net.minecraft.block.Block"), "func_149684_b", String.class).invoke(null, "minecraft:redstone_wire");
            Method tell = Content1710.named(World1710.type("net.minecraft.world.World"), "func_147460_e", int.class, int.class, int.class,
                    World1710.type("net.minecraft.block.Block"));
            for (String entry : spec.split(";")) {
                String[] p = entry.split(",");
                if (p.length < 4 || p[3].length() < 6) continue;
                int x = Integer.parseInt(p[0]), y = Integer.parseInt(p[1]), z = Integer.parseInt(p[2]);
                for (int d = 0; d < 6; d++) {
                    int given = Character.digit(p[3].charAt(d), 16);
                    long k = at(x + SIDES[d][0], y + SIDES[d][1], z + SIDES[d][2], d);
                    if (given > 0) POWER.put(k, given);
                    else POWER.remove(k);
                }
                try {
                    tell.invoke(level, x, y, z, wire);
                } catch (Throwable t) {
                    System.err.println("[horizon] redstone told to a block of theirs at " + entry + ": " + World1710.causeOf(t));
                }
            }
            return null;
        });
    }

    /**
     * The mods' blocks redstone matters to, `name=flags;...`: 1 gives it, 2 looks for it (it has a tile,
     * or hears of its neighbours and is none of those that do for what holds them up).
     */
    static String redstoneBlocks() throws Exception {
        World1710.init();
        Class<?> block = World1710.type("net.minecraft.block.Block");
        List<Class<?>> held = new ArrayList<>();
        for (String n : new String[] {"BlockBush", "BlockLeavesBase", "BlockLog", "BlockFalling", "BlockTorch", "BlockVine", "BlockCactus", "BlockReed",
                "BlockLadder", "BlockSnow", "BlockLiquid", "BlockStairs", "BlockWall", "BlockPane", "BlockFence", "BlockCarpet", "BlockGrass", "BlockFire"}) {
            try {
                held.add(World1710.type("net.minecraft.block." + n));
            } catch (ClassNotFoundException e) {
                // not one of this version's
            }
        }
        Object registry = World1710.type("cpw.mods.fml.common.registry.GameData").getMethod("getBlockRegistry").invoke(null);
        Method nameOf = Content1710.named(registry.getClass(), "func_148750_c", Object.class);
        Class<?> access = World1710.type("net.minecraft.world.IBlockAccess");
        Method tiled = Content1710.named(block, "hasTileEntity", int.class);
        StringBuilder out = new StringBuilder();
        for (Object b : (Iterable<?>) registry) {
            String name = String.valueOf(nameOf.invoke(registry, b));
            if (name.startsWith("minecraft:")) continue;
            int flags = 0;
            try {
                if (Boolean.TRUE.equals(Content1710.named(b.getClass(), "func_149744_f").invoke(b))) flags |= 1;
                // One that gives some without saying that it does (Electrical Age's converters).
                for (String n : new String[] {"func_149709_b", "func_149748_c"}) {
                    if (Content1710.named(b.getClass(), n, access, int.class, int.class, int.class, int.class).getDeclaringClass() != block) flags |= 1;
                }
                boolean hears = Content1710.named(b.getClass(), "func_149695_a", World1710.type("net.minecraft.world.World"), int.class, int.class,
                        int.class, block).getDeclaringClass() != block;
                for (Class<?> c : held) hears &= !c.isInstance(b);
                for (int meta = 0; meta < 16 && !hears; meta++) hears = Boolean.TRUE.equals(tiled.invoke(b, meta));
                if (hears) flags |= 2;
            } catch (Throwable t) {
                flags |= 2;
            }
            if (flags != 0) out.append(name).append('=').append(flags).append(';');
        }
        return out.toString();
    }

    private static volatile List<int[]> watched = List.of();
    private static final Map<String, String> TOLD = new HashMap<>();
    private static final StringBuilder SIGNALS = new StringBuilder();

    /** The blocks whose redstone Horizon wants to hear of from now on, `x,y,z;...`. */
    static void watch(String spec) {
        List<int[]> all = new ArrayList<>();
        for (String entry : spec.split(";")) {
            String[] p = entry.split(",");
            if (p.length == 3) all.add(new int[] {Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])});
        }
        synchronized (SIGNALS) {
            watched = all;
            // All of them told again: Horizon keeps none of those it let go.
            TOLD.clear();
            SIGNALS.setLength(0);
        }
    }

    /** What changed of it since the last call: `x,y,z=` and twelve hex digits (to each side weakly, then strongly). */
    static String signals() {
        synchronized (SIGNALS) {
            String out = SIGNALS.toString();
            SIGNALS.setLength(0);
            return out;
        }
    }

    /** `HORIZON_1710_DEBUG`: what each block watched gets and gives, every two seconds. */
    private static final boolean DEBUG = System.getenv("HORIZON_1710_DEBUG") != null;

    private static void debug(Object level) throws Exception {
        Class<?> w = World1710.type("net.minecraft.world.World");
        for (int[] p : watched) {
            Object b = Content1710.named(w, "func_147439_a", int.class, int.class, int.class).invoke(level, p[0], p[1], p[2]);
            System.out.println("[debug] " + p[0] + "," + p[1] + "," + p[2] + " " + b.getClass().getSimpleName()
                    + " gets " + Content1710.named(w, "func_94572_D", int.class, int.class, int.class).invoke(level, p[0], p[1], p[2])
                    + " gives " + TOLD.get(p[0] + "," + p[1] + "," + p[2]) + "; " + POWER.size() + " powered sides, in the same world " + (level == powered)
                    + ", time " + Content1710.named(w, "func_72820_D").invoke(level) + ", light " + Content1710.named(w, "func_72957_l", int.class, int.class, int.class).invoke(level, p[0], p[1] + 1, p[2]));
        }
    }

    /** The overworld's hour and weather as Horizon's are (crops, solar panels, what comes out at night). */
    static void sky(int time, boolean rain, boolean thunder) {
        World1710.later(() -> {
            Object level = World1710.worldObject();
            Class<?> w = World1710.type("net.minecraft.world.World");
            long is = ((Number) Content1710.named(w, "func_72820_D").invoke(level)).longValue();
            if (Math.abs(is - time) > 40) Content1710.named(w, "func_72877_b", long.class).invoke(level, (long) time);
            Object info = Content1710.named(w, "func_72912_H").invoke(level);
            Content1710.named(info.getClass(), "func_76084_b", boolean.class).invoke(info, rain);
            Content1710.named(info.getClass(), "func_76069_a", boolean.class).invoke(info, thunder);
            // (Not changed by its own clock before it is told again.)
            Content1710.named(info.getClass(), "func_76080_g", int.class).invoke(info, 12_000);
            Content1710.named(info.getClass(), "func_76090_f", int.class).invoke(info, 12_000);
            return null;
        });
    }

    /** After each tick of theirs, on the server thread. */
    static void tickEnd() {
        List<int[]> all = watched;
        if (DEBUG && World1710.ticks() % 40 == 0) {
            try {
                debug(World1710.here());
            } catch (Throwable t) {
                System.out.println("[debug] " + World1710.causeOf(t));
            }
        }
        if (all.isEmpty() || World1710.ticks() % 2 != 0) return;
        try {
            Object level = World1710.here();
            Class<?> block = World1710.type("net.minecraft.block.Block"), access = World1710.type("net.minecraft.world.IBlockAccess");
            Method get = Content1710.named(World1710.type("net.minecraft.world.World"), "func_147439_a", int.class, int.class, int.class);
            Method weak = Content1710.named(block, "func_149709_b", access, int.class, int.class, int.class, int.class);
            Method strong = Content1710.named(block, "func_149748_c", access, int.class, int.class, int.class, int.class);
            synchronized (SIGNALS) {
                if (all != watched) return;
                for (int[] p : all) {
                    Object b = get.invoke(level, p[0], p[1], p[2]);
                    StringBuilder now = new StringBuilder(12);
                    for (int i = 0; i < 12; i++) {
                        int given = 0;
                        try {
                            given = ((Number) (i < 6 ? weak : strong).invoke(b, level, p[0], p[1], p[2], i % 6)).intValue();
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            // gives none
                        }
                        now.append(Character.forDigit(Math.max(0, Math.min(15, given)), 16));
                    }
                    String key = p[0] + "," + p[1] + "," + p[2], is = now.toString();
                    if (is.equals(TOLD.getOrDefault(key, "000000000000"))) continue;
                    TOLD.put(key, is);
                    SIGNALS.append(key).append('=').append(is).append(';');
                }
            }
        } catch (Throwable t) {
            // the next tick's
        }
    }

    // ---- a hopper ----

    /** The items at a place as a hopper finds them (both halves of a chest), null for none. */
    private static Object inventory(Object level, int x, int y, int z) throws Exception {
        return Content1710.named(World1710.type("net.minecraft.tileentity.TileEntityHopper"), "func_145893_b", World1710.type("net.minecraft.world.World"),
                double.class, double.class, double.class).invoke(null, level, x + 0.5, y + 0.5, z + 0.5);
    }

    /** A stack as `name,meta,count,data`. */
    static String written(Object stack) throws Exception {
        return itemName(stack) + "," + ((Number) call(stack, "func_77960_j")).intValue() + "," + count(stack) + "," + World1710.itemData(stack);
    }

    static Object stack(String name, int meta, int count, String data) throws Exception {
        Object registry = World1710.type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
        Object item = Content1710.named(registry.getClass(), "func_82594_a", String.class).invoke(registry, name);
        if (item == null) return null;
        Object stack = World1710.type("net.minecraft.item.ItemStack").getConstructor(World1710.type("net.minecraft.item.Item"), int.class, int.class)
                .newInstance(item, count, meta);
        World1710.withData(stack, data);
        return stack;
    }

    private static int count(Object stack) {
        return stack == null ? 0 : ((Number) Content1710.field(stack, "field_77994_a")).intValue();
    }

    /**
     * One item of the first of `slots` (`name,meta,data;...`, an empty one for an empty slot) that the block takes through
     * `side`: that slot's index, "-1" when it takes none of them, "" when it holds no items.
     */
    static String hopperInsert(int x, int y, int z, int side, String slots) throws Exception {
        World1710.init();
        return (String) World1710.onServer(() -> {
            Object level = World1710.here();
            Object into = inventory(level, x, y, z);
            if (into == null) return "";
            Method insert = Content1710.named(World1710.type("net.minecraft.tileentity.TileEntityHopper"), "func_145889_a",
                    World1710.type("net.minecraft.inventory.IInventory"), World1710.type("net.minecraft.item.ItemStack"), int.class);
            String[] all = slots.split(";", -1);
            for (int i = 0; i < all.length; i++) {
                String[] p = all[i].split(",", -1);
                if (p.length < 3) continue;
                Object one = stack(p[0], Integer.parseInt(p[1]), 1, p[2]);
                if (one != null && count(insert.invoke(null, into, one, side)) == 0) {
                    call(into, "func_70296_d");
                    return String.valueOf(i);
                }
            }
            return "-1";
        });
    }

    private static Object call(Object on, String name) throws Exception {
        return Content1710.named(on.getClass(), name).invoke(on);
    }

    /**
     * One item the block gives through `side` that fits: any when `anyRoom`, else one like those of `partial`
     * (`name,meta,data;...`). `name,meta,1,data`; "-" when it gives none, "" when it holds no items.
     */
    static String hopperExtract(int x, int y, int z, int side, boolean anyRoom, String partial) throws Exception {
        World1710.init();
        return (String) World1710.onServer(() -> {
            Object from = inventory(World1710.here(), x, y, z);
            if (from == null) return "";
            Class<?> stackType = World1710.type("net.minecraft.item.ItemStack"), sided = World1710.type("net.minecraft.inventory.ISidedInventory");
            int[] slots;
            if (sided.isInstance(from)) {
                slots = (int[]) Content1710.named(from.getClass(), "func_94128_d", int.class).invoke(from, side);
            } else {
                slots = new int[((Number) call(from, "func_70302_i_")).intValue()];
                for (int i = 0; i < slots.length; i++) slots[i] = i;
            }
            if (slots == null) return "-";
            java.util.Set<String> wanted = new java.util.HashSet<>(List.of(partial.split(";")));
            for (int slot : slots) {
                Object there = Content1710.named(from.getClass(), "func_70301_a", int.class).invoke(from, slot);
                if (count(there) <= 0) continue;
                if (sided.isInstance(from) && !Boolean.TRUE.equals(Content1710.named(from.getClass(), "func_102008_b", int.class, stackType, int.class)
                        .invoke(from, slot, there, side))) continue;
                String name = itemName(there), data = World1710.itemData(there);
                int meta = ((Number) call(there, "func_77960_j")).intValue();
                if (!anyRoom && !wanted.contains(name + "," + meta + "," + data)) continue;
                Object one = Content1710.named(from.getClass(), "func_70298_a", int.class, int.class).invoke(from, slot, 1);
                if (count(one) <= 0) continue;
                call(from, "func_70296_d");
                return name + "," + meta + "," + count(one) + "," + data;
            }
            return "-";
        });
    }

    private static String itemName(Object stack) throws Exception {
        Object registry = World1710.type("cpw.mods.fml.common.registry.GameData").getMethod("getItemRegistry").invoke(null);
        return String.valueOf(Content1710.named(registry.getClass(), "func_148750_c", Object.class).invoke(registry, call(stack, "func_77973_b")));
    }

    // ---- bone meal, and what an item says ----

    /** What stands at and over a place (`HORIZON_1710_DEBUG`). */
    static void debugColumn(String what, int x, int y, int z) throws Exception {
        if (!DEBUG) return;
        Object level = World1710.here();
        StringBuilder column = new StringBuilder();
        for (int dy = -1; dy < 12; dy++) column.append(' ').append(World1710.atIn(level, x, y + dy, z));
        System.out.println("[debug] " + what + " at " + x + "," + y + "," + z + ", up from below:" + column + ", light " + Content1710.named(
                World1710.type("net.minecraft.world.World"), "func_72957_l", int.class, int.class, int.class).invoke(level, x, y + 1, z));
    }

    /** Bone meal on the block, as `ItemDye` uses it (its event is the mods' too): whether it was taken. */
    static String bonemeal(int x, int y, int z) throws Exception {
        World1710.init();
        return (String) World1710.onServer(() -> {
            Object meal = stack("minecraft:dye", 15, 1, "");
            Object taken = Content1710.named(World1710.type("net.minecraft.item.ItemDye"), "applyBonemeal", World1710.type("net.minecraft.item.ItemStack"),
                    World1710.type("net.minecraft.world.World"), int.class, int.class, int.class, World1710.type("net.minecraft.entity.player.EntityPlayer"))
                    .invoke(null, meal, World1710.here(), x, y, z, World1710.playerObject());
            debugColumn("bone meal taken " + taken, x, y, z);
            return String.valueOf(taken);
        });
    }

    /**
     * What the item itself writes under its name, a line each, then a line of "\u0001" and what mods add to any item's
     * (`ItemTooltipEvent`). `flags`: 1 advanced tooltips, 2 shift held, 4 control, 8 alt.
     */
    static synchronized String tooltip(String name, int meta, int count, String data, int flags) throws Exception {
        World1710.init();
        Object stack = stack(name, meta, count, data);
        if (stack == null) return "";
        Class<?> player = World1710.type("net.minecraft.entity.player.EntityPlayer"), stackType = World1710.type("net.minecraft.item.ItemStack");
        Class<?> minecraft = World1710.type("net.minecraft.client.Minecraft");
        Object client = Content1710.field(Content1710.named(minecraft, "func_71410_x").invoke(null), "field_71439_g");
        Object who = client != null ? client : World1710.playerObject();
        boolean advanced = (flags & 1) != 0;
        List<Object> own = new ArrayList<>(), all = new ArrayList<>();
        int before = Hooks1710.modifiers;
        Hooks1710.modifiers = flags >> 1 & 7;
        try {
            Object item = call(stack, "func_77973_b");
            try {
                Content1710.named(item.getClass(), "func_77624_a", stackType, player, List.class, boolean.class).invoke(item, stack, who, own, advanced);
            } catch (java.lang.reflect.InvocationTargetException e) {
                System.err.println("[horizon] what " + name + " says of itself: " + World1710.causeOf(e));
            }
            all.add(call(stack, "func_82833_r"));
            all.addAll(own);
            List<Object> was = new ArrayList<>(all);
            try {
                Object event = World1710.type("net.minecraftforge.event.entity.player.ItemTooltipEvent").getConstructor(stackType, player, List.class, boolean.class)
                        .newInstance(stack, who, all, advanced);
                Object bus = World1710.type("net.minecraftforge.common.MinecraftForge").getField("EVENT_BUS").get(null);
                bus.getClass().getMethod("post", World1710.type("cpw.mods.fml.common.eventhandler.Event")).invoke(bus, event);
            } catch (java.lang.reflect.InvocationTargetException e) {
                System.err.println("[horizon] what mods add to " + name + ": " + World1710.causeOf(e));
            }
            for (Object line : was) all.remove(line);
        } finally {
            Hooks1710.modifiers = before;
        }
        StringBuilder out = new StringBuilder();
        for (Object line : own) out.append(String.valueOf(line).replace('\n', ' ')).append('\n');
        out.append("\u0001\n");
        for (Object line : all) out.append(String.valueOf(line).replace('\n', ' ')).append('\n');
        return out.toString();
    }

    /** How long an item burns in a furnace, in ticks (its own say, and the mods' fuel handlers'). */
    static int burns(Object stack) {
        try {
            return ((Number) Content1710.named(World1710.type("net.minecraft.tileentity.TileEntityFurnace"), "func_145952_a",
                    World1710.type("net.minecraft.item.ItemStack")).invoke(null, stack)).intValue();
        } catch (Throwable t) {
            return 0;
        }
    }
}
