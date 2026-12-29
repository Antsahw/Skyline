package dev.horizonlab.platform120.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The headless client has no render thread: nothing here renders. RenderSystem checks it is on
 * one before touching GL, which a mod's screen does around its drawing; with every GL call
 * stopped (GlStateManagerMixin) there is nothing for the check to protect, so it always passes.
 *
 * <p>Calls made off the render thread are queued for it to run later. With no render thread
 * the queue would only grow, and what is in it -- a shader colour, a texture to bind -- is
 * nothing Horizon reads, so it is dropped.
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
    @Inject(method = {"assertOnRenderThread()V", "assertOnRenderThreadOrInit()V"},
            at = @At("HEAD"), cancellable = true)
    private static void horizon$anyThread(CallbackInfo ci) {
        if (!dev.horizonlab.platform120.Loader120.headless()) return;
        ci.cancel();
    }

    @Inject(method = "recordRenderCall(Lcom/mojang/blaze3d/pipeline/RenderCall;)V",
            at = @At("HEAD"), cancellable = true)
    private static void horizon$noQueue(CallbackInfo ci) {
        if (!dev.horizonlab.platform120.Loader120.headless()) return;
        ci.cancel();
    }

    /**
     * The texture a draw through a BufferBuilder will sample, while a frame is recorded
     * (BufferUploaderMixin turns its quads into blits of it).
     */
    @Inject(method = "setShaderTexture(ILnet/minecraft/resources/ResourceLocation;)V", at = @At("HEAD"))
    private static void horizon$shaderTexture(int slot, net.minecraft.resources.ResourceLocation texture, CallbackInfo ci) {
        if (!dev.horizonlab.platform120.Loader120.headless()) return;
        if (slot == 0) dev.horizonlab.platform120.Graphics120.shaderTexture = texture;
    }

    /** The tint a mod draws under (a tank's fluid, a faded icon): off the render thread the game only queues it. */
    @Inject(method = "setShaderColor(FFFF)V", at = @At("HEAD"))
    private static void horizon$shaderColor(float r, float g, float b, float a, CallbackInfo ci) {
        if (dev.horizonlab.platform120.Loader120.headless()) dev.horizonlab.platform120.Graphics120.tint(r, g, b, a);
    }

    /** Mods ask before they keep what they draw with (Immersive Engineering's model of the stack being drawn). */
    @Inject(method = "isOnRenderThread()Z", at = @At("HEAD"), cancellable = true)
    private static void horizon$onRenderThread(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform120.Loader120.headless() && dev.horizonlab.platform120.Gl120.drawsHere()) cir.setReturnValue(true);
    }
}
