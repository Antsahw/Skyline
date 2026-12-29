package dev.horizonlab.platform120.mixin;

import java.util.Map;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A texture manager made without its textures (Render120, no GL): an atlas asked of it is a
 * stand-in (Sprites120), and a mod's own texture only gets its name.
 */
@Mixin(TextureManager.class)
public abstract class TextureManagerMixin {
    @Shadow
    @Final
    private Map<ResourceLocation, AbstractTexture> byPath;

    @Inject(method = "getTexture(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/texture/AbstractTexture;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$texture(ResourceLocation name, CallbackInfoReturnable<AbstractTexture> cir) {
        if (byPath == null) cir.setReturnValue(dev.horizonlab.platform120.Sprites120.standIn(name));
    }

    @Inject(method = "getTexture(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)Lnet/minecraft/client/renderer/texture/AbstractTexture;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$textureOr(ResourceLocation name, AbstractTexture other, CallbackInfoReturnable<AbstractTexture> cir) {
        if (byPath == null) cir.setReturnValue(other);
    }

    @Inject(method = "register(Ljava/lang/String;Lnet/minecraft/client/renderer/texture/DynamicTexture;)Lnet/minecraft/resources/ResourceLocation;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$dynamic(String name, DynamicTexture texture, CallbackInfoReturnable<ResourceLocation> cir) {
        if (byPath == null) cir.setReturnValue(new ResourceLocation("dynamic/" + name));
    }

    @Inject(method = "register(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$register(ResourceLocation name, AbstractTexture texture, CallbackInfo ci) {
        if (byPath == null) ci.cancel();
    }

    @Inject(method = "release", at = @At("HEAD"), cancellable = true)
    private void horizon$release(ResourceLocation name, CallbackInfo ci) {
        if (byPath == null) ci.cancel();
    }
}
