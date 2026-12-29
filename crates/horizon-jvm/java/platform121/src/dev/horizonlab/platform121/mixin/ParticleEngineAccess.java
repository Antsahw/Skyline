package dev.horizonlab.platform121.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** A particle made by its type's provider, in the engine's level, and not added to the engine. */
@Mixin(ParticleEngine.class)
public interface ParticleEngineAccess {
    @Invoker("makeParticle")
    <T extends ParticleOptions> Particle horizon$make(T options, double x, double y, double z, double vx, double vy, double vz);
}
