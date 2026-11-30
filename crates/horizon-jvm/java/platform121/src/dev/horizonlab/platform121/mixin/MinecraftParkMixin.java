package dev.horizonlab.platform121.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A client that went headless (NeoForge's, once it has loaded: Loader121.goHeadless) runs no
 * more frames: its render thread waits here, and the platform answers Horizon from the
 * conversation thread as the Fabric runtime's headless client does. Until then each frame asks
 * whether the client has loaded (Loader121.whenLoaded). The Fabric runtime's client never runs a
 * frame at all; this mixin is in the NeoForge jar's config only.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftParkMixin {
    @Inject(method = "runTick(Z)V", at = @At("HEAD"), cancellable = true)
    private void horizon$park(boolean render, CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) {
            dev.horizonlab.platform121.Loader121.runWhenLoaded(((Minecraft) (Object) this).getOverlay() == null);
            // Not this frame either once it went headless: its GL is the platform's to stop now.
            if (!dev.horizonlab.platform121.Loader121.headless()) return;
        }
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        ci.cancel();
    }
}
