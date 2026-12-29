package dev.horizonlab.platform120.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.AtlasSet;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A model manager made without its atlases (Models120): each asked for is a stand-in (Sprites120). */
@Mixin(ModelManager.class)
public abstract class ModelManagerAtlasMixin {
    @Shadow
    private AtlasSet atlases;

    @Inject(method = "getAtlas", at = @At("HEAD"), cancellable = true)
    private void horizon$atlas(ResourceLocation name, CallbackInfoReturnable<TextureAtlas> cir) {
        if (atlases == null) cir.setReturnValue(dev.horizonlab.platform120.Sprites120.standIn(name));
    }
}
