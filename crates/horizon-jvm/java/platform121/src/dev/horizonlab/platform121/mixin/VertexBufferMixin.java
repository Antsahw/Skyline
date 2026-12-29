package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A buffer kept on the graphics card, with none here (VertexBuffers121). */
@Mixin(VertexBuffer.class)
public abstract class VertexBufferMixin {
    @Inject(method = "upload(Lcom/mojang/blaze3d/vertex/MeshData;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$upload(com.mojang.blaze3d.vertex.MeshData mesh, CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        dev.horizonlab.platform121.VertexBuffers121.upload((VertexBuffer) (Object) this, mesh);
        ci.cancel();
    }

    @Inject(method = "drawWithShader(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lnet/minecraft/client/renderer/ShaderInstance;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$draw(org.joml.Matrix4f view, org.joml.Matrix4f projection, net.minecraft.client.renderer.ShaderInstance shader,
            CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        dev.horizonlab.platform121.VertexBuffers121.draw((VertexBuffer) (Object) this, view);
        ci.cancel();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void horizon$closed(CallbackInfo ci) {
        dev.horizonlab.platform121.VertexBuffers121.closed((VertexBuffer) (Object) this);
    }
}
