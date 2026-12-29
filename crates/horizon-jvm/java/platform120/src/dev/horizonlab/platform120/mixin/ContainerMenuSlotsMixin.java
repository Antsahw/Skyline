package dev.horizonlab.platform120.mixin;

import net.minecraft.core.NonNullList;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * One menu serves both halves here, so it has the slots a screen puts into its client's copy alone (AE2's list of a
 * network), which vanilla's lists of what each slot last held know nothing of: they get a place there.
 */
@Mixin(AbstractContainerMenu.class)
public abstract class ContainerMenuSlotsMixin {
    @Shadow
    @Final
    public NonNullList<Slot> slots;
    @Shadow
    @Final
    private NonNullList<ItemStack> lastSlots;
    @Shadow
    @Final
    private NonNullList<ItemStack> remoteSlots;

    @Inject(method = {"broadcastChanges", "broadcastFullState", "sendAllDataToRemote"}, at = @At("HEAD"))
    private void horizon$places(CallbackInfo ci) {
        while (lastSlots.size() < slots.size()) lastSlots.add(ItemStack.EMPTY);
        while (remoteSlots.size() < slots.size()) remoteSlots.add(ItemStack.EMPTY);
    }
}
