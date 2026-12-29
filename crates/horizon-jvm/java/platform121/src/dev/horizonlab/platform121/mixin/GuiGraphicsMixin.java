package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Graphics121;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A mod's screen drawn into {@link Graphics121} instead of onto a GPU this runtime does not
 * have. Each call is recorded and cancelled.
 *
 * <p>The targets are the methods the others funnel into, so an overload is caught once rather
 * than six times: {@code fill} and {@code fillGradient} end at the ones taking a RenderType,
 * every {@code blit} ends at {@code innerBlit}, and every {@code renderItem} at the one taking
 * a living entity and a level. Text is the exception -- its three forms reach the font by three
 * routes -- so all three are taken, the styled one first, which stops it reaching the shaped
 * one and being recorded twice.
 *
 * <p>Nothing happens unless a screen is being recorded: with no recorder these are not a
 * mod's drawing but vanilla's own, and there is nothing to take.
 */
@Mixin(GuiGraphics.class)
public abstract class GuiGraphicsMixin {
    /**
     * Where (x, y) lands under the pose the screen drew it with: a container screen
     * translates to its own corner before drawing its slots and labels, so the coordinates a
     * call is given are not where it goes. Rotation and shear are left out -- screens use
     * translation and scale.
     */
    private int[] horizon$at(float x, float y) {
        GuiGraphics self = (GuiGraphics) (Object) this;
        if (self.pose() == null) {
            return new int[] {Math.round(x), Math.round(y)};
        }
        org.joml.Matrix4f m = self.pose().last().pose();
        return new int[] {
                Math.round(m.m00() * x + m.m10() * y + m.m30()),
                Math.round(m.m01() * x + m.m11() * y + m.m31())};
    }
    /**
     * A flush draws the batched vertices on the GPU. A recorder has no buffers and nothing
     * batched: what it drew is already recorded (Immersive Aircraft's HUD flushes mid-frame).
     */
    @Inject(method = "flush()V", at = @At("HEAD"), cancellable = true)
    private void horizon$flush(CallbackInfo ci) {
        if (Graphics121.current() != null) {
            Graphics121.empty();
            ci.cancel();
        }
    }

