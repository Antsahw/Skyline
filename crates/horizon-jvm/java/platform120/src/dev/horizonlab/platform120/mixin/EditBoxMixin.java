package dev.horizonlab.platform120.mixin;

import net.minecraft.client.gui.components.EditBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Which text box has the keyboard (Overlay120.typing). */
@Mixin(EditBox.class)
public abstract class EditBoxMixin {
    @Inject(method = "setFocused(Z)V", at = @At("HEAD"))
    private void horizon$focused(boolean on, CallbackInfo ci) {
        dev.horizonlab.platform120.Overlay120.focused((EditBox) (Object) this, on);
    }
}
