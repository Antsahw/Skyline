package dev.horizonlab.platform121.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ServerLevel.class)
public interface ServerLevelAccess {
    @Mutable
    @Accessor("server")
    void horizon$setServer(MinecraftServer server);

    @Mutable
    @Accessor("serverLevelData")
    void horizon$setServerLevelData(net.minecraft.world.level.storage.ServerLevelData data);
}
