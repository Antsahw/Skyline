package dev.horizonlab.platform120.mixin;

import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Where Forge makes the game's window when its early display is off: Forge's patched Window hands
 * the making to ImmediateWindowHandler, whose fallback calls this. A client Horizon started makes
 * it hidden from the first frame (WindowHiddenMixin only hides it after, which flashed it).
 */
@Mixin(targets = "net.minecraftforge.client.loading.NoVizFallback", remap = false)
public abstract class NoVizWindowMixin {
    @Redirect(method = "lambda$windowHandoff$0", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J", remap = false))
    private static long horizon$createHidden(int width, int height, CharSequence title, long monitor, long share) {
        if (System.getenv("HORIZON_REMOTE_CONNECT") != null) GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        return GLFW.glfwCreateWindow(width, height, title, monitor, share);
    }
}
