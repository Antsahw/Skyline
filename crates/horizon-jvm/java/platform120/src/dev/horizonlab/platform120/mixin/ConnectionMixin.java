package dev.horizonlab.platform120.mixin;

import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * What the headless client sends through its connection (Screens120.clientConnection) goes to
 * the server half in this same runtime, as what it sends through its packet listener does
 * (ClientPacketListenerMixin): there is no server at the other end.
 */
@Mixin(Connection.class)
public abstract class ConnectionMixin {
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$send(Packet<?> packet, PacketSendListener listener, CallbackInfo ci) {
        // What the server sends one player's connection itself, not their listener (Forge's PacketDistributor.PLAYER).
        var player = dev.horizonlab.platform120.Mirror120.playerOf((Connection) (Object) this);
        if (player != null) {
            dev.horizonlab.platform120.Screens120.toClient(player, packet);
            ci.cancel();
            return;
        }
        if ((Object) this != dev.horizonlab.platform120.Screens120.clientConnectionIfMade()) {
            dev.horizonlab.platform120.Dropped120.note(dev.horizonlab.platform120.Dropped120.Kind.LOST, "packet " + packet.getClass().getSimpleName(), "sent through a connection that is nobody's");
            return;
        }
        dev.horizonlab.platform120.Loader120.get().fromClient(packet);
        ci.cancel();
    }

    /**
     * Both halves are in this one game, as in single player: what a mod syncs only to another game
     * (Forge's order of tool tiers, which the client half answered by syncing it again) it leaves out.
     */
    @Inject(method = "isMemoryConnection", at = @At("HEAD"), cancellable = true)
    private void horizon$memory(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        var self = (Connection) (Object) this;
        if (self == dev.horizonlab.platform120.Screens120.clientConnectionIfMade()
                || dev.horizonlab.platform120.Mirror120.playerOf(self) != null) cir.setReturnValue(true);
    }
}
