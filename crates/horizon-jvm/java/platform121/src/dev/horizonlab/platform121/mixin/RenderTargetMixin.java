package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A framebuffer of a mod's own holds nothing here and there is no screen to put it on, nor the shader that would. */
@Mixin(RenderTarget.class)
public abstract class RenderTargetMixin {
    @Inject(method = "_blitToScreen(IIZ)V", at = @At("HEAD"), cancellable = true)
    private void horizon$noScreen(int width, int height, boolean opaque, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Loader121.headless()) ci.cancel();
    }
}
