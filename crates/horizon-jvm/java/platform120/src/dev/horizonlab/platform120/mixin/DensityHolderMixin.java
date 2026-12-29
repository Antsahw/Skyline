package dev.horizonlab.platform120.mixin;

import dev.horizonlab.platform120.Density120;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A noise used in many places is copied once ({@link Density120}). */
@Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder")
public abstract class DensityHolderMixin {
    @Shadow @Final private Holder<DensityFunction> function;

    @Inject(method = "mapAll", at = @At("HEAD"), cancellable = true, require = 0)
    private void horizon$again(DensityFunction.Visitor visitor, CallbackInfoReturnable<DensityFunction> cir) {
        var copies = Density120.copies(visitor);
        var copy = copies == null ? null : copies.get(function.value());
        if (copy != null) cir.setReturnValue(copy);
    }

    @Inject(method = "mapAll", at = @At("RETURN"), require = 0)
    private void horizon$copied(DensityFunction.Visitor visitor, CallbackInfoReturnable<DensityFunction> cir) {
        var copies = Density120.copies(visitor);
        if (copies != null) copies.put(function.value(), cir.getReturnValue());
    }
}
