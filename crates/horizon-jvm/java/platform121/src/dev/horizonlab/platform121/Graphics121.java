package dev.horizonlab.platform121;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

/**
 * What a 1.21.1 mod's screen draws, recorded for Horizon to draw: the same operations as
 * 1.20.1's recorder ({@code {"op": "fill" | "gradient" | "blit" | "text" | "item" | ...}}), so
 * Horizon's screen drawing reads both. The calls are taken by {@code GuiGraphicsMixin} before
 * any GPU is touched, and cancelled.
 */
public final class Graphics121 {
    private static Graphics121 current;

    /** What a draw through a BufferBuilder samples (RenderSystemMixin, BufferUploaderMixin). */
    public static volatile ResourceLocation shaderTexture;

    private final JsonArray ops = new JsonArray();

    /** Starts recording; what was recorded before is dropped. */
    public static Graphics121 begin() {
        current = new Graphics121();
        return current;
    }

    /** Stops recording and gives what was drawn, in drawing order. */
    public JsonArray finish() {
        empty();
        if (current == this) current = null;
        return ops;
    }

    /** The recorder the mixins write to, or null when nothing is being recorded. */
    public static Graphics121 current() {
        return current;
    }

    /** A text box in this frame has the keyboard. */
    void typing() {
        op("typing");
    }

    /** The screen stops a single-player world while open (Screen.isPauseScreen): a menu's does not. */
    public void pausing() {
        op("pausing");
    }

    /** What a mod drew through the graphics' buffers (GuiGraphics.bufferSource: Jade's panel) and nobody has flushed. */
    static net.minecraft.client.renderer.MultiBufferSource.BufferSource batched;
    private static boolean emptying;

    /** That, drawn now: before the next thing is, as it would have been. */
    public static void empty() {
        if (batched == null || emptying) return;
        emptying = true;
        try {
            batched.endBatch();
        } finally {
            emptying = false;
        }
    }

    /** The pose the next operation is drawn through, when it does more than move it (a mod's half-size text). */
    private float[] pose;

    /** Where text or an item asked for at (x, y) under `m` goes: moved there, or as asked with the pose sent along. */
    public int[] placed(org.joml.Matrix4f m, float x, float y) {
        pose = null;
        if (m == null) return new int[] {Math.round(x), Math.round(y)};
        if (Math.abs(m.m00() - 1) < 1e-3 && Math.abs(m.m11() - 1) < 1e-3 && Math.abs(m.m01()) < 1e-3 && Math.abs(m.m10()) < 1e-3) {
            return new int[] {Math.round(m.m00() * x + m.m10() * y + m.m30()), Math.round(m.m01() * x + m.m11() * y + m.m31())};
        }
        pose = new float[] {m.m00(), m.m01(), m.m10(), m.m11(), m.m30(), m.m31()};
        return new int[] {Math.round(x), Math.round(y)};
    }

    private JsonObject op(String name) {
        empty();
        JsonObject o = new JsonObject();
        o.addProperty("op", name);
        // (What drew nothing, a null text, leaves its pose for no other.)
        if (pose != null && (name.equals("text") || name.equals("item") || name.equals("decorations"))) {
            JsonArray through = new JsonArray();
            for (float f : pose) through.add(f);
            o.add("pose", through);
        }
        pose = null;
        // Clipping is kept whoever set it: a mod's drawing inside vanilla's clip stays inside.
        if (modsOnly && !name.endsWith("scissor") && !drawnByMod()) {
            dropped++;
            return o;
        }
        ops.add(o);
        return o;
    }

    /**
     * Only what the mods draw is kept (the HUD: vanilla's parts are Horizon's, and run only for
     * the mods' drawing injected into them). An operation is a mod's when, going out from the
     * drawing call, a mod's frame comes before this glue's: a class of a mod, or a mod's mixin
     * handler merged into a vanilla class. Fabric's own handlers are vanilla's here: its HUD
     * callback's invoker hands on to the mods' callbacks, which are further up. As the 26.3
     * bridge's HorizonGraphics does.
     */
    boolean modsOnly;
    /** Operations left out as vanilla's ({@link #modsOnly}). */
    int dropped;

