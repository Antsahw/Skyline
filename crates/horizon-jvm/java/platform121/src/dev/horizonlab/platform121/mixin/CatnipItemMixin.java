package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.horizonlab.platform121.Screens121;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Catnip's GUI items (Ponder's library, which Create's screens draw with) go to the item
 * renderer directly, past {@code GuiGraphics}: recorded like any other item.
 */
@Pseudo
@Mixin(targets = "net.createmod.catnip.gui.element.GuiGameElement$GuiItemRenderBuilder", remap = false)
public abstract class CatnipItemMixin {
    @Inject(method = "renderItemIntoGUI", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void horizon$item(PoseStack pose, ItemStack stack, boolean lighting, CallbackInfo ci) {
        var graphics = Screens121.drawing();
        if (graphics == null) return;
        // The pose is the graphics' own, already moved to the item's corner.
        graphics.renderItem(stack, 0, 0);
        ci.cancel();
    }
}