    @Inject(method = "fill(Lnet/minecraft/client/renderer/RenderType;IIIIII)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$fill(RenderType type, int x0, int y0, int x1, int y1, int z, int color,
            CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            var pose = ((GuiGraphics) (Object) this).pose();
            if (pose != null && dev.horizonlab.platform121.ScreenMesh121.rect(to, pose.last().pose(), x0, y0, x1, y1, z, color, color)) {
                ci.cancel();
                return;
            }
            int[] a = horizon$at(x0, y0), b = horizon$at(x1, y1);
            to.fill(a[0], a[1], b[0], b[1], color);
            ci.cancel();
        }
    }

    /**
     * The RenderType overload takes z *last* -- `(type, x0, y0, x1, y1, from, to, z)` -- unlike
     * `fill`, whose z comes before its colour. Reading it fill's way shifts both colours by one.
     */
    @Inject(method = "fillGradient(Lnet/minecraft/client/renderer/RenderType;IIIIIII)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$fillGradient(RenderType type, int x0, int y0, int x1, int y1, int top,
            int bottom, int z, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            var pose = ((GuiGraphics) (Object) this).pose();
            if (pose != null && dev.horizonlab.platform121.ScreenMesh121.rect(to, pose.last().pose(), x0, y0, x1, y1, z, top, bottom)) {
                ci.cancel();
                return;
            }
            int[] a = horizon$at(x0, y0), b = horizon$at(x1, y1);
            to.gradient(a[0], a[1], b[0], b[1], top, bottom);
            ci.cancel();
        }
    }

    /**
     * Every blit ends here. 1.20.1 gives the corners already as fractions of the sheet and the
     * horizontal pair before the vertical, which is not the order anything else uses.
     */
    @Inject(method = "innerBlit(Lnet/minecraft/resources/ResourceLocation;IIIIIFFFF)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$blit(ResourceLocation texture, int x0, int x1, int y0, int y1, int z,
            float u0, float u1, float v0, float v1, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = horizon$at(x0, y0), b = horizon$at(x1, y1);
            to.blitUv(texture, a[0], a[1], b[0] - a[0], b[1] - a[1], u0, v0, u1, v1);
            ci.cancel();
        }
    }

    /** The tinted blit (a mod's coloured bar): the tint is not carried. */
    @Inject(method = "innerBlit(Lnet/minecraft/resources/ResourceLocation;IIIIIFFFFFFFF)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$tintedBlit(ResourceLocation texture, int x0, int x1, int y0, int y1, int z,
            float u0, float u1, float v0, float v1, float r, float g, float b, float alpha,
            CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = horizon$at(x0, y0), c = horizon$at(x1, y1);
            int argb = (Math.round(alpha * 255) << 24) | (Math.round(r * 255) << 16)
                    | (Math.round(g * 255) << 8) | Math.round(b * 255);
            to.blitUv(texture, a[0], a[1], c[0] - a[0], c[1] - a[1], u0, v0, u1, v1, argb);
            ci.cancel();
        }
    }

    /**
     * A GUI sprite (container/furnace/lit_progress): its picture is a texture of the resource
     * packs, which Horizon draws from. The four overloads end at one private method, but it
     * takes the sprite object, which this runtime has no atlas to make; so the names are
     * taken here. `texW`/`texH`/`u`/`v` pick a part (a progress arrow).
     */
    @Inject(method = "blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$sprite4(ResourceLocation sprite, int x, int y, int w, int h, CallbackInfo ci) {
        horizon$wholeSprite(sprite, x, y, w, h, ci);
    }

    @Inject(method = "blitSprite(Lnet/minecraft/resources/ResourceLocation;IIIII)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$sprite5(ResourceLocation sprite, int x, int y, int z, int w, int h, CallbackInfo ci) {
        horizon$wholeSprite(sprite, x, y, w, h, ci);
    }

    @Inject(method = "blitSprite(Lnet/minecraft/resources/ResourceLocation;IIIIIIII)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$spritePart(ResourceLocation sprite, int texW, int texH, int u, int v,
            int x, int y, int w, int h, CallbackInfo ci) {
        horizon$sprite(sprite, x, y, w, h, (float) u / texW, (float) v / texH,
                (float) (u + w) / texW, (float) (v + h) / texH, ci);
    }

    @Inject(method = "blitSprite(Lnet/minecraft/resources/ResourceLocation;IIIIIIIII)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$spritePartZ(ResourceLocation sprite, int texW, int texH, int u, int v,
            int x, int y, int z, int w, int h, CallbackInfo ci) {
        horizon$sprite(sprite, x, y, w, h, (float) u / texW, (float) v / texH,
                (float) (u + w) / texW, (float) (v + h) / texH, ci);
    }

    private void horizon$wholeSprite(ResourceLocation sprite, int x, int y, int w, int h, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = horizon$at(x, y), b = horizon$at(x + w, y + h);
            to.sprite(sprite, a[0], a[1], b[0] - a[0], b[1] - a[1]);
            ci.cancel();
        }
    }

    private void horizon$sprite(ResourceLocation sprite, int x, int y, int w, int h,
            float u0, float v0, float u1, float v1, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = horizon$at(x, y), b = horizon$at(x + w, y + h);
            to.blitUv(Graphics121.spriteTexture(sprite), a[0], a[1], b[0] - a[0], b[1] - a[1],
                    u0, v0, u1, v1);
            ci.cancel();
        }
    }

    /** A sprite object of an atlas (a fluid's, a mod's): recorded by its own name. */
    @Inject(method = "blit(IIIIILnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$atlasSprite(int x, int y, int z, int w, int h,
            net.minecraft.client.renderer.texture.TextureAtlasSprite sprite, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            if (sprite != null && sprite.contents() != null) {
                ResourceLocation name = sprite.contents().name();
                int[] a = horizon$at(x, y), b = horizon$at(x + w, y + h);
                // A GUI atlas sprite (RebornCore's slots, from GuiSpriteManager) is
                // textures/gui/sprites/<name>.png; the others' names are under textures/.
                ResourceLocation atlas = sprite.atlasLocation();
                boolean gui = atlas != null && atlas.getPath().endsWith("atlas/gui.png");
                ResourceLocation texture = gui ? Graphics121.spriteTexture(name)
                        : dev.horizonlab.platform121.Sprites121.file(name).withPath(p -> "textures/" + p + ".png");
                to.blitUv(texture, a[0], a[1], b[0] - a[0], b[1] - a[1], 0f, 0f, 1f, 1f);
            }
            ci.cancel();
        }
    }

    @Inject(method = "renderItem(Lnet/minecraft/world/entity/LivingEntity;"
            + "Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;IIII)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$item(net.minecraft.world.entity.LivingEntity entity,
            net.minecraft.world.level.Level level, ItemStack stack, int x, int y, int seed,
            int guiOffset, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = to.placed(((GuiGraphics) (Object) this).pose() == null ? null : ((GuiGraphics) (Object) this).pose().last().pose(), x, y);
            to.item(stack, a[0], a[1]);
            ci.cancel();
        }
    }

    /** Styled text: taken before it is shaped, so its styling survives as the component's JSON. */
    @Inject(method = "drawString(Lnet/minecraft/client/gui/Font;"
            + "Lnet/minecraft/network/chat/Component;IIIZ)I", at = @At("HEAD"), cancellable = true)
    private void horizon$textComponent(Font font, Component text, int x, int y, int color,
            boolean shadow, CallbackInfoReturnable<Integer> cir) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = to.placed(((GuiGraphics) (Object) this).pose() == null ? null : ((GuiGraphics) (Object) this).pose().last().pose(), x, y);
            to.text(text, a[0], a[1], color, shadow);
            cir.setReturnValue(font == null ? 0 : font.width(text));
        }
    }

    /** Text already shaped by someone else: its styling is gone, so it goes as characters. */
    @Inject(method = "drawString(Lnet/minecraft/client/gui/Font;"
            + "Lnet/minecraft/util/FormattedCharSequence;IIIZ)I", at = @At("HEAD"),
            cancellable = true)
    private void horizon$textShaped(Font font, FormattedCharSequence text, int x, int y,
            int color, boolean shadow, CallbackInfoReturnable<Integer> cir) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = to.placed(((GuiGraphics) (Object) this).pose() == null ? null : ((GuiGraphics) (Object) this).pose().last().pose(), x, y);
            to.text(text, a[0], a[1], color, shadow);
            cir.setReturnValue(font == null ? 0 : font.width(text));
        }
    }

    @Inject(method = "drawString(Lnet/minecraft/client/gui/Font;Ljava/lang/String;IIIZ)I",
            at = @At("HEAD"), cancellable = true)
    private void horizon$textPlain(Font font, String text, int x, int y, int color,
            boolean shadow, CallbackInfoReturnable<Integer> cir) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = to.placed(((GuiGraphics) (Object) this).pose() == null ? null : ((GuiGraphics) (Object) this).pose().last().pose(), x, y);
            to.text(text, a[0], a[1], color, shadow);
            cir.setReturnValue(font == null || text == null ? 0 : font.width(text));
        }
    }

    /** Whether a point is inside the clip: a widget asks to know whether it is hovered. */
    @Inject(method = "containsPointInScissor(II)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$inScissor(int x, int y, CallbackInfoReturnable<Boolean> cir) {
        if (Graphics121.current() != null) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "enableScissor(IIII)V", at = @At("HEAD"), cancellable = true)
    private void horizon$scissor(int x0, int y0, int x1, int y1, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = horizon$at(x0, y0), b = horizon$at(x1, y1);
            to.scissor(a[0], a[1], b[0], b[1]);
            ci.cancel();
        }
    }

    @Inject(method = "disableScissor()V", at = @At("HEAD"), cancellable = true)
    private void horizon$unscissor(CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            to.unscissor();
            ci.cancel();
        }
    }

    /** A slot's count and durability bar: Horizon draws them over the item. */
    @Inject(method = "renderItemDecorations(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$decorations(Font font, ItemStack stack, int x, int y, String text, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            int[] a = to.placed(((GuiGraphics) (Object) this).pose() == null ? null : ((GuiGraphics) (Object) this).pose().last().pose(), x, y);
            to.decorations(stack, a[0], a[1], text);
            ci.cancel();
        }
    }

    /** An item's tooltip, as its stack: Horizon writes its lines. */
    @Inject(method = "renderTooltip(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;II)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$itemTooltip(Font font, ItemStack stack, int x, int y, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            to.itemTooltip(stack);
            ci.cancel();
        }
    }

    /** A tooltip of lines (an item's in a container screen, with its image, which is lost). */
    @Inject(method = "renderTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;Ljava/util/Optional;II)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$tooltipWithImage(Font font, java.util.List<Component> lines,
            java.util.Optional<?> image, int x, int y, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            to.tooltip(lines);
            ci.cancel();
        }
    }

    @Inject(method = "renderTooltip(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;II)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$tooltipLine(Font font, Component line, int x, int y, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            to.tooltip(java.util.List.of(line));
            ci.cancel();
        }
    }

    @Inject(method = "renderComponentTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$tooltipLines(Font font, java.util.List<Component> lines, int x, int y, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            to.tooltip(lines);
            ci.cancel();
        }
    }

    @Inject(method = "renderTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$tooltipShaped(Font font, java.util.List<? extends FormattedCharSequence> lines,
            int x, int y, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            to.tooltipChars(lines);
            ci.cancel();
        }
    }

    @Inject(method = "renderTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;"
            + "Lnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;II)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$tooltipPlaced(Font font, java.util.List<FormattedCharSequence> lines,
            net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner positioner,
            int x, int y, CallbackInfo ci) {
        Graphics121 to = Graphics121.current();
        if (to != null) {
            to.tooltipChars(lines);
            ci.cancel();
        }
    }
}
