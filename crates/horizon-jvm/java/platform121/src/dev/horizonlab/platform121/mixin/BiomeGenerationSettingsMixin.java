package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Worldgen121;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A feature's biome filter asks the biome whether it lists the feature. Which biomes a mod's
 * features go in (its biome modifications) is Horizon's to decide, over its own biomes; when
 * Horizon hands a feature here to place, the biome has said yes.
 */
@Mixin(BiomeGenerationSettings.class)
public class BiomeGenerationSettingsMixin {
    @Inject(method = "hasFeature", at = @At("HEAD"), cancellable = true)
    private void horizon$hasFeature(PlacedFeature feature, CallbackInfoReturnable<Boolean> cir) {
        if (Worldgen121.placing()) cir.setReturnValue(true);
    }
}