    private static final java.util.Map<String, Boolean> MOD_FRAMES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private static boolean drawnByMod() {
        return WALKER.walk(frames -> {
            var it = frames.iterator();
            while (it.hasNext()) {
                var frame = it.next();
                Class<?> owner = frame.getDeclaringClass();
                String name = owner.getName();
                // The recorder, and GuiGraphics with this glue's handlers merged into it.
                if (name.startsWith("dev.horizonlab.platform121.Graphics121")
                        || owner == net.minecraft.client.gui.GuiGraphics.class) {
                    continue;
                }
                if (name.startsWith("dev.horizonlab.")) return false;
                if (MOD_FRAMES.computeIfAbsent(name + "#" + frame.getMethodName() + frame.getDescriptor(),
                        k -> isModFrame(owner, frame))) {
                    return true;
                }
            }
            return false;
        });
    }

    private static boolean isModFrame(Class<?> owner, StackWalker.StackFrame frame) {
        String name = owner.getName();
        boolean platform = name.startsWith("net.minecraft.") || name.startsWith("com.mojang.")
                || name.startsWith("net.fabricmc.") || name.startsWith("java.") || name.startsWith("jdk.")
                || name.startsWith("sun.") || name.startsWith("org.joml.") || name.startsWith("com.google.")
                || name.startsWith("it.unimi.") || name.startsWith("org.spongepowered.");
        if (!platform) return true;
        if (!frame.getMethodName().contains("$")) return false;
        try {
            var method = owner.getDeclaredMethod(frame.getMethodName(), frame.getMethodType().parameterArray());
            var merged = method.getAnnotation(org.spongepowered.asm.mixin.transformer.meta.MixinMerged.class);
            return merged != null && !merged.mixin().startsWith("net.fabricmc.")
                    && !merged.mixin().startsWith("dev.horizonlab.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    private static void rect(JsonObject o, int x, int y, int width, int height) {
        o.addProperty("x0", x);
        o.addProperty("y0", y);
        o.addProperty("x1", x + width);
        o.addProperty("y1", y + height);
    }

    private static String json(Component text) {
        return Component.Serializer.toJson(text, Registries121.provider());
    }

    private static String nbt(ItemStack stack) {
        return stack.save(Registries121.provider()).toString();
    }

    /**
     * `argb` under the shader colour a mod set ({@code RenderSystem.setShaderColor}: a faded
     * button, a tinted slot), as the GUI shaders' ColorModulator multiplies it.
     */
    static int shaded(int argb) {
        float[] c;
        try {
            c = com.mojang.blaze3d.systems.RenderSystem.getShaderColor();
        } catch (RuntimeException | LinkageError e) {
            return argb;
        }
        if (c == null || c.length < 4 || (c[0] == 1f && c[1] == 1f && c[2] == 1f && c[3] == 1f)) return argb;
        int a = Math.round(((argb >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, c[3])));
        int r = Math.round(((argb >>> 16) & 0xFF) * Math.max(0f, Math.min(1f, c[0])));
        int g = Math.round(((argb >>> 8) & 0xFF) * Math.max(0f, Math.min(1f, c[1])));
        int b = Math.round((argb & 0xFF) * Math.max(0f, Math.min(1f, c[2])));
        return a << 24 | r << 16 | g << 8 | b;
    }

    public void fill(int x0, int y0, int x1, int y1, int color) {
        JsonObject o = op("fill");
        rect(o, Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0));
        o.addProperty("color", shaded(color));
    }

    /** Quads that are no upright rectangles (ScreenMesh121), sorted with those just drawn before them. */
    void mesh(Render121.Capture capture) {
        if (modsOnly && !drawnByMod()) return;
        JsonObject last = ops.isEmpty() ? null : ops.get(ops.size() - 1).getAsJsonObject();
        if (last == null || !last.has("m") || !"mesh".equals(last.get("op").getAsString())) {
            last = new JsonObject();
            last.addProperty("op", "mesh");
            last.add("m", new JsonArray());
            ops.add(last);
        }
        ScreenMesh121.add(last, capture);
    }

    public void gradient(int x0, int y0, int x1, int y1, int top, int bottom) {
        JsonObject o = op("gradient");
        rect(o, Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0));
        o.addProperty("top", top);
        o.addProperty("bottom", bottom);
    }

