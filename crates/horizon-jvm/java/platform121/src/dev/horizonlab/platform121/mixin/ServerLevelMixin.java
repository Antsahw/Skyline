package dev.horizonlab.platform121.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import dev.horizonlab.platform121.Mirror121;

/**
 * What a server level sends to its players (sounds, level events, game events) goes to Horizon,
 * whose world has the players; a mirror level has no player list to broadcast on. Quiet for now.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/player/Player;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$sound(net.minecraft.world.entity.player.Player except, double x, double y, double z,
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound, net.minecraft.sounds.SoundSource source,
            float volume, float pitch, long seed, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) {
            dev.horizonlab.platform121.Mirror121.sound((ServerLevel) (Object) this, x, y, z, sound, source, volume, pitch);
            ci.cancel();
        }
    }

    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$entitySound(net.minecraft.world.entity.player.Player except, net.minecraft.world.entity.Entity entity,
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound, net.minecraft.sounds.SoundSource source,
            float volume, float pitch, long seed, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) {
            dev.horizonlab.platform121.Mirror121.sound((ServerLevel) (Object) this, entity.getX(), entity.getY(), entity.getZ(),
                    sound, source, volume, pitch);
            ci.cancel();
        }
    }

    /** Particles a mod sends its players (a pot's steam, a mob's hearts): Horizon sends them. */
    @Inject(method = "sendParticles(Lnet/minecraft/core/particles/ParticleOptions;DDDIDDDD)I", at = @At("HEAD"), cancellable = true)
    private void horizon$particles(net.minecraft.core.particles.ParticleOptions options, double x, double y, double z,
            int count, double dx, double dy, double dz, double speed, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Integer> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) {
            dev.horizonlab.platform121.Mirror121.particles((ServerLevel) (Object) this, options, x, y, z, count, dx, dy, dz, speed);
            cir.setReturnValue(0);
        }
    }

    @Inject(method = "blockEvent", at = @At("HEAD"), cancellable = true)
    private void horizon$blockEvent(BlockPos pos, net.minecraft.world.level.block.Block block, int a, int b, CallbackInfo ci) {
        var level = (ServerLevel) (Object) this;
        if (!dev.horizonlab.platform121.Mirror121.isMirror(level)) return;
        ci.cancel();
        dev.horizonlab.platform121.BlockEvents121.ask(level, pos, block, a, b);
    }

    @Inject(method = "levelEvent", at = @At("HEAD"), cancellable = true)
    private void horizon$levelEvent(net.minecraft.world.entity.player.Player except, int type, BlockPos pos, int data, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
    }

    @Inject(method = "gameEvent(Lnet/minecraft/core/Holder;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/gameevent/GameEvent$Context;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$gameEvent(net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
            net.minecraft.world.phys.Vec3 pos, net.minecraft.world.level.gameevent.GameEvent.Context context, CallbackInfo ci) {
        var level = (ServerLevel) (Object) this;
        if (!dev.horizonlab.platform121.Mirror121.isMirror(level)) return;
        ci.cancel();
        try {
            dev.horizonlab.platform121.Loader121.get().gameEvent(level, event, pos, context);
        } catch (RuntimeException | LinkageError e) {
            dev.horizonlab.platform121.Dropped121.note(dev.horizonlab.platform121.Dropped121.Kind.FAILED, "a listener of game events", String.valueOf(e));
        }
    }

    /** The cracks of a block a machine breaks (a drill): Horizon tells its players. */
    @Inject(method = "destroyBlockProgress", at = @At("HEAD"), cancellable = true)
    private void horizon$cracks(int by, BlockPos pos, int progress, CallbackInfo ci) {
        var level = (ServerLevel) (Object) this;
        if (!dev.horizonlab.platform121.Mirror121.isMirror(level)) return;
        ci.cancel();
        dev.horizonlab.platform121.Mirror121.cracks(level, by, pos, progress);
    }

    /** Neighbour updates are Horizon's to run: ServerLevel's own versions go through an updater a mirror level has not got. */
    @Inject(method = "updateNeighborsAt", at = @At("HEAD"), cancellable = true)
    private void horizon$neighbours(BlockPos pos, net.minecraft.world.level.block.Block block, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
    }

    @Inject(method = "updateNeighborsAtExceptFromFacing", at = @At("HEAD"), cancellable = true)
    private void horizon$neighboursExcept(BlockPos pos, net.minecraft.world.level.block.Block block,
            net.minecraft.core.Direction side, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
    }

    @Inject(method = "neighborChanged(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$neighbourChanged(BlockPos pos, net.minecraft.world.level.block.Block block, BlockPos from, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
    }

    /** A mod telling one of its blocks at once (Create's cart assembler looks for redstone as it is placed). */
    @Inject(method = "neighborChanged(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos;Z)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$stateChanged(net.minecraft.world.level.block.state.BlockState state, BlockPos pos,
            net.minecraft.world.level.block.Block block, BlockPos from, boolean moving, CallbackInfo ci) {
        var level = (ServerLevel) (Object) this;
        if (!dev.horizonlab.platform121.Mirror121.isMirror(level)) return;
        ci.cancel();
        if (dev.horizonlab.platform121.Mirror121.modded(state)) state.handleNeighborChanged(level, pos, block, from, moving);
    }

    /** A mirror level has no entity manager: nobody is in it (Horizon owns the entities). */
    @Inject(method = "getEntities()Lnet/minecraft/world/level/entity/LevelEntityGetter;", at = @At("HEAD"), cancellable = true)
    private void horizon$entities(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.world.level.entity.LevelEntityGetter<net.minecraft.world.entity.Entity>> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) {
            cir.setReturnValue(dev.horizonlab.platform121.Mirror121.entities((ServerLevel) (Object) this));
        }
    }

    /** ServerLevel's own addFreshEntity (it overrides Level's): the same, Horizon's. */
    @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$addEntity(net.minecraft.world.entity.Entity entity,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) {
            cir.setReturnValue(dev.horizonlab.platform121.Mirror121.addEntity((ServerLevel) (Object) this, entity));
        }
    }

    /** A mirror level has no raids: Horizon has none to hand the mods yet. */
    /** A mirror level's points of interest (Mirror121.poi): its chunk map has none. */
    @Inject(method = "getPoiManager", at = @At("HEAD"), cancellable = true)
    private void horizon$poi(CallbackInfoReturnable<net.minecraft.world.entity.ai.village.poi.PoiManager> cir) {
        var level = (ServerLevel) (Object) this;
        var poi = dev.horizonlab.platform121.Mirror121.isMirror(level) ? dev.horizonlab.platform121.Mirror121.poi(level) : null;
        if (poi != null) cir.setReturnValue(poi);
    }

    @Inject(method = "getRaidAt", at = @At("HEAD"), cancellable = true)
    private void horizon$raidAt(BlockPos pos, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.world.entity.raid.Raid> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) cir.setReturnValue(null);
    }

    /** Spawn protection is the server's; a mirror level lets the mods' code interact. */
    @Inject(method = "mayInteract", at = @At("HEAD"), cancellable = true)
    private void horizon$mayInteract(net.minecraft.world.entity.player.Player player, BlockPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) cir.setReturnValue(true);
    }

    /** A mirror level's players are Horizon's in it this tick (Mirror121.tickEntities). */
    @Inject(method = "players", at = @At("HEAD"), cancellable = true)
    private void horizon$players(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.List<net.minecraft.server.level.ServerPlayer>> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) {
            cir.setReturnValue(dev.horizonlab.platform121.Mirror121.present((ServerLevel) (Object) this));
        }
    }



    /**
     * A block's change told to those watching it and to the mobs pathing over it
     * (sendBlockUpdated: a cooking pot's contents, a machine's state): a mirror level has neither
     * (its chunk map and path cache are never made, and it threw, taking the click or the tick
     * with it); Horizon tells its own players and mobs.
     */
    @org.spongepowered.asm.mixin.injection.Inject(method = "sendBlockUpdated", at = @org.spongepowered.asm.mixin.injection.At("HEAD"), cancellable = true)
    private void horizon$sendBlockUpdated(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState old,
            net.minecraft.world.level.block.state.BlockState now, int flags,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) return;
        dev.horizonlab.platform121.Mirror121.updated((ServerLevel) (Object) this, pos);
        ci.cancel();
    }

    /** Every place of a mirror level ticks: it has no chunks of its own to wait for (a train's carriage asks before it appears). */
    @Inject(method = "isPositionEntityTicking", at = @At("HEAD"), cancellable = true)
    private void horizon$ticks(net.minecraft.core.BlockPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) cir.setReturnValue(((ServerLevel) (Object) this).isLoaded(pos));
    }

    @Inject(method = "shouldTickBlocksAt", at = @At("HEAD"), cancellable = true)
    private void horizon$blocksTick(long chunk, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) cir.setReturnValue(((ServerLevel) (Object) this).getChunkSource().isPositionTicking(chunk));
    }

    @Inject(method = {"areEntitiesLoaded", "isPositionTickingWithEntitiesLoaded"}, at = @At("HEAD"), cancellable = true)
    private void horizon$entitiesLoaded(long chunk,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) cir.setReturnValue(true);
    }

    /** The other ways an entity is added (kept UUID, with passengers): as addFreshEntity's. */
    @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$added(net.minecraft.world.entity.Entity entity,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        var level = (ServerLevel) (Object) this;
        if (dev.horizonlab.platform121.Mirror121.isMirror(level)) cir.setReturnValue(level.addFreshEntity(entity));
    }

    @Inject(method = "tryAddFreshEntityWithPassengers", at = @At("HEAD"), cancellable = true)
    private void horizon$addedWithPassengers(net.minecraft.world.entity.Entity entity,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        var level = (ServerLevel) (Object) this;
        if (!dev.horizonlab.platform121.Mirror121.isMirror(level)) return;
        entity.getSelfAndPassengers().forEach(level::addFreshEntity);
        cir.setReturnValue(true);
    }

    @Inject(method = "addPlayer", at = @At("HEAD"), cancellable = true)
    private void horizon$player(net.minecraft.server.level.ServerPlayer player, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (!dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) return;
        dev.horizonlab.platform121.Mirror121.playerAdded((ServerLevel) (Object) this, player);
        ci.cancel();
    }

    /** Points of interest (a bed, a bell, a bee nest set down by a mod) are kept by Horizon, as its blocks change. */
    @Inject(method = "onBlockStateChange", at = @At("HEAD"), cancellable = true)
    private void horizon$noPoints(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState before,
            net.minecraft.world.level.block.state.BlockState after, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
    }
}
