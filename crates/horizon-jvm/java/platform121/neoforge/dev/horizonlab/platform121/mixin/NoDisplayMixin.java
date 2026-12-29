package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.platform.GLX;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A client Horizon started on a machine with no display (a server's): GLFW found no platform and the client ended, and with
 * it all the mods draw. Its own platform of no windows is asked for instead, which draws through EGL
 * ({@link dev.horizonlab.platform121.NoDisplay121#NO_DISPLAY}; the window's context: where it is made hidden).
 */
@Mixin(value = GLX.class)
public abstract class NoDisplayMixin {
    @Inject(method = "_initGlfw", at = @At("HEAD"))
    private static void horizon$noDisplay(CallbackInfoReturnable<java.util.function.LongSupplier> cir) {
        if (dev.horizonlab.platform121.NoDisplay121.NO_DISPLAY) GLFW.glfwInitHint(GLFW.GLFW_PLATFORM, GLFW.GLFW_PLATFORM_NULL);
    }
}
