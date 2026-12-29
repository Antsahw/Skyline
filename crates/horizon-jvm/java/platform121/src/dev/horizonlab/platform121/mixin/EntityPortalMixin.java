package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A mirror level has no portals to come out of: a mob in one failed at every tick, and hung there. */
@Mixin(Entity.class)
public abstract class EntityPortalMixin {
    @Inject(method = "handlePortal", at = @At("HEAD"), cancellable = true)
    private void horizon$noPortals(CallbackInfo ci) {
        if (((Entity) (Object) this).level() instanceof ServerLevel) ci.cancel();
    }
}
