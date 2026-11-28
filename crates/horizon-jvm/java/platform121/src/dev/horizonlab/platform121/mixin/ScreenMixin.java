package dev.horizonlab.platform121.mixin;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A screen in the headless client: no narrator, no blur pass, no options. The wash behind a
 * menu is vanilla's own colours, drawn through the recorder.
 */
@Mixin(Screen.class)
public abstract class ScreenMixin {
    @Shadow
    public int width;
    @Shadow
    public int height;

    @Inject(method = "renderBackground(Lnet/minecraft/client/gui/GuiGraphics;IIF)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$background(GuiGraphics graphics, int mouseX, int mouseY, float partial, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Graphics121.current() != null) {
            graphics.fillGradient(0, 0, this.width, this.height, -1072689136, -804253680);
            ci.cancel();
        }
    }

    @Inject(method = "shouldRunNarration()Z", at = @At("HEAD"), cancellable = true)
    private void horizon$noNavigationNarration(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    @Inject(method = "triggerImmediateNarration(Z)V", at = @At("HEAD"), cancellable = true)
    private void horizon$noNarration(boolean onlyNarrateNew, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "scheduleNarration(JZ)V", at = @At("HEAD"), cancellable = true)
    private void horizon$noScheduledNarration(long delay, boolean onlyNarrateNew, CallbackInfo ci) {
        ci.cancel();
    }
}
