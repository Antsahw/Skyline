package dev.horizonlab.platform121.mixin;

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The stand-in client's connection leads nowhere: vanilla's own packets (a container closed, a slot chosen) tell the server
 * what Horizon does itself. The mods' payloads don't come this way.
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientCommonPacketListenerMixin {
    @Shadow
    @Final
    protected Connection connection;

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$nowhere(Packet<?> packet, CallbackInfo ci) {
        if (connection instanceof dev.horizonlab.platform121.Line121
                && packet instanceof net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket custom) {
            dev.horizonlab.platform121.Mirror121.clientSend(custom.payload());
            ci.cancel();
            return;
        }
        if (connection != null && !(connection instanceof dev.horizonlab.platform121.Line121)) return;
        String kind = String.valueOf(packet.type().id());
        boolean mods = packet instanceof net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
        if (packet instanceof net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket its) kind = String.valueOf(its.payload().type().id());
        dev.horizonlab.platform121.Dropped121.note(mods ? dev.horizonlab.platform121.Dropped121.Kind.LOST : dev.horizonlab.platform121.Dropped121.Kind.EXPECTED,
                "packet to the server " + kind, mods ? "sent through the client's connection, which has none" : "vanilla's own");
        ci.cancel();
    }
}
