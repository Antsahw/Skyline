package dev.horizonlab.platform1710;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.opengl.GL11;

/**
 * The blocks a mod draws itself (a tile entity's renderer: every cable, lamp and machine of Electrical Age, LOTR's mugs and
 * racks), whose block model is nothing. The hidden client has them in its world as any client does: each is drawn by its
 * own renderer there in GL's feedback mode, which gives back every polygon as it would go to the screen (immediate mode,
 * display lists and the Tessellator alike), and Horizon is told of it as one more thing standing in the mods' world
 * (`World1710.entities`, `modelAsk`). Read again now and then; told again only when it looks different.
 */
public final class Tiles1710 {
    private Tiles1710() {}

    /** Their ids (no entity's of the game's, nor a popup's): `FIRST - n`. */
    private static final int FIRST = -1_100_000, MOST = 512;
    private static final double SIGHT = 40;
    /**
     * Where in its cell the thing stands. Horizon's stand-in for one is a bat at rest, which hangs itself from the top of its
     * cell (`Bat.tick`: the cell's top less its own height, 0.06): put just there, so that it stays where it is put.
     */
    static final double ASIDE = 0.3, OVER = 0.94;
    /**
     * The cells beside a block it can stand in, by choice. Not the block's own, nor the ground: it suffocates in a
     * solid block.
     */
    private static final int[][] BESIDE = {{0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}};

    private static final class Slot {
        int n, x, y, z;
        Object tile;
        /** What it looks like, as `modelAsk` answers it; null before it was drawn (or when it draws nothing). */
        volatile String model;
        volatile boolean told;
        volatile long toldAt;
        /** Turned over at each new look: Horizon asks for a thing's model again when its pitch moves. */
        volatile boolean flip;
        /** The cell beside it that it stands in as Horizon knows it (`stands`), and as its look was last drawn for (`next`). */
        volatile int[] stands;
        volatile int[] next;
        int[] free = BESIDE[0];
        /** One that stands in its own block, its look turned about the middle of it. */
        boolean spin;
        long hash, drawnAt = Long.MIN_VALUE, changedAt = -1000;
    }

    /** Its own cell (one that spins). */
    private static final int[] MIDDLE = {0, 0, 0};

    /** By place, and by number (what Horizon asks with). */
    private static final Map<String, Slot> SLOTS = new HashMap<>();
    private static final Map<Integer, Slot> BY_ID = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.ArrayDeque<Integer> FREE = new java.util.ArrayDeque<>();
    private static int made;
    private static Object clientWorld;
    private static volatile long ticks;
    private static volatile boolean queued;
    /** Some in sight were never drawn: nothing is seen there until they are. */
    private static volatile boolean waiting;
    private static long lookedAt = -10;
    private static int failures;

    // ---- Which, and when (their render thread). ----

    /** A server tick went by (server thread): the next drawing asked of the render thread, one at a time. */
    static void tick() {
        ticks++;
        // Not while the client logs in: only once it has a world to draw from.
        if (queued || (ticks & 1) != 0 && !waiting || Gui1710.joined().isEmpty()) return;
        queued = true;
        Gui1710.renderLater(() -> {
            try {
                work();
            } catch (Throwable t) {
                if (failures++ < 5) System.err.println("[horizon] drawing the mods' blocks: " + World1710.causeOf(t));
            } finally {
                queued = false;
            }
            return null;
        });
    }

    private static void work() throws Exception {
        Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
        Object world = Content1710.field(mc, "field_71441_e"), viewer = Content1710.field(mc, "field_71439_g");
        Object bridge = World1710.player;
        if (world != clientWorld) {
            for (Slot s : new ArrayList<>(SLOTS.values())) drop(s);
            SLOTS.clear();
            clientWorld = world;
        }
        if (world == null || viewer == null || bridge == null) return;
        long now = ticks;
        if (now - lookedAt >= 4) {
            lookedAt = now;
            look(world, viewer, bridge);
        }
        long start = System.nanoTime();
        // Never drawn first, then those due: one that keeps changing (a turbine, a clock) more often than one at rest.
        List<Slot> due = new ArrayList<>();
        for (Slot s : SLOTS.values()) {
            long every = now - s.changedAt < 60 ? 6 : 40;
            if (s.drawnAt == Long.MIN_VALUE || now - s.drawnAt >= every) due.add(s);
        }
        due.sort(java.util.Comparator.comparingLong(s -> s.drawnAt));
        boolean first = true;
        for (Slot s : due) {
            // Those not seen yet get most of a tick (a base walked up to stands there at once), a new look of one a little.
            long spent = System.nanoTime() - start;
            if (!first && spent > (s.drawnAt == Long.MIN_VALUE ? 30_000_000L : 4_000_000L)) break;
            if (first) World1710.renderInfo();
            first = false;
            s.drawnAt = now;
            String model = null;
            try {
                origin = s.free;
                aside = s.spin ? 0.5 : ASIDE;
                model = draw(s.tile);
            } catch (Throwable t) {
                if (failures++ < 20) System.err.println("[horizon] drawing " + s.tile.getClass().getName() + ": " + World1710.causeOf(t));
            }
            long hash = model == null || model.isEmpty() ? 0 : hash(model);
            if (hash == s.hash) continue;
            s.hash = hash;
            s.changedAt = now;
            s.next = origin;
            if (s.stands == null) s.stands = origin;
            s.model = hash == 0 ? null : model;
            s.told = false;
            s.flip = !s.flip;
        }
        boolean left = false;
        for (Slot s : SLOTS.values()) left |= s.drawnAt == Long.MIN_VALUE;
        waiting = left;
    }