    /** A part of a texture, the corners already fractions of it. */
    public void blitUv(ResourceLocation texture, int x, int y, int width, int height,
            float u0, float v0, float u1, float v1) {
        blitUv(texture, x, y, width, height, u0, v0, u1, v1, -1);
    }

    /** The same, tinted (ARGB; -1 is none). */
    public void blitUv(ResourceLocation texture, int x, int y, int width, int height,
            float u0, float v0, float u1, float v1, int tint) {
        if (texture == null) return;
        // From an atlas: the picture there, by itself (JEI draws its sprites by their corners).
        var within = Sprites121.drawnAt(texture, (u0 + u1) / 2, (v0 + v1) / 2);
        if (within != null) {
            float us = (float) within[1], du = (float) within[2], vs = (float) within[3], dv = (float) within[4];
            texture = (ResourceLocation) within[0];
            u0 = (u0 - us) / du;
            u1 = (u1 - us) / du;
            v0 = (v0 - vs) / dv;
            v1 = (v1 - vs) / dv;
        }
        JsonObject o = op("blit");
        o.addProperty("texture", texture.toString());
        rect(o, x, y, width, height);
        o.addProperty("u0", u0);
        o.addProperty("v0", v0);
        o.addProperty("u1", u1);
        o.addProperty("v1", v1);
        int shaded = shaded(tint);
        if (shaded != -1) o.addProperty("color", shaded);
    }

    /** A sprite's scaling from its .mcmeta: {kind (0 stretch, 1 nine slice, 2 tile), w, h, l, t, r, b}. */
    private static final java.util.Map<ResourceLocation, int[]> SCALING = new java.util.concurrent.ConcurrentHashMap<>();

