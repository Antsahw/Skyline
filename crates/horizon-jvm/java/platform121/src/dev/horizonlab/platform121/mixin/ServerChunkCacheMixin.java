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
