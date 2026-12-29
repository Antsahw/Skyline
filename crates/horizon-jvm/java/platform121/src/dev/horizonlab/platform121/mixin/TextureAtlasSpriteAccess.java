package dev.horizonlab.platform121.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A stand-in sprite made without an atlas (Sprites121). */
@Mixin(TextureAtlasSprite.class)
public interface TextureAtlasSpriteAccess {
    @Mutable
    @Accessor("atlasLocation")
    void horizon$setAtlas(ResourceLocation atlas);

    @Mutable
    @Accessor("contents")
    void horizon$setContents(SpriteContents contents);

    @Mutable
    @Accessor("x")
    void horizon$setX(int value);

    @Mutable
    @Accessor("u0")
    void horizon$setU0(float value);

    @Mutable
    @Accessor("u1")
    void horizon$setU1(float value);

    @Mutable
    @Accessor("v0")
    void horizon$setV0(float value);

    @Mutable
    @Accessor("v1")
    void horizon$setV1(float value);
}
