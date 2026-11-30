package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Uploading pixels to the GPU is left out (no GL here). */
@Mixin(DynamicTexture.class)
public class DynamicTextureMixin {
    @Inject(method = "upload", at = @At("HEAD"), cancellable = true)
    private void horizon$upload(CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        ci.cancel();
    }
}