    private static long hash(String s) {
        long h = 1125899906842597L;
        for (int i = 0; i < s.length(); i++) h = 31 * h + s.charAt(i);
        return h == 0 ? 1 : h;
    }

    /** The tiles in sight that a renderer of a mod's draws and whose block shows nothing itself. */
    private static void look(Object world, Object viewer, Object bridge) throws Exception {
        Map<String, Slot> gone = new HashMap<>(SLOTS);
        if (java.util.Objects.equals(Content1710.field(viewer, "field_71093_bK"), Content1710.field(bridge, "field_71093_bK"))) {
            double px = num(bridge, "field_70165_t"), py = num(bridge, "field_70163_u"), pz = num(bridge, "field_70161_v");
            List<Object[]> near = new ArrayList<>();
            for (Object tile : new ArrayList<>((List<?>) Content1710.field(world, "field_147482_g"))) {
                if (tile == null || tile.getClass().getName().startsWith("net.minecraft.") || Boolean.TRUE.equals(Content1710.field(tile, "field_145846_f"))) continue;
                int x = (int) num(tile, "field_145851_c"), y = (int) num(tile, "field_145848_d"), z = (int) num(tile, "field_145849_e");
                double dx = x + 0.5 - px, dy = y + 0.5 - py, dz = z + 0.5 - pz, far = dx * dx + dy * dy + dz * dz;
                if (far > SIGHT * SIGHT) continue;
                Object block = Content1710.named(World1710.type("net.minecraft.world.World"), "func_147439_a", int.class, int.class, int.class).invoke(world, x, y, z);
                if (!(spins(tile) || drawnByTile(block)) || renderer(tile) == null) continue;
                near.add(new Object[] {far, tile, x, y, z});
            }
            near.sort(java.util.Comparator.comparingDouble(a -> (Double) a[0]));
            for (Object[] a : near.subList(0, Math.min(near.size(), MOST - 64))) {
                String key = a[2] + "," + a[3] + "," + a[4];
                Slot s = gone.remove(key);
                if (s == null) {
                    s = new Slot();
                    // A number let go is taken again last: Horizon forgets who had it by then.
                    s.n = made < MOST ? made++ : FREE.isEmpty() ? -1 : FREE.poll();
                    if (s.n < 0) continue;
                    s.x = (Integer) a[2];
                    s.y = (Integer) a[3];
                    s.z = (Integer) a[4];
                    SLOTS.put(key, s);
                    BY_ID.put(FIRST - s.n, s);
                }
                if (spins(a[1])) {
                    s.spin = true;
                    s.free = MIDDLE;
                } else if (s.spin || !free(world, s, s.free)) {
                    s.spin = false;
                    for (int[] beside : BESIDE) {
                        if (!free(world, s, beside)) continue;
                        s.free = beside;
                        s.drawnAt = Long.MIN_VALUE;
                        break;
                    }
                }
                if (s.tile != a[1]) {
                    s.tile = a[1];
                    s.drawnAt = Long.MIN_VALUE;
                }
            }
        }
        for (Map.Entry<String, Slot> e : gone.entrySet()) {
            SLOTS.remove(e.getKey());
            drop(e.getValue());
        }
    }

    /** A mob spawner of a mod's: the creature its renderer draws stands inside the cage and turns. */
    private static boolean spins(Object tile) {
        for (Class<?> c = tile.getClass(); c != null; c = c.getSuperclass())
            if (c.getSimpleName().contains("MobSpawner")) return true;
        return false;
    }

    /** Whether nothing solid is in the cell `beside` the slot's block. */
    private static boolean free(Object world, Slot s, int[] beside) throws Exception {
        Object block = Content1710.named(World1710.type("net.minecraft.world.World"), "func_147439_a", int.class, int.class, int.class)
                .invoke(world, s.x + beside[0], s.y + beside[1], s.z + beside[2]);
        if (drawnByTile(block)) return false;
        Object material = Content1710.named(World1710.type("net.minecraft.block.Block"), "func_149688_o").invoke(block);
        return Boolean.FALSE.equals(Content1710.named(World1710.type("net.minecraft.block.material.Material"), "func_76230_c").invoke(material));
    }

    private static void drop(Slot s) {
        BY_ID.remove(FIRST - s.n);
        FREE.add(s.n);
    }

    private static double num(Object on, String field) {
        return ((Number) Content1710.field(on, field)).doubleValue();
    }

    private static Object renderer(Object tile) throws Exception {
        Class<?> type = World1710.type("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher");
        Object all = type.getField("field_147556_a").get(null);
        return Content1710.named(type, "func_147547_b", World1710.type("net.minecraft.tileentity.TileEntity")).invoke(all, tile);
    }

