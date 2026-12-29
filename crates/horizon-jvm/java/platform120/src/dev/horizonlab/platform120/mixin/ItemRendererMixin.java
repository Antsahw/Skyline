package dev.horizonlab.platform120.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * An item a screen draws straight with the item renderer, as GuiGraphics.renderItem does inside (REI's lists): recorded as
 * the item it is, for Horizon to draw. Into the client's own buffers only: a mod that keeps what is drawn for later
 * (EMI's batches) gets its vertices.
 */
@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
    @Inject(method = "render(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;ZLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraft/client/resources/model/BakedModel;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$inScreen(ItemStack stack, ItemDisplayContext context, boolean left, PoseStack pose, MultiBufferSource buffers,
            int light, int overlay, BakedModel model, CallbackInfo ci) {
        var to = dev.horizonlab.platform120.Graphics120.current();
        if (to == null || context != ItemDisplayContext.GUI || buffers.getClass() != MultiBufferSource.BufferSource.class
                || dev.horizonlab.platform120.World120.capturing()) return;
        var at = pose.last().pose();
        // As large as an item of a slot, upright: another is a drawing of its own.
        if (Math.abs(at.m00() - 16f) > 3f || Math.abs(at.m11() + 16f) > 3f || Math.abs(at.m01()) > 0.01f) return;
        to.item(stack, Math.round(at.m30() - 8f), Math.round(at.m31() - 8f));
        ci.cancel();
    }
}
