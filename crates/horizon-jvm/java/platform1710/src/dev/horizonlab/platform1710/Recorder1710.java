package dev.horizonlab.platform1710;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A screen of the hidden client as drawing operations (the ones Horizon draws the 1.20/1.21 mods' screens from:
 * `fill`, `gradient`, `blit`, `text`, `item`, `decorations`, `image`), in place of its pixels: what it sends through
 * the `Tessellator` (its backgrounds, bars, arrows, tooltips' boxes), with the GL texture, colour and matrix they are
 * drawn with; its text (`FontRenderer.renderString`); its items (`RenderItem`'s GUI rendering). Horizon draws them
 * sharp at its own size, its text in its font, its items as its own (its textures, its packs).
 *
 * <p>A texture is sent once per screen as an image (`horizon:dynamic/t1710_<id>`), read back from GL, so a mod's own
 * textures and the packs over them are what the hidden client has. What this can't follow (a quad turned, a texture
 * too big, nothing drawn through the Tessellator) makes the frame the pixels again ({@link #failed}).
 */
public final class Recorder1710 {
    private Recorder1710() {}

    /** Recording this frame (the render thread's). */
    static boolean on;
    /** Inside text or an item's drawing: their own quads are theirs, not recorded. */
    private static int inside;
    /** What this frame drew could not be written as operations. */
    static boolean failed;
    private static List<String> ops = new ArrayList<>();
    /** The textures sent with this screen (GL id → its name and size), sent again with the next screen. */
    private static Map<Integer, String> sent = new HashMap<>();
    /** Images not sent yet, by name (a part sent again before a frame went out keeps only its newest pixels). */
    private static Map<String, String> images = new java.util.LinkedHashMap<>();
    private static boolean shadowPending;
    private static Field raw, count, mode, hasColor, hasTexture;
    private static final FloatBuffer matrix = org.lwjgl.BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer colour = org.lwjgl.BufferUtils.createFloatBuffer(16);
    private static final IntBuffer ints = org.lwjgl.BufferUtils.createIntBuffer(16);

    /** A new screen: its textures go again (the window may have let older ones go). */
    static void newScreen() {
        sent.clear();
        images.clear();
        parts.clear();
        cachedId = -1;
        cachedPixels = null;
    }

    static void begin() {
        on = true;
        failed = false;
        inside = 0;
        ops.clear();
        cropsThisFrame.clear();
        shadowPending = false;
        clip = null;
        clipScale = 0;
        if (!inHud) {
            modelBox = null;
            modelImages = 0;
        }
    }

    /** The part of the screen drawn to (`glScissor`: a map's frame, a list's), in GUI units; null for all of it. */
    private static int[] clip, hudClip;
    private static int clipScale, clipHeight;

    /** An operation, inside whatever part of the screen GL draws to now. */
    private static void draw(String op) {
        int[] now = null;
        try {
            if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST)) {
                if (clipScale == 0) {
                    Class<?> game = World1710.type("net.minecraft.client.Minecraft");
                    Object mc = Content1710.named(game, "func_71410_x").invoke(null);
                    int w = ((Number) Content1710.field(mc, "field_71443_c")).intValue();
                    clipHeight = ((Number) Content1710.field(mc, "field_71440_d")).intValue();
                    Class<?> resolution = World1710.type("net.minecraft.client.gui.ScaledResolution");
                    Object sr = resolution.getConstructor(game, int.class, int.class).newInstance(mc, w, clipHeight);
                    clipScale = ((Number) Content1710.named(resolution, "func_78325_e").invoke(sr)).intValue();
                }
                FloatBuffer box = org.lwjgl.BufferUtils.createFloatBuffer(16);
                Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_SCISSOR_BOX, box);
                // GL's counts from the bottom.
                int x = (int) box.get(0), y = (int) box.get(1), w = (int) box.get(2), h = (int) box.get(3);
                now = new int[] {x / clipScale, (clipHeight - y - h) / clipScale, (x + w) / clipScale, (clipHeight - y) / clipScale};
            }
        } catch (Throwable t) {
            // drawn whole
        }
        if (!java.util.Arrays.equals(now, clip)) {
            if (clip != null) ops.add("{\"op\":\"unscissor\"}");
            if (now != null) {
                ops.add("{\"op\":\"scissor\",\"x0\":" + now[0] + ",\"y0\":" + now[1] + ",\"x1\":" + now[2] + ",\"y1\":" + now[3] + "}");
            }
            clip = now;
        }
        ops.add(op);
    }

    /** This frame's operations (a JSON array's items), or null when it must be pixels. */
    static String end() {
        if (on && !inHud && modelBox != null) modelsAsPixels();
        on = false;
        if (failed || ops.isEmpty()) return null;
        return String.join(",", ops);
    }

    /** For a log run: the model read back from a screen, beside the game's folder (`horizon-screen-model.png`). */
    private static void dump(int w, int h, byte[] rgba) {
        if (System.getenv("HORIZON_SOUND_LOG") == null) return;
        try {
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < w * h; i++) {
                int at = i * 4;
                image.setRGB(i % w, i / w, (rgba[at + 3] & 255) << 24 | (rgba[at] & 255) << 16 | (rgba[at + 1] & 255) << 8 | rgba[at + 2] & 255);
            }
            javax.imageio.ImageIO.write(image, "png", new java.io.File("horizon-screen-model.png"));
        } catch (Throwable t) {
            System.err.println("[horizon] dump: " + t);
        }
    }

    /** Model parts whose display lists were made again as a screen first drew them. */
    private static final Map<Object, Boolean> remade = new java.util.WeakHashMap<>();

    private static List<String> hudOps = new ArrayList<>();
    private static Map<Integer, String> hudSent = new HashMap<>();
    private static Map<String, String> hudImages = new java.util.LinkedHashMap<>();
    private static Map<String, String> hudParts = new HashMap<>();
    private static boolean hudOn, hudFailed, hudShadow;
    private static int hudInside;
    /** Recording the HUD (`hudOpen` .. `hudClose`): what draws then is the HUD's, in a state of its own. */
    private static boolean inHud;
    /** In the HUD's state: what can't be written as operations (a 3D model, a line) is left out, not a failed frame. */
    private static boolean lenient;

    /** What can't be written as operations: the frame is pixels again, but a HUD only leaves that drawing out. */
    private static void fail() {
        if (!lenient) {
            failed = true;
            return;
        }
        // The HUD simply leaves that drawing out.
    }

    /** Exchanges the recording state of the screen with the HUD's (what each has sent of textures is its own). */
    private static void swapHud() {
        List<String> o = ops; ops = hudOps; hudOps = o;
        Map<Integer, String> s = sent; sent = hudSent; hudSent = s;
        Map<String, String> i = images; images = hudImages; hudImages = i;
        Map<String, String> p = parts; parts = hudParts; hudParts = p;
        boolean b = on; on = hudOn; hudOn = b;
        b = failed; failed = hudFailed; hudFailed = b;
        b = shadowPending; shadowPending = hudShadow; hudShadow = b;
        int n = inside; inside = hudInside; hudInside = n;
        int[] c = clip; clip = hudClip; hudClip = c;
    }

    /** From here until `hudClose` what the client draws is the HUD's (the mods' draw it at the end of a frame). */
    static void hudOpen() {
        if (inHud) hudClose();
        // A model drawn last on the screen under it: its pixels, before the HUD's go over them.
        if (on && modelBox != null) modelsAsPixels();
        swapHud();
        lenient = true;
        begin();
        inHud = true;
        modelBox = null;
        modelImages = 0;
    }

    /** The HUD drawn since `hudOpen`, as `@[images and operations]` (`@[]` for none), the screen's state put back. */
    static String hudClose() {
        if (!inHud) return "@[]";
        modelsAsPixels();
        String drawn = ops.isEmpty() ? null : String.join(",", ops);
        String shown;
        synchronized (Recorder1710.class) {
            shown = String.join(",", images.values());
            hudPending.putAll(images);
            images.clear();
        }
        on = false;
        lenient = false;
        inHud = false;
        swapHud();
        // The images wait apart until they are taken (`takeHudImages`): a frame overwritten before Horizon read it must
        // not take them with it.
        return drawn == null ? "@[]" : "@[" + drawn + "]";
    }

    /** The HUD's images made since last taken, by name (a newer one of a name replaces the older). */
    private static final Map<String, String> hudPending = new java.util.LinkedHashMap<>();

    /** The HUD's images made since last taken (a JSON array's items, "" for none). */
    static synchronized String takeHudImages() {
        String out = String.join(",", hudPending.values());
        hudPending.clear();
        return out;
    }

    /** Where the models drawn in the HUD this frame are, in the frame's pixels: x0, y0 (from the bottom), x1, y1; and GUI scale. */
    private static int[] modelBox;
    private static float modelScale = 1;
    private static final FloatBuffer projection = org.lwjgl.BufferUtils.createFloatBuffer(16);

    /**
     * A model part drawn while the HUD or a screen is recorded (LOTR's compass, the player in its shields screen, an NPC's
     * head): drawn from display lists, nothing of it is recorded, so the square its parts can reach on the screen is read
     * back as pixels before what is drawn over it ({@link #modelsAsPixels}).
     */
    public static void hudModel(Object part, float scale) {
        if (!on || !inHud && (failed || inside > 0)) return;
        try {
            float reach = reach(part, 0) * scale;
            if (reach <= 0) return;
            if (!inHud && remade.put(part, Boolean.TRUE) == null) World1710.setField(part, "field_78812_q", false);
            if (!inHud && System.getenv("HORIZON_SOUND_LOG") != null) {
                Object boxes = Content1710.field(part, "field_78804_l");
                matrix.clear();
                Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, matrix);
                System.err.println("[horizon] screen model part: " + (boxes instanceof List<?> l ? l.size() : -1) + " box(es), scale " + scale
                        + ", towards the viewer " + matrix.get(2) + "," + matrix.get(6) + "," + matrix.get(10)
                        + ", depth test " + org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_DEPTH_TEST)
                        + ", cull " + org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_CULL_FACE)
                        + ", shown " + Content1710.field(part, "field_78806_j") + ", hidden " + Content1710.field(part, "field_78807_k")
                        + ", compiled " + Content1710.field(part, "field_78812_q") + ", list " + Content1710.field(part, "field_78811_r")
                        + ", texture at " + Content1710.field(part, "field_78803_o") + "," + Content1710.field(part, "field_78813_p"));
            }
            matrix.clear();
            Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, matrix);
            projection.clear();
            Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX, projection);
            // The viewport as floats (the GL11 here has only the single-value glGetInteger).
            colour.clear();
            Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_VIEWPORT, colour);
            int vx = (int) colour.get(0), vy = (int) colour.get(1), vw = (int) colour.get(2), vh = (int) colour.get(3);
            float[] mv = new float[16], pr = new float[16];
            matrix.get(mv);
            projection.get(pr);
            float[] o = project(mv, pr, 0, 0, 0);
            float r = 0, sum = 0;
            for (float[] axis : new float[][] {{reach, 0, 0}, {0, reach, 0}, {0, 0, reach}}) {
                float[] e = project(mv, pr, axis[0], axis[1], axis[2]);
                float d = (float) Math.hypot((e[0] - o[0]) * vw / 2, (e[1] - o[1]) * vh / 2);
                r = Math.max(r, d);
                sum += d * d;
            }
            // Seen askew no axis is seen whole: the reach itself is.
            r = Math.max(r, (float) Math.sqrt(sum / 2)) + 1;
            float cx = vx + (o[0] + 1) * vw / 2, cy = vy + (o[1] + 1) * vh / 2;
            int x0 = Math.max(vx, (int) Math.floor(cx - r)), y0 = Math.max(vy, (int) Math.floor(cy - r));
            int x1 = Math.min(vx + vw, (int) Math.ceil(cx + r)), y1 = Math.min(vy + vh, (int) Math.ceil(cy + r));
            grow(x0, y0, x1, y1, pr, vw, vh + vy);
        } catch (Throwable t) {
            // left out
        }
    }

    /** The square models are drawn in this time reaches x0..x1, y0..y1 (pixels, from the bottom) too. */
    private static void grow(int x0, int y0, int x1, int y1, float[] pr, int vw, int viewH) throws Exception {
        if (x1 <= x0 || y1 <= y0) return;
        // Their models are drawn with the depth test (a head's back face over its face without it: they are not culled).
        if (modelBox == null) depthWas = org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
        org.lwjgl.opengl.GL11.glDepthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
        org.lwjgl.opengl.GL11.glDepthMask(true);
        // What the screen drew where the model goes is recorded already: the square starts see-through, so only the model is read.
        int[][] fresh = modelBox == null ? new int[][] {{x0, y0, x1, y1}} : new int[0][];
        // The box stays a rectangle: what it takes in beside this part starts see-through as well.
        int[] all = modelBox == null ? new int[] {x0, y0, x1, y1}
                : new int[] {Math.min(modelBox[0], x0), Math.min(modelBox[1], y0), Math.max(modelBox[2], x1), Math.max(modelBox[3], y1)};
        if (modelBox != null && !inHud) {
            int[] m = modelBox;
            fresh = new int[][] {{all[0], all[1], all[2], m[1]}, {all[0], m[3], all[2], all[3]}, {all[0], m[1], m[0], m[3]}, {m[2], m[1], all[2], m[3]}};
        }
        if (fresh.length > 0) {
            boolean scissor = org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST);
            FloatBuffer was = org.lwjgl.BufferUtils.createFloatBuffer(16);
            Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_SCISSOR_BOX, was);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST);
            org.lwjgl.opengl.GL11.glClearColor(0f, 0f, 0f, 0f);
            for (int[] f : fresh) {
                if (f[2] <= f[0] || f[3] <= f[1]) continue;
                org.lwjgl.opengl.GL11.glScissor(f[0], f[1], f[2] - f[0], f[3] - f[1]);
                org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
            }
            org.lwjgl.opengl.GL11.glScissor((int) was.get(0), (int) was.get(1), (int) was.get(2), (int) was.get(3));
            if (!scissor) org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST);
        }
        modelBox = all;
        // GUI units per pixel from the screen's orthographic projection (2 / GUI width).
        if (pr[0] > 0 && pr[15] == 1) modelScale = vw * pr[0] / 2;
        modelViewH = viewH;
    }

    /** What the Tessellator draws turned out of the screen's plane (the shield on that player's arm): part of the model there,
     *  its depth with it. Whether it was. */
    private static boolean solid(int[] buffer, int n) throws Exception {
        matrix.clear();
        Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, matrix);
        float[] mv = new float[16], pr = new float[16];
        matrix.get(mv);
        if (Math.abs(mv[2]) + Math.abs(mv[6]) + Math.abs(mv[8]) + Math.abs(mv[9]) < 1e-3f) return false;
        projection.clear();
        Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX, projection);
        projection.get(pr);
        colour.clear();
        Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_VIEWPORT, colour);
        int vx = (int) colour.get(0), vy = (int) colour.get(1), vw = (int) colour.get(2), vh = (int) colour.get(3);
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        for (int v = 0; v < n; v++) {
            float[] e = project(mv, pr, Float.intBitsToFloat(buffer[v * 8]), Float.intBitsToFloat(buffer[v * 8 + 1]), Float.intBitsToFloat(buffer[v * 8 + 2]));
            float x = vx + (e[0] + 1) * vw / 2, y = vy + (e[1] + 1) * vh / 2;
            x0 = Math.min(x0, x);
            x1 = Math.max(x1, x);
            y0 = Math.min(y0, y);
            y1 = Math.max(y1, y);
        }
        grow(Math.max(vx, (int) Math.floor(x0)), Math.max(vy, (int) Math.floor(y0)), Math.min(vx + vw, (int) Math.ceil(x1)),
                Math.min(vy + vh, (int) Math.ceil(y1)), pr, vw, vh + vy);
        return true;
    }

    private static int modelViewH;
    private static boolean depthWas;
    /** The HUD's GUI scale (`ScaledResolution`'s), set as it is drawn: pixels per GUI unit. */
    static volatile int hudGuiScale;
    private static int modelImages;

    private static float[] project(float[] mv, float[] pr, float x, float y, float z) {
        float[] e = new float[4], c = new float[4];
        for (int i = 0; i < 4; i++) e[i] = mv[i] * x + mv[4 + i] * y + mv[8 + i] * z + mv[12 + i];
        for (int i = 0; i < 4; i++) c[i] = pr[i] * e[0] + pr[4 + i] * e[1] + pr[8 + i] * e[2] + pr[12 + i] * e[3];
        float w = c[3] == 0 ? 1 : c[3];
        return new float[] {c[0] / w, c[1] / w};
    }

    /** How far a model part (its boxes and children, in model units) can reach from its parent's origin. */
    private static float reach(Object part, int depth) throws Exception {
        if (part == null || depth > 8) return 0;
        float px = num(part, "field_78800_c") + num(part, "field_82906_o"), py = num(part, "field_78797_d") + num(part, "field_82908_p"),
                pz = num(part, "field_78798_e") + num(part, "field_82907_q");
        float own = 0;
        Object boxes = Content1710.field(part, "field_78804_l");
        if (boxes instanceof List<?> list) {
            for (Object b : list) {
                float[] c = {num(b, "field_78252_a"), num(b, "field_78250_b"), num(b, "field_78251_c"), num(b, "field_78248_d"), num(b, "field_78249_e"),
                        num(b, "field_78246_f")};
                for (int i = 0; i < 8; i++) {
                    float x = c[(i & 1) == 0 ? 0 : 3], y = c[(i & 2) == 0 ? 1 : 4], z = c[(i & 4) == 0 ? 2 : 5];
                    own = Math.max(own, (float) Math.sqrt(x * x + y * y + z * z));
                }
            }
        }
        Object children = Content1710.field(part, "field_78805_m");
        if (children instanceof List<?> list) for (Object child : list) own = Math.max(own, reach(child, depth + 1));
        return (float) Math.sqrt(px * px + py * py + pz * pz) + own;
    }

    private static float num(Object on, String field) {
        Object v = Content1710.field(on, field);
        return v instanceof Number n ? n.floatValue() : 0;
    }

    /** The square the HUD's models were drawn in, read back from the frame and drawn as an image of its own. */
    private static void modelsAsPixels() {
        int[] box = modelBox;
        modelBox = null;
        if (box == null) return;
        if (!depthWas) org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
        try {
            int w = box[2] - box[0], h = box[3] - box[1];
            if (w <= 0 || h <= 0 || inHud && (w > 512 || h > 512)) return;
            ByteBuffer read = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
            org.lwjgl.opengl.GL11.glReadPixels(box[0], box[1], w, h, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, read);
            byte[] rgba = new byte[w * h * 4];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w * 4; x += 4) {
                    int from = (h - 1 - y) * w * 4 + x, to = y * w * 4 + x;
                    int a = read.get(from + 3) & 0xFF;
                    for (int k = 0; k < 3; k++) {
                        // Drawn over nothing (the frame starts see-through): its colour was weighed by its alpha.
                        int c = read.get(from + k) & 0xFF;
                        rgba[to + k] = (byte) (a == 0 ? 0 : Math.min(255, c * 255 / a));
                    }
                    rgba[to + 3] = (byte) a;
                }
            }
            if (!inHud) {
                dump(w, h, rgba);
                screenModel(box, w, h, rgba);
                return;
            }
            String name = "horizon:dynamic/t1710_hudmodel" + (modelImages++ == 0 ? "" : String.valueOf(modelImages - 1));
            images.put(name, "{\"op\":\"image\",\"name\":\"" + name + "\",\"width\":" + w + ",\"height\":" + h + ",\"rgba\":\""
                    + Base64.getEncoder().encodeToString(rgba) + "\"}");
            float k = hudGuiScale > 0 ? hudGuiScale : modelScale <= 0 ? 1 : modelScale;
            float gx0 = box[0] / k, gx1 = box[2] / k, gy0 = (modelViewH - box[3]) / k, gy1 = (modelViewH - box[1]) / k;
            draw("{\"op\":\"blit\",\"texture\":\"" + name + "\",\"u0\":0,\"v0\":0,\"u1\":1,\"v1\":1,\"color\":4294967295,\"x0\":" + gx0
                    + ",\"y0\":" + gy0 + ",\"x1\":" + gx1 + ",\"y1\":" + gy1 + ",\"pose\":[1.0,0.0,0.0,1.0,0.0,0.0],\"model\":" + (System.nanoTime() / 1_000_000) + "}");
        } catch (Throwable t) {
            // left out
        }
    }

    /** A screen's model: only what is drawn of its square, half as sharp while bigger than an image may be, sent when it changed. */
    private static void screenModel(int[] box, int w, int h, byte[] rgba) {
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (rgba[(y * w + x) * 4 + 3] == 0) continue;
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minY = Math.min(minY, y);
                maxY = y;
            }
        }
        if (maxX < 0) return;
        int cw = maxX - minX + 1, ch = maxY - minY + 1, step = 1;
        while (cw / step > 512 || ch / step > 512) step++;
        int ow = cw / step, oh = ch / step;
        if (ow <= 0 || oh <= 0) return;
        byte[] out = new byte[ow * oh * 4];
        for (int y = 0; y < oh; y++) {
            for (int x = 0; x < ow; x++) System.arraycopy(rgba, ((minY + y * step) * w + minX + x * step) * 4, out, (y * ow + x) * 4, 4);
        }
        String name = "horizon:dynamic/t1710_model" + modelImages++;
        int hash = java.util.Arrays.hashCode(out) * 31 + ow;
        if (!String.valueOf(hash).equals(parts.get(name))) {
            images.put(name, "{\"op\":\"image\",\"name\":\"" + name + "\",\"width\":" + ow + ",\"height\":" + oh + ",\"rgba\":\""
                    + Base64.getEncoder().encodeToString(out) + "\"}");
            parts.put(name, String.valueOf(hash));
        }
        float k = modelScale <= 0 ? 1 : modelScale;
        float x0 = (box[0] + minX) / k, y0 = (modelViewH - box[3] + minY) / k;
        draw("{\"op\":\"blit\",\"texture\":\"" + name + "\",\"u0\":0,\"v0\":0,\"u1\":1,\"v1\":1,\"color\":4294967295,\"x0\":" + x0
                + ",\"y0\":" + y0 + ",\"x1\":" + (x0 + ow * step / k) + ",\"y1\":" + (y0 + oh * step / k)
                + ",\"pose\":[1.0,0.0,0.0,1.0,0.0,0.0],\"model\":" + (hash & 0x7fffffff) + "}");
    }

    /** The images of textures not sent yet (a JSON array's items, "" for none): taken by the frame that is sent. */
    static String takeImages() {
        String out = String.join(",", images.values());
        images.clear();
        return out;
    }

    /** The 2D part of the current model-view matrix: `[m00,m01,m10,m11,m20,m21]` as Horizon's GUI pose. */
    private static String pose() throws Exception {
        matrix.clear();
        Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, matrix);
        return "[" + matrix.get(0) + "," + matrix.get(1) + "," + matrix.get(4) + "," + matrix.get(5) + "," + matrix.get(12) + ","
                + matrix.get(13) + "]";
    }

    private static long glColour() throws Exception {
        colour.clear();
        Hooks1710.getMatrix().invoke(null, org.lwjgl.opengl.GL11.GL_CURRENT_COLOR, colour);
        return argb(colour.get(0), colour.get(1), colour.get(2), colour.get(3));
    }

    private static long argb(float r, float g, float b, float a) {
        int ri = Math.round(Math.max(0, Math.min(1, r)) * 255), gi = Math.round(Math.max(0, Math.min(1, g)) * 255);
        int bi = Math.round(Math.max(0, Math.min(1, b)) * 255), ai = Math.round(Math.max(0, Math.min(1, a)) * 255);
        return ((long) ai << 24) | ((long) ri << 16) | ((long) gi << 8) | bi;
    }

    /** A Tessellator vertex colour (bytes r,g,b,a in memory order) as ARGB, tinted by nothing else. */
    private static long vertexColour(int c) {
        int r = c & 0xFF, g = (c >>> 8) & 0xFF, b = (c >>> 16) & 0xFF, a = (c >>> 24) & 0xFF;
        return ((long) a << 24) | ((long) r << 16) | ((long) g << 8) | b;
    }

    /** `Tessellator.draw()` while recording: its quads as fills, gradients or blits. */
    static void tess(Object t) {
        if (!on || inside > 0 || failed) return;
        try {
            // A model part writing its display list, not drawn here.
            if (org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_LIST_INDEX) != 0) return;
            Class<?> c = t.getClass();
            if (raw == null) {
                raw = field(c, "field_78405_h");
                count = field(c, "field_78406_i");
                mode = field(c, "field_78409_u");
                hasColor = field(c, "field_78399_n");
                hasTexture = field(c, "field_78400_o");
            }
            int[] buffer = (int[]) raw.get(t);
            int n = count.getInt(t);
            int how = mode.getInt(t);
            if (n == 0) return;
            if (!inHud && solid(buffer, n)) return;
            // A model drawn before it: its pixels read now, before this draws over them.
            if (modelBox != null) modelsAsPixels();
            if (how != 7) {
                // Lines and triangles (a graph, a compass needle): not a screen's usual shapes.
                fail();
                return;
            }
            boolean coloured = hasColor.getBoolean(t);
            boolean textured = hasTexture.getBoolean(t) && org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            String pose = pose();
            long tint = glColour();
            // A texture up to 512 square goes whole, once; a bigger one (an atlas, LOTR's map) goes as the part each quad
            // shows.
            int[] size = textured ? size() : null;
            boolean whole = size != null && size[0] <= 512 && size[1] <= 512;
            String texture = textured && whole ? texture(size) : null;
            if (textured && size == null) {
                fail();
                return;
            }
            // A HUD leaves out what is cut from a big texture (a part per quad: dozens of them would push the bar's own image
            // out of Horizon's few big image slots).
            if (lenient && textured && !whole) return;
            for (int v = 0; v + 4 <= n; v += 4) {
                float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                float[] xs = new float[4], ys = new float[4], us = new float[4], vs = new float[4];
                long[] cs = new long[4];
                for (int k = 0; k < 4; k++) {
                    int i = (v + k) * 8;
                    xs[k] = Float.intBitsToFloat(buffer[i]);
                    ys[k] = Float.intBitsToFloat(buffer[i + 1]);
                    us[k] = Float.intBitsToFloat(buffer[i + 3]);
                    vs[k] = Float.intBitsToFloat(buffer[i + 4]);
                    cs[k] = coloured ? vertexColour(buffer[i + 5]) : tint;
                    minX = Math.min(minX, xs[k]);
                    maxX = Math.max(maxX, xs[k]);
                    minY = Math.min(minY, ys[k]);
                    maxY = Math.max(maxY, ys[k]);
                }
                // Only rectangles along the axes (each corner on the box's sides).
                int corner00 = -1, corner11 = -1;
                for (int k = 0; k < 4; k++) {
                    boolean onX = xs[k] == minX || xs[k] == maxX, onY = ys[k] == minY || ys[k] == maxY;
                    if (!onX || !onY) {
                        fail();
                        return;
                    }
                    if (xs[k] == minX && ys[k] == minY) corner00 = k;
                    if (xs[k] == maxX && ys[k] == maxY) corner11 = k;
                }
                if (corner00 < 0 || corner11 < 0 || maxX <= minX || maxY <= minY) continue;
                StringBuilder o = new StringBuilder("{\"op\":");
                if (textured && texture == null) {
                    // The part of the big texture this quad shows, as an image of its own.
                    float ua = Math.min(us[corner00], us[corner11]), ub = Math.max(us[corner00], us[corner11]);
                    float va = Math.min(vs[corner00], vs[corner11]), vb = Math.max(vs[corner00], vs[corner11]);
                    int px = (int) Math.floor(ua * size[0]), py = (int) Math.floor(va * size[1]);
                    int pw = (int) Math.ceil(ub * size[0]) - px, ph = (int) Math.ceil(vb * size[1]) - py;
                    px = Math.max(0, px);
                    py = Math.max(0, py);
                    pw = Math.min(pw, size[0] - px);
                    ph = Math.min(ph, size[1] - py);
                    if (pw <= 0 || ph <= 0 || pw > 1024 || ph > 1024) {
                        fail();
                        return;
                    }
                    String part = crop(size, px, py, pw, ph);
                    long tinted = coloured ? cs[0] : tint;
                    // Its corners' coordinates within the part (a flipped quad stays flipped).
                    float u0 = (us[corner00] * size[0] - px) / pw, u1 = (us[corner11] * size[0] - px) / pw;
                    float v0 = (vs[corner00] * size[1] - py) / ph, v1 = (vs[corner11] * size[1] - py) / ph;
                    o.append("\"blit\",\"texture\":\"").append(part).append("\",\"u0\":").append(u0).append(",\"v0\":").append(v0)
                            .append(",\"u1\":").append(u1).append(",\"v1\":").append(v1).append(",\"color\":").append(tinted);
                } else if (texture != null) {
                    long tinted = coloured ? cs[0] : tint;
                    o.append("\"blit\",\"texture\":\"").append(texture).append("\",\"u0\":").append(us[corner00]).append(",\"v0\":")
                            .append(vs[corner00]).append(",\"u1\":").append(us[corner11]).append(",\"v1\":").append(vs[corner11])
                            .append(",\"color\":").append(tinted);
                } else {
                    // Its top and bottom colours (a gradient's, as drawGradientRect gives them).
                    long top = cs[0], bottom = cs[0];
                    for (int k = 0; k < 4; k++) {
                        if (ys[k] == minY) top = cs[k];
                        else bottom = cs[k];
                    }
                    if (top == bottom) o.append("\"fill\",\"color\":").append(top);
                    else o.append("\"gradient\",\"top\":").append(top).append(",\"bottom\":").append(bottom);
                }
                o.append(",\"x0\":").append(minX).append(",\"y0\":").append(minY).append(",\"x1\":").append(maxX).append(",\"y1\":").append(maxY)
                        .append(",\"pose\":").append(pose).append('}');
                draw(o.toString());
            }
        } catch (Throwable e) {
            fail();
        }
    }

    /** The bound texture: its GL id, width and height (null when it has none, or one too big to read). */
    private static int[] size() {
        int id = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
        int w = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
        int h = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
        if (w <= 0 || h <= 0 || (long) w * h > 4096L * 4096L) return null;
        return new int[] {w, h, id};
    }

    /** The bound texture's pixels (the last big one read is kept: a map's parts are cut from it as it moves). */
    private static byte[] pixels(int[] size) {
        if (cachedId == size[2] && cachedPixels != null && cachedPixels.length == size[0] * size[1] * 4) return cachedPixels;
        ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(size[0] * size[1] * 4);
        org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, pixels);
        byte[] bytes = new byte[size[0] * size[1] * 4];
        pixels.get(bytes);
        if (size[0] > 512 || size[1] > 512) {
            cachedId = size[2];
            cachedPixels = bytes;
        }
        return bytes;
    }

    private static int cachedId = -1;
    private static byte[] cachedPixels;

    /** The bound texture's name, its pixels sent first with this screen. */
    private static String texture(int[] size) {
        int id = size[2], w = size[0], h = size[1];
        String name = "horizon:dynamic/t1710_" + id + "_" + w + "x" + h;
        if (name.equals(sent.get(id))) return name;
        images.put(name, "{\"op\":\"image\",\"name\":\"" + name + "\",\"width\":" + w + ",\"height\":" + h + ",\"rgba\":\""
                + Base64.getEncoder().encodeToString(pixels(size)) + "\"}");
        sent.put(id, name);
        return name;
    }

    /** A part of the bound (big) texture as an image of its own, sent once with this screen. */
    private static String crop(int[] size, int px, int py, int pw, int ph) {
        // Named by its place in the frame (the n-th part of that texture), so a moving map replaces its parts in the
        // window rather than piling new ones up; sent again only when what it shows changed.
        int n = cropsThisFrame.merge(size[2], 1, Integer::sum);
        String name = "horizon:dynamic/t1710_" + size[2] + "_part" + n;
        String rect = px + "," + py + "," + pw + "," + ph;
        if (rect.equals(parts.get(name))) return name;
        byte[] all = pixels(size);
        byte[] out = new byte[pw * ph * 4];
        for (int y = 0; y < ph; y++) System.arraycopy(all, ((py + y) * size[0] + px) * 4, out, y * pw * 4, pw * 4);
        images.put(name, "{\"op\":\"image\",\"name\":\"" + name + "\",\"width\":" + pw + ",\"height\":" + ph + ",\"rgba\":\""
                + Base64.getEncoder().encodeToString(out) + "\"}");
        parts.put(name, rect);
        return name;
    }

    private static Map<String, String> parts = new HashMap<>();
    private static final Map<Integer, Integer> cropsThisFrame = new HashMap<>();

    /** `FontRenderer.renderString(text, x, y, colour, shadow)`: a shadow's pass marks the text after it as shadowed. */
    public static void text(Object text, int x, int y, int colour, boolean shadow) {
        if (Popups1710.reading()) Popups1710.text(text, x, y, colour);
        // A model drawn before it: its pixels read now, before this draws over them.
        if (on && modelBox != null) modelsAsPixels();
        inside++;
        if (!on || inside > 1 || failed || text == null) return;
        if (shadow) {
            shadowPending = true;
            return;
        }
        try {
            draw("{\"op\":\"text\",\"json\":" + Runtime1710.quote(legacyJson(String.valueOf(text))) + ",\"x\":" + x + ",\"y\":" + y + ",\"color\":"
                    + (colour & 0xFFFFFFFFL) + ",\"shadow\":" + shadowPending + ",\"pose\":" + pose() + "}");
        } catch (Throwable e) {
            fail();
        }
        shadowPending = false;
    }

    /** `RenderItem`'s item in a GUI at x, y (the outermost of its calls). */
    public static void item(Object stack, int x, int y) {
        // A model drawn before it: its pixels read now, before this draws over them.
        if (on && modelBox != null) modelsAsPixels();
        inside++;
        if (!on || inside > 1 || failed || stack == null) return;
        try {
            String[] s = stackOf(stack);
            draw("{\"op\":\"item\",\"name\":" + Runtime1710.quote(s[0]) + ",\"meta\":" + s[1] + ",\"count\":" + s[2] + ",\"x\":" + x + ",\"y\":" + y
                    + ",\"pose\":" + pose() + "}");
        } catch (Throwable e) {
            fail();
        }
    }

    /** `RenderItem`'s count and damage bar over an item at x, y. */
    public static void decorations(Object stack, int x, int y, Object text) {
        // A model drawn before it: its pixels read now, before this draws over them.
        if (on && modelBox != null) modelsAsPixels();
        inside++;
        if (!on || inside > 1 || failed || stack == null) return;
        try {
            String[] s = stackOf(stack);
            String count = text != null ? String.valueOf(text) : Integer.parseInt(s[2]) > 1 ? s[2] : null;
            draw("{\"op\":\"decorations\",\"name\":" + Runtime1710.quote(s[0]) + ",\"meta\":" + s[1] + ",\"count\":" + s[2] + ",\"text\":"
                    + (count == null ? "null" : Runtime1710.quote(count)) + ",\"x\":" + x + ",\"y\":" + y + ",\"pose\":" + pose() + "}");
        } catch (Throwable e) {
            fail();
        }
    }

    /** Out of text's or an item's drawing. */
    public static void leave() {
        if (inside > 0) inside--;
    }

    /** An ItemStack's item name, damage and count. */
    private static String[] stackOf(Object stack) throws Exception {
        Object item = Content1710.named(stack.getClass(), "func_77973_b").invoke(stack);
        Object name = item == null ? null : Content1710.nameOfItem(item);
        String id = name == null ? "minecraft:air" : String.valueOf(name);
        int meta = ((Number) Content1710.named(stack.getClass(), "func_77960_j").invoke(stack)).intValue();
        int n = ((Number) Content1710.field(stack, "field_77994_a")).intValue();
        return new String[] {id, String.valueOf(meta), String.valueOf(n)};
    }

    /** Text with § codes as a JSON text component (its parts coloured and styled as the codes say). */
    static String legacyJson(String s) {
        String[] names = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua",
                "red", "light_purple", "yellow", "white"};
        StringBuilder out = new StringBuilder("{\"text\":\"\",\"extra\":[");
        String color = null;
        boolean bold = false, italic = false, under = false, strike = false, obf = false;
        StringBuilder part = new StringBuilder();
        boolean first = true;
        for (int i = 0; i <= s.length(); i++) {
            boolean code = i < s.length() - 1 && s.charAt(i) == '§';
            if (i == s.length() || code) {
                if (part.length() > 0) {
                    if (!first) out.append(',');
                    first = false;
                    out.append("{\"text\":").append(Runtime1710.quote(part.toString()));
                    if (color != null) out.append(",\"color\":\"").append(color).append('"');
                    if (bold) out.append(",\"bold\":true");
                    if (italic) out.append(",\"italic\":true");
                    if (under) out.append(",\"underlined\":true");
                    if (strike) out.append(",\"strikethrough\":true");
                    if (obf) out.append(",\"obfuscated\":true");
                    out.append('}');
                    part.setLength(0);
                }
                if (i == s.length()) break;
                char k = Character.toLowerCase(s.charAt(++i));
                int c = "0123456789abcdef".indexOf(k);
                if (c >= 0) {
                    color = names[c];
                    bold = italic = under = strike = obf = false;
                } else if (k == 'l') bold = true;
                else if (k == 'o') italic = true;
                else if (k == 'n') under = true;
                else if (k == 'm') strike = true;
                else if (k == 'k') obf = true;
                else if (k == 'r') {
                    color = null;
                    bold = italic = under = strike = obf = false;
                }
                continue;
            }
            part.append(s.charAt(i));
        }
        if (first) out.append("{\"text\":\"\"}");
        return out.append("]}").toString();
    }

    private static Field field(Class<?> c, String name) throws Exception {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                // its parent's
            }
        }
        throw new NoSuchFieldException(name);
    }
}
