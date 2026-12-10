package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * NeoForge's client, started by Horizon, never shows its window: it needs GL to load the mods
 * and bake their models, but Horizon draws the game. The window is made hidden (the hint just
 * before it is made, after vanilla's own hints), and hidden again once made in case a loader
 * made it another way. Started by hand, the client is left as it is.
 */
@Mixin(Window.class)
public abstract class NeoWindowHiddenMixin {
    @Inject(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J"))
    private void horizon$hiddenHint(CallbackInfo ci) {
        if (System.getenv("HORIZON_REMOTE_CONNECT") != null) GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
    }

    /**
     * NeoForge's Window has FML make the window ({@code ImmediateWindowHandler.setupMinecraftWindow};
     * with its early loading window off, the dummy provider creates it from the hints set now).
     */
    @Inject(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/neoforged/fml/loading/ImmediateWindowHandler;setupMinecraftWindow(Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J"))
    private void horizon$hiddenHintNeo(CallbackInfo ci) {
        if (System.getenv("HORIZON_REMOTE_CONNECT") != null) GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void horizon$hidden(CallbackInfo ci) {
        if (System.getenv("HORIZON_REMOTE_CONNECT") != null) GLFW.glfwHideWindow(((Window) (Object) this).getWindow());
    }
}
