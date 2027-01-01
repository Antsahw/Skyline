package dev.horizonlab.platform120.mixin;

import net.minecraft.client.particle.TextureSheetParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The picture a particle shows now. */
@Mixin(TextureSheetParticle.class)
public interface TextureSheetParticleAccess {
    @Accessor("sprite")
    net.minecraft.client.renderer.texture.TextureAtlasSprite horizon$sprite();
}
