package dev.horizonlab.platform121.mixin;

import java.util.Collection;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Who tracks an entity of a mirror level: nobody here (Horizon's players see what Horizon sends). */
@Mixin(value = PlayerLookup.class, remap = false)
public abstract class PlayerLookupMixin {
    @Inject(method = "tracking(Lnet/minecraft/world/entity/Entity;)Ljava/util/Collection;", at = @At("HEAD"), cancellable = true)
    private static void horizon$tracking(Entity entity, CallbackInfoReturnable<Collection<ServerPlayer>> cir) {
        if (entity.level() instanceof net.minecraft.server.level.ServerLevel level
                && dev.horizonlab.platform121.Mirror121.isMirror(level)) {
            cir.setReturnValue(java.util.List.of());
        }
    }
}
