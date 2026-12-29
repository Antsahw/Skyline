package dev.horizonlab.platform121.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A mod lets go of a key in its client tick (a remote control takes the movement keys): Keys121.letGo. */
@Mixin(KeyMapping.class)
public abstract class KeyMappingMixin {
    @Inject(method = "setDown(Z)V", at = @At("HEAD"))
    private void horizon$setDown(boolean down, CallbackInfo ci) {
        dev.horizonlab.platform121.LetGo121.set((KeyMapping) (Object) this, down);
    }
}
