package dev.horizonlab.platform121.mixin;

import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A mirror player's packet listener has no connection: what a mod sends "the player" is swallowed
 * here (Horizon's player is the real one, and has its own connection).
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ServerCommonPacketListenerMixin {
    @Shadow
    @Final
    protected Connection connection;

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$send(Packet<?> packet, CallbackInfo ci) {
        if (connection == null || connection instanceof dev.horizonlab.platform121.Line121) {
            horizon$taken(packet);
            ci.cancel();
        }
    }

    private void horizon$taken(Packet<?> packet) {
        if ((Object) this instanceof net.minecraft.server.network.ServerGamePacketListenerImpl game && game.player != null) {
            dev.horizonlab.platform121.Mirror121.sentToPlayer(game.player, packet);
        }
    }

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$sendListening(Packet<?> packet, PacketSendListener listener, CallbackInfo ci) {
        if (connection == null || connection instanceof dev.horizonlab.platform121.Line121) {
            horizon$taken(packet);
            ci.cancel();
        }
    }
}
