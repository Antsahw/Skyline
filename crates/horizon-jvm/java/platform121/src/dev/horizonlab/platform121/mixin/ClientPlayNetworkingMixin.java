package dev.horizonlab.platform121.mixin;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The headless client has no connection: what a mod's client half sends goes to Horizon's server half. */
@Mixin(value = ClientPlayNetworking.class, remap = false)
public abstract class ClientPlayNetworkingMixin {
    @Inject(method = "send(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;)V",
            at = @At("HEAD"), cancellable = true)
    private static void horizon$send(CustomPacketPayload payload, CallbackInfo ci) {
        dev.horizonlab.platform121.Mirror121.clientSend(payload);
        ci.cancel();
    }

    @Inject(method = "canSend(Lnet/minecraft/resources/ResourceLocation;)Z", at = @At("HEAD"), cancellable = true)
    private static void horizon$canSend(ResourceLocation id, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl.PLAY_C2S.get(id) != null);
    }

    @Inject(method = "registerReceiver", at = @At("HEAD"), cancellable = true)
    private static void horizon$own(net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?> type, net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.PlayPayloadHandler<?> handler, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.FabricPackets121.ownOfClient(type.id(), handler));
    }

    @Inject(method = "unregisterReceiver", at = @At("HEAD"), cancellable = true)
    private static void horizon$disown(ResourceLocation id, CallbackInfoReturnable<net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.PlayPayloadHandler<?>> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.FabricPackets121.disownOfClient(id));
    }
}
