package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Screens121;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A screen the mods open themselves (config screens, a packet's, a key's) opens for a player. */
@Mixin(Minecraft.class)
public class MinecraftScreenMixin {
    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void horizon$setScreen(Screen screen, CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        Screens121.setFree(screen);
        ci.cancel();
    }
}
