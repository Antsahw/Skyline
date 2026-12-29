package dev.horizonlab.platform120.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A stand-in atlas (Sprites120) has a stand-in sprite for each name. */
@Mixin(TextureAtlas.class)
public abstract class TextureAtlasMixin {
    @Inject(method = "getSprite", at = @At("HEAD"), cancellable = true)
    private void horizon$sprite(ResourceLocation name, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        var sprite = dev.horizonlab.platform120.Sprites120.standInSprite((TextureAtlas) (Object) this, name);
        if (sprite != null) cir.setReturnValue(sprite);
    }

    @Inject(method = "location", at = @At("HEAD"), cancellable = true)
    private void horizon$location(CallbackInfoReturnable<ResourceLocation> cir) {
        var name = dev.horizonlab.platform120.Sprites120.standInName((TextureAtlas) (Object) this);
        if (name != null) cir.setReturnValue(name);
    }
}
