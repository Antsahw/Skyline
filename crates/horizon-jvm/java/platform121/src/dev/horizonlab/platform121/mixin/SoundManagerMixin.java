package dev.horizonlab.platform121.mixin;

import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The headless client has no sound engine: a screen that plays a click or a scroll itself (its frame failed on it) plays nothing. */
@Mixin(SoundManager.class)
public abstract class SoundManagerMixin {
    @Inject(method = {"play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
            "queueTickingSound(Lnet/minecraft/client/resources/sounds/TickableSoundInstance;)V"}, at = @At("HEAD"), cancellable = true)
    private void horizon$silent(CallbackInfo ci) {
        if (dev.horizonlab.platform121.Loader121.headless()) ci.cancel();
    }

    @Inject(method = "playDelayed(Lnet/minecraft/client/resources/sounds/SoundInstance;I)V", at = @At("HEAD"), cancellable = true)
    private void horizon$silentLater(SoundInstance sound, int delay, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Loader121.headless()) ci.cancel();
    }

    @Inject(method = "stop(Lnet/minecraft/client/resources/sounds/SoundInstance;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$nothingToStop(SoundInstance sound, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Loader121.headless()) ci.cancel();
    }
}
