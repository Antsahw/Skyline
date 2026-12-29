package dev.horizonlab.platform120;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

/**
 * What a 1.20.1 mod's screen draws, recorded for Horizon to draw.
 *
 * <p>The 26.3 bridge records the same way (`HorizonGraphics`) but can extend vanilla's own
 * `GuiGraphicsExtractor`, which 1.20.1 has no equivalent of: there `GuiGraphics` draws straight
 * to the GPU, and this runtime has no GPU, no window and no render system. So the calls are
 * taken by mixins on `GuiGraphics` instead ({@code GuiGraphicsMixin}), which record here and
 * cancel the real drawing. Nothing reaches a GPU.
 *
 * <p>The operations are exactly the ones Horizon's screen drawing already reads
 * (`game/java_screen.rs`, a frame being {@code {"window": id, "ops": [...]}}), so the whole
 * Rust half is shared with the 26.3 bridge rather than written twice.
 */
public final class Graphics120 {
    /** The recorder the mixins write to while a screen draws, or null when none does. */
    private static Graphics120 current;

    private final JsonArray ops = new JsonArray();

    /** Starts recording; what was recorded before is dropped. */
    public static Graphics120 begin() {
        current = new Graphics120();
        tint(1f, 1f, 1f, 1f);
        return current;
    }

    /** Stops recording and gives what was drawn, in drawing order. */
    public JsonArray finish() {
        empty();
        current = null;
        return ops;
    }

    /** How many operations were kept so far. */
    int finishedCount() {
        return ops.size();
    }

    /** The texture last set for shaders to sample (RenderSystemMixin), for BufferUploaderMixin. */
    public static volatile ResourceLocation shaderTexture;

