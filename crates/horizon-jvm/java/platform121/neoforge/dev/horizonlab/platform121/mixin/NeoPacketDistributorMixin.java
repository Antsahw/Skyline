package dev.horizonlab.platform121.mixin;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.PacketDistributor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The headless client has no connection: what a mod's client half sends to the server
 * (`PacketDistributor.sendToServer`, a backpack's Equip button) goes to Horizon's server half.
 */
@Mixin(value = PacketDistributor.class, remap = false)
public abstract class NeoPacketDistributorMixin {
    @Inject(method = "sendToServer", at = @At("HEAD"), cancellable = true)
    private static void horizon$sendToServer(CustomPacketPayload payload, CustomPacketPayload[] payloads, CallbackInfo ci) {
        dev.horizonlab.platform121.Loader121.get().clientSend(payload);
        for (CustomPacketPayload more : payloads) dev.horizonlab.platform121.Loader121.get().clientSend(more);
        ci.cancel();
    }
}
