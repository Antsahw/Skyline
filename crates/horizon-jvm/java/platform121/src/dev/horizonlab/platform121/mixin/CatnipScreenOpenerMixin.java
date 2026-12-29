package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Screens121;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Catnip's screens fade over a picture of the one before, taken from a framebuffer: none here, so none before. */
@Pseudo
@Mixin(targets = "net.createmod.catnip.gui.ScreenOpener", remap = false)
public abstract class CatnipScreenOpenerMixin {
    @Inject(method = "getPreviouslyRenderedScreen", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void horizon$none(CallbackInfoReturnable<Screen> cir) {
        if (Screens121.drawing() != null) cir.setReturnValue(null);
    }
}
