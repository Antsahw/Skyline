package dev.horizonlab.platform121;

import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.SheetGlyphInfo;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;

/** The headless font's glyphs: each one's advance is the default font's; nothing is drawn. */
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
}