    private static final Map<Object, Boolean> NOTHING = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether a block's own model is nothing, its tile's renderer drawing it: render type -1, or a cube with a see-through
     * texture (Electrical Age's cables: `eln:air`). Not a portal, which is shown as its own texture.
     */
    static boolean drawnByTile(Object block) {
        return NOTHING.computeIfAbsent(block, b -> {
            try {
                if (b.getClass().getName().startsWith("net.minecraft.")) return false;
                int kind = ((Number) Content1710.call(Content1710.named(b.getClass(), "func_149645_b"), b)).intValue();
                Class<?> icon = World1710.type("net.minecraft.util.IIcon");
                Object face = Content1710.bySignature(World1710.type("net.minecraft.block.Block"), icon, int.class, int.class).invoke(b, 2, 0);
                String name = face == null ? "" : String.valueOf(Content1710.named(icon, "func_94215_i").invoke(face));
                if (kind == -1) return !name.equals("portal");
                if (kind != 0 || !name.contains(":")) return false;
                String path = "assets/" + name.substring(0, name.indexOf(':')) + "/textures/blocks/" + name.substring(name.indexOf(':') + 1) + ".png";
                try (java.io.InputStream in = Tiles1710.class.getClassLoader().getResourceAsStream(path)) {
                    if (in == null) return false;
                    java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(in);
                    for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) if (image.getRGB(x, y) >>> 24 != 0) return false;
                    return true;
                }
            } catch (Throwable t) {
                return false;
            }
        });
    }

    // ---- What Horizon asks (any thread). ----

    static boolean is(int id) {
        return id <= FIRST && id > FIRST - MOST;
    }

    /** Those with a look, as `World1710.entities` lists the world's. */
    static void list(StringBuilder out) {
        for (Map.Entry<Integer, Slot> e : BY_ID.entrySet()) {
            Slot s = e.getValue();
            int[] stands = s.stands;
            if (s.model == null || stands == null) continue;
            out.append(e.getKey()).append(s.spin ? ",horizon.spin" : ",horizon.tile").append(s.n);
            double aside = s.spin ? 0.5 : ASIDE;
            // Facing so that its model is drawn as it is (Horizon turns a mob's by 180 - yaw).
            for (double v : new double[] {s.x + stands[0] + aside, s.y + stands[1] + OVER, s.z + stands[2] + aside, 180, s.flip ? 10 : 0}) {
                out.append(',');
                World1710.fixed(out, v, 1000);
            }
            out.append(",0.0,0.06,0.06,0;");
        }
    }

    /** Its look, when Horizon does not have it yet ("?": as it was); told again now and then, in case it was let go. */
    static String model(int id) {
        Slot s = BY_ID.get(id);
        String model = s == null ? null : s.model;
        if (model == null) return "?";
        if (s.told && ticks - s.toldAt < 400) return "?";
        s.told = true;
        // Where it stands goes with the look that was drawn for it.
        s.stands = s.next;
        s.toldAt = ticks;
        return model;
    }

    // ---- Drawing one (their render thread). ----

    /** The sheets of the blocks' textures. */
    static final Sheets1710 SHEETS = new Sheets1710(false);

    /** Set while a tile is drawn: the textures bound, by the number passed through GL's feedback. */
    private static List<Object> bound;
    /** The cell the thing drawn now stands in, from the block's. */
    private static int[] origin = BESIDE[0];
    private static double aside = ASIDE;
    private static FloatBuffer feedback;
    /** The space that is read, in blocks to each side of the block. */
    private static final float REACH = 32;
    /** Turned so that no side of a block is seen edge on (a side seen edge on is not drawn at all). */
    private static final float[][] TURNS = {{33.7f, 1, 0, 0}, {-41.3f, 0, 1, 0}};

    /** `TextureManager.bindTexture`. */
    static void bound(Object location) {
        List<Object> all = bound;
        if (all == null) return;
        all.add(location);
        GL11.glPassThrough(all.size() - 1);
    }

    private static final Map<String, Method> GL = new HashMap<>();

    /** A GL call that takes floats: LWJGL 2's name, which lwjgl3ify keeps, or LWJGL 3's (`...fv`). */
    private static void gl(String name, Object... args) throws Exception {
        Method m = GL.get(name);
        if (m == null) {
            for (String n : new String[] {name, name + "fv"})
                for (Method c : GL11.class.getMethods()) {
                    Class<?>[] p = c.getParameterTypes();
                    if (m == null && c.getName().equals(n) && p.length == args.length && p[p.length - 1] == FloatBuffer.class) m = c;
                }
            if (m == null) throw new NoSuchMethodException("GL11." + name);
            GL.put(name, m);
        }
        m.invoke(null, args);
    }

    record Poly(Object texture, int tint, float[] v) {}

