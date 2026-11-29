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

    @Inject(method = "levelEvent", at = @At("HEAD"), cancellable = true)
    private void horizon$levelEvent(net.minecraft.world.entity.player.Player except, int type, BlockPos pos, int data, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
    }

    @Inject(method = "gameEvent(Lnet/minecraft/core/Holder;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/gameevent/GameEvent$Context;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$gameEvent(net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
            net.minecraft.world.phys.Vec3 pos, net.minecraft.world.level.gameevent.GameEvent.Context context, CallbackInfo ci) {
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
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
        if (dev.horizonlab.platform121.Mirror121.isMirror((ServerLevel) (Object) this)) ci.cancel();
    }
}
