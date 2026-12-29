package dev.horizonlab.platform120.mixin;

import dev.horizonlab.platform120.Mirror120;
import dev.horizonlab.platform120.Screens120;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What the mods' client half says to its player over the hotbar (Create's "Click again to confirm"): to that player's game. */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    @Inject(method = "displayClientMessage", at = @At("HEAD"), cancellable = true)
    private void horizon$message(Component text, boolean overlay, CallbackInfo ci) {
        var player = Screens120.speaking();
        if (player == null) return;
        Mirror120.message(player, text, overlay);
        ci.cancel();
    }
}
