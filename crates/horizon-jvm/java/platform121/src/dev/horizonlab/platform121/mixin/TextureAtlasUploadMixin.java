package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An atlas a mod stitches itself (ComputerCraft's own of its screens): where each picture lies in it (Sprites121.drawnAt). */
@Mixin(TextureAtlas.class)
public abstract class TextureAtlasUploadMixin {
    @Inject(method = "upload", at = @At("HEAD"))
    private void horizon$stitched(SpriteLoader.Preparations made, CallbackInfo ci) {
        dev.horizonlab.platform121.Sprites121.stitched(((TextureAtlas) (Object) this).location(), made.regions().values());
    }
}
