package dev.horizonlab.platform120.mixin;

import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Create's value screen moves the mouse onto the current value: there is no window to move it in. */
@Pseudo
@Mixin(targets = "com.simibubi.create.foundation.blockEntity.behaviour.ValueSettingsScreen", remap = false)
public class CreateCursorMixin {
    @Inject(method = "setCursor", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void horizon$noCursor(Vec2 to, CallbackInfo ci) {
        ci.cancel();
    }
}