    private static String draw(Object tile) throws Exception {
        Object renderer = renderer(tile);
        if (renderer == null) return "";
        List<Poly> polys = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        // Twice, the second time mirrored: a side facing away the first time faces the reader then. One seen both times
        // (drawn without culling) has both faces.
        Method render = Content1710.named(World1710.type("net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer"), "func_147500_a",
                World1710.type("net.minecraft.tileentity.TileEntity"), double.class, double.class, double.class, float.class);
        for (int pass = 0; pass < 2; pass++) read(() -> render.invoke(renderer, tile, 0.0, 0.0, 0.0, 0f), pass == 1, polys, seen);
        for (Poly p : polys)
            for (int i = 0; i < 4; i++) {
                p.v[i * 5] -= (float) (origin[0] + aside);
                p.v[i * 5 + 1] -= (float) (origin[1] + OVER);
                p.v[i * 5 + 2] -= (float) (origin[2] + aside);
            }
        return SHEETS.model(polys.size() > 12000 ? polys.subList(0, 12000) : polys);
    }

    /** What draws something, with GL. */
    interface Drawing {
        void draw() throws Exception;
    }

    /** Every polygon `drawing` draws, in its own space (render thread). */
    static List<Poly> polygons(Drawing drawing) throws Exception {
        List<Poly> polys = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        for (int pass = 0; pass < 2; pass++) read(drawing, pass == 1, polys, seen);
        return polys;
    }

