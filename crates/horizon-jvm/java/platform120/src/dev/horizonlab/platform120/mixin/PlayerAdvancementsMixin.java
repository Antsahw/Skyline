package dev.horizonlab.platform120.mixin;

import net.minecraft.advancements.Advancement;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A mirror player's advancements (PlayerListMixin) can be read, and say none is done; one a mod
 * awards itself goes no further: Horizon keeps the player's real ones.
 */
@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementsMixin {
    @Shadow
    private PlayerList playerList;

    @Inject(method = "award", at = @At("HEAD"), cancellable = true)
    private void horizon$award(Advancement advancement, String criterion, CallbackInfoReturnable<Boolean> cir) {
        if (playerList == null) cir.setReturnValue(false);
    }
}
