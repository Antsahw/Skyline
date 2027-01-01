package dev.horizonlab.platform1710;

import java.nio.FloatBuffer;

/** What the changed game classes ask ({@link Transformer1710}). */
public final class Hooks1710 {
    private Hooks1710() {}

    /** Set while the bridge moves its player between dimensions: no portal is looked for or built. */
    static volatile boolean quietTeleport;
    /** Set on the render thread while a model is read: its parts are recorded into `captured`, not drawn. */
    static boolean capturing;
    /** What was recorded, by the texture it was drawn with ("domain:path"), in the order the textures came. */
    static java.util.LinkedHashMap<String, StringBuilder> layers;
    /** The texture bound last while capturing. */
    static String texture = "";
    private static final FloatBuffer MATRIX = org.lwjgl.BufferUtils.createFloatBuffer(16);

    private static java.lang.reflect.Method get;

    /** GL11.glGetFloat(int, FloatBuffer): LWJGL 2's name, which lwjgl3ify keeps (or LWJGL 3's glGetFloatv). */
    static java.lang.reflect.Method getMatrix() throws Exception {
        if (get != null) return get;
        Class<?> gl = Class.forName("org.lwjgl.opengl.GL11", true, Hooks1710.class.getClassLoader());
        for (String name : new String[] {"glGetFloat", "glGetFloatv"}) {
            try {
                return get = gl.getMethod(name, int.class, FloatBuffer.class);
            } catch (NoSuchMethodException e) {
                // the other name
            }
        }
        throw new NoSuchMethodException("GL11.glGetFloat");
    }

    /** `MinecraftServer.run`'s `Thread.sleep` between ticks (see {@link Transformer1710}): the queue is served until the
     *  next one is due, which is one tick's time later on the clock that loop reads ({@link #clock}). */
    public static void sleep(long ms) {
        World1710.pump();
        clock += clock == began ? 51 : 50;
    }

    private static final long began = System.currentTimeMillis();
    private static long clock = began;

    /** The time `MinecraftServer.run` counts its ticks by: it moves a tick at each {@link #sleep}, so it makes one tick a
     *  wait, no more to catch up (Horizon's ticks not yet answered are counted by {@link World1710#step}). */
    public static long clock() {
        return clock;
    }

    /** Horizon's game ticks now, and theirs with it: a tick of theirs for each of its own. */
    static boolean driven() {
        long last = horizonTick;
        return last != 0 && !joining && System.nanoTime() - last < 500_000_000L;
    }

    /** The hidden client's wait between frames. */
    public static void frame(int limit) {
        Gui1710.awaitFrame();
    }

    private static int lightTick;
    private static long lightSpent;

