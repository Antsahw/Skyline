package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Density121;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Nodes the copy leaves as they are aren't looked up ({@link Density121}). */
@Mixin(NoiseChunk.class)
public abstract class NoiseChunkMixin {
    @Inject(method = "wrap", at = @At("HEAD"), cancellable = true, require = 0)
    private void horizon$itself(DensityFunction node, CallbackInfoReturnable<DensityFunction> cir) {
        if (Density121.itself(node)) cir.setReturnValue(node);
    }
}