    /** The recorder a mixin writes to, or null when nothing is being recorded. */
    public static Graphics120 current() {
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

    /** Quads that are no upright rectangles (ScreenMesh120), sorted with those just drawn before them. */
    void mesh(Render120.Capture capture) {
        JsonObject last = ops.isEmpty() ? null : ops.get(ops.size() - 1).getAsJsonObject();
        if (last == null || !last.has("m") || !"mesh".equals(last.get("op").getAsString()) || modsOnly && !drawnByMod()) {
            last = op("mesh");
            last.add("m", new JsonArray());
        }
        ScreenMesh120.add(last, capture);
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
                if (name.startsWith("dev.horizonlab.platform120.Graphics120")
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

    /** A rectangle as Horizon's screen drawing reads one: its two corners. */
    private static void rect(JsonObject o, int x, int y, int width, int height) {
        o.addProperty("x0", x);
        o.addProperty("y0", y);
        o.addProperty("x1", x + width);
        o.addProperty("y1", y + height);
    }

    /**
     * The field of view as the mods make it, a scale of the player's setting (a zoom mod's):
     * kept whoever asks, as it is no drawing (Horizon's server sends it to the camera).
     */
    public void fov(double factor) {
        JsonObject o = new JsonObject();
        o.addProperty("op", "fov");
        o.addProperty("factor", factor);
        ops.add(o);
    }

    /** A filled rectangle. `GuiGraphics.fill`. */
    /** What everything is drawn under (RenderSystem.setShaderColor). */
    private static float tintR = 1f, tintG = 1f, tintB = 1f, tintA = 1f;

    public static void tint(float r, float g, float b, float a) {
        tintR = Math.max(0f, Math.min(1f, r));
        tintG = Math.max(0f, Math.min(1f, g));
        tintB = Math.max(0f, Math.min(1f, b));
        tintA = Math.max(0f, Math.min(1f, a));
    }

    /** A colour (ARGB) under that. */
    static int shaded(int argb) {
        if (tintR == 1f && tintG == 1f && tintB == 1f && tintA == 1f) return argb;
        return Math.round((argb >>> 24) * tintA) << 24 | Math.round((argb >>> 16 & 0xFF) * tintR) << 16
                | Math.round((argb >>> 8 & 0xFF) * tintG) << 8 | Math.round((argb & 0xFF) * tintB);
    }

    public void fill(int x0, int y0, int x1, int y1, int color) {
        JsonObject o = op("fill");
        rect(o, Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0));
        o.addProperty("color", shaded(color));
    }

    /** A rectangle shading from one colour to another. `GuiGraphics.fillGradient`. */
    public void gradient(int x0, int y0, int x1, int y1, int top, int bottom) {
        JsonObject o = op("gradient");
        rect(o, Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0));
        o.addProperty("top", top);
        o.addProperty("bottom", bottom);
    }

    /**
     * A part of a texture, the corners already fractions of it: 1.20.1 works the pixels out
     * before it reaches the drawing, and gives the horizontal pair before the vertical.
     */
    public void blitUv(ResourceLocation texture, int x, int y, int width, int height,
            float u0, float v0, float u1, float v1) {
        blitUv(texture, x, y, width, height, u0, v0, u1, v1, -1);
    }

    /** The same, tinted (ARGB; -1 is none). */
    public void blitUv(ResourceLocation texture, int x, int y, int width, int height,
            float u0, float v0, float u1, float v1, int tint) {
        if (texture == null) {
            return;
        }
        // From an atlas: the picture there, by itself (JEI draws its sprites by their corners).
        var within = Sprites120.drawnAt(texture, (u0 + u1) / 2, (v0 + v1) / 2);
        if (within != null) {
            float us = (float) within[1], du = (float) within[2], vs = (float) within[3], dv = (float) within[4];
            texture = (ResourceLocation) within[0];
            u0 = (u0 - us) / du;
            u1 = (u1 - us) / du;
            v0 = (v0 - vs) / dv;
            v1 = (v1 - vs) / dv;
        }
        // 1.20.1's widget sheets are gone in 26.3, whose GUI sprites hold the same pictures.
        Object[] sprite = widgetSprite(texture, u0, v0, u1, v1);
        if (sprite != null) {
            texture = (ResourceLocation) sprite[0];
            float[] uv = (float[]) sprite[1];
            u0 = uv[0];
            v0 = uv[1];
            u1 = uv[2];
            v1 = uv[3];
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

    /**
     * A blit from 1.20.1's widget sheets ({@code widgets.png}'s buttons, {@code slider.png},
     * {@code checkbox.png}) as 26.3's sprite of the same picture, the UVs made the sprite's own:
     * {texture, {u0, v0, u1, v1}}, or null for any other texture or part.
     */
    static Object[] widgetSprite(ResourceLocation texture, float u0, float v0, float u1, float v1) {
        if (!"minecraft".equals(texture.getNamespace())) return null;
        String path = texture.getPath();
        if (path.equals("textures/gui/icons.png")) return iconSprite(u0, v0, u1, v1);
        // The part's top-left corner in the sheet's pixels.
        float size = path.equals("textures/gui/checkbox.png") ? 64f : 256f;
        float x = Math.min(u0, u1) * size, y = Math.min(v0, v1) * size;
        String name;
        float left, top, width, height;
        switch (path) {
            case "textures/gui/widgets.png" -> {
                if (x >= 200f) return null;
                int row = (int) Math.floor((y - 46f) / 20f);
                if (y < 46f || row > 2) return null;
                name = new String[] {"button_disabled", "button", "button_highlighted"}[row];
                left = 0f;
                top = 46f + 20f * row;
                width = 200f;
                height = 20f;
            }
            case "textures/gui/slider.png" -> {
                int row = (int) Math.floor(y / 20f);
                if (row < 0 || row > 3) return null;
                name = new String[] {"slider", "slider_highlighted", "slider_handle", "slider_handle_highlighted"}[row];
                left = 0f;
                top = 20f * row;
                width = row < 2 ? 200f : 8f;
                height = 20f;
            }
            case "textures/gui/checkbox.png" -> {
                boolean focused = x >= 20f, selected = y >= 20f;
                name = "checkbox" + (selected ? "_selected" : "") + (focused ? "_highlighted" : "");
                left = focused ? 20f : 0f;
                top = selected ? 20f : 0f;
                width = 20f;
                height = 20f;
            }
            default -> {
                return null;
            }
        }
        float px0 = u0 * size - left, px1 = u1 * size - left;
        if (width == 8f && Math.max(px0, px1) > 8f) {
            // The handle is nine-sliced out of a 200 wide row whose right edge is the handle's:
            // a piece from that end is the sprite's right edge.
            px0 -= 192f;
            px1 -= 192f;
        }
        float[] uv = {px0 / width, (v0 * size - top) / height, px1 / width, (v1 * size - top) / height};
        return new Object[] {new ResourceLocation("minecraft", "textures/gui/sprites/widget/" + name + ".png"), uv};
    }

    /**
     * A 9x9 icon from 1.20.1's {@code icons.png} that mods draw again (Jade's and HUD mods'
     * hearts, food, armour): the 26.3 HUD sprite with the same picture, with the part of the
     * cell asked for. Null for the rest of the sheet.
     */
    private static Object[] iconSprite(float u0, float v0, float u1, float v1) {
        float x = Math.min(u0, u1) * 256f, y = Math.min(v0, v1) * 256f;
        int column = (int) Math.floor(x / 9f) * 9, row = (int) Math.floor(y / 9f) * 9;
        // The cells' left edges are 16 + 9n, the rows' tops 0 (hearts), 9 (armour), 27 (food).
        int left = 16 + (int) Math.floor((x - 16f) / 9f) * 9;
        String name = switch ((int) Math.floor(y / 9f) * 9) {
            case 0 -> switch (left) {
                case 16 -> "hud/heart/container";
                case 52 -> "hud/heart/full";
                case 61 -> "hud/heart/half";
                default -> null;
            };
            case 9 -> switch (left) {
                case 16 -> "hud/armor_empty";
                case 25 -> "hud/armor_half";
                case 34 -> "hud/armor_full";
                default -> null;
            };
            case 27 -> switch (left) {
                case 16 -> "hud/food_empty";
                case 52 -> "hud/food_full";
                case 61 -> "hud/food_half";
                default -> null;
            };
            default -> null;
        };
        if (name == null || x < 16f) return null;
        float top = row;
        float[] uv = {(u0 * 256f - left) / 9f, (v0 * 256f - top) / 9f, (u1 * 256f - left) / 9f, (v1 * 256f - top) / 9f};
        return new Object[] {new ResourceLocation("minecraft", "textures/gui/sprites/" + name + ".png"), uv};
    }

    /** A line of text. Styled text keeps its styling, as Horizon reads the component's JSON. */
    public void text(Component text, int x, int y, int color, boolean shadow) {
        if (text == null) {
            return;
        }
        JsonObject o = op("text");
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("color", color);
        o.addProperty("shadow", shadow);
        o.addProperty("json", Component.Serializer.toJson(text));
    }

    /** A line of already-shaped text: its styling is gone, so it goes as plain characters. */
    public void text(FormattedCharSequence text, int x, int y, int color, boolean shadow) {
        if (text == null) {
            return;
        }
        StringBuilder out = new StringBuilder();
        text.accept((index, style, codePoint) -> {
            out.appendCodePoint(codePoint);
            return true;
        });
        text(out.toString(), x, y, color, shadow);
    }

    /** A line of plain text. */
    public void text(String text, int x, int y, int color, boolean shadow) {
        if (text == null) {
            return;
        }
        JsonObject o = op("text");
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("color", color);
        o.addProperty("shadow", shadow);
        o.addProperty("text", text);
    }

    /** An item in a slot, as its NBT: Horizon draws it with its own model. */
    public void item(ItemStack stack, int x, int y) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        JsonObject o = op("item");
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("item", stack.save(new net.minecraft.nbt.CompoundTag()).toString());
    }

    /**
     * A slot's count and durability bar over its item. `text` is what the screen asked to show
     * for the count (null: vanilla's own, the count unless it is one).
     */
    public void decorations(ItemStack stack, int x, int y, String text) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        JsonObject o = op("decorations");
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("item", stack.save(new net.minecraft.nbt.CompoundTag()).toString());
        String count = text != null ? text : stack.getCount() != 1 ? Integer.toString(stack.getCount()) : null;
        if (count != null) {
            o.addProperty("count", count);
        }
    }

    /** A tooltip of lines, each kept as its component's JSON; Horizon places it at its mouse. */
    public void tooltip(java.util.List<? extends Component> lines) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        JsonArray out = new JsonArray();
        for (Component line : lines) {
            out.add(Component.Serializer.toJson(line));
        }
        op("tooltip").add("lines", out);
    }

