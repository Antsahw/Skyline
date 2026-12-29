package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Graphics121;
import dev.horizonlab.platform121.World121;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Text a mod's screen or HUD draws with the font itself, past {@code GuiGraphics.drawString}
 * (tooltip components, Create's goggles panel): recorded where its matrix puts it.
 */
@Mixin(Font.class)
public abstract class FontMixin {
    private static Graphics121 horizon$to() {
        return World121.capturing() ? null : Graphics121.current();
    }

    @Inject(method = "drawInBatch(Ljava/lang/String;FFIZLorg/joml/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;"
            + "Lnet/minecraft/client/gui/Font$DisplayMode;IIZ)I", at = @At("HEAD"), cancellable = true)
    private void horizon$string(String text, float x, float y, int color, boolean shadow, Matrix4f pose,
            MultiBufferSource buffers, Font.DisplayMode mode, int background, int light, boolean bidi,
            CallbackInfoReturnable<Integer> cir) {
        Graphics121 to = horizon$to();
        if (to == null) return;
        int[] a = to.placed(pose, x, y);
        to.text(text, a[0], a[1], color, shadow);
        cir.setReturnValue((int) x + ((Font) (Object) this).width(text));
    }

    @Inject(method = "drawInBatch(Lnet/minecraft/network/chat/Component;FFIZLorg/joml/Matrix4f;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/client/gui/Font$DisplayMode;II)I",
            at = @At("HEAD"), cancellable = true)
    private void horizon$component(Component text, float x, float y, int color, boolean shadow, Matrix4f pose,
            MultiBufferSource buffers, Font.DisplayMode mode, int background, int light, CallbackInfoReturnable<Integer> cir) {
        Graphics121 to = horizon$to();
        if (to == null) return;
        int[] a = to.placed(pose, x, y);
        to.text(text, a[0], a[1], color, shadow);
        cir.setReturnValue((int) x + ((Font) (Object) this).width(text));
    }

    @Inject(method = "drawInBatch(Lnet/minecraft/util/FormattedCharSequence;FFIZLorg/joml/Matrix4f;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/client/gui/Font$DisplayMode;II)I",
            at = @At("HEAD"), cancellable = true)
    private void horizon$shaped(FormattedCharSequence text, float x, float y, int color, boolean shadow, Matrix4f pose,
            MultiBufferSource buffers, Font.DisplayMode mode, int background, int light, CallbackInfoReturnable<Integer> cir) {
        Graphics121 to = horizon$to();
        if (to == null) return;
        int[] a = to.placed(pose, x, y);
        to.text(text, a[0], a[1], color, shadow);
        cir.setReturnValue((int) x + ((Font) (Object) this).width(text));
    }
}
