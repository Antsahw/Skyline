package dev.horizonlab.platform121.mixin;

import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A block entity said it changed (its own setChanged, as it says so for its chunk to be saved): the mirror's call
 * end saves only those to compare with Horizon's copy (Mirror121.finish; docs/bridge-performance.md S9), not every
 * block entity it holds after every call.
 */
@Mixin(BlockEntity.class)
public abstract class BlockEntityChangedMixin {
    @Inject(method = "setChanged()V", at = @At("HEAD"))
    private void horizon$changed(CallbackInfo ci) {
        dev.horizonlab.platform121.Mirror121.changed((BlockEntity) (Object) this);
    }
}
