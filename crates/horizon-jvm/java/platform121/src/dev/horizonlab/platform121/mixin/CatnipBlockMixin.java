package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Screens121;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Catnip's 3D blocks in a GUI draw straight to the GPU, which a recorded screen has none of:
 * left out, so the rest of the screen still draws.
 */
@Pseudo
@Mixin(targets = {
        "net.createmod.catnip.gui.element.GuiGameElement$GuiBlockModelRenderBuilder",
        "net.createmod.catnip.gui.element.GuiGameElement$GuiBlockStateRenderBuilder",
        "net.createmod.catnip.gui.element.GuiGameElement$GuiBlockEntityRenderBuilder"}, remap = false)
public abstract class CatnipBlockMixin {
    @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;)V", at = @At("HEAD"), cancellable = true,
            require = 0, remap = false)
    private void horizon$skip(GuiGraphics graphics, CallbackInfo ci) {
        if (Screens121.drawing() != null) ci.cancel();
    }
}
