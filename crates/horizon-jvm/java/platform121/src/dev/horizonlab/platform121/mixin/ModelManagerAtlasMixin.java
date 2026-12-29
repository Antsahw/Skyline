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
        TextureAtlas stand = ATLASES.computeIfAbsent(name, n -> {
            TextureAtlas atlas = Mirror121.make(TextureAtlas.class);
            ((TextureAtlasAccess) atlas).horizon$setLocation(n);
            return atlas;
        });
        // What code looking through all of an atlas finds (AE2 tells a quad's sprite by its UVs): the loader's client's own.
        var access = (TextureAtlasAccess) stand;
        if ((access.horizon$sprites() == null || access.horizon$sprites().isEmpty()) && name.equals(TextureAtlas.LOCATION_BLOCKS)) {
            var all = new java.util.HashMap<ResourceLocation, net.minecraft.client.renderer.texture.TextureAtlasSprite>();
            for (var sprite : dev.horizonlab.platform121.Loader121.get().blockSprites()) all.put(sprite.contents().name(), sprite);
            access.horizon$setSprites(all);
        }
        cir.setReturnValue(stand);
    }

    private static final java.util.Map<ResourceLocation, TextureAtlas> ATLASES = new java.util.concurrent.ConcurrentHashMap<>();
}