    /**
     * A chunk just made has its light worked out the first time it ticks (`Chunk.func_150809_p`, milliseconds each): a row of
     * them come at once as the player walks, and held up one tick for all. A few milliseconds of it a tick; the rest wait.
     */
    public static void light(Object chunk) {
        try {
            java.lang.reflect.Method work = Content1710.named(chunk.getClass(), "func_150809_p");
            if (!World1710.onServerThread()) {
                work.invoke(chunk);
                return;
            }
            int tick = World1710.ticks();
            if (tick != lightTick) {
                lightTick = tick;
                lightSpent = 0;
            }
            if (lightSpent > 4_000_000L) return;
            long from = System.nanoTime();
            work.invoke(chunk);
            lightSpent += System.nanoTime() - from;
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            if (e.getCause() instanceof Error r) throw r;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whether a model is being read now (the frustum lets everything through then). */
    /** When Horizon last ticked the runtime (its game's tick or the player's place): 0 before it ever did. */
    static volatile long horizonTick;
    private static final java.util.Map<Object, Integer> DIMS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * A world of the server that does not run this tick (`WorldServer.tick` and `updateEntities` return at once): every
     * world while Horizon's game is not ticking (paused, a menu, loading), and every world but the one the player is in
     * (Middle-earth's while there: the overworld's mobs neither move nor hurt anyone, as Horizon has no one there).
     */
    /** The screens' client is joining: every world runs (its login and first chunks wait on them). */
    static volatile boolean joining;

    public static boolean idle(Object world) {
        if (joining) return false;
        long last = horizonTick;
        if (last == 0) return false;
        // As soon as Horizon has stopped driving it (`driven`): any longer and their mobs went on a second into a pause.
        if (System.nanoTime() - last > 500_000_000L) return true;
        int sight = World1710.sightDim();
        if (sight == Integer.MIN_VALUE) return false;
        Integer dim = DIMS.get(world);
        if (dim == null) {
            try {
                dim = ((Number) Content1710.field(Content1710.field(world, "field_73011_w"), "field_76574_g")).intValue();
            } catch (Throwable t) {
                return false;
            }
            DIMS.put(world, dim);
        }
        return dim != sight;
    }

    /** A chat line the server gave a player: the runtime's own player's are Horizon's player's to read. */
    public static void said(Object player, Object component) {
        World1710.said(player, component);
    }

    /** Whether the window has slot `index`. */
    public static boolean hasSlot(Object container, int index) {
        try {
            java.util.List<?> slots = (java.util.List<?>) Content1710.field(container, "field_75151_b");
            return index >= 0 && slots != null && index < slots.size();
        } catch (Throwable t) {
            return true;
        }
    }

    public static void putStacks(Object container, Object[] stacks) {
        try {
            java.util.List<?> slots = (java.util.List<?>) Content1710.field(container, "field_75151_b");
            java.lang.reflect.Method put = null;
            for (int i = 0; i < Math.min(stacks.length, slots.size()); i++) {
                Object slot = slots.get(i);
                if (put == null) put = Content1710.named(slot.getClass(), "func_75215_d", World1710.type("net.minecraft.item.ItemStack"));
                put.invoke(slot, stacks[i]);
            }
        } catch (Throwable t) {
            System.err.println("[horizon] window items not put: " + t);
        }
    }

    private static final java.util.UUID OWN = java.util.UUID.nameUUIDFromBytes("horizon".getBytes()),
            VIEWER = java.util.UUID.nameUUIDFromBytes("horizon-viewer".getBytes());

    /**
     * Horizon's player as `world` has it, asked for by either of its two ids (the bridge's player, and the hidden client's,
     * which clicks and has the screens): the one acting now, for a mod's "is it theirs" (a hired soldier's captain) to hold
     * whichever of them it was that hired. Null for anybody else.
     */
    public static Object byUuid(Object world, java.util.UUID id) {
        if (!OWN.equals(id) && !VIEWER.equals(id)) return null;
        try {
            Object who;
            if (Boolean.TRUE.equals(Content1710.field(world, "field_72995_K"))) {
                Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
                who = Content1710.field(mc, "field_71439_g");
            } else {
                // Off the server's thread it is a packet of the client's being handled.
                who = World1710.onServerThread() ? World1710.playerObject() : Gui1710.viewer;
            }
            return who != null && Content1710.field(who, "field_70170_p") == world ? who : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** `EntityPlayerMP.setPositionAndUpdate`. */
    public static void sentTo(Object who, double x, double y, double z) {
        World1710.sentTo(who, x, y, z);
    }

    /** `GuiNewChat.printChatMessage` of the hidden client. */
    public static void clientSaid(Object component) {
        World1710.clientSaid(component);
    }

    /** The HUD is being drawn for recording (`Gui1710.drawHud`): the client's own `renderGameOverlay` runs then. */
    static volatile boolean hudNow;

    public static boolean hudNow() {
        return hudNow;
    }

    /** In place of the HUD (not drawn by the hidden client): the screen's 2D view it would have set up. */
    public static void overlay() {
        try {
            Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            // The whole window (its world, not drawn, set the place drawn to: the window's size before it was resized).
            int w = ((Number) Content1710.field(mc, "field_71443_c")).intValue();
            int h = ((Number) Content1710.field(mc, "field_71440_d")).intValue();
            org.lwjgl.opengl.GL11.glViewport(0, 0, w, h);
            // As the world's drawing (skipped here) leaves it: without the depth test a model's far sides went over its near
            // ones (LOTR's shields screen: a player seen through, as if from below).
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            org.lwjgl.opengl.GL11.glDepthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
            org.lwjgl.opengl.GL11.glDepthMask(true);
            Object renderer = Content1710.field(mc, "field_71460_t");
            Content1710.named(renderer.getClass(), "func_78478_c").invoke(renderer);
        } catch (Throwable t) {
            // as it is
        }
    }

    /** `World.getIndirectPowerLevelTo`'s answer: {@link Machines1710#power}. */
    public static int power(int own, Object world, int x, int y, int z, int side) {
        return Machines1710.power(own, world, x, y, z, side);
    }

    /** The mouse buttons Horizon's player holds on a mods' screen (bit per button). */
    static volatile int buttons;

    public static boolean mouseDown(int button) {
        return button >= 0 && button < 8 && (buttons & (1 << button)) != 0;
    }

    /** What Horizon's player held with their last click or key on a screen: 1 shift, 2 control, 4 alt (GLFW's). */
    static volatile int modifiers;

    /** `Keyboard.isKeyDown`: shift, control and alt as Horizon's player holds them (a stack moved by shift); any other key as it was. */
    public static boolean keyDown(int key) {
        int held = modifiers;
        if (held != 0) {
            if (key == 42 || key == 54) return (held & 1) != 0;
            if (key == 29 || key == 157) return (held & 2) != 0;
            if (key == 56 || key == 184) return (held & 4) != 0;
        }
        return org.lwjgl.input.Keyboard.isKeyDown(key);
    }

    /** The server's move warnings left out (Horizon's players are moved by the bridge); any other warning as it was. */
    public static void warn(org.apache.logging.log4j.Logger logger, String message) {
        if (message != null && (message.contains(" moved too quickly!") || message.contains(" moved wrongly!"))) return;
        logger.warn(message);
    }

    public static boolean capturing() {
        return capturing;
    }

    public static boolean quiet() {
        return quietTeleport;
    }

    /** `ModelRenderer.render(scale)`: while a model is read, the part (and its children) under the current matrix. */
    static StringBuilder current() {
        return layers.computeIfAbsent(texture, k -> new StringBuilder());
    }

    /** `TextureManager.bindTexture`: while capturing, what follows is drawn with `location`. */
    public static void bound(Object location) {
        if (location != null) Tiles1710.bound(location);
        if (!capturing || location == null) return;
        texture = Content1710.field(location, "field_110626_a") + ":" + Content1710.field(location, "field_110625_b");
    }

    private static java.lang.reflect.Field raw, count, mode, drawing, hasColour;
    private static java.lang.reflect.Method reset;

    private static java.lang.reflect.Field field(Class<?> c, String name) throws Exception {
        java.lang.reflect.Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /**
     * `Tessellator.draw()`: while a model is read, its vertices (quads, or triangles as degenerate quads) are recorded
     * under the current matrix and texture, and the tessellator is cleared as a draw would.
     */
    public static boolean tessellate(Object t) {
        if (Recorder1710.on) Recorder1710.tess(t);
        if (!capturing || layers == null) return false;
        try {
            Class<?> c = t.getClass();
            if (raw == null) {
                raw = field(c, "field_78405_h");
                count = field(c, "field_78406_i");
                mode = field(c, "field_78409_u");
                drawing = field(c, "field_78415_z");
                hasColour = field(c, "field_78399_n");
                reset = c.getDeclaredMethod("func_78379_d");
                reset.setAccessible(true);
            }
            int[] buffer = (int[]) raw.get(t);
            int n = count.getInt(t);
            int how = mode.getInt(t);
            double[] m = matrix();
            boolean popup = Popups1710.reading();
            int per = how == 4 ? 3 : how == 7 ? 4 : 0;
            StringBuilder out = popup ? null : current();
            // Its own vertex colours where it has them, else what GL's colour is set to.
            boolean coloured = hasColour.getBoolean(t);
            long set = coloured || popup ? World1710.WHITE : colour();
            for (int v = 0; per > 0 && v + per <= n; v += per) {
                double[][] p = new double[4][];
                double[][] uv = new double[4][];
                // The Tessellator's colour bytes are r, g, b, a in memory: ABGR as an int; drawn opaque here.
                long colour = coloured ? (buffer[v * 8 + 5] | 0xFF000000) & 0xFFFFFFFFL : set;
                for (int k = 0; k < 4; k++) {
                    int i = (v + Math.min(k, per - 1)) * 8;
                    double x = Float.intBitsToFloat(buffer[i]), y = Float.intBitsToFloat(buffer[i + 1]), z = Float.intBitsToFloat(buffer[i + 2]);
                    p[k] = new double[] {m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]};
                    uv[k] = new double[] {Float.intBitsToFloat(buffer[i + 3]), Float.intBitsToFloat(buffer[i + 4])};
                }
                if (popup) Popups1710.quad(texture, p, uv);
                else {
                    // Cut from the sheet of all icons (a held item): from its own file instead. The sheet is too large for
                    // Horizon to keep whole, and shrunk it left a few pixels an item.
                    String own = atlasSprite(uv);
                    World1710.quad(p, uv, colour, own == null ? out : layers.computeIfAbsent(own, k -> new StringBuilder()));
                }
            }
            drawing.setBoolean(t, false);
            reset.invoke(t);
        } catch (Throwable e) {
            System.err.println("[horizon] tessellated: " + e);
            return false;
        }
        return true;
    }

    /** Each atlas's pictures: where they are in it, and their files. */
    private static final java.util.Map<String, java.util.List<Object[]>> ATLASES = new java.util.HashMap<>();

    /**
     * For a quad drawn from the items' or blocks' atlas: the file of the picture it is cut from, its corners `uv` turned into
     * that file's; null when it is of no atlas, or of none of its files.
     */
    private static String atlasSprite(double[][] uv) {
        String atlas = texture;
        if (!atlas.equals("minecraft:textures/atlas/items.png") && !atlas.equals("minecraft:textures/atlas/blocks.png")) return null;
        double u = 0, v = 0;
        for (double[] c : uv) {
            u += c[0] / 4;
            v += c[1] / 4;
        }
        for (Object[] s : ATLASES.computeIfAbsent(atlas, Hooks1710::sprites)) {
            double[] at = (double[]) s[0];
            if (u < at[0] || u > at[1] || v < at[2] || v > at[3]) continue;
            for (double[] c : uv) {
                c[0] = Math.max(0, Math.min(1, (c[0] - at[0]) / (at[1] - at[0])));
                // One that moves is a strip of its frames: the first.
                c[1] = Math.max(0, Math.min(1, (c[1] - at[2]) / (at[3] - at[2]))) / (Integer) s[2];
            }
            return (String) s[1];
        }
        return null;
    }

    private static java.util.List<Object[]> sprites(String atlas) {
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        try {
            Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object textures = Content1710.call(Content1710.named(mc.getClass(), "func_110434_K"), mc);
            Class<?> location = World1710.type("net.minecraft.util.ResourceLocation");
            Object map = Content1710.named(textures.getClass(), "func_110581_b", location).invoke(textures,
                    location.getConstructor(String.class).newInstance(atlas));
            Class<?> sprite = World1710.type("net.minecraft.client.renderer.texture.TextureAtlasSprite");
            String folder = atlas.endsWith("items.png") ? "textures/items/" : "textures/blocks/";
            for (Object one : ((java.util.Map<?, ?>) Content1710.field(map, "field_94252_e")).values()) {
                String name = String.valueOf(Content1710.named(sprite, "func_94215_i").invoke(one));
                int colon = name.indexOf(':');
                String domain = colon < 0 ? "minecraft" : name.substring(0, colon), path = folder + name.substring(colon + 1) + ".png";
                java.awt.image.BufferedImage image;
                try (java.io.InputStream in = Hooks1710.class.getClassLoader().getResourceAsStream("assets/" + domain + "/" + path)) {
                    if (in == null) continue;
                    image = javax.imageio.ImageIO.read(in);
                }
                if (image == null) continue;
                double[] at = new double[4];
                int i = 0;
                for (String edge : new String[] {"func_94209_e", "func_94212_f", "func_94206_g", "func_94210_h"})
                    at[i++] = ((Number) Content1710.named(sprite, edge).invoke(one)).doubleValue();
                if (at[1] > at[0] && at[3] > at[2]) out.add(new Object[] {at, domain + ":" + path, Math.max(1, image.getHeight() / Math.max(1, image.getWidth()))});
            }
        } catch (Throwable t) {
            System.err.println("[horizon] the pictures of " + atlas + ": " + World1710.causeOf(t));
        }
        return out;
    }

    /** GL's current colour as ABGR, opaque. */
    static long colour() {
        try {
            MATRIX.clear();
            getMatrix().invoke(null, 0x0B00, MATRIX);
            long abgr = 0xFF000000L;
            for (int c = 0; c < 3; c++) abgr |= (long) Math.round(Math.max(0f, Math.min(1f, MATRIX.get(c))) * 255) << (8 * c);
            return abgr;
        } catch (Exception e) {
            return World1710.WHITE;
        }
    }

    /** The current model-view matrix, row-major. */
    static double[] matrix() throws Exception {
        MATRIX.clear();
        getMatrix().invoke(null, 0x0BA6, MATRIX);
        double[] m = new double[16];
        for (int c = 0; c < 4; c++)
            for (int r = 0; r < 4; r++) m[r * 4 + c] = MATRIX.get(c * 4 + r);
        return m;
    }

    public static boolean part(Object part, float scale) {
        if (!capturing || layers == null) {
            // Drawn in the HUD: where it is, for its pixels to be read back.
            Recorder1710.hudModel(part, scale);
            return false;
        }
        try {
            World1710.modelPart(part, matrix(), current(), scale, true);
        } catch (Throwable t) {
            System.err.println("[horizon] model part: " + t);
        }
        return true;
    }

    /** `EntityRenderer.renderWorld`, which the hidden client skips: what it told the renderers each frame (the world, the
     *  viewer, the font) is told them still, or a screen's 3D model (an NPC's head in LOTR's talk screen, the player in
     *  its shields screen) drew nothing: `RenderManager` draws no entity without them. */
    public static void renderInfo() {
        World1710.renderInfo();
    }

    /** `Chunk`: a block set in it, or its metadata (`World1710.placed`). */
    public static void placed(Object chunk, int x, int y, int z) {
        World1710.placed(chunk, x, y, z);
    }
}
