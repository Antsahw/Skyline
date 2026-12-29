package dev.horizonlab.platform120.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A mod asking for a piece of the world to be drawn again: Horizon draws it, and this one has no pieces. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow private ViewArea viewArea;

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("HEAD"), cancellable = true)
    private void horizon$noPieces(int x, int y, int z, boolean now, CallbackInfo ci) {
        if (viewArea == null) ci.cancel();
    }
}
