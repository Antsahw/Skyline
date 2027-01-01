package dev.horizonlab.platform120.mixin;

import dev.horizonlab.platform120.Hud120;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A stand-in client level (Hud120.clientLevel) has no connection and holds no entities of
 * its own: what ClientLevel asks of those is its server level's (an entity by id, which a
 * mod's sync packet names: Trinkets' player; the enabled features, which a tooltip asks).
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Inject(method = "getEntity(I)Lnet/minecraft/world/entity/Entity;", at = @At("HEAD"), cancellable = true)
    private void horizon$entity(int id, CallbackInfoReturnable<Entity> cir) {
        Level server = Hud120.serverFor((Level) (Object) this);
        if (server != null) {
            // The client's own copy of a mod's entity, where one is kept.
            var copy = dev.horizonlab.platform120.Mirror120.clientEntity(server, id);
            cir.setReturnValue(copy != null ? copy : server.getEntity(id));
        }
    }

    /**
     * Its entities (what a mod's client tick looks through: Create's trains): the server
     * level's, none without one. Its own entity storage was never made.
     */
    @Inject(method = "getEntities()Lnet/minecraft/world/level/entity/LevelEntityGetter;", at = @At("HEAD"), cancellable = true)
    private void horizon$entities(CallbackInfoReturnable<net.minecraft.world.level.entity.LevelEntityGetter<Entity>> cir) {
        Level server = Hud120.serverFor((Level) (Object) this);
        if (server != null) {
            cir.setReturnValue(((LevelAccess) server).horizon$entities());
        } else if (dev.horizonlab.platform120.Loader120.headless()) {
            cir.setReturnValue(dev.horizonlab.platform120.NoEntities.INSTANCE);
        }
    }

    /** Its enabled features (its connection's): the server level's. */
    @Inject(method = "enabledFeatures()Lnet/minecraft/world/flag/FeatureFlagSet;", at = @At("HEAD"), cancellable = true)
    private void horizon$features(CallbackInfoReturnable<net.minecraft.world.flag.FeatureFlagSet> cir) {
        Level server = Hud120.serverFor((Level) (Object) this);
        if (server != null) cir.setReturnValue(server.enabledFeatures());
    }

    /** What the client half does to the world is a client's guess: Horizon's server half has the say. */
    @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD"), cancellable = true)
    private void horizon$setBlock(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags,
            int depth, CallbackInfoReturnable<Boolean> cir) {
        if (Hud120.serverFor((Level) (Object) this) != null) cir.setReturnValue(false);
    }

    /** Its recipes (its connection's): the server level's. */
    @Inject(method = "getRecipeManager()Lnet/minecraft/world/item/crafting/RecipeManager;", at = @At("HEAD"), cancellable = true)
    private void horizon$recipes(CallbackInfoReturnable<net.minecraft.world.item.crafting.RecipeManager> cir) {
        Level server = Hud120.serverFor((Level) (Object) this);
        if (server != null) cir.setReturnValue(server.getRecipeManager());
    }

    /** Its particles: no renderer takes them here. */
    @Inject(method = {"addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V",
            "addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V",
            "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V",
            "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V"},
            at = @At("HEAD"), cancellable = true)
    private void horizon$particles(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (Hud120.serverFor((Level) (Object) this) != null) ci.cancel();
    }

    /** The world's scoreboard, which an entity's name asks for its team. */
    @Inject(method = "getScoreboard", at = @At("HEAD"), cancellable = true)
    private void horizon$scoreboard(CallbackInfoReturnable<net.minecraft.world.scores.Scoreboard> cir) {
        Level server = Hud120.serverFor((Level) (Object) this);
        if (server != null) cir.setReturnValue(server.getScoreboard());
    }

    /** An entity of a mod's client alone (a free camera) comes and goes: the level keeps none, it is the mod's to hold. */
    @Inject(method = "addEntity(ILnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$added(int id, Entity entity, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (Hud120.serverFor((Level) (Object) this) != null) ci.cancel();
    }

    @Inject(method = "removeEntity(ILnet/minecraft/world/entity/Entity$RemovalReason;)V", at = @At("HEAD"), cancellable = true)
    private void horizon$removed(int id, Entity.RemovalReason reason, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (Hud120.serverFor((Level) (Object) this) != null) ci.cancel();
    }
}
