package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * This runtime has no render thread: nothing here renders. RenderSystem checks it is on one
 * before touching GL, which a mod's screen does around its drawing; with every GL call stopped
 * (GlStateManagerMixin) there is nothing for the check to protect, so it always passes. Calls
 * queued for the render thread would only pile up, and are dropped.
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
    @Inject(method = {"assertOnRenderThread()V", "assertOnRenderThreadOrInit()V"},
            at = @At("HEAD"), cancellable = true)
    private static void horizon$anyThread(CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        ci.cancel();
    }

    @Inject(method = "recordRenderCall(Lcom/mojang/blaze3d/pipeline/RenderCall;)V",
            at = @At("HEAD"), cancellable = true)
    private static void horizon$noQueue(CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        ci.cancel();
    }
}
