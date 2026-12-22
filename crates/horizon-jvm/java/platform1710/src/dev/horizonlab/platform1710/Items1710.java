package dev.horizonlab.platform1710;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * The items a mod's own code draws in a slot as something in three dimensions no model of a block's textures stands for: a mob
 * spawner with its creature in the cage, a beacon, a chest, a machine. Each is drawn once by that code in the hidden client,
 * as `Tiles1710` reads a block's tile, and Horizon has the polygons for the item's model.
 */
final class Items1710 {
    private Items1710() {}

    /** At most this many polygons an item. */
    private static final int MOST = 3000;
    /** The longest all of them may take, in milliseconds. */
    private static final long LONGEST = 60_000;

    /**
     * Draws them all. The textures go to `folder` as `0.png`..., the models to `models.txt` there, a line each: `<id>|<meta>`, a
     * tab, and its polygons `sheet,facing,x,y,z*4,u,v*4;...` (the facing in the order down, up, north, south, west, east; a block
     * is 0..1). Answers how many models and sheets there are.
     */
    static String models(String folder) throws Exception {
        World1710.init();
        long started = System.currentTimeMillis();
        Class<?> itemBlock = World1710.type("net.minecraft.item.ItemBlock"), stack = World1710.type("net.minecraft.item.ItemStack");
        Class<?> item = World1710.type("net.minecraft.item.Item"), tabs = World1710.type("net.minecraft.creativetab.CreativeTabs");
        List<Object[]> all = new ArrayList<>();
        for (Object[] entry : Content1710.items()) {
            String id = String.valueOf(entry[0]);
            if (id.startsWith("minecraft:")) continue;
            try {
                List<Object> subs = new ArrayList<>();
                Content1710.named(item, "func_150895_a", item, tabs, List.class).invoke(entry[1], entry[1], null, subs);
                java.util.Set<Integer> had = new java.util.HashSet<>();
                for (Object sub : subs) {
                    int meta = (Integer) Content1710.call(Content1710.named(stack, "func_77960_j"), sub);
                    if (had.add(meta)) all.add(new Object[] {id, meta, sub, itemBlock.isInstance(entry[1]) ? Content1710.field(entry[1], "field_150939_a") : null});
                }
            } catch (Throwable t) {
                // one that lists none
            }
        }
        Object level = World1710.here();
        Tiles1710.Sheets1710 sheets = new Tiles1710.Sheets1710(true);
        Map<String, String> out = new LinkedHashMap<>();
        String[] failure = {""};
        int[] failed = {0};
        // A second or so of them a frame, and no more than `LONGEST` in all: the game is waited for. The rest keep their icons.
        int[] next = {0};
        String[] now = {"the world"};
        try {
            // The tiles' renderers are told of the world, as when a client enters one (a spawner's makes its creatures then).
            render(() -> enter(level), now);
            long told = System.currentTimeMillis();
            while (next[0] < all.size() && System.currentTimeMillis() - told < LONGEST) {
                render(() -> {
                    World1710.renderInfo();
                    long until = System.currentTimeMillis() + 1000;
                    while (next[0] < all.size() && System.currentTimeMillis() < until) {
                        Object[] one = all.get(next[0]++);
                        now[0] = one[0] + "|" + one[1];
                        try {
                            String model = model(one, sheets);
                            if (model != null) out.put(now[0], model);
                        } catch (Throwable t) {
                            failed[0]++;
                            failure[0] = now[0] + ": " + World1710.causeOf(t);
                        }
                    }
                }, now);
                if (System.currentTimeMillis() - told > 5000)
                    System.err.println("[horizon] items drawn by the mods' own code: " + next[0] + " of " + all.size() + " looked at, " + out.size() + " drawn");
            }
            render(() -> enter(null), now);
        } catch (java.util.concurrent.TimeoutException e) {
            // Said by `render`; those drawn until then are kept.
        }
        File to = new File(folder);
        to.mkdirs();
        for (int i = 0; i < sheets.pages.size(); i++) {
            int[] pixels = sheets.pages.get(i);
            int size = (int) Math.round(Math.sqrt(pixels.length));
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, size, size, pixels, 0, size);
            javax.imageio.ImageIO.write(image, "png", new File(to, i + ".png"));
        }
        try (java.io.Writer w = java.nio.file.Files.newBufferedWriter(new File(to, "models.txt").toPath())) {
            for (Map.Entry<String, String> e : out.entrySet()) {
                w.write(e.getKey());
                w.write('\t');
                w.write(e.getValue());
                w.write('\n');
            }
        }
        System.err.println("[horizon] " + out.size() + " of " + all.size() + " items drawn by the mods' own code, " + sheets.pages.size() + " sheet(s), in "
                + (System.currentTimeMillis() - started) + " ms" + (failed[0] > 0 ? "; " + failed[0] + " failed, the last " + failure[0] : ""));
        return out.size() + "," + sheets.pages.size();
    }

    /** Does `job` on the render thread; one that does not end is given up, and the log told what it was at (`now`). */
    private static void render(Tiles1710.Drawing job, String[] now) throws Exception {
        Thread[] on = {null};
        FutureTask<Object> task = new FutureTask<>(() -> {
            on[0] = Thread.currentThread();
            job.draw();
            return null;
        });
        Gui1710.renderLater(() -> {
            task.run();
            return null;
        });
        try {
            task.get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            StringBuilder at = new StringBuilder("[horizon] drawing the mods' items stopped at " + now[0] + (on[0] == null ? ": no frame was drawn" : ""));
            if (on[0] != null) for (StackTraceElement line : on[0].getStackTrace()) at.append("\n[horizon]   at ").append(line);
            System.err.println(at);
            throw e;
        }
    }

    private static Object hadWorld, hadViewer;

    /** The renderers of tiles and entities are in `world` (null: in none, as before a game). */
    private static void enter(Object world) throws Exception {
        Class<?> tiles = World1710.type("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher");
        Object all = tiles.getField("field_147556_a").get(null);
        Class<?> managerType = World1710.type("net.minecraft.client.renderer.entity.RenderManager");
        java.lang.reflect.Field one = managerType.getDeclaredField("field_78727_a");
        one.setAccessible(true);
        Object manager = one.get(null);
        if (world != null) {
            hadWorld = Content1710.field(manager, "field_78722_g");
            hadViewer = Content1710.field(manager, "field_78734_h");
            Content1710.setField(manager, "field_78722_g", world);
            // Someone to look: a name over a head asks how far they are.
            Object someone = World1710.player;
            if (hadViewer == null && someone != null) Content1710.setField(manager, "field_78734_h", someone);
        } else {
            Content1710.setField(manager, "field_78722_g", hadWorld);
            Content1710.setField(manager, "field_78734_h", hadViewer);
        }
        Method told = Content1710.named(World1710.type("net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer"), "func_147496_a", World1710.type("net.minecraft.world.World"));
        for (Object renderer : new java.util.HashSet<>(((Map<?, ?>) Content1710.field(all, "field_147559_m")).values())) {
            if (renderer == null || renderer.getClass().getName().startsWith("net.minecraft.")) continue;
            try {
                told.invoke(renderer, world);
            } catch (Throwable t) {
                System.err.println("[horizon] " + renderer.getClass().getSimpleName() + " in a world: " + World1710.causeOf(t));
            }
        }
    }

    /** One item's model, or null when a mod's code does not draw it in three dimensions, or only with its blocks' textures. */
    private static String model(Object[] one, Tiles1710.Sheets1710 sheets) throws Exception {
        Object stack = one[2], block = one[3];
        Class<?> kinds = World1710.type("net.minecraftforge.client.IItemRenderer$ItemRenderType"), helps = World1710.type("net.minecraftforge.client.IItemRenderer$ItemRendererHelper");
        Object inventory = kinds.getField("INVENTORY").get(null);
        Class<?> stackType = World1710.type("net.minecraft.item.ItemStack");
        Object own = World1710.type("net.minecraftforge.client.MinecraftForgeClient").getMethod("getItemRenderer", stackType, kinds).invoke(null, stack, inventory);
        Class<?> blocks = World1710.type("net.minecraft.client.renderer.RenderBlocks");
        Object drawer = blocks.getConstructor().newInstance();
        List<Tiles1710.Poly> polys;
        if (own != null) {
            Class<?> renderer = World1710.type("net.minecraftforge.client.IItemRenderer");
            Object cube = helps.getField("INVENTORY_BLOCK").get(null);
            // One that draws on the slot itself (an icon) has its icon.
            if (!Boolean.TRUE.equals(renderer.getMethod("shouldUseRenderHelper", kinds, stackType, helps).invoke(own, inventory, stack, cube))) return null;
            Method render = renderer.getMethod("renderItem", kinds, stackType, Object[].class);
            polys = Tiles1710.polygons(() -> render.invoke(own, inventory, stack, new Object[] {drawer}));
        } else {
            if (block == null) return null;
            int type = ((Number) Content1710.call(Content1710.named(block.getClass(), "func_149645_b"), block)).intValue();
            // The game's own ways of drawing a block (0..41) are Horizon's own models.
            if (type < 42 || !Boolean.TRUE.equals(Content1710.named(blocks, "func_147739_a", int.class).invoke(null, type))) return null;
            Method render = Content1710.named(blocks, "func_147800_a", World1710.type("net.minecraft.block.Block"), int.class, float.class);
            Object textures = textures();
            Object sheet = World1710.type("net.minecraft.client.renderer.texture.TextureMap").getField("field_110575_b").get(null);
            Method bind = Content1710.named(textures.getClass(), "func_110577_a", World1710.type("net.minecraft.util.ResourceLocation"));
            polys = Tiles1710.polygons(() -> {
                bind.invoke(textures, sheet);
                render.invoke(drawer, block, one[1], 1f);
            });
        }
        // Only its blocks' textures: what the content's own model of it shows.
        boolean more = false;
        for (Tiles1710.Poly p : polys) more |= !Tiles1710.Sheets1710.name(p.texture()).equals("minecraft:textures/atlas/blocks.png");
        if (!more) return null;
        // One far larger than its slot (a tower) keeps its icon, as nothing would be seen of it.
        for (Tiles1710.Poly p : polys) for (int i = 0; i < 20; i++) if (i % 5 < 3 && Math.abs(p.v()[i]) > 2.5) return null;
        Map<Tiles1710.Poly, Tiles1710.Sheets1710.Place> places = sheets.places(polys.size() > MOST ? polys.subList(0, MOST) : polys);
        if (places.isEmpty()) return null;
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Tiles1710.Poly, Tiles1710.Sheets1710.Place> e : places.entrySet()) {
            float[] v = e.getKey().v();
            double[][] p = new double[4][];
            for (int k = 0; k < 4; k++) {
                double x = v[k * 5], y = v[k * 5 + 1], z = v[k * 5 + 2];
                // Around the middle of a block. A block's item is turned a quarter in 1.7.10's slot (`RenderItem`), one of a
                // renderer of its own is not.
                p[k] = own != null ? new double[] {x + 0.5, y + 0.5, z + 0.5} : new double[] {z + 0.5, y + 0.5, 0.5 - x};
            }
            double ax = p[2][0] - p[0][0], ay = p[2][1] - p[0][1], az = p[2][2] - p[0][2], bx = p[3][0] - p[1][0], by = p[3][1] - p[1][1], bz = p[3][2] - p[1][2];
            double nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
            if (nx * nx + ny * ny + nz * nz < 1e-16) continue;
            // The side it was drawn to be seen from (its corners as given, counterclockwise from there).
            out.append(e.getValue().sheet()).append(',').append(facing(nx, ny, nz));
            for (int k = 0; k < 4; k++)
                for (int a = 0; a < 3; a++) {
                    out.append(',');
                    World1710.fixed(out, p[k][a], 10000);
                }
            for (int k = 0; k < 4; k++) {
                double[] at = Tiles1710.Sheets1710.uv(v, k, e.getValue());
                out.append(',');
                World1710.fixed(out, at[0], 100000);
                out.append(',');
                World1710.fixed(out, at[1], 100000);
            }
            out.append(';');
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static Object textures() throws Exception {
        Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
        return Content1710.call(Content1710.named(mc.getClass(), "func_110434_K"), mc);
    }

    private static int facing(double x, double y, double z) {
        double ax = Math.abs(x), ay = Math.abs(y), az = Math.abs(z);
        if (ay >= ax && ay >= az) return y > 0 ? 1 : 0;
        if (ax >= az) return x > 0 ? 5 : 4;
        return z > 0 ? 3 : 2;
    }
}
