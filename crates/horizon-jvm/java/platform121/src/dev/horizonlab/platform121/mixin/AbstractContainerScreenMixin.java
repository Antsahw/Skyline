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

    /**
     * The stack on the cursor: what it draws is marked, so the player's game draws it at its own
     * cursor every frame rather than where the mouse was when the server drew the frame.
     */
    @Inject(method = "renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V",
            at = @At("HEAD"), require = 0)
    private void horizon$carriedStart(net.minecraft.client.gui.GuiGraphics graphics,
            net.minecraft.world.item.ItemStack stack, int x, int y, String text, CallbackInfo ci) {
        dev.horizonlab.platform121.Graphics121.carried(true);
    }

    @Inject(method = "renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V",
            at = @At("RETURN"), require = 0)
    private void horizon$carriedEnd(net.minecraft.client.gui.GuiGraphics graphics,
            net.minecraft.world.item.ItemStack stack, int x, int y, String text, CallbackInfo ci) {
        dev.horizonlab.platform121.Graphics121.carried(false);
    }

    @Inject(method = "slotClicked(Lnet/minecraft/world/inventory/Slot;IILnet/minecraft/world/inventory/ClickType;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$click(Slot slot, int slotId, int button, ClickType type, CallbackInfo ci) {
        var player = dev.horizonlab.platform121.Screens121.acting();
        if (player != null) {
            long before = dev.horizonlab.platform121.Screens121.layout(this.menu);
            dev.horizonlab.platform121.ClientMenus121.server(player, this.menu).clicked(slot != null ? slot.index : slotId, button, type, player);
            // The menu laid its slots out anew (a backpack given its tanks): one menu serves both halves here, so the client's
            // own hearing of it never comes, and the screen is made for it again as on a new size.
            if (dev.horizonlab.platform121.Screens121.layout(this.menu) != before) {
                var screen = (net.minecraft.client.gui.screens.Screen) (Object) this;
                screen.resize(net.minecraft.client.Minecraft.getInstance(), screen.width, screen.height);
            }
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
