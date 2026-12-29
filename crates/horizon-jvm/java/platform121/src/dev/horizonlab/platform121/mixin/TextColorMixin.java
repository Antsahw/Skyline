package dev.horizonlab.platform121.mixin;

import net.minecraft.network.chat.TextColor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A colour given with an alpha (Patchouli's pages) is drawn without it, and written so: eight digits are read by no one. */
@Mixin(TextColor.class)
public abstract class TextColorMixin {
    @Shadow @Final private int value;

    @Inject(method = "formatValue", at = @At("HEAD"), cancellable = true)
    private void horizon$sixDigits(CallbackInfoReturnable<String> cir) {
        if ((value & 0xFF000000) != 0) cir.setReturnValue(String.format(java.util.Locale.ROOT, "#%06X", value & 0xFFFFFF));
    }
}
