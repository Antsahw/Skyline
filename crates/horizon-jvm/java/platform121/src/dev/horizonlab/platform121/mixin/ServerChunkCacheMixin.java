package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The only chunk caches in this runtime are the mirror levels' hollow ones (Mirror121): chunks are
 * Horizon's, so a position is always "there" for a mod that asks (a command, a feature), and no
 * chunk object is ever handed out.
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
    @Inject(method = "hasChunk", at = @At("HEAD"), cancellable = true)
    private void horizon$hasChunk(int x, int z, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(true);
    }

    /**
     * A chunk asked for outright (not by its blocks, which the level answers): an empty stand-in
     * at its place, kept a while, rather than a load the hollow cache can't do (it threw).
     */
    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$chunk(int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load,
            CallbackInfoReturnable<net.minecraft.world.level.chunk.ChunkAccess> cir) {
        var level = ((dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) this).horizon$getLevel();
        cir.setReturnValue(load ? dev.horizonlab.platform121.Mirror121.standInChunk(level, x, z) : null);
    }

    @Inject(method = "getChunkNow", at = @At("HEAD"), cancellable = true)
    private void horizon$chunkNow(int x, int z, CallbackInfoReturnable<net.minecraft.world.level.chunk.LevelChunk> cir) {
        cir.setReturnValue(null);
    }

    @Inject(method = "getLightEngine()Lnet/minecraft/server/level/ThreadedLevelLightEngine;", at = @At("HEAD"), cancellable = true)
    private void horizon$light(CallbackInfoReturnable<net.minecraft.server.level.ThreadedLevelLightEngine> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.Mirror121.lightEngine(
                ((dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) this).horizon$getLevel()));
    }

    /** The generator a mod's feature filters ask the chunk source for (cave filters read its bottom). */
    @Inject(method = "getGenerator", at = @At("HEAD"), cancellable = true)
    private void horizon$generator(CallbackInfoReturnable<net.minecraft.world.level.chunk.ChunkGenerator> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.Worldgen121.generator());
    }

    /**
     * A block changed (sendBlockUpdated: a cooking pot's contents, a waystone made): the mirror
     * level has no chunk map to look the chunk up in (it threw, and took the click, the tick or
     * the feature with it); Horizon sends block and block entity changes itself.
     */
    @Inject(method = "blockChanged", at = @At("HEAD"), cancellable = true)
    private void horizon$blockChanged(net.minecraft.core.BlockPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ci.cancel();
    }

    /** The same for a light change at a section (a lamp's): Horizon lights its own world. */
    @Inject(method = "onLightUpdate", at = @At("HEAD"), cancellable = true, require = 0)
    private void horizon$lightUpdate(net.minecraft.world.level.LightLayer layer, net.minecraft.core.SectionPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ci.cancel();
    }

    /** Nobody watches a mirror level's chunks: what would be sent to those who do is Horizon's. */
    @Inject(method = "broadcast", at = @At("HEAD"), cancellable = true)
    private void horizon$broadcast(net.minecraft.world.entity.Entity entity, net.minecraft.network.protocol.Packet<?> packet,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "broadcastAndSend", at = @At("HEAD"), cancellable = true)
    private void horizon$broadcastAndSend(net.minecraft.world.entity.Entity entity, net.minecraft.network.protocol.Packet<?> packet,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ci.cancel();
    }
}
