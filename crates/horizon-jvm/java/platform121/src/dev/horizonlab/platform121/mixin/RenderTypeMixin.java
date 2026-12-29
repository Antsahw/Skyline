package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import dev.horizonlab.platform121.World121;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A buffer drawn with a render type while the mods' level drawing runs (World121): kept with the
 * type's texture, before the type sets up GL state (lightmap, targets) this client hasn't got.
 */
@Mixin(RenderType.class)
public abstract class RenderTypeMixin {
    @Inject(method = "draw(Lcom/mojang/blaze3d/vertex/MeshData;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$draw(MeshData buffer, CallbackInfo ci) {
        if (!World121.capturing()) {
            if (dev.horizonlab.platform121.Graphics121.current() == null) return;
            // A screen's or HUD's: recorded as one drawn straight from a BufferBuilder (BufferUploaderMixin).
            World121.shaderTexture((RenderType) (Object) this);
            com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(buffer);
            ci.cancel();
            return;
        }
        try {
            World121.drawn(buffer, (RenderType) (Object) this);
        } finally {
            buffer.close();
            ci.cancel();
        }
    }
}
