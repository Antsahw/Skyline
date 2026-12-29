package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Client121;
import dev.horizonlab.platform121.Mirror121;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A stand-in client level (Client121.level) has no connection, chunks or entities of its own:
 * what ClientLevel asks of those is its mirror level's.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    private net.minecraft.server.level.ServerLevel horizon$of() {
        return Client121.serverFor((Level) (Object) this);
    }

    @Inject(method = "getEntity(I)Lnet/minecraft/world/entity/Entity;", at = @At("HEAD"), cancellable = true)
    private void horizon$entity(int id, CallbackInfoReturnable<Entity> cir) {
        var server = horizon$of();
        if (server == null) return;
        for (var player : ((ClientLevel) (Object) this).players()) {
            if (player.getId() == id) {
                cir.setReturnValue(player);
                return;
            }
        }
        var copy = dev.horizonlab.platform121.Mirror121.clientEntity(server, id);
        cir.setReturnValue(copy != null ? copy : server.getEntity(id));
    }

    @Inject(method = "getEntities()Lnet/minecraft/world/level/entity/LevelEntityGetter;", at = @At("HEAD"), cancellable = true)
    private void horizon$entities(CallbackInfoReturnable<net.minecraft.world.level.entity.LevelEntityGetter<Entity>> cir) {
        var server = horizon$of();
        if (server != null) cir.setReturnValue(Mirror121.entities(server));
    }

    @Inject(method = "enabledFeatures()Lnet/minecraft/world/flag/FeatureFlagSet;", at = @At("HEAD"), cancellable = true)
    private void horizon$features(CallbackInfoReturnable<net.minecraft.world.flag.FeatureFlagSet> cir) {
        var server = horizon$of();
        if (server != null) cir.setReturnValue(server.enabledFeatures());
    }

    @Inject(method = "getRecipeManager", at = @At("HEAD"), cancellable = true)
    private void horizon$recipes(CallbackInfoReturnable<net.minecraft.world.item.crafting.RecipeManager> cir) {
        var server = horizon$of();
        if (server != null) cir.setReturnValue(server.getRecipeManager());
    }

    @Inject(method = "getScoreboard", at = @At("HEAD"), cancellable = true)
    private void horizon$scoreboard(CallbackInfoReturnable<net.minecraft.world.scores.Scoreboard> cir) {
        var server = horizon$of();
        if (server != null) cir.setReturnValue(server.getScoreboard());
    }

    @Inject(method = "potionBrewing", at = @At("HEAD"), cancellable = true)
    private void horizon$brewing(CallbackInfoReturnable<net.minecraft.world.item.alchemy.PotionBrewing> cir) {
        var server = horizon$of();
        if (server != null) cir.setReturnValue(server.potionBrewing());
    }

    /** A client's prediction: the world is Horizon's to change. */
    @Inject(method = "setBlock", at = @At("HEAD"), cancellable = true)
    private void horizon$setBlock(BlockPos pos, BlockState state, int flags, int depth, CallbackInfoReturnable<Boolean> cir) {
        if (horizon$of() != null) cir.setReturnValue(false);
    }

    @Inject(method = "sendBlockUpdated", at = @At("HEAD"), cancellable = true)
    private void horizon$updated(BlockPos pos, BlockState before, BlockState after, int flags, CallbackInfo ci) {
        if (horizon$of() != null) ci.cancel();
    }

    @Inject(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$particle(ParticleOptions options, double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci) {
        horizon$particles(options, x, y, z, vx, vy, vz, ci);
    }

    @Inject(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$particle(ParticleOptions options, boolean far, double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci) {
        horizon$particles(options, x, y, z, vx, vy, vz, ci);
    }

    @Inject(method = "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$visible(ParticleOptions options, double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci) {
        horizon$particles(options, x, y, z, vx, vy, vz, ci);
    }

    @Inject(method = "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$visible(ParticleOptions options, boolean far, double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci) {
        horizon$particles(options, x, y, z, vx, vy, vz, ci);
    }

    /** A particle added with a velocity is the packet's count 0 (its spread times the speed is the velocity). */
    private void horizon$particles(ParticleOptions options, double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci) {
        var server = horizon$of();
        if (server == null) return;
        Mirror121.effectFromClient(() -> Mirror121.particles(server, options, x, y, z, 0, vx, vy, vz, 1.0));
        ci.cancel();
    }

    @Inject(method = "playSound(DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZJ)V", at = @At("HEAD"), cancellable = true)
    private void horizon$sound(double x, double y, double z, SoundEvent sound, SoundSource source, float volume, float pitch,
            boolean delayed, long seed, CallbackInfo ci) {
        var server = horizon$of();
        if (server == null) return;
        Mirror121.effectFromClient(() -> Mirror121.sound(server, x, y, z,
                net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), source, volume, pitch));
        ci.cancel();
    }

    /** An entity of a mod's client alone (a free camera) comes and goes: the level keeps none, it is the mod's to hold. */
    @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$added(net.minecraft.world.entity.Entity entity, CallbackInfo ci) {
        if (horizon$of() != null) ci.cancel();
    }

    @Inject(method = "removeEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$removed(int id, net.minecraft.world.entity.Entity.RemovalReason reason, CallbackInfo ci) {
        if (horizon$of() != null) ci.cancel();
    }

    /** Water's and grass's colours at a place: the biome's there, as its caches (none are made) would be filled with. */
    @Inject(method = "getBlockTint", at = @At("HEAD"), cancellable = true)
    private void horizon$tint(net.minecraft.core.BlockPos pos, net.minecraft.world.level.ColorResolver colours, CallbackInfoReturnable<Integer> cir) {
        var server = horizon$of();
        if (server != null) cir.setReturnValue(colours.getColor(server.getBiome(pos).value(), pos.getX(), pos.getZ()));
    }
}
