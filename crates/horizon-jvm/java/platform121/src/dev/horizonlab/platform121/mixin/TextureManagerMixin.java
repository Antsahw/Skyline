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
