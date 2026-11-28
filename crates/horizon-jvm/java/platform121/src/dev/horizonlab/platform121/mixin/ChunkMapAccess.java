package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkMap.class)
public interface ChunkMapAccess {
    @Mutable
    @Accessor("worldGenContext")
    void horizon$setWorldGenContext(net.minecraft.world.level.chunk.status.WorldGenContext context);
}
