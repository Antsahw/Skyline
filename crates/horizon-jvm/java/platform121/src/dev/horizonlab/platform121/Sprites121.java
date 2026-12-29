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
        // An atlas drawn from in the world: the blocks', and the chests', beds', signs'... A screen's keep their names.
        String path = atlas.getPath();
        boolean blocks = !(path.endsWith("/gui.png") || path.endsWith("/mob_effects.png") || path.endsWith("/particles.png")
                || path.endsWith("/map_decorations.png"));
        return name -> {
            // Its sprites are slots, so a quad drawn from one says which it is
            // (Render121's capture reads the slot back from its U).
            if (blocks) return bakeSprite(new net.minecraft.client.resources.model.Material(atlas, name));
            synchronized (Sprites121.class) {
                return MADE.computeIfAbsent(name, n -> {
                    TextureAtlasSprite sprite = Mirror121.make(TextureAtlasSprite.class);
                    var access = (dev.horizonlab.platform121.mixin.TextureAtlasSpriteAccess) sprite;
                    access.horizon$setAtlas(atlas);
                    // A place of its own, as the blocks' have: a screen drawing from the atlas itself says which it draws.
                    int slot = SLOTS.size();
                    SLOTS.add(n);
                    access.horizon$setU0(slot);
                    access.horizon$setU1(slot + 1);
                    access.horizon$setV0(0);
                    access.horizon$setV1(1);
                    SpriteContents contents = Mirror121.make(SpriteContents.class);
                    var contentsAccess = (dev.horizonlab.platform121.mixin.SpriteContentsAccess) contents;
                    contentsAccess.horizon$setName(n);
                    pixels(contentsAccess, path.endsWith("/gui.png") ? guiFile(n) : n);
                    access.horizon$setX(slot * contents.width());
                    access.horizon$setContents(contents);
                    return sprite;
                });
            }
        };
    }

    /** The stand-in last asked for its atlas ({@link #atlasTexture}). */
    private static final ThreadLocal<TextureAtlasSprite> ASKED = new ThreadLocal<>();

    public static void asked(TextureAtlasSprite sprite) {
        ASKED.set(sprite);
    }

    /**
     * The texture of an atlas, for code that works in its pixels (AE2 divides a sprite's x and width by the atlas's): as wide
     * and high as the sprite just asked for its atlas, whose x is its slot times that. Null when `name` is no atlas.
     */
    public static net.minecraft.client.renderer.texture.TextureAtlas atlasTexture(ResourceLocation name) {
        if (!name.getPath().startsWith("textures/atlas/")) return null;
        var atlas = Mirror121.make(net.minecraft.client.renderer.texture.TextureAtlas.class);
        var access = (dev.horizonlab.platform121.mixin.TextureAtlasAccess) atlas;
        access.horizon$setLocation(name);
        var sprite = ASKED.get();
        boolean its = sprite != null && sprite.contents() != null && name.equals(sprite.atlasLocation()) && sprite.getU1() > sprite.getU0();
        // (A real atlas's sprite: its x and U say how wide that is.)
        access.horizon$setWidth(its ? Math.max(1, Math.round(sprite.contents().width() / (sprite.getU1() - sprite.getU0()))) : 16);
        access.horizon$setHeight(its ? Math.max(1, Math.round(sprite.contents().height() / (sprite.getV1() - sprite.getV0()))) : 16);
        return atlas;
    }

    /** The atlases stitched for real, by their names: what lies in each. */
    private static final Map<ResourceLocation, java.util.List<TextureAtlasSprite>> STITCHED = new HashMap<>();

    public static synchronized void stitched(ResourceLocation atlas, java.util.Collection<TextureAtlasSprite> sprites) {
        // (The game's own atlases are Horizon's, and big.)
        if (!atlas.getNamespace().equals("minecraft")) STITCHED.put(atlas, java.util.List.copyOf(sprites));
    }

    /** What is drawn at (u, v) of an atlas a mod stitched, as {@link #drawnAt} has it; null: no such atlas, or nothing there. */
    private static synchronized Object[] stitchedAt(ResourceLocation atlas, float u, float v) {
        for (var sprite : STITCHED.getOrDefault(atlas, java.util.List.of())) {
            if (u < sprite.getU0() || u > sprite.getU1() || v < sprite.getV0() || v > sprite.getV1()) continue;
            return new Object[] {file(sprite.contents().name()).withPath(p -> "textures/" + p + ".png"), sprite.getU0(), sprite.getU1() - sprite.getU0(),
                    sprite.getV0(), sprite.getV1() - sprite.getV0()};
        }
        return null;
    }

    /** What is drawn at (u, v) of an atlas: {its own texture, how far its U starts, how wide it is, the same of V}; null: no atlas's. */
    public static Object[] drawnAt(ResourceLocation atlas, float u, float v) {
        String path = atlas.getPath();
        if (!path.startsWith("textures/atlas/")) return null;
        var stitched = stitchedAt(atlas, u, v);
        if (stitched != null) return stitched;
        ResourceLocation name = slot((int) Math.floor(u));
        if (name != null) {
            return new Object[] {path.endsWith("/gui.png") ? Graphics121.spriteTexture(name) : name.withPath(p -> "textures/" + p + ".png"),
                    (float) Math.floor(u), 1f, 0f, 1f};
        }
        var real = path.endsWith("/blocks.png") ? Models121.spriteAt(u, v) : null;
        if (real == null) return null;
        return new Object[] {real.contents().name().withPath(p -> "textures/" + p + ".png"), real.getU0(), real.getU1() - real.getU0(),
                real.getV0(), real.getV1() - real.getV0()};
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
    /** By slot. The first is nobody's: its Us are the ones a real atlas's sprites have. */
    private static final java.util.List<ResourceLocation> SLOTS = new java.util.ArrayList<>(java.util.Collections.singletonList(null));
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
            access.horizon$setX(slot * contents.width());
            access.horizon$setContents(contents);
            NAMES.put(sprite, n);
            return sprite;
        });
    }

    /** Every atlas's own sources (atlases/*.json of every pack): single files by their sprite's name, and folders. */
    private static Map<ResourceLocation, ResourceLocation> singles;
    private static final java.util.List<String[]> FOLDERS = new java.util.ArrayList<>();
    private static final Map<ResourceLocation, ResourceLocation> FILES = new HashMap<>();

    /**
     * Where a sprite of a mod's atlas has its picture, under textures/ and without its .png: at its name, or where the
     * atlas's sources say (JEI's own are a folder's files without the folder's name).
     */
    public static synchronized ResourceLocation file(ResourceLocation sprite) {
        return FILES.computeIfAbsent(sprite, s -> there(s) ? s : sourced(s, s));
    }

    private static ResourceLocation sourced(ResourceLocation s, ResourceLocation usual) {
        if (singles == null) sources();
        var single = singles.get(s);
        if (single != null) return single;
        for (var folder : FOLDERS) {
            if (!s.getPath().startsWith(folder[1])) continue;
            var file = s.withPath(folder[0] + "/" + s.getPath().substring(folder[1].length()));
            if (there(file)) return file;
        }
        return usual;
    }

    private static boolean there(ResourceLocation file) {
        return Resources121.manager().getResource(file.withPath(p -> "textures/" + p + ".png")).isPresent();
    }

    private static void sources() {
        singles = new HashMap<>();
        for (var packs : Resources121.manager().listResourceStacks("atlases", n -> n.getPath().endsWith(".json")).entrySet()) {
            for (var pack : packs.getValue()) {
                try (var in = pack.openAsReader()) {
                    for (var each : com.google.gson.JsonParser.parseReader(in).getAsJsonObject().getAsJsonArray("sources")) {
                        var source = each.getAsJsonObject();
                        switch (source.get("type").getAsString().replace("minecraft:", "")) {
                            case "single" -> {
                                var file = ResourceLocation.parse(source.get("resource").getAsString());
                                singles.put(source.has("sprite") ? ResourceLocation.parse(source.get("sprite").getAsString()) : file, file);
                            }
                            case "directory" -> FOLDERS.add(new String[] {source.get("source").getAsString(), source.get("prefix").getAsString()});
                            default -> {}
                        }
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    System.out.println("Sprites121: " + packs.getKey() + " of " + pack.sourcePackId() + " isn't read: " + e);
                }
            }
        }
    }

    private static final Map<ResourceLocation, ResourceLocation> GUI_FILES = new HashMap<>();

    /** The same of a sprite of the GUI's atlas, whose usual folder is gui/sprites/ (ComputerCraft's borders are single files of gui/). */
    public static synchronized ResourceLocation guiFile(ResourceLocation sprite) {
        return GUI_FILES.computeIfAbsent(sprite, s -> {
            var usual = s.withPrefix("gui/sprites/");
            return there(usual) ? usual : sourced(s, usual);
        });
    }

    /** A stand-in's pixels: the texture's own where the resources have it, else a blank 16x16. */
    private static void pixels(dev.horizonlab.platform121.mixin.SpriteContentsAccess contents, ResourceLocation name) {
        com.mojang.blaze3d.platform.NativeImage image = null;
        // What its file says of it: how it stretches (JEI's panels ask), and how tall one frame of an animated one is.
        var metadata = net.minecraft.server.packs.resources.ResourceMetadata.EMPTY;
        try {
            var resource = Resources121.manager().getResource(name.withPath(p -> "textures/" + p + ".png"));
            if (resource.isPresent()) {
                try (var in = resource.get().open()) {
                    image = com.mojang.blaze3d.platform.NativeImage.read(in);
                }
                metadata = resource.get().metadata();
            }
        } catch (java.io.IOException | RuntimeException | LinkageError e) {
            image = null;
        }
        if (image == null) image = new com.mojang.blaze3d.platform.NativeImage(16, 16, true);
        contents.horizon$setOriginalImage(image);
        contents.horizon$setMetadata(metadata);
        var whole = image;
        int width = image.getWidth(), height = image.getHeight();
        try {
            var frame = metadata.getSection(net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.SERIALIZER)
                    .map(a -> a.calculateFrameSize(whole.getWidth(), whole.getHeight()));
            if (frame.isPresent()) {
                width = frame.get().width();
                height = frame.get().height();
            }
        } catch (RuntimeException e) {
            // (A file with a broken animation: the whole of it.)
        }
        contents.horizon$setWidth(width);
        contents.horizon$setHeight(height);
    }

    /** The texture a stand-in sprite is drawn from (`ns:textures/path.png`), or null. */
    public static synchronized String texture(TextureAtlasSprite sprite) {
        ResourceLocation name = NAMES.get(sprite);
        return name == null ? null : name.getNamespace() + ":textures/" + name.getPath() + ".png";
    }
}
