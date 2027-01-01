package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * No OpenGL in the headless client: every GL call 1.21.1 makes goes through GlStateManager and
 * this runtime has no GL context, so each of its void calls is stopped at the head. A mod's
 * screen sets blending and textures around its drawing; the drawing itself is recorded
 * (GuiGraphicsMixin) and drawn by Horizon with its own state. The list is every void underscore-prefixed method
 * of 1.21.1's GlStateManager, taken from Mojang's names rather than written by hand.
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    @Inject(method = {
            "_disableScissorTest()V",
            "_enableScissorTest()V",
            "_scissorBox(IIII)V",
            "_disableDepthTest()V",
            "_enableDepthTest()V",
            "_depthFunc(I)V",
            "_depthMask(Z)V",
            "_disableBlend()V",
            "_enableBlend()V",
            "_blendFunc(II)V",
            "_blendFuncSeparate(IIII)V",
            "_blendEquation(I)V",
            "_glUseProgram(I)V",
            "_glUniform1(ILjava/nio/IntBuffer;)V",
            "_glUniform1i(II)V",
            "_glUniform1(ILjava/nio/FloatBuffer;)V",
            "_glUniform2(ILjava/nio/IntBuffer;)V",
            "_glUniform2(ILjava/nio/FloatBuffer;)V",
            "_glUniform3(ILjava/nio/IntBuffer;)V",
            "_glUniform3(ILjava/nio/FloatBuffer;)V",
            "_glUniform4(ILjava/nio/IntBuffer;)V",
            "_glUniform4(ILjava/nio/FloatBuffer;)V",
            "_glUniformMatrix2(IZLjava/nio/FloatBuffer;)V",
            "_glUniformMatrix3(IZLjava/nio/FloatBuffer;)V",
            "_glUniformMatrix4(IZLjava/nio/FloatBuffer;)V",
            "_glBindAttribLocation(IILjava/lang/CharSequence;)V",
            "_glBindBuffer(II)V",
            "_glBindVertexArray(I)V",
            "_glBufferData(ILjava/nio/ByteBuffer;I)V",
            "_glBufferData(IJI)V",
            "_glUnmapBuffer(I)V",
            "_glDeleteBuffers(I)V",
            "_glCopyTexSubImage2D(IIIIIIII)V",
            "_glDeleteVertexArrays(I)V",
            "_glBindFramebuffer(II)V",
            "_glBlitFrameBuffer(IIIIIIIIII)V",
            "_glBindRenderbuffer(II)V",
            "_glDeleteRenderbuffers(I)V",
            "_glDeleteFramebuffers(I)V",
            "_glRenderbufferStorage(IIII)V",
            "_glFramebufferRenderbuffer(IIII)V",
            "_glFramebufferTexture2D(IIIII)V",
            "_enableCull()V",
            "_disableCull()V",
            "_polygonMode(II)V",
            "_enablePolygonOffset()V",
            "_disablePolygonOffset()V",
            "_polygonOffset(FF)V",
            "_enableColorLogicOp()V",
            "_disableColorLogicOp()V",
            "_logicOp(I)V",
            "_activeTexture(I)V",
            "_texParameter(IIF)V",
            "_texParameter(III)V",
            "_genTextures([I)V",
            "_deleteTexture(I)V",
            "_deleteTextures([I)V",
            "_bindTexture(I)V",
            "_texImage2D(IIIIIIIILjava/nio/IntBuffer;)V",
            "_texSubImage2D(IIIIIIIIJ)V",
            "_getTexImage(IIIIJ)V",
            "_viewport(IIII)V",
            "_colorMask(ZZZZ)V",
            "_stencilFunc(III)V",
            "_stencilMask(I)V",
            "_stencilOp(III)V",
            "_clearDepth(D)V",
            "_clearColor(FFFF)V",
            "_clearStencil(I)V",
            "_clear(IZ)V",
            "_glDrawPixels(IIIIJ)V",
            "_vertexAttribPointer(IIIZIJ)V",
            "_vertexAttribIPointer(IIIIJ)V",
            "_enableVertexAttribArray(I)V",
            "_disableVertexAttribArray(I)V",
            "_drawElements(IIIJ)V",
            "_pixelStore(II)V",
            "_readPixels(IIIIIILjava/nio/ByteBuffer;)V",
            "_readPixels(IIIIIIJ)V"
    }, at = @At("HEAD"), cancellable = true)
    private static void horizon$noGl(CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        ci.cancel();
    }

    /** A framebuffer of a mod's own is "complete" (GL_FRAMEBUFFER_COMPLETE): vanilla throws otherwise, and nothing is drawn into it. */
    @Inject(method = "glCheckFramebufferStatus(I)I", at = @At("HEAD"), cancellable = true, require = 0)
    private static void horizon$complete(int target, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Integer> cir) {
        if (dev.horizonlab.platform121.Loader121.headless()) cir.setReturnValue(0x8CD5);
    }
}
