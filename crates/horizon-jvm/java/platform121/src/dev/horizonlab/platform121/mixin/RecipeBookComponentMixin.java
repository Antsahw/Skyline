package dev.horizonlab.platform121.mixin;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The recipe book beside a machine's or a crafting screen: it needs the client's player, its
 * recipe book and level, none of which this runtime has, and Horizon shows none of it yet. It is
 * closed and inert, so a screen that holds one (the furnaces', the crafting table's, a cooking
 * pot's) lays out as vanilla does with the book shut.
 */
@Mixin(RecipeBookComponent.class)
public abstract class RecipeBookComponentMixin {
    @Inject(method = "init(IILnet/minecraft/client/Minecraft;ZLnet/minecraft/world/inventory/RecipeBookMenu;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$init(int width, int height, net.minecraft.client.Minecraft minecraft,
            boolean widthTooNarrow, net.minecraft.world.inventory.RecipeBookMenu<?, ?> menu, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "initVisuals()V", at = @At("HEAD"), cancellable = true)
    private void horizon$initVisuals(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "tick()V", at = @At("HEAD"), cancellable = true)
    private void horizon$tick(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("HEAD"), cancellable = true)
    private void horizon$render(GuiGraphics graphics, int x, int y, float partial, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;IIII)V", at = @At("HEAD"), cancellable = true)
    private void horizon$tooltip(GuiGraphics graphics, int a, int b, int c, int d, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "renderGhostRecipe(Lnet/minecraft/client/gui/GuiGraphics;IIZF)V", at = @At("HEAD"), cancellable = true)
    private void horizon$ghost(GuiGraphics graphics, int x, int y, boolean b, float partial, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "slotClicked(Lnet/minecraft/world/inventory/Slot;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$slotClicked(net.minecraft.world.inventory.Slot slot, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "recipesUpdated()V", at = @At("HEAD"), cancellable = true)
    private void horizon$recipesUpdated(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "isVisible()Z", at = @At("HEAD"), cancellable = true)
    private void horizon$closed(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    @Inject(method = "updateScreenPosition(II)I", at = @At("HEAD"), cancellable = true)
    private void horizon$position(int width, int imageWidth, CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue((width - imageWidth) / 2);
    }

    @Inject(method = "hasClickedOutside(DDIIIII)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$outside(double x, double y, int a, int b, int c, int d, int e, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(true);
    }

    @Inject(method = "mouseClicked(DDI)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$click(double x, double y, int button, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    @Inject(method = "keyPressed(III)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$key(int key, int scancode, int mods, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    @Inject(method = "keyReleased(III)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$keyUp(int key, int scancode, int mods, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    @Inject(method = "charTyped(CI)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$char(char c, int mods, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    @Inject(method = "isMouseOver(DD)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$over(double x, double y, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }
}
