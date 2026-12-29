package dev.horizonlab.platform120.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * What a mirror level can't do without a server and chunks behind it. Sounds and particles go
 * to Horizon, which sends them to its players; level events are Horizon's to play (a later
 * step sends them); neighbour updates and scheduled ticks are Horizon's to run.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Inject(method = "levelEvent", at = @At("HEAD"), cancellable = true)
    private void horizon$levelEvent(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "gameEvent", at = @At("HEAD"), cancellable = true)
    private void horizon$gameEvent(net.minecraft.world.level.gameevent.GameEvent event, net.minecraft.world.phys.Vec3 pos,
            net.minecraft.world.level.gameevent.GameEvent.Context context, CallbackInfo ci) {
        ci.cancel();
        try {
            dev.horizonlab.platform120.Loader120.get().gameEvent((ServerLevel) (Object) this, event, pos, context);
        } catch (RuntimeException | LinkageError e) {
            dev.horizonlab.platform120.Dropped120.note(dev.horizonlab.platform120.Dropped120.Kind.FAILED, "a listener of game events", String.valueOf(e));
        }
    }

    @Inject(method = "sendBlockUpdated", at = @At("HEAD"), cancellable = true)
    private void horizon$blockUpdated(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState before,
            net.minecraft.world.level.block.state.BlockState now, int flags, CallbackInfo ci) {
        dev.horizonlab.platform120.Mirror120.updated((net.minecraft.world.level.Level) (Object) this, pos);
        ci.cancel();
    }

    @Inject(method = "updateNeighborsAt", at = @At("HEAD"), cancellable = true)
    private void horizon$neighbours(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "blockUpdated", at = @At("HEAD"), cancellable = true)
    private void horizon$updated(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "updateNeighborsAtExceptFromFacing", at = @At("HEAD"), cancellable = true)
    private void horizon$neighboursExcept(CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "neighborChanged(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$neighbourChanged(CallbackInfo ci) {
        ci.cancel();
    }

    /** A mod telling one of its blocks at once (Create's cart assembler looks for redstone as it is placed). */
    @Inject(method = "neighborChanged(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos;Z)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$stateChanged(net.minecraft.world.level.block.state.BlockState state, net.minecraft.core.BlockPos pos,
            net.minecraft.world.level.block.Block block, net.minecraft.core.BlockPos from, boolean moving, CallbackInfo ci) {
        ci.cancel();
        var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!"minecraft".equals(id.getNamespace())) state.neighborChanged((ServerLevel) (Object) this, pos, block, from, moving);
    }

    @Inject(method = "blockEvent", at = @At("HEAD"), cancellable = true)
    private void horizon$blockEvent(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.Block block, int a, int b, CallbackInfo ci) {
        var level = (ServerLevel) (Object) this;
        ci.cancel();
        dev.horizonlab.platform120.BlockEvents120.ask(level, pos, block, a, b);
    }

    /**
     * Particles a mod sends its players (ServerLevel.sendParticles: a cooking pot's steam, a
     * mob's hearts): Horizon sends them, as the packet vanilla would.
     */
    @Inject(method = "sendParticles(Lnet/minecraft/core/particles/ParticleOptions;DDDIDDDD)I", at = @At("HEAD"), cancellable = true)
    private void horizon$particles(net.minecraft.core.particles.ParticleOptions options, double x, double y, double z,
            int count, double dx, double dy, double dz, double speed, CallbackInfoReturnable<Integer> cir) {
        dev.horizonlab.platform120.Mirror120.particles((ServerLevel) (Object) this, options, x, y, z, count, dx, dy, dz, speed);
        cir.setReturnValue(0);
    }

    /**
     * What a mod drops or ejects into the world (a chest spilling its items, a machine putting
     * its output out): Horizon spawns it, since it owns this world's entities and a mirror
     * level has nowhere to put one. On ServerLevel and not Level, which has no such method.
     */
    @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$addEntity(net.minecraft.world.entity.Entity entity,
            CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(dev.horizonlab.platform120.Mirror120.addEntity(
                (net.minecraft.world.level.Level) (Object) this, entity));
    }

    /**
     * The entities: the mods' own living here (Entities120), rather than the entity manager a
     * mirror level never made (which every asker would throw on). Placing a block asks, through
     * isUnobstructed; a mob looking around asks.
     */
    @Inject(method = "getEntities()Lnet/minecraft/world/level/entity/LevelEntityGetter;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$entities(
            CallbackInfoReturnable<net.minecraft.world.level.entity.LevelEntityGetter<
                    net.minecraft.world.entity.Entity>> cir) {
        cir.setReturnValue(dev.horizonlab.platform120.Entities120.of((net.minecraft.world.level.Level) (Object) this));
    }

    /**
     * A mirror level's scoreboard, the mirror server's empty one, whatever server field the
     * level was made with (an entity's team, asked as a renderer draws its name).
     */
    @Inject(method = "getScoreboard()Lnet/minecraft/server/ServerScoreboard;", at = @At("HEAD"), cancellable = true)
    private void horizon$scoreboard(CallbackInfoReturnable<net.minecraft.server.ServerScoreboard> cir) {
        var server = dev.horizonlab.platform120.Mirror120.server();
        if (server != null && server.getScoreboard() != null) cir.setReturnValue(server.getScoreboard());
    }

    /**
     * A mirror level's points of interest: a manager of its own (Mirror120.poi), where the
     * chunk map a mirror level never made has none. A mob looking for its feeder or its hive
     * (Alex's Mobs' hummingbird) asks, and its every tick threw on the null.
     */
    @Inject(method = "getPoiManager", at = @At("HEAD"), cancellable = true)
    private void horizon$poi(CallbackInfoReturnable<net.minecraft.world.entity.ai.village.poi.PoiManager> cir) {
        var poi = dev.horizonlab.platform120.Mirror120.poi((ServerLevel) (Object) this);
        if (poi != null) cir.setReturnValue(poi);
    }

    /** A mirror level's players are Horizon's in it this tick (Mirror120.tickEntities). */
    @Inject(method = "players", at = @At("HEAD"), cancellable = true)
    private void horizon$players(CallbackInfoReturnable<java.util.List<net.minecraft.server.level.ServerPlayer>> cir) {
        cir.setReturnValue(dev.horizonlab.platform120.Mirror120.present((net.minecraft.server.level.ServerLevel) (Object) this));
    }

    /**
     * Raids are Horizon's: a mirror level has none (its raid manager was never made), and an
     * illager of a mod's asking whether it's in one (Raider.aiStep) is told it isn't.
     */
    @Inject(method = "getRaidAt", at = @At("HEAD"), cancellable = true)
    private void horizon$raidAt(net.minecraft.core.BlockPos pos, CallbackInfoReturnable<net.minecraft.world.entity.raid.Raid> cir) {
        cir.setReturnValue(null);
    }

    @Inject(method = "isRaided", at = @At("HEAD"), cancellable = true)
    private void horizon$raided(net.minecraft.core.BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }

    /**
     * A sound played in a mirror level (a mod's block or mob, as Level.playSound ends here):
     * Horizon plays it for its players, by its name, as the packet vanilla would send them.
     */
    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/player/Player;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$sound(net.minecraft.world.entity.player.Player except, double x, double y, double z,
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound, net.minecraft.sounds.SoundSource source,
            float volume, float pitch, long seed, CallbackInfo ci) {
        dev.horizonlab.platform120.Mirror120.sound((ServerLevel) (Object) this, x, y, z, sound, source, volume, pitch);
        ci.cancel();
    }

    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"), cancellable = true)
    private void horizon$entitySound(net.minecraft.world.entity.player.Player except, net.minecraft.world.entity.Entity entity,
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound, net.minecraft.sounds.SoundSource source,
            float volume, float pitch, long seed, CallbackInfo ci) {
        dev.horizonlab.platform120.Mirror120.sound((ServerLevel) (Object) this, entity.getX(), entity.getY(), entity.getZ(),
                sound, source, volume, pitch);
        ci.cancel();
    }

    /**
     * A stand-in for one of Horizon's mobs (Hud120.standIn) is found by its id, though it isn't
     * in the level: what a client overlay asks the server about by id (Jade's mob data).
     */
    @org.spongepowered.asm.mixin.injection.Inject(method = "getEntity(I)Lnet/minecraft/world/entity/Entity;",
            at = @org.spongepowered.asm.mixin.injection.At("HEAD"), cancellable = true)
    private void horizon$standIn(int id,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.world.entity.Entity> cir) {
        var standIn = dev.horizonlab.platform120.Hud120.standIn(id);
        if (standIn != null && standIn.level() == (Object) this) cir.setReturnValue(standIn);
    }

    /** Every loaded place of a mirror level ticks: it has no chunks of its own to wait for (a train's carriage asks before it appears). */
    @Inject(method = "isPositionEntityTicking", at = @At("HEAD"), cancellable = true)
    private void horizon$ticks(net.minecraft.core.BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(((ServerLevel) (Object) this).isLoaded(pos));
    }

    @Inject(method = "shouldTickBlocksAt", at = @At("HEAD"), cancellable = true)
    private void horizon$blocksTick(long chunk, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(((ServerLevel) (Object) this).getChunkSource().isPositionTicking(chunk));
    }

    @Inject(method = {"areEntitiesLoaded", "isPositionTickingWithEntitiesLoaded"}, at = @At("HEAD"), cancellable = true)
    private void horizon$entitiesLoaded(long chunk, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(true);
    }

    /** The other ways an entity is added (kept UUID, with passengers): as addFreshEntity's. */
    @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$added(net.minecraft.world.entity.Entity entity, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(((ServerLevel) (Object) this).addFreshEntity(entity));
    }

    @Inject(method = "tryAddFreshEntityWithPassengers", at = @At("HEAD"), cancellable = true)
    private void horizon$addedWithPassengers(net.minecraft.world.entity.Entity entity, CallbackInfoReturnable<Boolean> cir) {
        entity.getSelfAndPassengers().forEach(((ServerLevel) (Object) this)::addFreshEntity);
        cir.setReturnValue(true);
    }

    /** Points of interest (a bed, a bell, a bee nest set down by a mod) are kept by Horizon, as its blocks change. */
    @Inject(method = "onBlockStateChange", at = @At("HEAD"), cancellable = true)
    private void horizon$noPoints(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState before,
            net.minecraft.world.level.block.state.BlockState after, CallbackInfo ci) {
        ci.cancel();
    }
}