    /** A tooltip of already-shaped lines: their styling is gone, so they go as plain text. */
    public void tooltipChars(java.util.List<? extends FormattedCharSequence> lines) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        java.util.List<Component> plain = new java.util.ArrayList<>();
        for (FormattedCharSequence line : lines) {
            StringBuilder out = new StringBuilder();
            line.accept((index, style, codePoint) -> {
                out.appendCodePoint(codePoint);
                return true;
            });
            plain.add(Component.literal(out.toString()));
        }
        tooltip(plain);
    }

    /** An item's own tooltip, which Horizon makes from the stack. */
    public void itemTooltip(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        op("item_tooltip").addProperty("item", stack.save(new net.minecraft.nbt.CompoundTag()).toString());
    }

    /** Drawing kept inside a rectangle until {@link #unscissor}. */
    public void scissor(int x0, int y0, int x1, int y1) {
        JsonObject o = op("scissor");
        rect(o, Math.min(x0, x1), Math.min(y0, y1), Math.abs(x1 - x0), Math.abs(y1 - y0));
    }

    /** The end of a {@link #scissor}. */
    public void unscissor() {
        op("unscissor");
    }

    /** Whether a GL scissor box is in the frame: GL's is one state, not a stack. */
    private boolean glScissor;

    /**
     * A scissor box set on GL, in window pixels from the bottom left: the window is the frame's
     * size at GUI scale 1 ({@link Screens120#pointer}), so only y turns over.
     */
    public void glScissor(int x, int y, int width, int height) {
        glUnscissor();
        int top = Screens120.windowHeight() - y - height;
        scissor(x, top, x + width, top + height);
        glScissor = true;
    }

    /** GL's scissor test turned off. */
    public void glUnscissor() {
        if (glScissor) {
            unscissor();
            glScissor = false;
        }
    }
}
