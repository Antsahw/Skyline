package dev.horizonlab.platform120.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Forge's own way to open a menu with more data (NetworkHooks.openScreen): its title goes in the
 * packet to the client, which is not sent, and is kept here as ServerPlayer.openMenu's is.
 */
@Mixin(value = net.minecraftforge.network.NetworkHooks.class, remap = false)
public abstract class NetworkHooksMixin {
    @Inject(method = "openScreen(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/MenuProvider;Ljava/util/function/Consumer;)V",
            at = @At("RETURN"))
    private static void horizon$opened(ServerPlayer player, MenuProvider provider,
            java.util.function.Consumer<net.minecraft.network.FriendlyByteBuf> more, CallbackInfo ci) {
        if (player.containerMenu != player.inventoryMenu) dev.horizonlab.platform120.Screens120.opened(player, provider.getDisplayName());
    }

    /** Before it is made: the screen may be asked for while it opens. */
    @Inject(method = "openScreen(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/MenuProvider;Ljava/util/function/Consumer;)V",
            at = @At("HEAD"))
    private static void horizon$opening(ServerPlayer player, MenuProvider provider,
            java.util.function.Consumer<net.minecraft.network.FriendlyByteBuf> more, CallbackInfo ci) {
        dev.horizonlab.platform120.ClientMenus120.opening(player, provider, more);
    }

    /** What the other side said at login: here both are this same game, with the same mods and channels (JEI asks for its own). */
    @Inject(method = "getConnectionData(Lnet/minecraft/network/Connection;)Lnet/minecraftforge/network/ConnectionData;", at = @At("RETURN"), cancellable = true)
    private static void horizon$bothSides(net.minecraft.network.Connection connection,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraftforge.network.ConnectionData> cir) {
        if (cir.getReturnValue() == null && dev.horizonlab.platform120.Loader120.headless()) {
            cir.setReturnValue(dev.horizonlab.platform120.ForgeLoader120.ownConnectionData());
        }
    }
}
