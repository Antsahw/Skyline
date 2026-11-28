package dev.horizonlab.platform121.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A container screen in the headless client, where its menu is the server's own. A click on a
 * slot is run on that menu for the player whose input it is (a client would send a packet for
 * the server to run the same method); closing is the player's input saying it closes.
 */
@Mixin(AbstractContainerScreen.class)
public abstract class AbstractContainerScreenMixin {
    @Shadow
    @Final
    protected AbstractContainerMenu menu;
    @Shadow
    protected Slot hoveredSlot;

    @Shadow
    protected abstract java.util.List<net.minecraft.network.chat.Component> getTooltipFromContainerItem(
            net.minecraft.world.item.ItemStack stack);

    @Inject(method = "slotClicked(Lnet/minecraft/world/inventory/Slot;IILnet/minecraft/world/inventory/ClickType;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$click(Slot slot, int slotId, int button, ClickType type, CallbackInfo ci) {
        var player = dev.horizonlab.platform121.Screens121.acting();
        if (player != null) {
            this.menu.clicked(slot != null ? slot.index : slotId, button, type, player);
        }
        ci.cancel();
    }

    /**
     * The hovered slot's tooltip as vanilla makes it, except that a mod whose tooltip code fails
     * here (it reads the client's player, which there is none of) gets the item's name alone
     * rather than taking the frame down.
     */
    @Inject(method = "renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;II)V", at = @At("HEAD"), cancellable = true)
    private void horizon$tooltip(net.minecraft.client.gui.GuiGraphics graphics, int x, int y, CallbackInfo ci) {
        ci.cancel();
        var to = dev.horizonlab.platform121.Graphics121.current();
        if (to == null || this.hoveredSlot == null || !this.hoveredSlot.hasItem() || !this.menu.getCarried().isEmpty()) {
            return;
        }
        var stack = this.hoveredSlot.getItem();
        java.util.List<net.minecraft.network.chat.Component> lines;
        try {
            lines = this.getTooltipFromContainerItem(stack);
        } catch (RuntimeException | LinkageError e) {
            lines = java.util.List.of(stack.getHoverName());
        }
        to.tooltip(lines);
    }

    @Inject(method = "onClose()V", at = @At("HEAD"), cancellable = true)
    private void horizon$close(CallbackInfo ci) {
        dev.horizonlab.platform121.Screens121.closeAsked();
        ci.cancel();
    }
}
