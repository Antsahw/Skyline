package dev.horizonlab.platform120.mixin;

import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A mirror player's packet listener swallows what is sent to it. Horizon owns the real players
 * and tells them about the world itself; a mod sending its own packet here has nobody to send
 * it to, and the listener has no connection behind it, so vanilla's send would throw.
 *
 * <p>A mod's own payload goes to its client half, in this same runtime (Packets120): the
 * headless client's receiver for that channel runs, standing in for this player.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {
    @org.spongepowered.asm.mixin.Shadow
    public net.minecraft.server.level.ServerPlayer player;

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$send(Packet<?> packet, CallbackInfo ci) {
        dev.horizonlab.platform120.Screens120.toClient(this.player, packet);
        ci.cancel();
    }

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$sendWithListener(Packet<?> packet,
            net.minecraft.network.PacketSendListener listener, CallbackInfo ci) {
        dev.horizonlab.platform120.Screens120.toClient(this.player, packet);
        ci.cancel();
    }

    /**
     * A mirror player's connection is open as long as they play: it has no channel of its own
     * (packets are handed over in-process), so vanilla's check (the channel is open) said no.
     * LibNetworkStack keeps no connection for a player whose handler says no, and GraphLib then
     * failed to tell the players of every graph merge: Wired Redstone's wires never linked.
     */
    /**
     * The player moved by the server (a waystone's teleport, a mod's /home): Horizon moves its
     * player there (Mirror120.teleported). A mirror player has no client to send the position.
     */
    @Inject(method = "teleport(DDDFFLjava/util/Set;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$teleport(double x, double y, double z, float yRot, float xRot,
            java.util.Set<net.minecraft.world.entity.RelativeMovement> relative, CallbackInfo ci) {
        // One who sits down is told the seat's place this way: their riding says it.
        if (!this.player.isPassenger()) dev.horizonlab.platform120.Mirror120.teleported(this.player, (net.minecraft.server.level.ServerLevel) this.player.level(),
                x, y, z, yRot, xRot, relative);
        ci.cancel();
    }

    @Inject(method = "isAcceptingMessages", at = @At("HEAD"), cancellable = true)
    private void horizon$accepting(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(true);
    }
}
