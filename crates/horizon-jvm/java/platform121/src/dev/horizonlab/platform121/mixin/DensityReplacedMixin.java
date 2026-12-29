package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Density121;
import org.spongepowered.asm.mixin.Mixin;

/** Marks the density functions {@code NoiseChunk.wrapNew} replaces ({@link Density121}). */
@Mixin(targets = {
        "net.minecraft.world.level.levelgen.DensityFunctions$Marker",
        "net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder",
        "net.minecraft.world.level.levelgen.DensityFunctions$BlendAlpha",
        "net.minecraft.world.level.levelgen.DensityFunctions$BlendOffset",
        "net.minecraft.world.level.levelgen.DensityFunctions$BeardifierMarker"})
public abstract class DensityReplacedMixin implements Density121.Replaced {}
