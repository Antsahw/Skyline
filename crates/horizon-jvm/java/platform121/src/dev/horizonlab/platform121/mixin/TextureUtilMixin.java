package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.platform.TextureUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** There is no GL here: a mod's dynamic texture (a blackboard's) gets an id and keeps its pixels in memory. */
@Mixin(TextureUtil.class)
public class TextureUtilMixin {
    @Inject(method = "generateTextureId", at = @At("HEAD"), cancellable = true)
    private static void horizon$id(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(0);
    }

    @Inject(method = "prepareImage", at = @At("HEAD"), cancellable = true)
    private static void horizon$prepare(CallbackInfo ci) {
        ci.cancel();
    }
}
