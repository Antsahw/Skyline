package dev.horizonlab.platform120.mixin;

import dev.horizonlab.platform120.Density120;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Nodes the copy leaves as they are aren't looked up ({@link Density120}). */
@Mixin(NoiseChunk.class)
public abstract class NoiseChunkMixin {
    @Inject(method = "wrap", at = @At("HEAD"), cancellable = true, require = 0)
    private void horizon$itself(DensityFunction node, CallbackInfoReturnable<DensityFunction> cir) {
        if (Density120.itself(node)) cir.setReturnValue(node);
    }
}