    private static int[] scaling(ResourceLocation sprite) {
        return SCALING.computeIfAbsent(sprite, s -> {
            int[] none = {0, 0, 0, 0, 0, 0, 0};
            try {
                var tex = spriteTexture(s);
                var meta = ResourceLocation.fromNamespaceAndPath(tex.getNamespace(), tex.getPath() + ".mcmeta");
                var res = Resources121.manager().getResource(meta);
                if (res.isEmpty()) return none;
                try (var in = res.get().open()) {
                    var json = com.google.gson.JsonParser.parseReader(
                            new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                    if (!json.has("gui")) return none;
                    var gui = json.getAsJsonObject("gui");
                    if (!gui.has("scaling")) return none;
                    var sc = gui.getAsJsonObject("scaling");
                    String type = sc.get("type").getAsString();
                    int w = sc.get("width").getAsInt(), h = sc.get("height").getAsInt();
                    if (type.equals("tile")) return new int[] {2, w, h, 0, 0, 0, 0};
                    if (!type.equals("nine_slice")) return none;
                    var b = sc.get("border");
                    if (b.isJsonObject()) {
                        var o = b.getAsJsonObject();
                        return new int[] {1, w, h, o.get("left").getAsInt(), o.get("top").getAsInt(),
                                o.get("right").getAsInt(), o.get("bottom").getAsInt()};
                    }
                    int n = b.getAsInt();
                    return new int[] {1, w, h, n, n, n, n};
                }
            } catch (Exception | LinkageError e) {
                return none;
            }
        });
    }

    /**
     * A whole GUI sprite at (x, y) w by h, drawn as its .mcmeta says: stretched, nine-sliced (the
     * corners as they are, the edges and middle stretched) or tiled. Used for the sprites a mod
     * draws whole (a button, a panel).
     */
    public void sprite(ResourceLocation sprite, int x, int y, int w, int h) {
        var texture = spriteTexture(sprite);
        int[] sc = scaling(sprite);
        if (sc[0] == 1) {
            int sw = sc[1], sh = sc[2], l = sc[3], t = sc[4], r = sc[5], b = sc[6];
            int[] xs = {0, l, w - r, w}, ys = {0, t, h - b, h};
            float[] us = {0, (float) l / sw, (float) (sw - r) / sw, 1}, vs = {0, (float) t / sh, (float) (sh - b) / sh, 1};
            for (int j = 0; j < 3; j++) {
                for (int i = 0; i < 3; i++) {
                    int pw = xs[i + 1] - xs[i], ph = ys[j + 1] - ys[j];
                    if (pw <= 0 || ph <= 0) continue;
                    blitUv(texture, x + xs[i], y + ys[j], pw, ph, us[i], vs[j], us[i + 1], vs[j + 1]);
                }
            }
        } else if (sc[0] == 2 && sc[1] > 0 && sc[2] > 0) {
            for (int ty = 0; ty < h; ty += sc[2]) {
                for (int tx = 0; tx < w; tx += sc[1]) {
                    int pw = Math.min(sc[1], w - tx), ph = Math.min(sc[2], h - ty);
                    blitUv(texture, x + tx, y + ty, pw, ph, 0, 0, (float) pw / sc[1], (float) ph / sc[2]);
                }
            }
        } else {
            blitUv(texture, x, y, w, h, 0, 0, 1, 1);
        }
    }

    /** A GUI sprite's picture in the resource packs ({@link Sprites121#guiFile}). */
    public static ResourceLocation spriteTexture(ResourceLocation sprite) {
        return Sprites121.guiFile(sprite).withPath(p -> "textures/" + p + ".png");
    }

    public void text(Component text, int x, int y, int color, boolean shadow) {
        if (text == null) return;
        JsonObject o = op("text");
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("color", color);
        o.addProperty("shadow", shadow);
        o.addProperty("json", json(text));
    }

    public void text(FormattedCharSequence text, int x, int y, int color, boolean shadow) {
        if (text == null) return;
        text(styled(text), x, y, color, shadow);
    }

    public void text(String text, int x, int y, int color, boolean shadow) {
        if (text == null) return;
        JsonObject o = op("text");
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("color", color);
        o.addProperty("shadow", shadow);
        o.addProperty("text", text);
    }

    /** Shaped text back as a component, each run in its style (a tooltip's colours, its icons' font). */
    private static Component styled(FormattedCharSequence text) {
        var out = Component.empty();
        var run = new StringBuilder();
        net.minecraft.network.chat.Style[] of = {net.minecraft.network.chat.Style.EMPTY};
        text.accept((index, style, codePoint) -> {
            if (!style.equals(of[0]) && !run.isEmpty()) {
                out.append(Component.literal(run.toString()).withStyle(of[0]));
                run.setLength(0);
            }
            of[0] = style;
            run.appendCodePoint(codePoint);
            return true;
        });
        if (!run.isEmpty()) out.append(Component.literal(run.toString()).withStyle(of[0]));
        return out;
    }

    /** Whether what is drawn now is the stack on the cursor (renderFloatingItem). */
    private static boolean carried;

    public static void carried(boolean on) {
        carried = on;
    }

    public void item(ItemStack stack, int x, int y) {
        if (stack == null || stack.isEmpty()) return;
        JsonObject o = op("item");
        if (carried) o.addProperty("carried", true);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("item", nbt(stack));
    }

    public void decorations(ItemStack stack, int x, int y, String text) {
        if (stack == null || stack.isEmpty()) return;
        JsonObject o = op("decorations");
        if (carried) o.addProperty("carried", true);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("item", nbt(stack));
        String count = text != null ? text : stack.getCount() != 1 ? Integer.toString(stack.getCount()) : null;
        if (count != null) o.addProperty("count", count);
    }

    public void tooltip(java.util.List<? extends Component> lines) {
        if (lines == null || lines.isEmpty()) return;
        JsonArray out = new JsonArray();
        for (Component line : lines) out.add(json(line));
        op("tooltip").add("lines", out);
    }

    public void tooltipChars(java.util.List<? extends FormattedCharSequence> lines) {
        if (lines == null || lines.isEmpty()) return;
        java.util.List<Component> plain = new java.util.ArrayList<>();
        for (FormattedCharSequence line : lines) plain.add(styled(line));
        tooltip(plain);
    }

    public void itemTooltip(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        op("item_tooltip").addProperty("item", nbt(stack));
    }

    public void scissor(int x0, int y0, int x1, int y1) {
        JsonObject o = op("scissor");
        rect(o, Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0));
    }

    public void unscissor() {
        op("unscissor");
    }
}
