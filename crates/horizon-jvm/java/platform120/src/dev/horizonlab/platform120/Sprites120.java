package dev.horizonlab.platform120;

import java.util.IdentityHashMap;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;

/**
 * Sprites of the texture atlases, for a client that has none. A real atlas is built when the
 * client loads its resources, which this runtime does not do: Horizon has its own atlases and
 * draws a sprite by its name. So a sprite here is a stand-in that only knows its name, and the
 * drawing of one is recorded as that name (GuiGraphicsMixin) for Horizon to find in its own.
 *
 * <p>An empty slot's outline is one: Farmer's Delight's cooking pot shows a bowl where the
 * bowl goes, and vanilla fetches it from the blocks atlas as it lays the slot out.
 */
public final class Sprites120 {
    private Sprites120() {}

    private static final Map<TextureAtlasSprite, ResourceLocation> NAMES = new IdentityHashMap<>();
    private static final Map<ResourceLocation, TextureAtlasSprite> MADE = new HashMap<>();
    /** By slot. The first is nobody's: its Us are the ones a real atlas's sprites have. */
    private static final java.util.List<ResourceLocation> SLOTS = new java.util.ArrayList<>(java.util.Collections.singletonList(null));

    /** The real block atlas's sprites, by the 1/64 cells they cover. */
    private static Map<Integer, java.util.List<TextureAtlasSprite>> real;

    /** The sprite of the client's own atlas at (u, v), where the loader's client baked the models (Forge's); else null. */
    private static TextureAtlasSprite realAt(double u, double v) {
        if (u <= 0 || u >= 1 || v <= 0 || v >= 1) return null;
        if (real == null) {
            real = new HashMap<>();
            for (var sprite : Loader120.get().blockSprites()) {
                for (int x = (int) (sprite.getU0() * 64); x <= (int) (sprite.getU1() * 64); x++) {
                    for (int y = (int) (sprite.getV0() * 64); y <= (int) (sprite.getV1() * 64); y++) {
                        real.computeIfAbsent(x * 65 + y, k -> new java.util.ArrayList<>()).add(sprite);
                    }
                }
            }
        }
        for (var sprite : real.getOrDefault((int) (u * 64) * 65 + (int) (v * 64), java.util.List.of())) {
            if (u >= sprite.getU0() && u <= sprite.getU1() && v >= sprite.getV0() && v <= sprite.getV1()) return sprite;
        }
        return null;
    }

    /**
     * The real atlas's sprite a quad centred at (u, v) is drawn from: the one it was baked with
     * (null when not known), unless its UVs were moved onto another (a connected texture keeps
     * the plain sprite on its quads); null for a stand-in slot's.
     */
    static synchronized TextureAtlasSprite realOf(TextureAtlasSprite baked, double u, double v) {
        if (baked != null && NAMES.containsKey(baked)) return null;
        if (baked != null && u >= baked.getU0() && u <= baked.getU1() && v >= baked.getV0() && v <= baked.getV1()) return baked;
        var at = realAt(u, v);
        return at != null ? at : baked;
    }

    /** The sprite of a slot (a U's whole part), or null. */
    static synchronized ResourceLocation slot(int slot) {
        return slot >= 0 && slot < SLOTS.size() ? SLOTS.get(slot) : null;
    }

    private static final Map<ResourceLocation, net.minecraft.client.renderer.texture.TextureAtlas> ATLASES = new HashMap<>();
    private static final Map<net.minecraft.client.renderer.texture.TextureAtlas, ResourceLocation> ATLAS_NAMES = new IdentityHashMap<>();

    /** An atlas as an object, for code that keeps one (`ModelManager.getAtlas`): its sprites are the stand-ins. */
    public static synchronized net.minecraft.client.renderer.texture.TextureAtlas standIn(ResourceLocation name) {
        return ATLASES.computeIfAbsent(name, n -> {
            var atlas = Allocate.make(net.minecraft.client.renderer.texture.TextureAtlas.class);
            ATLAS_NAMES.put(atlas, n);
            return atlas;
        });
    }

    /** The name of a stand-in atlas; null for a real one. */
    public static synchronized ResourceLocation standInName(net.minecraft.client.renderer.texture.TextureAtlas atlas) {
        return ATLAS_NAMES.get(atlas);
    }

    /** The sprite `name` of a stand-in atlas; null for a real one. */
    public static synchronized TextureAtlasSprite standInSprite(net.minecraft.client.renderer.texture.TextureAtlas atlas, ResourceLocation name) {
        ResourceLocation at = ATLAS_NAMES.get(atlas);
        if (at == null) {
            // One a mod made itself, which nothing fills here (Reborn Core's, for its screens): stand-ins as well.
            var sprites = ((dev.horizonlab.platform120.mixin.TextureAtlasAccess) atlas).horizon$sprites();
            if (sprites == null || sprites.isEmpty()) at = atlas.location();
        }
        return at == null ? null : atlas(at).apply(name);
    }

    /** The sprite whose slot holds `u`. */
    public static synchronized TextureAtlasSprite at(float u) {
        ResourceLocation name = slot((int) Math.floor(u));
        return name == null ? standInMissing() : MADE.get(name);
    }

    private static TextureAtlasSprite standInMissing() {
        return atlas(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS)
                .apply(net.minecraft.client.renderer.texture.MissingTextureAtlasSprite.getLocation());
    }

    /** A material's stand-in sprite (`ModelBakery.bakeModels`' getter). */
    static TextureAtlasSprite sprite(net.minecraft.client.resources.model.Material material) {
        return atlas(material.atlasLocation()).apply(material.texture());
    }

