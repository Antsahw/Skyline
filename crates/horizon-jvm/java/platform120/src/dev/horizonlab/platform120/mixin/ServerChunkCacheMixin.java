package dev.horizonlab.platform120.mixin;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A mirror level's chunk source holds no chunks: the blocks are Horizon's, read one at a time
 * (Mirror120), and this source exists only for the saved data a mod keeps on the level.
 *
 * <p>It is made without its constructor, so its chunk map is null. Vanilla and mods ask it for
 * chunks on the way through code that has nothing to do with them ({@code BlockEntity.setChanged}
 * asks {@code hasChunkAt} twice), and every one of those would be a NullPointerException. A
 * position is always "there", as {@code Level.isLoaded} says, and a chunk handed out is a
 * stand-in that reads through to the level (StandInChunk120).
 */
@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheMixin {
    @org.spongepowered.asm.mixin.Shadow
    @org.spongepowered.asm.mixin.Final
    net.minecraft.server.level.ServerLevel level;

    /** As {@code hasChunk}: what is there runs (AE2 starts a network only where block entities tick). */
    @Inject(method = "isPositionTicking", at = @At("HEAD"), cancellable = true)
    private void horizon$ticking(long chunk, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(level != null);
    }

    @Inject(method = "hasChunk", at = @At("HEAD"), cancellable = true)
    private void horizon$hasChunk(int x, int z, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(level != null);
    }

    @Inject(method = "getChunkNow", at = @At("HEAD"), cancellable = true)
    private void horizon$chunkNow(int x, int z, CallbackInfoReturnable<LevelChunk> cir) {
        cir.setReturnValue(level == null ? null : dev.horizonlab.platform120.Mirror120.standInChunk(level, x, z));
    }

    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$chunk(int x, int z, net.minecraft.world.level.chunk.ChunkStatus status,
            boolean require, CallbackInfoReturnable<ChunkAccess> cir) {
        // Also when asked only if it is loaded, as the level says it is (isLoaded): Create's pipes
        // take none for an unloaded place and move nothing. Marks on it go nowhere; its blocks are
        // written through the level, which is Horizon's world.
        cir.setReturnValue(level == null ? null : dev.horizonlab.platform120.Mirror120.standInChunk(level, x, z));
    }

    /** A chunk asked for later (a teleport loads where it goes): here at once. */
    @Inject(method = "getChunkFuture", at = @At("HEAD"), cancellable = true)
    private void horizon$chunkLater(int x, int z, net.minecraft.world.level.chunk.ChunkStatus status, boolean load,
            CallbackInfoReturnable<java.util.concurrent.CompletableFuture<com.mojang.datafixers.util.Either<ChunkAccess, net.minecraft.server.level.ChunkHolder.ChunkLoadingFailure>>> cir) {
        if (level == null) return;
        cir.setReturnValue(java.util.concurrent.CompletableFuture.completedFuture(com.mojang.datafixers.util.Either.left(
                dev.horizonlab.platform120.Mirror120.standInChunk(level, x, z))));
    }

    /**
     * Packets about an entity to the players tracking it (a mob hurt, a mob's event): a mirror
     * level tracks nobody; Horizon draws the mods' entities from their snapshots (Entities120).
     */
    @Inject(method = {"broadcast", "broadcastAndSend"}, at = @At("HEAD"), cancellable = true)
    private void horizon$broadcast(net.minecraft.world.entity.Entity entity, net.minecraft.network.protocol.Packet<?> packet, CallbackInfo ci) {
        // A mod's own goes to every player in the level.
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket) {
            for (var player : ((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel()).players()) player.connection.send(packet);
        } else {
            dev.horizonlab.platform120.Dropped120.note(dev.horizonlab.platform120.Dropped120.Kind.EXPECTED, "packet about an entity " + packet.getClass().getSimpleName(), "vanilla's own");
        }
        ci.cancel();
    }

    @Inject(method = "getGenerator", at = @At("HEAD"), cancellable = true)
    private void horizon$generator(CallbackInfoReturnable<net.minecraft.world.level.chunk.ChunkGenerator> cir) {
        if (level != null) cir.setReturnValue(dev.horizonlab.platform120.Worldgen120.generatorOf(level));
    }

    /** A mirror level tracks no entity: one added or removed changes nothing here. */
    @Inject(method = {"addEntity", "removeEntity"}, at = @At("HEAD"), cancellable = true)
    private void horizon$track(CallbackInfo ci) {
        ci.cancel();
    }

    /** Chunk tickets, vanilla's and the loader's form of them: the mirror loads no chunks, Horizon does (Tickets120). */
    private void horizon$ticket(net.minecraft.server.level.TicketType<?> type, net.minecraft.world.level.ChunkPos pos, int distance,
            Object key, boolean on) {
        if (((net.minecraft.server.level.ServerChunkCache) (Object) this).getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
            dev.horizonlab.platform120.Tickets120.ticket(level, type, pos, distance, key, on);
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

    /**
     * A block changed for those who see it: Horizon sends blocks itself, but what its block entity shows clients may have
     * changed though it saves nothing of it (Create says it here, not by sendBlockUpdated).
     */
    @org.spongepowered.asm.mixin.injection.Inject(method = "blockChanged", at = @org.spongepowered.asm.mixin.injection.At("HEAD"), cancellable = true)
    private void horizon$blockChanged(net.minecraft.core.BlockPos pos, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        var level = ((net.minecraft.server.level.ServerChunkCache) (Object) this).getLevel();
        if (level instanceof net.minecraft.server.level.ServerLevel mirror) dev.horizonlab.platform120.Mirror120.updated(mirror, pos);
        ci.cancel();
    }

    /** A chunk a mod keeps loaded (a chunk loader): Horizon keeps it. */
    @Inject(method = "updateChunkForced", at = @At("HEAD"), cancellable = true)
    private void horizon$forced(net.minecraft.world.level.ChunkPos pos, boolean on, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        dev.horizonlab.platform120.Mirror120.forceChunk(((net.minecraft.server.level.ServerChunkCache) (Object) this).getLevel(), pos, on);
        ci.cancel();
    }

    /** Whom a player sees chunks with is Horizon's: nothing to move here. */
    @Inject(method = "move", at = @At("HEAD"), cancellable = true)
    private void horizon$moved(net.minecraft.server.level.ServerPlayer player, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        ci.cancel();
    }
}