    private static void read(Drawing drawing, boolean mirrored, List<Poly> polys, Map<String, Integer> seen) throws Exception {
        if (feedback == null) feedback = org.lwjgl.BufferUtils.createFloatBuffer(3_000_000);
        feedback.clear();
        List<Object> textures = new ArrayList<>();
        int count;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        int attributes = GL11.glGetInteger(0x0BB0); // GL_ATTRIB_STACK_DEPTH
        double vx = 0, vy = 0, vw = 1024, vh = 1024;
        GL11.glViewport(0, 0, 1024, 1024);
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(mirrored ? REACH : -REACH, mirrored ? -REACH : REACH, -REACH, REACH, -REACH, REACH);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        int matrices = GL11.glGetInteger(0x0BA3);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        for (float[] t : TURNS) GL11.glRotatef(t[0], t[1], t[2], t[3]);
        double[] view = Hooks1710.matrix();
        Throwable failed = null;
        try {
            GL11.glDepthRange(0, 1);
            GL11.glFrontFace(GL11.GL_CCW);
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            // Horizon lights it: the colours as they are given, whatever lights the renderer turns on.
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_COLOR_MATERIAL);
            FloatBuffer one = org.lwjgl.BufferUtils.createFloatBuffer(4), none = org.lwjgl.BufferUtils.createFloatBuffer(4);
            one.put(new float[] {1, 1, 1, 1}).flip();
            none.put(new float[] {0, 0, 0, 1}).flip();
            gl("glLightModel", GL11.GL_LIGHT_MODEL_AMBIENT, one);
            for (int light = 0; light < 2; light++) {
                gl("glLight", GL11.GL_LIGHT0 + light, GL11.GL_AMBIENT, none);
                gl("glLight", GL11.GL_LIGHT0 + light, GL11.GL_DIFFUSE, none);
                gl("glLight", GL11.GL_LIGHT0 + light, GL11.GL_SPECULAR, none);
            }
            GL11.glColorMaterial(GL11.GL_FRONT_AND_BACK, GL11.GL_AMBIENT_AND_DIFFUSE);
            GL11.glEnable(GL11.GL_COLOR_MATERIAL);
            GL11.glColor4f(1, 1, 1, 1);
            GL11.glFeedbackBuffer(GL11.GL_4D_COLOR_TEXTURE, feedback);
            GL11.glRenderMode(GL11.GL_FEEDBACK);
            bound = textures;
            try {
                drawing.draw();
            } catch (Throwable t) {
                failed = t;
            }
        } finally {
            bound = null;
            // One that failed between a `glBegin` and its `glEnd` left it open: nothing else is heard until it is closed.
            if (failed != null) GL11.glEnd();
            count = GL11.glRenderMode(GL11.GL_RENDER);
            World1710.endTessellator();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            // (One that failed halfway left its own on top.)
            for (int left = GL11.glGetInteger(0x0BA3); left > matrices; left--) GL11.glPopMatrix(); // GL_MODELVIEW_STACK_DEPTH
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_TEXTURE);
            GL11.glPopMatrix();
            // (Creatures' renderers leave theirs on the stack; it holds sixteen, and a full one spoils every later draw.)
            for (int left = GL11.glGetInteger(0x0BB0); left > attributes; left--) GL11.glPopAttrib();
            GL11.glPopAttrib();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            // What is bound now is not what the game's own code thinks: bound anew at its next draw.
            for (int errors = 0; errors < 32 && GL11.glGetError() != 0; errors++) { } // (some drivers answer one for ever)
        }
        // More than the buffer holds: what fit is not known to be whole.
        if (count < 0) throw new IllegalStateException("more than can be read");
        Object texture = null;
        int at = 0;
        while (at < count) {
            int token = (int) feedback.get(at++);
            switch (token) {
                case GL11.GL_PASS_THROUGH_TOKEN -> {
                    int k = (int) feedback.get(at++);
                    texture = k >= 0 && k < textures.size() ? textures.get(k) : null;
                }
                case GL11.GL_POINT_TOKEN, GL11.GL_BITMAP_TOKEN, GL11.GL_DRAW_PIXEL_TOKEN, GL11.GL_COPY_PIXEL_TOKEN -> at += 12;
                case GL11.GL_LINE_TOKEN, GL11.GL_LINE_RESET_TOKEN -> at += 24;
                case GL11.GL_POLYGON_TOKEN -> {
                    int n = (int) feedback.get(at++);
                    float[][] c = new float[n][5];
                    float r = 0, g = 0, b = 0, a = 0;
                    for (int i = 0; i < n; i++, at += 12) {
                        double x = ((feedback.get(at) - vx) / vw * 2 - 1) * (mirrored ? -REACH : REACH);
                        double y = ((feedback.get(at + 1) - vy) / vh * 2 - 1) * REACH;
                        double z = -(feedback.get(at + 2) * 2 - 1) * REACH;
                        // Back through the turn (its inverse is its transpose).
                        c[i][0] = (float) (view[0] * x + view[4] * y + view[8] * z);
                        c[i][1] = (float) (view[1] * x + view[5] * y + view[9] * z);
                        c[i][2] = (float) (view[2] * x + view[6] * y + view[10] * z);
                        r += feedback.get(at + 4) / n;
                        g += feedback.get(at + 5) / n;
                        b += feedback.get(at + 6) / n;
                        a += feedback.get(at + 7) / n;
                        float q = feedback.get(at + 11);
                        if (q == 0) q = 1;
                        c[i][3] = feedback.get(at + 8) / q;
                        c[i][4] = feedback.get(at + 9) / q;
                    }
                    if (texture == null || a < 0.35f) continue;
                    int tint = Sheets1710.tint(r, g, b);
                    // A fan of quads (the last a triangle: its last corner twice).
                    for (int i = 1; i + 1 < n; i += 2) add(texture, tint, new float[][] {c[0], c[i], c[i + 1], c[Math.min(i + 2, n - 1)]}, polys, seen);
                }
                default -> throw new IllegalStateException("feedback token " + token);
            }
        }
        if (failed != null && failures++ < 20) System.err.println("[horizon] a block of theirs drawn in part: " + World1710.causeOf(failed));
        if (failed != null && polys.isEmpty()) throw new IllegalStateException(World1710.causeOf(failed));
    }

    private static void add(Object texture, int tint, float[][] c, List<Poly> polys, Map<String, Integer> seen) {
        // The same polygon from the other side: its other face.
        StringBuilder key = new StringBuilder(80).append(tint);
        List<String> corners = new ArrayList<>(4);
        for (float[] p : c) corners.add(Math.round(p[0] * 200) + "," + Math.round(p[1] * 200) + "," + Math.round(p[2] * 200) + "," + Math.round(p[3] * 64) + "," + Math.round(p[4] * 64));
        java.util.Collections.sort(corners);
        key.append(corners).append(System.identityHashCode(texture));
        // Once: Horizon draws a thing's both faces.
        if (seen.merge(key.toString(), 1, Integer::sum) > 1) return;
        float[] v = new float[20];
        for (int i = 0; i < 4; i++) {
            v[i * 5] = c[i][0];
            v[i * 5 + 1] = c[i][1];
            v[i * 5 + 2] = c[i][2];
            v[i * 5 + 3] = c[i][3];
            v[i * 5 + 4] = c[i][4];
        }
        polys.add(new Poly(texture, tint, v));
    }

    // ---- Their textures. ----

    /**
     * The textures those are drawn with, put together in a few sheets: Horizon keeps each image it is told of for good and has
     * few places for them, so a sheet is made once, with what a model needs that no sheet has yet and, in the room left,
     * the other textures of the same mod's models.
     */
    static final class Sheets1710 {
        private static final int BIG = 512, SMALL = 64, WIDEST = 128, MOST_BIG = 7, MOST_SMALL = 40;
        /** For files read when all are made (the items' models): any number of sheets, each filled before the next. */
        private final boolean filling;
        private Rows last;

        Sheets1710(boolean filling) {
            this.filling = filling;
        }

        static final String PATH = "textures/horizon/tiles";

        /** A texture of a tint (or a part of it, `u0`.. in its own turns): where it is in which sheet. */
        record Place(int sheet, int size, int x, int y, int w, int h, double u0, double v0, double u1, double v1) {}
        private record Image(int w, int h, int[] argb) {}
        private static final class Want {
            String key;
            Object location;
            int tint, w, h;
            double u0, v0, u1, v1;
            Image image;
        }

        private final Map<String, Place> PLACES = new HashMap<>();
        private final Map<String, Image> READ = new HashMap<>();
        final List<int[]> pages = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final Set<String> FOLDERS = new HashSet<>();
        private final java.util.ArrayDeque<String> SPARE = new java.util.ArrayDeque<>();
        private int bigs, smalls;

        static int tint(float r, float g, float b) {
            // Few steps of each: a lamp that dims makes no hundred tints.
            int R = Math.round(clamp(r) * 8), G = Math.round(clamp(g) * 8), B = Math.round(clamp(b) * 8);
            return R << 16 | G << 8 | B;
        }

        private static float clamp(float f) {
            return Math.max(0, Math.min(1, f));
        }

        static String name(Object location) {
            return Content1710.field(location, "field_110626_a") + ":" + Content1710.field(location, "field_110625_b");
        }

        /** Whether anything of the picture is seen (a glow's halo is not: Horizon draws no half-seen things here). */
        private static boolean shows(Image image) {
            int solid = 0;
            for (int p : image.argb) if (p >>> 24 > 128) solid++;
            return solid * 50 >= image.argb.length;
        }

        private static final int WHITE = 8 << 16 | 8 << 8 | 8;

        String model(List<Poly> polys) throws Exception {
            Map<Integer, StringBuilder> layers = new LinkedHashMap<>();
            for (Map.Entry<Poly, Place> e : places(polys).entrySet()) write(e.getKey().v, e.getValue(), layers.computeIfAbsent(e.getValue().sheet, k -> new StringBuilder()));
            StringBuilder all = new StringBuilder();
            for (Map.Entry<Integer, StringBuilder> e : layers.entrySet()) {
                if (all.length() > 0) all.append('\u001e');
                all.append("minecraft:").append(PATH).append(e.getKey()).append(".png|").append(e.getValue());
            }
            return all.toString();
        }

        /** Where each polygon's texture is; those with none to show are left out. */
        Map<Poly, Place> places(List<Poly> polys) throws Exception {
            Map<String, List<Poly>> groups = new LinkedHashMap<>();
            for (Poly p : polys) groups.computeIfAbsent(name(p.texture) + "#" + Integer.toHexString(p.tint), k -> new ArrayList<>()).add(p);
            Map<String, Place> at = new HashMap<>();
            List<Want> wants = new ArrayList<>();
            for (Map.Entry<String, List<Poly>> g : groups.entrySet()) {
                Poly any = g.getValue().get(0);
                String name = name(any.texture);
                Image image = read(name, any.texture);
                if (image == null || !shows(image)) continue;
                double u0 = 1e9, v0 = 1e9, u1 = -1e9, v1 = -1e9;
                for (Poly p : g.getValue())
                    for (int i = 0; i < 4; i++) {
                        u0 = Math.min(u0, p.v[i * 5 + 3]);
                        u1 = Math.max(u1, p.v[i * 5 + 3]);
                        v0 = Math.min(v0, p.v[i * 5 + 4]);
                        v1 = Math.max(v1, p.v[i * 5 + 4]);
                    }
                Want w = new Want();
                w.location = any.texture;
                w.tint = any.tint;
                w.image = image;
                double e = 1e-3;
                if (u0 >= -e && v0 >= -e && u1 <= 1 + e && v1 <= 1 + e && image.w <= WIDEST && image.h <= WIDEST) {
                    w.u1 = w.v1 = 1;
                } else {
                    // A part of a big picture (an atlas), or one laid several times over: that part, whole pixels of it.
                    w.u0 = Math.floor(u0 * image.w + 0.01) / image.w;
                    w.v0 = Math.floor(v0 * image.h + 0.01) / image.h;
                    w.u1 = Math.max(w.u0 + 1.0 / image.w, Math.ceil(u1 * image.w - 0.01) / image.w);
                    w.v1 = Math.max(w.v0 + 1.0 / image.h, Math.ceil(v1 * image.h - 0.01) / image.h);
                }
                w.w = (int) Math.max(1, Math.min(WIDEST, Math.round((w.u1 - w.u0) * image.w)));
                w.h = (int) Math.max(1, Math.min(WIDEST, Math.round((w.v1 - w.v0) * image.h)));
                w.key = key(name, w);
                Place have = PLACES.get(w.key);
                if (have != null) at.put(g.getKey(), have);
                else wants.add(w);
            }
            if (!wants.isEmpty()) sheet(wants);
            for (Map.Entry<String, List<Poly>> g : groups.entrySet()) {
                if (at.containsKey(g.getKey())) continue;
                Poly any = g.getValue().get(0);
                for (Want w : wants) if (w.location == any.texture && w.tint == any.tint || name(w.location).equals(name(any.texture)) && w.tint == any.tint) {
                    Place p = PLACES.get(w.key);
                    // No room left for its tint: the same texture in another that there is.
                    if (p == null) p = other(name(any.texture), w);
                    if (p != null) at.put(g.getKey(), p);
                }
            }
            Map<Poly, Place> out = new LinkedHashMap<>();
            for (Map.Entry<String, List<Poly>> g : groups.entrySet()) {
                Place p = at.get(g.getKey());
                if (p != null) for (Poly q : g.getValue()) out.put(q, p);
            }
            return out;
        }

        private static String key(String name, Want w) {
            return name + "#" + Integer.toHexString(w.tint) + (w.u0 == 0 && w.v0 == 0 && w.u1 == 1 && w.v1 == 1 ? "" : "@" + w.u0 + "," + w.v0 + "," + w.u1 + "," + w.v1);
        }

        private Place other(String name, Want w) {
            Place best = null;
            for (Map.Entry<String, Place> e : PLACES.entrySet()) {
                Place p = e.getValue();
                if (e.getKey().startsWith(name + "#") && p.u0 <= w.u0 + 1e-6 && p.v0 <= w.v0 + 1e-6 && p.u1 >= w.u1 - 1e-6 && p.v1 >= w.v1 - 1e-6) best = p;
            }
            return best;
        }

        /** Corner `k`'s place in the sheet. */
        static double[] uv(float[] v, int k, Place p) {
            double u = Math.max(0, Math.min(1, (v[k * 5 + 3] - p.u0) / (p.u1 - p.u0))), w = Math.max(0, Math.min(1, (v[k * 5 + 4] - p.v0) / (p.v1 - p.v0)));
            return new double[] {(p.x + 0.02 + u * (p.w - 0.04)) / p.size, (p.y + 0.02 + w * (p.h - 0.04)) / p.size};
        }

        private static void write(float[] v, Place p, StringBuilder out) {
            // Its normal: both diagonals', so a triangle's (its last corner twice) is right as well.
            double ax = v[10] - v[0], ay = v[11] - v[1], az = v[12] - v[2], bx = v[15] - v[5], by = v[16] - v[6], bz = v[17] - v[7];
            double nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx, len = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1e-9) return;
            // Both faces, as the bridge's other models have them.
            for (int side = 0; side < 2; side++) {
                double sign = side == 0 ? 1 : -1;
                for (int k = 0; k < 4; k++) {
                    int i = (side == 0 ? k : 3 - k) * 5;
                    double[] at = uv(v, i / 5, p);
                    double u = at[0], w = at[1];
                    World1710.fixed(out, v[i], 10000);
                    out.append(',');
                    World1710.fixed(out, v[i + 1], 10000);
                    out.append(',');
                    World1710.fixed(out, v[i + 2], 10000);
                    out.append(',');
                    World1710.fixed(out, u, 100000);
                    out.append(',');
                    World1710.fixed(out, w, 100000);
                    out.append(',');
                    World1710.fixed(out, sign * nx / len, 1000);
                    out.append(',');
                    World1710.fixed(out, sign * ny / len, 1000);
                    out.append(',');
                    World1710.fixed(out, sign * nz / len, 1000);
                    out.append(';');
                }
            }
        }

        /** Rows of pictures in a square, tallest first. */
        private static final class Rows {
            final int size;
            int x, y, row;

            Rows(int size) {
                this.size = size;
            }

            int[] put(int w, int h) {
                if (x + w > size) {
                    x = 0;
                    y += row;
                    row = 0;
                }
                if (w > size || y + h > size) return null;
                int[] at = {x, y};
                x += w;
                row = Math.max(row, h);
                return at;
            }
        }

        private void sheet(List<Want> wants) throws Exception {
            wants.sort((a, b) -> b.h != a.h ? b.h - a.h : b.w - a.w);
            if (filling) {
                for (Want w : wants) {
                    if (last != null && place(w, pages.size() - 1, last, pages.get(pages.size() - 1), BIG)) continue;
                    last = new Rows(BIG);
                    pages.add(new int[BIG * BIG]);
                    place(w, pages.size() - 1, last, pages.get(pages.size() - 1), BIG);
                }
                return;
            }
            Rows small = new Rows(SMALL);
            boolean fits = true;
            for (Want w : wants) fits &= small.put(w.w, w.h) != null;
            // Plain textures of a mod come with the rest of its models' in a big one; a tint or two in a small one.
            boolean plain = false;
            for (Want w : wants) plain |= w.tint == WHITE && spare(name(w.location));
            int size = fits && (!plain || bigs >= MOST_BIG) && smalls < MOST_SMALL || bigs >= MOST_BIG ? SMALL : BIG;
            if (size == SMALL && smalls >= MOST_SMALL) return;
            if (size == BIG) bigs++;
            else smalls++;
            int id = pages.size();
            int[] pixels = new int[size * size];
            Rows rows = new Rows(size);
            for (Want w : wants) place(w, id, rows, pixels, size);
            if (size == BIG) {
                List<Want> more = new ArrayList<>();
                while (!SPARE.isEmpty() && more.size() < 400) {
                    String path = SPARE.poll();
                    Want w = new Want();
                    w.tint = WHITE;
                    w.u1 = w.v1 = 1;
                    w.key = key(path, w);
                    if (PLACES.containsKey(w.key)) continue;
                    w.image = read(path, null);
                    if (w.image == null || w.image.w > WIDEST || w.image.h > WIDEST || !shows(w.image)) continue;
                    w.w = w.image.w;
                    w.h = w.image.h;
                    more.add(w);
                }
                more.sort((a, b) -> b.h != a.h ? b.h - a.h : b.w - a.w);
                for (Want w : more) if (!place(w, id, rows, pixels, size)) SPARE.add(w.key.substring(0, w.key.indexOf('#')));
            }
            pages.add(pixels);
        }

        private boolean place(Want w, int id, Rows rows, int[] pixels, int size) {
            int[] at = rows.put(w.w, w.h);
            if (at == null) return false;
            int r = w.tint >> 16 & 255, g = w.tint >> 8 & 255, b = w.tint & 255;
            for (int y = 0; y < w.h; y++)
                for (int x = 0; x < w.w; x++) {
                    int sx = Math.floorMod((int) Math.floor((w.u0 + (x + 0.5) / w.w * (w.u1 - w.u0)) * w.image.w), w.image.w);
                    int sy = Math.floorMod((int) Math.floor((w.v0 + (y + 0.5) / w.h * (w.v1 - w.v0)) * w.image.h), w.image.h);
                    int p = w.image.argb[sy * w.image.w + sx];
                    pixels[(at[1] + y) * size + at[0] + x] = p & 0xFF000000 | (p >> 16 & 255) * r / 8 << 16 | (p >> 8 & 255) * g / 8 << 8 | (p & 255) * b / 8;
                }
            PLACES.put(w.key, new Place(id, size, at[0], at[1], w.w, w.h, w.u0, w.v0, w.u1, w.v1));
            return true;
        }

        /** The folder of a mod's models a texture is from has more of them: known from then on. True when it is such. */
        private boolean spare(String name) {
            int colon = name.indexOf(':'), slash = name.indexOf('/', colon);
            if (slash < 0) return false;
            String domain = name.substring(0, colon), top = name.substring(colon + 1, slash);
            if (domain.equals("minecraft") || top.equals("textures")) return false;
            if (!FOLDERS.add(domain + "/" + top)) return true;
            try {
                java.net.URL url = Tiles1710.class.getClassLoader().getResource("assets/" + domain + "/" + name.substring(colon + 1));
                String s = url == null ? "" : url.toString();
                if (!s.startsWith("jar:") || !s.contains("!/")) return true;
                String start = "assets/" + domain + "/" + top + "/";
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(new java.io.File(new java.net.URI(s.substring(4, s.indexOf("!/")))))) {
                    zip.stream().map(java.util.zip.ZipEntry::getName).filter(n -> n.startsWith(start) && n.endsWith(".png"))
                            .forEach(n -> SPARE.add(domain + ":" + n.substring(("assets/" + domain + "/").length())));
                }
            } catch (Throwable t) {
                // no others known
            }
            return true;
        }

        /** A texture's pixels: its file's, else the client's (one made while the game runs, an atlas). */
        private Image read(String name, Object location) {
            if (READ.containsKey(name)) return READ.get(name);
            Image image = null;
            try (java.io.InputStream in = Tiles1710.class.getClassLoader().getResourceAsStream("assets/" + name.replaceFirst(":", "/"))) {
                java.awt.image.BufferedImage b = in == null ? null : javax.imageio.ImageIO.read(in);
                if (b != null) image = new Image(b.getWidth(), b.getHeight(), b.getRGB(0, 0, b.getWidth(), b.getHeight(), null, 0, b.getWidth()));
            } catch (Throwable t) {
                // the client's, then
            }
            try {
                if (image == null && location != null) image = bound(location);
            } catch (Throwable t) {
                // none
            }
            READ.put(name, image);
            return image;
        }

        private static Image bound(Object location) throws Exception {
            Object mc = Content1710.named(World1710.type("net.minecraft.client.Minecraft"), "func_71410_x").invoke(null);
            Object textures = Content1710.call(Content1710.named(mc.getClass(), "func_110434_K"), mc);
            int was = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            try {
                Content1710.named(textures.getClass(), "func_110577_a", World1710.type("net.minecraft.util.ResourceLocation")).invoke(textures, location);
                int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH), h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
                if (w <= 0 || h <= 0 || (long) w * h > 4096L * 4096) return null;
                ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
                GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
                int[] argb = new int[w * h];
                for (int i = 0; i < argb.length; i++)
                    argb[i] = (pixels.get(i * 4 + 3) & 255) << 24 | (pixels.get(i * 4) & 255) << 16 | (pixels.get(i * 4 + 1) & 255) << 8 | pixels.get(i * 4 + 2) & 255;
                return new Image(w, h, argb);
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, was);
            }
        }

        /** Sheet `path`, as `World1710.texture` answers a texture; "" when it is none. */
        String texture(String path) {
            int[] pixels;
            try {
                pixels = pages.get(Integer.parseInt(path.substring(PATH.length(), path.length() - 4)));
            } catch (RuntimeException e) {
                return "";
            }
            int size = (int) Math.round(Math.sqrt(pixels.length));
            byte[] rgba = new byte[pixels.length * 4];
            for (int i = 0; i < pixels.length; i++) {
                rgba[i * 4] = (byte) (pixels[i] >> 16);
                rgba[i * 4 + 1] = (byte) (pixels[i] >> 8);
                rgba[i * 4 + 2] = (byte) pixels[i];
                rgba[i * 4 + 3] = (byte) (pixels[i] >>> 24);
            }
            return size + "," + size + "," + java.util.Base64.getEncoder().encodeToString(rgba);
        }
    }
}