    /** An atlas: a sprite for each name asked of it. `Minecraft.getTextureAtlas`. */
    public static synchronized Function<ResourceLocation, TextureAtlasSprite> atlas(ResourceLocation atlas) {
        return name -> {
            synchronized (Sprites120.class) {
                return MADE.computeIfAbsent(name, n -> {
                    TextureAtlasSprite sprite = Allocate.make(TextureAtlasSprite.class);
                    // Its own slot of a wide atlas: U from its index to the next, V 0 to 1, so
                    // a quad's UVs say which sprite it is drawn from and where in it (Models120).
                    int slot = SLOTS.size();
                    SLOTS.add(n);
                    var access = (dev.horizonlab.platform120.mixin.TextureAtlasSpriteAccess) sprite;
                    access.horizon$setU0(slot);
                    access.horizon$setU1(slot + 1);
                    access.horizon$setV0(0);
                    access.horizon$setV1(1);
                    access.horizon$setAtlas(atlas);
                    var contents = Allocate.make(net.minecraft.client.renderer.texture.SpriteContents.class);
                    var contentsAccess = (dev.horizonlab.platform120.mixin.SpriteContentsAccess) contents;
                    contentsAccess.horizon$setName(n);
                    int[] size = size(file(n));
                    contentsAccess.horizon$setWidth(size[0]);
                    contentsAccess.horizon$setHeight(size[1]);
                    contentsAccess.horizon$setOriginalImage(pixels(file(n)));
                    access.horizon$setContents(contents);
                    NAMES.put(sprite, n);
                    return sprite;
                });
            }
        };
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
        return Loader120.get().clientResources().getResource(file.withPath(p -> "textures/" + p + ".png")).isPresent();
    }

    private static void sources() {
        singles = new HashMap<>();
        for (var packs : Loader120.get().clientResources().listResourceStacks("atlases", n -> n.getPath().endsWith(".json")).entrySet()) {
            for (var pack : packs.getValue()) {
                try (var in = pack.openAsReader()) {
                    for (var each : com.google.gson.JsonParser.parseReader(in).getAsJsonObject().getAsJsonArray("sources")) {
                        var source = each.getAsJsonObject();
                        switch (source.get("type").getAsString().replace("minecraft:", "")) {
                            case "single" -> {
                                var file = new ResourceLocation(source.get("resource").getAsString());
                                singles.put(source.has("sprite") ? new ResourceLocation(source.get("sprite").getAsString()) : file, file);
                            }
                            case "directory" -> FOLDERS.add(new String[] {source.get("source").getAsString(), source.get("prefix").getAsString()});
                            default -> {}
                        }
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    System.out.println("Sprites120: " + packs.getKey() + " of " + pack.sourcePackId() + " isn't read: " + e);
                }
            }
        }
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
    public static synchronized Object[] drawnAt(ResourceLocation atlas, float u, float v) {
        if (!atlas.getPath().startsWith("textures/atlas/")) return null;
        var stitched = stitchedAt(atlas, u, v);
        if (stitched != null) return stitched;
        ResourceLocation name = slot((int) Math.floor(u));
        return name == null ? null : new Object[] {file(name).withPath(p -> "textures/" + p + ".png"), (float) Math.floor(u), 1f, 0f, 1f};
    }

    /** A stand-in's pixels, which mods read colours from (Supplementaries' blackboard): its file's, else a blank 16x16. */
    private static com.mojang.blaze3d.platform.NativeImage pixels(ResourceLocation name) {
        try {
            var file = Loader120.get().clientResources().getResource(name.withPath(p -> "textures/" + p + ".png"));
            if (file.isPresent()) {
                try (var in = file.get().open()) {
                    return com.mojang.blaze3d.platform.NativeImage.read(in);
                }
            }
        } catch (java.io.IOException | RuntimeException | LinkageError e) {
            // Blank, then.
        }
        return new com.mojang.blaze3d.platform.NativeImage(16, 16, true);
    }

    /** How big a sprite is (one frame of an animated one), from the head of its file; 16x16 where there is none. */
    private static int[] size(ResourceLocation name) {
        try {
            var file = Loader120.get().clientResources().getResource(name.withPath(p -> "textures/" + p + ".png"));
            if (file.isEmpty()) return new int[] {16, 16};
            int width, height;
            try (var in = new java.io.DataInputStream(file.get().open())) {
                // PNG: eight bytes of signature, the header chunk's length and name, then the two.
                in.skipNBytes(16);
                width = in.readInt();
                height = in.readInt();
            }
            if (width <= 0 || height <= 0 || width > 16384 || height > 16384) return new int[] {16, 16};
            var animation = file.get().metadata()
                    .getSection(net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.SERIALIZER);
            if (animation.isPresent()) {
                var frame = animation.get().calculateFrameSize(width, height);
                return new int[] {frame.width(), frame.height()};
            }
            return new int[] {width, height};
        } catch (java.io.IOException | RuntimeException e) {
            return new int[] {16, 16};
        }
    }

    /**
     * The texture a sprite is drawn from, as Horizon names textures (`ns:textures/path.png`),
     * or null for a sprite this class did not make.
     */
    public static synchronized String texture(TextureAtlasSprite sprite) {
        ResourceLocation named = NAMES.get(sprite), name = named == null ? null : file(named);
        return name == null ? null : name.getNamespace() + ":textures/" + name.getPath() + ".png";
    }
}
