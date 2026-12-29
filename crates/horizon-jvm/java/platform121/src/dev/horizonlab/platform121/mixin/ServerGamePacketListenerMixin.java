package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A mirror player's connection moves them by telling Horizon: there is no client to send a position to. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "teleport(DDDFFLjava/util/Set;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$teleport(double x, double y, double z, float yRot, float xRot,
            java.util.Set<net.minecraft.world.entity.RelativeMovement> relative, CallbackInfo ci) {
        // One who sits down is told the seat's place this way: their riding says it.
        if (!player.isPassenger()) dev.horizonlab.platform121.Mirror121.teleported(player, (ServerLevel) player.level(), x, y, z, yRot, xRot, relative);
        ci.cancel();
    }
}
