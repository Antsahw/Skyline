package dev.horizonlab.platform121.mixin;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What Horizon's players' games take: what the mods' client half here listens to. Their stand-ins have no connection to ask. */
@Mixin(value = ServerPlayNetworking.class, remap = false)
public abstract class ServerPlayNetworkingMixin {
    @Inject(method = "canSend(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;Lnet/minecraft/resources/ResourceLocation;)Z",
            at = @At("HEAD"), cancellable = true)
    private static void horizon$canSend(ServerGamePacketListenerImpl handler, ResourceLocation id, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl.PLAY_S2C.get(id) != null);
    }

    @Inject(method = "registerReceiver", at = @At("HEAD"), cancellable = true)
    private static void horizon$own(ServerGamePacketListenerImpl connection, net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?> type, ServerPlayNetworking.PlayPayloadHandler<?> handler, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.FabricPackets121.own(connection, type.id(), handler));
    }

    @Inject(method = "unregisterReceiver", at = @At("HEAD"), cancellable = true)
    private static void horizon$disown(ServerGamePacketListenerImpl connection, ResourceLocation id, CallbackInfoReturnable<ServerPlayNetworking.PlayPayloadHandler<?>> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.FabricPackets121.disown(connection, id));
    }
}
