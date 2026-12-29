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

    /**
     * The texture a draw through a BufferBuilder will sample, while a frame is recorded
     * (BufferUploaderMixin turns its quads into blits of it).
     */
    @Inject(method = "setShaderTexture(ILnet/minecraft/resources/ResourceLocation;)V", at = @At("HEAD"))
    private static void horizon$shaderTexture(int slot, net.minecraft.resources.ResourceLocation texture, CallbackInfo ci) {
        if (slot == 0) dev.horizonlab.platform121.Graphics121.shaderTexture = texture;
    }

    /** The mods' client half runs on the thread that answers Horizon, which draws for them. */
    @Inject(method = "isOnRenderThread", at = @At("HEAD"), cancellable = true)
    private static void horizon$onRenderThread(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Loader121.headless()) cir.setReturnValue(true);
    }
}
