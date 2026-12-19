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
    }

    /** This frame's operations (a JSON array's items), or null when it must be pixels. */
    static String end() {
        on = false;
        if (failed || ops.isEmpty()) return null;
        return String.join(",", ops);
    }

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
        // The HUD leaves it out: counted by the line that gave it up (logged now and then by `hudReport`).
        int line = new Throwable().getStackTrace()[1].getLineNumber();
        hudDropped.merge(line, 1, Integer::sum);
    }

    private static final Map<Integer, Integer> hudDropped = new java.util.TreeMap<>();
    private static int hudReports;

    /** What the HUD drew and left out, logged for the first frames and then every 300th (for finding what a mod's HUD needs). */
    static void hudReport(String drawn) {
        int n = hudReports++;
        if (n >= 5 && n % 300 != 0) {
            hudDropped.clear();
            return;
        }
        int quads = 0, texts = 0, images = 0;
        for (int i = drawn.indexOf("\"op\":\""); i >= 0; i = drawn.indexOf("\"op\":\"", i + 6)) {
            if (drawn.startsWith("\"op\":\"text", i)) texts++;
            else if (drawn.startsWith("\"op\":\"image", i)) images++;
            else quads++;
        }
        if (images > 0) {
            // The first images' names and sizes (what the HUD draws from).
            StringBuilder names = new StringBuilder();
            int shown = 0;
            for (int i = drawn.indexOf("\"op\":\"image\""); i >= 0 && shown < 8; i = drawn.indexOf("\"op\":\"image\"", i + 6), shown++) {
                int rgba = drawn.indexOf(",\"rgba\"", i);
                names.append(drawn, i + 6, rgba < 0 ? Math.min(drawn.length(), i + 120) : rgba).append(' ');
            }
            System.err.println("[horizon] hud images: " + names);
        }
        if (n < 3) {
            // The shapes themselves (not texts or images): where, what colour, which texture part.
            StringBuilder shapes = new StringBuilder();
            for (String op : ops) {
                if (op.startsWith("{\"op\":\"text") || op.startsWith("{\"op\":\"image")) continue;
                shapes.append(op.length() > 400 ? op.substring(0, 400) : op).append('\n');
            }
            System.err.println("[horizon] hud shapes:\n" + shapes);
        }
        System.err.println("[horizon] hud frame: " + quads + " shapes, " + texts + " texts, " + images + " images, left out (Recorder1710 line:count) " + hudDropped);
        hudDropped.clear();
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
    }

    /** From here until `hudClose` what the client draws is the HUD's (the mods' draw it at the end of a frame). */
    static void hudOpen() {
        if (inHud) hudClose();
        swapHud();
        lenient = true;
        begin();
        inHud = true;
    }

    /** The HUD drawn since `hudOpen`, as `@[images and operations]` (`@[]` for none), the screen's state put back. */
    static String hudClose() {
        if (!inHud) return "@[]";
        String drawn = ops.isEmpty() ? null : String.join(",", ops);
        String shown = takeImages();
        hudReport((drawn == null ? "" : drawn) + shown);
        on = false;
        lenient = false;
        inHud = false;
        swapHud();
        // The images wait apart until they are taken (`takeHudImages`): a frame overwritten before Horizon read it must
        // not take them with it.
        if (!shown.isEmpty()) synchronized (Recorder1710.class) { hudShown = hudShown.isEmpty() ? shown : hudShown + "," + shown; }
        return drawn == null ? "@[]" : "@[" + drawn + "]";
    }

    private static String hudShown = "";

    /** The HUD's images made since last taken (a JSON array's items, "" for none). */
    static synchronized String takeHudImages() {
        String out = hudShown;
        hudShown = "";
        return out;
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
                ops.add(o.toString());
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
        inside++;
        if (!on || inside > 1 || failed || text == null) return;
        if (shadow) {
            shadowPending = true;
            return;
        }
        try {
            ops.add("{\"op\":\"text\",\"json\":" + Runtime1710.quote(legacyJson(String.valueOf(text))) + ",\"x\":" + x + ",\"y\":" + y + ",\"color\":"
                    + (colour & 0xFFFFFFFFL) + ",\"shadow\":" + shadowPending + ",\"pose\":" + pose() + "}");
        } catch (Throwable e) {
            fail();
        }
        shadowPending = false;
    }

    /** `RenderItem`'s item in a GUI at x, y (the outermost of its calls). */
    public static void item(Object stack, int x, int y) {
        inside++;
        if (!on || inside > 1 || failed || stack == null) return;
        try {
            String[] s = stackOf(stack);
            ops.add("{\"op\":\"item\",\"name\":" + Runtime1710.quote(s[0]) + ",\"meta\":" + s[1] + ",\"count\":" + s[2] + ",\"x\":" + x + ",\"y\":" + y
                    + ",\"pose\":" + pose() + "}");
        } catch (Throwable e) {
            fail();
        }
    }

    /** `RenderItem`'s count and damage bar over an item at x, y. */
    public static void decorations(Object stack, int x, int y, Object text) {
        inside++;
        if (!on || inside > 1 || failed || stack == null) return;
        try {
            String[] s = stackOf(stack);
            String count = text != null ? String.valueOf(text) : Integer.parseInt(s[2]) > 1 ? s[2] : null;
            ops.add("{\"op\":\"decorations\",\"name\":" + Runtime1710.quote(s[0]) + ",\"meta\":" + s[1] + ",\"count\":" + s[2] + ",\"text\":"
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
