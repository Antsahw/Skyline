package dev.horizonlab.platform121.mixin;

import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a server's constructor sets that the mirror's (Server121) sets itself. */
@Mixin(MinecraftServer.class)
public interface MinecraftServerAccess {
    @Mutable
    @Accessor("registries")
    void horizon$setRegistries(LayeredRegistryAccess<RegistryLayer> registries);

    @Mutable
    @Accessor("levels")
    void horizon$setLevels(java.util.Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, net.minecraft.server.level.ServerLevel> levels);

    @Mutable
    @Accessor("worldData")
    void horizon$setWorldData(net.minecraft.world.level.storage.WorldData data);

    @Mutable
    @Accessor("scoreboard")
    void horizon$setScoreboard(net.minecraft.server.ServerScoreboard scoreboard);
}
