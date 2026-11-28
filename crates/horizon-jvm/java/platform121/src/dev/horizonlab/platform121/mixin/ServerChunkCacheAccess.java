package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.storage.DimensionDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ServerChunkCache.class)
public interface ServerChunkCacheAccess {
    @Mutable
    @Accessor("dataStorage")
    void horizon$setDataStorage(DimensionDataStorage storage);

    @Mutable
    @Accessor("level")
    void horizon$setLevel(net.minecraft.server.level.ServerLevel level);

    @Mutable
    @Accessor("chunkMap")
    void horizon$setChunkMap(net.minecraft.server.level.ChunkMap map);

    @Accessor("level")
    net.minecraft.server.level.ServerLevel horizon$getLevel();
}
