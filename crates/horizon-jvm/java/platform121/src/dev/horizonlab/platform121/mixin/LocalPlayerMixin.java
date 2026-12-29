package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Client121;
import dev.horizonlab.platform121.Mirror121;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What the mods' client half says to its player (a status over the hotbar, a line of chat): to that player's game. */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    @Inject(method = "displayClientMessage", at = @At("HEAD"), cancellable = true)
    private void horizon$message(Component text, boolean overlay, CallbackInfo ci) {
        horizon$say(text, overlay, ci);
    }

    @Inject(method = "sendSystemMessage", at = @At("HEAD"), cancellable = true)
    private void horizon$system(Component text, CallbackInfo ci) {
        horizon$say(text, false, ci);
    }

    /** A screen that closes itself its own way (Supplementaries' pulley): AbstractContainerScreen's goes past this. */
    @Inject(method = "closeContainer", at = @At("HEAD"))
    private void horizon$close(CallbackInfo ci) {
        dev.horizonlab.platform121.Screens121.closeAsked();
    }

    private void horizon$say(Component text, boolean overlay, CallbackInfo ci) {
        LocalPlayer player = (LocalPlayer) (Object) this;
        if (Client121.serverFor(player.level()) == null) return;
        Mirror121.fromClient(() -> Mirror121.message(player.getUUID(), text, overlay));
        ci.cancel();
    }
}
