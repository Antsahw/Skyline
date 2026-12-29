package dev.horizonlab.platform120.mixin;

import net.minecraft.server.dedicated.DedicatedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The mirror's server is of a dedicated one's class, but the client half runs beside it, as in a single-player game: mods
 * that ask do there what they'd do twice otherwise (Jade loads its plugins as the client starts, or as such a server does).
 */
@Mixin(DedicatedServer.class)
public abstract class DedicatedServerMixin {
    @Inject(method = "isDedicatedServer", at = @At("HEAD"), cancellable = true)
    private void horizon$besideItsClient(CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }
}
