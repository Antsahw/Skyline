package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The texture manager here keeps nothing (no GL): a mod's dynamic texture only gets its name. */
@Mixin(TextureManager.class)
public class TextureManagerMixin {
    @org.spongepowered.asm.mixin.Shadow
    @org.spongepowered.asm.mixin.Final
    private java.util.Map<ResourceLocation, AbstractTexture> byPath;

    /** One a render type binds before it draws (World121, a mod's HUD): its name is all that's read. */
    @Inject(method = "getTexture(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/texture/AbstractTexture;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$texture(ResourceLocation name, CallbackInfoReturnable<AbstractTexture> cir) {
        if (byPath != null) return;
        var atlas = dev.horizonlab.platform121.Sprites121.atlasTexture(name);
        cir.setReturnValue(atlas != null ? atlas : new net.minecraft.client.renderer.texture.SimpleTexture(name));
    }

    @Inject(method = "getTexture(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)Lnet/minecraft/client/renderer/texture/AbstractTexture;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$textureOr(ResourceLocation name, AbstractTexture other, CallbackInfoReturnable<AbstractTexture> cir) {
        if (byPath == null) cir.setReturnValue(other);
    }

    @Inject(method = "register(Ljava/lang/String;Lnet/minecraft/client/renderer/texture/DynamicTexture;)Lnet/minecraft/resources/ResourceLocation;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$dynamic(String name, DynamicTexture texture, CallbackInfoReturnable<ResourceLocation> cir) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        cir.setReturnValue(ResourceLocation.withDefaultNamespace("dynamic/" + name));
    }

    @Inject(method = "register(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/client/renderer/texture/AbstractTexture;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$register(ResourceLocation name, AbstractTexture texture, CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        ci.cancel();
    }

    @Inject(method = "release", at = @At("HEAD"), cancellable = true)
    private void horizon$release(ResourceLocation name, CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        ci.cancel();
    }
}
