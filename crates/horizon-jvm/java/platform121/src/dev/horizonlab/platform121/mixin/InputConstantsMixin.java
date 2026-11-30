package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Whether a key is held, asked of GLFW by a screen (a shift-click moves a whole stack): there is
 * no GLFW here, so the answer is the modifiers the player's input came with.
 */
@Mixin(InputConstants.class)
public abstract class InputConstantsMixin {
    @Inject(method = "isKeyDown(JI)Z", at = @At("HEAD"), cancellable = true)
    private static void horizon$keyDown(long window, int key, CallbackInfoReturnable<Boolean> cir) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        cir.setReturnValue(dev.horizonlab.platform121.Screens121.keyDown(key));
    }
}
