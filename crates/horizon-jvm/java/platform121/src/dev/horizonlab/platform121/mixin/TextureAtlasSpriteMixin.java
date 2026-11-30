package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Sprites121;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The stand-in atlases (ModelManagerAtlasMixin) give out `Sprites121`'s sprites. */
@Mixin(TextureAtlas.class)
public abstract class TextureAtlasSpriteMixin {
    @Inject(method = "getSprite", at = @At("HEAD"), cancellable = true)
    private void horizon$sprite(ResourceLocation name, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        var location = ((TextureAtlas) (Object) this).location();
        if (location != null) cir.setReturnValue(Sprites121.atlas(location).apply(name));
    }
}
