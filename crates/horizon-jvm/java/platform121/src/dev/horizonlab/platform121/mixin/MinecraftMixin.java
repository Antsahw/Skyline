package dev.horizonlab.platform121.mixin;

import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The headless client's texture atlases: names only, for Horizon to draw from its own. */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "getTextureAtlas(Lnet/minecraft/resources/ResourceLocation;)Ljava/util/function/Function;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$atlas(ResourceLocation atlas,
            CallbackInfoReturnable<Function<ResourceLocation, TextureAtlasSprite>> cir) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        cir.setReturnValue(dev.horizonlab.platform121.Sprites121.atlas(atlas));
    }

    @Inject(method = "getGuiSprites()Lnet/minecraft/client/gui/GuiSpriteManager;", at = @At("HEAD"), cancellable = true)
    private void horizon$guiSprites(CallbackInfoReturnable<net.minecraft.client.gui.GuiSpriteManager> cir) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        cir.setReturnValue(dev.horizonlab.platform121.Sprites121.guiManager());
    }

    /** The account's own settings, which the headless client has none of: what a player may write is the server's to judge. */
    @Inject(method = "isTextFilteringEnabled()Z", at = @At("HEAD"), cancellable = true)
    private void horizon$noFilter(CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Loader121.headless()) cir.setReturnValue(false);
    }

    @Inject(method = "isLocalServer()Z", at = @At("HEAD"), cancellable = true)
    private void horizon$oneProgram(CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Client121.receiving) cir.setReturnValue(true);
    }
}
