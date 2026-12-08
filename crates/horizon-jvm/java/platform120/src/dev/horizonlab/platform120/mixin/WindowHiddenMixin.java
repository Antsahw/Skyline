package dev.horizonlab.platform120.mixin;

import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A client Horizon started (Forge's: docs/java-bridge-120-forge.md) keeps its window hidden: it
 * needs GL to load its mods and bake their models, but nothing of it is ever shown (Horizon draws
 * the game). The Fabric runtime's headless client makes no window at all.
 */
@Mixin(Window.class)
public abstract class WindowHiddenMixin {
    /**
     * Made hidden in the first place: the hint just before the window is made, after vanilla's own
     * hints (Forge's Mixin takes no @Inject in a constructor's middle, so the call is redirected).
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J", remap = false))
    private long horizon$createHidden(int width, int height, CharSequence title, long monitor, long share) {
        if (System.getenv("HORIZON_REMOTE_CONNECT") != null) GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        return GLFW.glfwCreateWindow(width, height, title, monitor, share);
    }

    /**
     * Hidden from the window's very first hints: vanilla sets none for visibility after its
     * defaults, so the hint holds to wherever the window is then made (Forge makes it in its own
     * fallback, NoVizWindowMixin, through ImmediateWindowHandler).
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwDefaultWindowHints()V", remap = false))
    private void horizon$defaultHintsHidden() {
        GLFW.glfwDefaultWindowHints();
        if (System.getenv("HORIZON_REMOTE_CONNECT") != null) GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
    }

    /** Hidden again once made, should anything have made it another way. */
    @Inject(method = "<init>", at = @At("RETURN"))
    private void horizon$hidden(CallbackInfo ci) {
        if (System.getenv("HORIZON_REMOTE_CONNECT") != null) GLFW.glfwHideWindow(((Window) (Object) this).getWindow());
    }
}
