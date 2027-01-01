package dev.horizonlab.platform120;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;

/**
 * A mod's particles whose look is in their options (a colour, an axis, an item), which Horizon has
 * no numbers for: the mod's own particle is made, ticked and drawn here, with what the mods draw in
 * the world ({@link World120}).
 */
final class Particles120 {
    private Particles120() {}

    /** Past this a level takes no more, as a flood of them would be sent every tick. */
    private static final int MOST = 400;
    private static final double FAR = 48 * 48;
    private static final Map<ServerLevel, Alive> LEVELS = new IdentityHashMap<>();
    private static final java.util.Set<String> FAILED = new java.util.HashSet<>();

    private static final class Alive {
        final List<Particle> all = new ArrayList<>();
        long ticked = Long.MIN_VALUE;
    }

    /** `count` of them as the particles packet says it: 0 is one with that velocity. */
    static void add(ServerLevel level, ParticleOptions options, double x, double y, double z, int count,
            double dx, double dy, double dz, double speed) {
        var engine = net.minecraft.client.Minecraft.getInstance().particleEngine;
        if (engine == null) return;
        var alive = LEVELS.computeIfAbsent(level, l -> new Alive());
        var random = level.getRandom();
        for (int i = 0; i < Math.max(1, Math.min(count, 64)) && alive.all.size() < MOST; i++) {
            double px = x, py = y, pz = z, vx = dx * speed, vy = dy * speed, vz = dz * speed;
            if (count > 0) {
                px += random.nextGaussian() * dx;
                py += random.nextGaussian() * dy;
                pz += random.nextGaussian() * dz;
                vx = random.nextGaussian() * speed;
                vy = random.nextGaussian() * speed;
                vz = random.nextGaussian() * speed;
            }
            var particle = make(engine, level, options, px, py, pz, vx, vy, vz);
            if (particle == null) return;
            alive.all.add(particle);
        }
    }

    private static Particle make(net.minecraft.client.particle.ParticleEngine engine, ServerLevel level, ParticleOptions options,
            double x, double y, double z, double vx, double vy, double vz) {
        try {
            Allocate.put(engine, net.minecraft.client.particle.ParticleEngine.class,
                    net.minecraft.client.multiplayer.ClientLevel.class, Hud120.clientLevel(level));
            return ((dev.horizonlab.platform120.mixin.ParticleEngineAccess) engine).horizon$make(options, x, y, z, vx, vy, vz);
        } catch (RuntimeException | LinkageError e) {
            failed(options.getClass().getName(), e);
            return null;
        }
    }

    private static void failed(String what, Throwable e) {
        if (FAILED.add(what + e.getClass())) {
            Mirror120.log(what + " failed: " + e);
            var at = e.getStackTrace();
            for (int i = 0; i < Math.min(at.length, 5); i++) Mirror120.log("    at " + at[i]);
        }
    }

    /** Those of `level` near the camera, ticked once a game tick whoever looks, into `into`. */
    static void draw(ServerLevel level, Camera camera, World120.Sink into) {
        var alive = LEVELS.get(level);
        if (alive == null || alive.all.isEmpty()) return;
        long now = level.getGameTime();
        if (alive.ticked != now) {
            alive.ticked = now;
            alive.all.removeIf(p -> {
                try {
                    p.tick();
                    return !p.isAlive();
                } catch (RuntimeException | LinkageError e) {
                    failed(p.getClass().getName(), e);
                    return true;
                }
            });
        }
        var eye = camera.getPosition();
        for (var particle : alive.all) {
            if (particle.getRenderType() == ParticleRenderType.NO_RENDER || particle.getRenderType() == ParticleRenderType.CUSTOM) continue;
            if (particle.getBoundingBox().getCenter().distanceToSqr(eye) > FAR) continue;
            TextureAtlasSprite sprite = particle instanceof TextureSheetParticle sheet
                    ? ((dev.horizonlab.platform120.mixin.TextureSheetParticleAccess) sheet).horizon$sprite() : null;
            String texture = null;
            if (sprite != null) {
                var name = sprite.contents().name();
                boolean ours = particle.getRenderType() != ParticleRenderType.TERRAIN_SHEET;
                texture = name.getNamespace() + ":textures/" + (ours ? "particle/" : "") + name.getPath() + ".png";
            }
            var out = into.quads(texture);
            try {
                particle.render(sprite == null ? out : new Unstitched(out, sprite), camera, 1f);
            } catch (RuntimeException | LinkageError e) {
                failed(particle.getClass().getName(), e);
            }
        }
    }

    /** UVs on the atlas put back on the sprite's own picture. */
    private record Unstitched(VertexConsumer to, TextureAtlasSprite sprite) implements VertexConsumer {
        @Override public VertexConsumer vertex(double x, double y, double z) { to.vertex(x, y, z); return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) { to.color(r, g, b, a); return this; }
        @Override public VertexConsumer uv(float u, float v) {
            float w = sprite.getU1() - sprite.getU0(), h = sprite.getV1() - sprite.getV0();
            to.uv(w == 0 ? 0 : (u - sprite.getU0()) / w, h == 0 ? 0 : (v - sprite.getV0()) / h);
            return this;
        }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { to.normal(x, y, z); return this; }
        @Override public void endVertex() { to.endVertex(); }
        @Override public void defaultColor(int r, int g, int b, int a) { to.defaultColor(r, g, b, a); }
        @Override public void unsetDefaultColor() { to.unsetDefaultColor(); }
    }
}
