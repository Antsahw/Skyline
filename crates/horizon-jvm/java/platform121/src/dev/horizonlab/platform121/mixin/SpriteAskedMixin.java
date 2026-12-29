package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Which sprite was last asked for its atlas, as its atlas's texture is looked for next (`Sprites121.atlasTexture`). */
@Mixin(TextureAtlasSprite.class)
public abstract class SpriteAskedMixin {
    @Inject(method = "atlasLocation", at = @At("HEAD"))
    private void horizon$asked(CallbackInfoReturnable<ResourceLocation> cir) {
        dev.horizonlab.platform121.Sprites121.asked((TextureAtlasSprite) (Object) this);
    }
}
