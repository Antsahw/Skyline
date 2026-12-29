package dev.horizonlab.platform120.mixin;

import dev.horizonlab.platform120.Density120;
import org.spongepowered.asm.mixin.Mixin;

/** Marks the density functions {@code NoiseChunk.wrapNew} replaces ({@link Density120}). */
@Mixin(targets = {
        "net.minecraft.world.level.levelgen.DensityFunctions$Marker",
        "net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder",
        "net.minecraft.world.level.levelgen.DensityFunctions$BlendAlpha",
        "net.minecraft.world.level.levelgen.DensityFunctions$BlendOffset",
        "net.minecraft.world.level.levelgen.DensityFunctions$BeardifierMarker"})
public abstract class DensityReplacedMixin implements Density120.Replaced {}
