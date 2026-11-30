package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.gui.GuiSpriteManager;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The headless client's GUI sprites: stand-ins that know their names (Sprites121). */
@Mixin(GuiSpriteManager.class)
public abstract class GuiSpriteManagerMixin {
    @Inject(method = "getSprite(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$sprite(ResourceLocation name, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        cir.setReturnValue(dev.horizonlab.platform121.Sprites121.gui(name));
    }
}
