package dev.horizonlab.platform121;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;

/**
 * Sprites of the texture atlases, for a client that has none: a real atlas is built when the
 * client loads its resources, which this runtime does not. Horizon has its own atlases and draws
 * a sprite by its name, so a sprite here is a stand-in that only knows its name (an empty
 * slot's outline: Farmer's Delight's cooking pot shows a bowl where the bowl goes).
 */
public final class Sprites121 {
    private Sprites121() {}

    private static final Map<ResourceLocation, TextureAtlasSprite> MADE = new HashMap<>();

    /** An atlas: a sprite for each name asked of it (`Minecraft.getTextureAtlas`). */
    public static Function<ResourceLocation, TextureAtlasSprite> atlas(ResourceLocation atlas) {
        return name -> {
            synchronized (Sprites121.class) {
                return MADE.computeIfAbsent(name, n -> {
                    TextureAtlasSprite sprite = Mirror121.make(TextureAtlasSprite.class);
                    var access = (dev.horizonlab.platform121.mixin.TextureAtlasSpriteAccess) sprite;
                    access.horizon$setAtlas(atlas);
                    access.horizon$setU0(0);
                    access.horizon$setU1(1);
                    access.horizon$setV0(0);
                    access.horizon$setV1(1);
                    SpriteContents contents = Mirror121.make(SpriteContents.class);
                    var contentsAccess = (dev.horizonlab.platform121.mixin.SpriteContentsAccess) contents;
                    contentsAccess.horizon$setName(n);
                    contentsAccess.horizon$setWidth(16);
                    contentsAccess.horizon$setHeight(16);
                    access.horizon$setContents(contents);
                    return sprite;
                });
            }
        };
    }

    private static net.minecraft.client.gui.GuiSpriteManager gui;

    /** The client's GUI sprites: a manager that answers by name (GuiSpriteManagerMixin). */
    public static synchronized net.minecraft.client.gui.GuiSpriteManager guiManager() {
        if (gui == null) gui = Mirror121.make(net.minecraft.client.gui.GuiSpriteManager.class);
        return gui;
    }

    /** A GUI sprite by its name. */
    public static TextureAtlasSprite gui(ResourceLocation name) {
        return atlas(ResourceLocation.withDefaultNamespace("textures/atlas/gui.png")).apply(name);
    }
}
