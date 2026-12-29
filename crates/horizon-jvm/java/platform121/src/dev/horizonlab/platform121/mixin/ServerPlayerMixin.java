package dev.horizonlab.platform121.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A mirror player: Horizon places it (no spawn search on a server's settings). */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    @Inject(method = "adjustSpawnLocation", at = @At("HEAD"), cancellable = true)
    private void horizon$noSpawnSearch(ServerLevel level, net.minecraft.core.BlockPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.core.BlockPos> cir) {
        cir.setReturnValue(pos);
    }

    /** The title of the menu a player is given: what the menu's provider calls it, kept for Horizon's screen. */
    @Inject(method = "openMenu", at = @At("HEAD"))
    private void horizon$title(net.minecraft.world.MenuProvider provider,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.OptionalInt> cir) {
        if (provider != null) {
            dev.horizonlab.platform121.Mirror121.menuTitle((ServerPlayer) (Object) this, provider.getDisplayName());
            dev.horizonlab.platform121.ClientMenus121.opening((ServerPlayer) (Object) this, provider, null);
        }
    }

    /** NeoForge's own, for a menu with data for its screen: vanilla's goes through it there. Fabric has none. */
    @Inject(method = "openMenu(Lnet/minecraft/world/MenuProvider;Ljava/util/function/Consumer;)Ljava/util/OptionalInt;",
            at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void horizon$titleOfOneWithData(net.minecraft.world.MenuProvider provider, java.util.function.Consumer<?> data,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.OptionalInt> cir) {
        if (provider != null) {
            dev.horizonlab.platform121.Mirror121.menuTitle((ServerPlayer) (Object) this, provider.getDisplayName());
            dev.horizonlab.platform121.ClientMenus121.opening((ServerPlayer) (Object) this, provider, data);
        }
    }

    /** Teleported by the mods' code (a waystone, a /home): Horizon moves its player there (Mirror121.teleported). */
    @Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDFF)V", at = @At("HEAD"), cancellable = true)
    private void horizon$teleport(ServerLevel to, double x, double y, double z, float yRot, float xRot, CallbackInfo ci) {
        dev.horizonlab.platform121.Mirror121.teleported((ServerPlayer) (Object) this, to, x, y, z, yRot, xRot, java.util.Set.of());
        ci.cancel();
    }

    /** The same with relative axes (Entity.teleportTo's form). */
    @Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FF)Z", at = @At("HEAD"), cancellable = true)
    private void horizon$teleportRelative(ServerLevel to, double x, double y, double z,
            java.util.Set<net.minecraft.world.entity.RelativeMovement> relative, float yRot, float xRot,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        dev.horizonlab.platform121.Mirror121.teleported((ServerPlayer) (Object) this, to, x, y, z, yRot, xRot, relative);
        cir.setReturnValue(true);
    }

    /** Horizon's player is hurt by Horizon: with its armour, its shield, its death. */
    @Inject(method = "hurt", at = @At("HEAD"), cancellable = true)
    private void horizon$hurt(net.minecraft.world.damagesource.DamageSource source, float amount,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (dev.horizonlab.platform121.PlayerWatch121.hurt((net.minecraft.server.level.ServerPlayer) (Object) this, source, amount)) cir.setReturnValue(true);
    }

    /** Put to bed by the mods' code (a sleeping bag, a hammock): Horizon's player lies down there (Mirror121.slept). */
    @Inject(method = "startSleepInBed", at = @At("RETURN"))
    private void horizon$slept(net.minecraft.core.BlockPos pos,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<com.mojang.datafixers.util.Either<?, ?>> cir) {
        if (cir.getReturnValue().right().isPresent()) dev.horizonlab.platform121.Mirror121.slept((ServerPlayer) (Object) this, pos);
    }
}
