package dev.horizonlab.platform121;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.systems.RenderSystem;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * The particle engine of a client that was never started (Fabric's; NeoForge's own has one): vanilla's, with the makers
 * the mods registered, and each particle's pictures by name as its file lists them. Nothing is stitched or uploaded:
 * what a particle draws goes to Horizon ({@link Particles121}).
 */
final class ParticleEngine121 {
    private ParticleEngine121() {}

    static void make(Minecraft client, ResourceManager resources) {
        if (client.particleEngine != null) return;
        try {
            // Asked of the graphics card, if it isn't known: there is none here.
            for (var field : RenderSystem.class.getDeclaredFields()) {
                if (field.getType() != int.class || !Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) continue;
                field.setAccessible(true);
                if (field.getInt(null) == -1) field.setInt(null, 16384);
            }
            var textures = Mirror121.make(TextureManager.class);
            for (var field : TextureManager.class.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                Object empty = field.getType() == Map.class ? new HashMap<>() : field.getType() == Set.class ? new HashSet<>()
                        : field.getType() == ResourceManager.class ? resources : null;
                if (empty != null) Mirror121.unsafe().putObject(textures, Mirror121.unsafe().objectFieldOffset(field), empty);
            }
            var engine = new ParticleEngine(null, textures);
            int named = pictures(engine, resources);
            Client121.put(client, Minecraft.class, ParticleEngine.class, engine);
            System.out.println("ParticleEngine121: " + named + " kind(s) of particle with pictures");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            System.out.println("ParticleEngine121: no particle engine: " + e);
        }
    }

    /** Each registered sprite set's pictures, from its {@code particles/<name>.json}. */
    private static int pictures(ParticleEngine engine, ResourceManager resources) throws ReflectiveOperationException {
        Map<?, ?> sets = null;
        for (var field : ParticleEngine.class.getDeclaredFields()) {
            if (field.getType() != Map.class || Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            var map = (Map<?, ?>) field.get(engine);
            if (map != null && map.keySet().stream().anyMatch(ResourceLocation.class::isInstance)) sets = map;
        }
        if (sets == null) return 0;
        var files = FileToIdConverter.json("particles");
        var atlas = Sprites121.atlas(TextureAtlas.LOCATION_PARTICLES);
        int named = 0;
        for (var file : files.listMatchingResources(resources).entrySet()) {
            var set = sets.get(files.fileToId(file.getKey()));
            if (set == null) continue;
            List<TextureAtlasSprite> sprites = new ArrayList<>();
            try (var in = file.getValue().openAsReader()) {
                var listed = JsonParser.parseReader(in).getAsJsonObject().getAsJsonArray("textures");
                if (listed == null) continue;
                for (var name : listed) sprites.add(atlas.apply(ResourceLocation.parse(name.getAsString()).withPrefix("particle/")));
            } catch (java.io.IOException | RuntimeException e) {
                continue;
            }
            for (var field : set.getClass().getDeclaredFields()) {
                if (field.getType() != List.class) continue;
                field.setAccessible(true);
                field.set(set, sprites);
                named++;
                break;
            }
        }
        return named;
    }
}
