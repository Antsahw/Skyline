package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Mirror121;
import dev.horizonlab.platform121.MirrorSection121;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.BulkSectionAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** An ore vein asks the level's chunk for its section; a mirror level has none: the level itself is the section. */
@Mixin(BulkSectionAccess.class)
public class BulkSectionAccessMixin {
    @Shadow
    @org.spongepowered.asm.mixin.Final
    private LevelAccessor level;

    @Inject(method = "getSection", at = @At("HEAD"), cancellable = true)
    private void horizon$section(BlockPos pos, CallbackInfoReturnable<LevelChunkSection> cir) {
        if (level instanceof Level l && Mirror121.isMirror(l)) {
            var biomes = dev.horizonlab.platform121.Worldgen121.biomes();
            cir.setReturnValue(new MirrorSection121(biomes, l, pos));
        }
    }
}
