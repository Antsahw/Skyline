package dev.horizonlab.platform121.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A stand-in of Horizon's mob doesn't die in the mirror: Horizon's mob takes the hit (and dies,
 * drops and is mourned there, the mods hearing it then).
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityStandInMixin {
    @Inject(method = "die", at = @At("HEAD"), cancellable = true)
    private void horizon$standInDies(DamageSource source, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Event121.isStandIn((LivingEntity) (Object) this)) ci.cancel();
    }
}
