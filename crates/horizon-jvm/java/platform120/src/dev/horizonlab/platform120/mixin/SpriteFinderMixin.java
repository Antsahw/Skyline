package dev.horizonlab.platform120.mixin;

import net.fabricmc.fabric.impl.renderer.SpriteFinderImpl;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fabric's finder of the sprite at a place of an atlas (connected textures, recoloured models): on a
 * stand-in atlas each sprite is a slot of its own (Sprites120), so the U says which.
 */
@Mixin(value = SpriteFinderImpl.class, remap = false)
public abstract class SpriteFinderMixin {
    private static SpriteFinderImpl horizon$finder;

    @Inject(method = "get(Lnet/minecraft/client/renderer/texture/TextureAtlas;)Lnet/fabricmc/fabric/impl/renderer/SpriteFinderImpl;",
            at = @At("HEAD"), cancellable = true)
    private static void horizon$get(TextureAtlas atlas, CallbackInfoReturnable<SpriteFinderImpl> cir) {
        if (dev.horizonlab.platform120.Sprites120.standInName(atlas) == null) return;
        if (horizon$finder == null) horizon$finder = dev.horizonlab.platform120.Allocate.make(SpriteFinderImpl.class);
        cir.setReturnValue(horizon$finder);
    }

    @Inject(method = "find(FF)Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;", at = @At("HEAD"), cancellable = true)
    private void horizon$find(float u, float v, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        if ((Object) this == horizon$finder) cir.setReturnValue(dev.horizonlab.platform120.Sprites120.at(u));
    }
}
