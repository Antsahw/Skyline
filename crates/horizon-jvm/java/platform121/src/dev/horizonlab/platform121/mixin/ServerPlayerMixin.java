package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A mirror player: Horizon places it (no spawn search on a server's settings). */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    @Inject(method = "adjustSpawnLocation", at = @At("HEAD"), cancellable = true)
    private void horizon$noSpawnSearch(ServerLevel level, net.minecraft.core.BlockPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.core.BlockPos> cir) {
        cir.setReturnValue(pos);
    }

    /** The title of the menu a player is given: what the menu's provider calls it, kept for Horizon's screen. */
    @Inject(method = "openMenu", at = @At("HEAD"))
    private void horizon$title(net.minecraft.world.MenuProvider provider,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.OptionalInt> cir) {
        if (provider != null) {
            dev.horizonlab.platform121.Mirror121.menuTitle((ServerPlayer) (Object) this, provider.getDisplayName());
        }
    }
}
