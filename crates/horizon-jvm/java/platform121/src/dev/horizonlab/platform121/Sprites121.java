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
        boolean blocks = atlas.getPath().equals("textures/atlas/blocks.png");
        return name -> {
            // The blocks atlas's sprites are slots too, so a quad drawn from one says which it is
            // (Render121's capture reads the slot back from its U).
            if (blocks) return bakeSprite(new net.minecraft.client.resources.model.Material(atlas, name));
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
                    pixels(contentsAccess, n);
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

    private static final Map<ResourceLocation, TextureAtlasSprite> SLOT_SPRITES = new HashMap<>();
    private static final java.util.List<ResourceLocation> SLOTS = new java.util.ArrayList<>();
    private static final Map<TextureAtlasSprite, ResourceLocation> NAMES = new java.util.IdentityHashMap<>();

    /** The sprite of a slot (a U's whole part), or null. */
    /** Whether a sprite is one of the stand-in slots (its U is a slot's number). */
    public static synchronized boolean isSlot(TextureAtlasSprite sprite) {
        return SLOT_SPRITES.containsValue(sprite);
    }

    public static synchronized ResourceLocation slot(int slot) {
        return slot >= 0 && slot < SLOTS.size() ? SLOTS.get(slot) : null;
    }

    /**
     * A model's sprite for baking: each its own slot of a wide atlas (U from its index to the next,
     * V 0 to 1), so a baked quad's UVs say which sprite it is drawn from and where in it.
     */
    public static synchronized TextureAtlasSprite bakeSprite(net.minecraft.client.resources.model.Material material) {
        return SLOT_SPRITES.computeIfAbsent(material.texture(), n -> {
            TextureAtlasSprite sprite = Mirror121.make(TextureAtlasSprite.class);
            int slot = SLOTS.size();
            SLOTS.add(n);
            var access = (dev.horizonlab.platform121.mixin.TextureAtlasSpriteAccess) sprite;
            access.horizon$setAtlas(material.atlasLocation());
            access.horizon$setU0(slot);
            access.horizon$setU1(slot + 1);
            access.horizon$setV0(0);
            access.horizon$setV1(1);
            SpriteContents contents = Mirror121.make(SpriteContents.class);
            var contentsAccess = (dev.horizonlab.platform121.mixin.SpriteContentsAccess) contents;
            contentsAccess.horizon$setName(n);
            pixels(contentsAccess, n);
            access.horizon$setContents(contents);
            NAMES.put(sprite, n);
            return sprite;
        });
    }

    /** A stand-in's pixels: the texture's own where the resources have it, else a blank 16x16. */
    private static void pixels(dev.horizonlab.platform121.mixin.SpriteContentsAccess contents, ResourceLocation name) {
        com.mojang.blaze3d.platform.NativeImage image = null;
        try {
            var resource = Resources121.manager().getResource(name.withPath(p -> "textures/" + p + ".png"));
            if (resource.isPresent()) {
                try (var in = resource.get().open()) {
                    image = com.mojang.blaze3d.platform.NativeImage.read(in);
                }
            }
        } catch (java.io.IOException | RuntimeException | LinkageError e) {
            image = null;
        }
        if (image == null) image = new com.mojang.blaze3d.platform.NativeImage(16, 16, true);
        contents.horizon$setOriginalImage(image);
        contents.horizon$setWidth(image.getWidth());
        contents.horizon$setHeight(image.getHeight());
    }

    /** The texture a stand-in sprite is drawn from (`ns:textures/path.png`), or null. */
    public static synchronized String texture(TextureAtlasSprite sprite) {
        ResourceLocation name = NAMES.get(sprite);
        return name == null ? null : name.getNamespace() + ":textures/" + name.getPath() + ".png";
    }
}
