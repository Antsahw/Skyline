package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Mirror121;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** No atlases are stitched here: each asked for is a stand-in whose sprites are `Sprites121`'s. */
@Mixin(ModelManager.class)
public class ModelManagerAtlasMixin {
    @Inject(method = "getAtlas", at = @At("HEAD"), cancellable = true)
    private void horizon$atlas(ResourceLocation name, CallbackInfoReturnable<TextureAtlas> cir) {
        if (!dev.horizonlab.platform121.Loader121.headless()) return;
        cir.setReturnValue(ATLASES.computeIfAbsent(name, n -> {
            TextureAtlas atlas = Mirror121.make(TextureAtlas.class);
            ((TextureAtlasAccess) atlas).horizon$setLocation(n);
            return atlas;
        }));
    }

    private static final java.util.Map<ResourceLocation, TextureAtlas> ATLASES = new java.util.concurrent.ConcurrentHashMap<>();
}
