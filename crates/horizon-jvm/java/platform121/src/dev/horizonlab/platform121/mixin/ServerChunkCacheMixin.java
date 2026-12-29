package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The only chunk caches in this runtime are the mirror levels' hollow ones (Mirror121): chunks are
 * Horizon's, so a position is always "there" for a mod that asks (a command, a feature), and a
 * chunk handed out is a stand-in that reads through to the level (StandInChunk121).
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
    /** As {@code hasChunk}: what is there runs (AE2 starts a network only where block entities tick). */
    @Inject(method = "isPositionTicking", at = @At("HEAD"), cancellable = true)
    private void horizon$ticking(long chunk, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(true);
    }

    @Inject(method = "hasChunk", at = @At("HEAD"), cancellable = true)
    private void horizon$hasChunk(int x, int z, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(true);
    }

    /**
     * A chunk asked for outright (not by its blocks, which the level answers): a stand-in, also
     * when asked only if it is loaded, as {@code hasChunk} says it is (Create's pipes take none
     * for an unloaded place and move nothing).
     */
    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$chunk(int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load,
            CallbackInfoReturnable<net.minecraft.world.level.chunk.ChunkAccess> cir) {
        var level = ((dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) this).horizon$getLevel();
        cir.setReturnValue(dev.horizonlab.platform121.Mirror121.standInChunk(level, x, z));
    }

    /** A chunk asked for later (a waystone's teleport loads where it goes): here at once. */
    @Inject(method = "getChunkFuture", at = @At("HEAD"), cancellable = true)
    private void horizon$chunkLater(int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load,
            CallbackInfoReturnable<java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>> cir) {
        var level = ((dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) this).horizon$getLevel();
        cir.setReturnValue(java.util.concurrent.CompletableFuture.completedFuture(net.minecraft.server.level.ChunkResult.of(
                dev.horizonlab.platform121.Mirror121.standInChunk(level, x, z))));
    }

    @Inject(method = "getChunkNow", at = @At("HEAD"), cancellable = true)
    private void horizon$chunkNow(int x, int z, CallbackInfoReturnable<net.minecraft.world.level.chunk.LevelChunk> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.Mirror121.standInChunk(
                ((dev.horizonlab.platform121.mixin.ServerChunkCacheAccess) this).horizon$getLevel(), x, z));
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
        // What its block entity shows clients may have changed though it saves nothing of it (Create says it here).
        var level = ((ServerChunkCache) (Object) this).getLevel();
        if (level != null) dev.horizonlab.platform121.Mirror121.updated((net.minecraft.world.level.Level) level, pos);
        ci.cancel();
    }

    /** The same for a light change at a section (a lamp's): Horizon lights its own world. */
    @Inject(method = "onLightUpdate", at = @At("HEAD"), cancellable = true, require = 0)
    private void horizon$lightUpdate(net.minecraft.world.level.LightLayer layer, net.minecraft.core.SectionPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ci.cancel();
    }

    /** To those who watch an entity: a mod's own packet to every player in the level, vanilla's is Horizon's to send. */
    private void horizon$watched(net.minecraft.network.protocol.Packet<?> packet) {
        if (!(packet instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket)) {
            dev.horizonlab.platform121.Dropped121.note(dev.horizonlab.platform121.Dropped121.Kind.EXPECTED, "packet about an entity " + packet.type().id(), "vanilla's own");
            return;
        }
        var level = ((net.minecraft.server.level.ServerChunkCache) (Object) this).getLevel();
        for (var player : dev.horizonlab.platform121.Mirror121.present(level)) dev.horizonlab.platform121.Mirror121.sentToPlayer(player, packet);
    }

    @Inject(method = "broadcast", at = @At("HEAD"), cancellable = true)
    private void horizon$broadcast(net.minecraft.world.entity.Entity entity, net.minecraft.network.protocol.Packet<?> packet,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        horizon$watched(packet);
        ci.cancel();
    }

    @Inject(method = "broadcastAndSend", at = @At("HEAD"), cancellable = true)
    private void horizon$broadcastAndSend(net.minecraft.world.entity.Entity entity, net.minecraft.network.protocol.Packet<?> packet,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        horizon$watched(packet);
        ci.cancel();
    }

    /** Chunk tickets, vanilla's and the loader's form of them: the mirror loads no chunks, Horizon does (Tickets121). */
    private void horizon$ticket(net.minecraft.server.level.TicketType<?> type, net.minecraft.world.level.ChunkPos pos, int distance,
            Object key, boolean on) {
        if (((net.minecraft.server.level.ServerChunkCache) (Object) this).getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
            dev.horizonlab.platform121.Tickets121.ticket(level, type, pos, distance, key, on);
        }
    }

    @Inject(method = "addRegionTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$addTicket(net.minecraft.server.level.TicketType<?> type, net.minecraft.world.level.ChunkPos pos, int distance,
            Object key, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        horizon$ticket(type, pos, distance, key, true);
        ci.cancel();
    }

    @Inject(method = "addRegionTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;Z)V", at = @At("HEAD"), cancellable = true, require = 0, expect = 0, remap = false)
    private void horizon$addLoadersTicket(net.minecraft.server.level.TicketType<?> type, net.minecraft.world.level.ChunkPos pos, int distance,
            Object key, boolean ticks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        horizon$ticket(type, pos, distance, key, true);
        ci.cancel();
    }

    @Inject(method = "removeRegionTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$removeTicket(net.minecraft.server.level.TicketType<?> type, net.minecraft.world.level.ChunkPos pos, int distance,
            Object key, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        horizon$ticket(type, pos, distance, key, false);
        ci.cancel();
    }

    @Inject(method = "removeRegionTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;Z)V", at = @At("HEAD"), cancellable = true, require = 0, expect = 0, remap = false)
    private void horizon$removeLoadersTicket(net.minecraft.server.level.TicketType<?> type, net.minecraft.world.level.ChunkPos pos, int distance,
            Object key, boolean ticks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        horizon$ticket(type, pos, distance, key, false);
        ci.cancel();
    }

    /** A chunk a mod keeps loaded (a chunk loader): Horizon keeps it. */
    @Inject(method = "updateChunkForced", at = @At("HEAD"), cancellable = true)
    private void horizon$forced(net.minecraft.world.level.ChunkPos pos, boolean on, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        dev.horizonlab.platform121.Mirror121.forceChunk(((net.minecraft.server.level.ServerChunkCache) (Object) this).getLevel(), pos, on);
        ci.cancel();
    }

    /** Whom a player sees chunks with is Horizon's: nothing to move here. */
    @Inject(method = "move", at = @At("HEAD"), cancellable = true)
    private void horizon$moved(net.minecraft.server.level.ServerPlayer player, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ci.cancel();
    }
}
