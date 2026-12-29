package dev.horizonlab.platform121;

import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.SheetGlyphInfo;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;

/**
 * The headless font's glyphs: each one's advance is the default font's. Text on a screen is Horizon's
 * to draw; text a mod draws in the world (a value on its box, a sign) is quads of the default font's
 * sheet, for the characters on it.
 */
final class MeasureFontSet121 extends FontSet {
    private MeasureFontSet121() {
        super(null, null);
    }

    static FontSet make() {
        return Mirror121.make(MeasureFontSet121.class);
    }

    @Override
    public GlyphInfo getGlyphInfo(int codePoint, boolean filterFishyGlyphs) {
        float advance = Screens121.advance(codePoint);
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

    @Override
    public BakedGlyph getGlyph(int codePoint) {
        if (codePoint <= 0x20 || codePoint >= 0x7F) return net.minecraft.client.gui.font.glyphs.EmptyGlyph.INSTANCE;
        return GLYPHS.computeIfAbsent(codePoint, c -> {
            // ascii.png: 16 by 16 characters, by code.
            float u = (c % 16) / 16f, v = (c / 16) / 16f;
            var types = net.minecraft.client.gui.font.GlyphRenderTypes.createForColorTexture(
                    net.minecraft.resources.ResourceLocation.withDefaultNamespace("textures/font/ascii.png"));
            return new BakedGlyph(types, u, u + 1 / 16f, v, v + 1 / 16f, 0f, 8f, 0f, 8f);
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
