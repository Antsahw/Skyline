package dev.horizonlab.platform120.mixin;

import java.util.Map;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A real atlas's sprites (Forge's client bakes its models on one). */
@Mixin(TextureAtlas.class)
public interface TextureAtlasAccess {
    @Accessor("texturesByName")
    Map<ResourceLocation, TextureAtlasSprite> horizon$sprites();
}
