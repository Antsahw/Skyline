package dev.horizonlab.platform120.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.horizonlab.platform120.World120;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A buffer drawn with a render type while the mods' level drawing runs (World120): kept with the type's texture. */
@Mixin(RenderType.class)
public abstract class RenderTypeMixin {
    @Inject(method = "end", at = @At("HEAD"), cancellable = true)
    private void horizon$end(BufferBuilder builder, VertexSorting sorting, CallbackInfo ci) {
        boolean screen = !World120.capturing();
        if (screen && dev.horizonlab.platform120.Graphics120.current() == null) return;
        ci.cancel();
        if (!builder.building()) return;
        if (screen) {
            // A screen's or HUD's: recorded as one drawn straight from a BufferBuilder (BufferUploaderMixin).
            World120.shaderTexture((RenderType) (Object) this);
            com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(builder.end());
            return;
        }
        var buffer = builder.end();
        try {
            World120.drawn(buffer, (RenderType) (Object) this);
        } finally {
            buffer.release();
        }
    }
}
