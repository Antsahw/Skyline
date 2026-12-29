package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A render type sets this texture up as it draws (EMI's batches): light and hurt flashes are Horizon's, and there is none here. */
@Mixin(LightTexture.class)
public abstract class LightTextureMixin {
    @Shadow @Final private net.minecraft.resources.ResourceLocation lightTextureLocation;

    @Inject(method = {"turnOnLightLayer()V", "turnOffLightLayer()V"}, at = @At("HEAD"), cancellable = true)
    private void horizon$none(CallbackInfo ci) {
        if (lightTextureLocation == null) ci.cancel();
    }
}
