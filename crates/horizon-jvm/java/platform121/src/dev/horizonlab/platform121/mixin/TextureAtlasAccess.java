package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TextureAtlas.class)
public interface TextureAtlasAccess {
    @Mutable
    @Accessor("location")
    void horizon$setLocation(ResourceLocation location);

    @Accessor("texturesByName")
    java.util.Map<ResourceLocation, net.minecraft.client.renderer.texture.TextureAtlasSprite> horizon$sprites();

    @Mutable
    @Accessor("texturesByName")
    void horizon$setSprites(java.util.Map<ResourceLocation, net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites);

    @Accessor("width")
    void horizon$setWidth(int width);

    @Accessor("height")
    void horizon$setHeight(int height);
}
