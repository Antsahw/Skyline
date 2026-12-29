package dev.horizonlab.platform120;

import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.SheetGlyphInfo;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;

/**
 * The headless font's glyphs, for what measures through the font's own font set rather than
 * its splitter: a font a mod makes from it (Jade's JadeFont asks `getFontSet`). Each glyph's
 * advance is the default font's ({@link Screens120#advance}); nothing is drawn with them, the
 * recorder takes text before it is shaped.
 */
final class MeasureFontSet120 extends FontSet {
    private MeasureFontSet120() {
        super(null, null);
    }

    static FontSet make() {
        return Allocate.make(MeasureFontSet120.class);
    }

    @Override
    public GlyphInfo getGlyphInfo(int codePoint, boolean filterFishyGlyphs) {
        float advance = Screens120.advance(codePoint);
        return new GlyphInfo() {
            @Override
            public float getAdvance() {
                return advance;
            }

            @Override
            public BakedGlyph bake(java.util.function.Function<SheetGlyphInfo, BakedGlyph> baker) {
                return null;
            }
        };
    }

    private static final java.util.Map<Integer, BakedGlyph> GLYPHS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Text a mod writes in the world itself (a number on a value box): ascii.png's characters, by code. */
    @Override
    public BakedGlyph getGlyph(int codePoint) {
        if (codePoint <= 0x20 || codePoint >= 0x7F) return net.minecraft.client.gui.font.glyphs.EmptyGlyph.INSTANCE;
        return GLYPHS.computeIfAbsent(codePoint, c -> {
            float u = (c % 16) / 16f, v = (c / 16) / 16f;
            var types = net.minecraft.client.gui.font.GlyphRenderTypes.createForColorTexture(
                    new net.minecraft.resources.ResourceLocation("textures/font/ascii.png"));
            // This version draws three above what the glyph says.
            return new BakedGlyph(types, u, u + 1 / 16f, v, v + 1 / 16f, 0f, 8f, 3f, 11f);
        });
    }

    @Override
    public BakedGlyph getRandomGlyph(GlyphInfo glyph) {
        return net.minecraft.client.gui.font.glyphs.EmptyGlyph.INSTANCE;
    }

    @Override
    public BakedGlyph whiteGlyph() {
        return net.minecraft.client.gui.font.glyphs.EmptyGlyph.INSTANCE;
    }
}
