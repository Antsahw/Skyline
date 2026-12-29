package dev.horizonlab.platform121.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What a server made without its constructor can't answer. */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    /** The server's profiler is one that records nothing. */
    @Inject(method = "getProfiler", at = @At("HEAD"), cancellable = true)
    private void horizon$profiler(CallbackInfoReturnable<net.minecraft.util.profiling.ProfilerFiller> cir) {
        cir.setReturnValue(net.minecraft.util.profiling.InactiveProfiler.INSTANCE);
    }

    @Inject(method = "getLevel", at = @At("HEAD"), cancellable = true)
    private void horizon$level(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> key,
            CallbackInfoReturnable<net.minecraft.server.level.ServerLevel> cir) {
        var made = dev.horizonlab.platform121.Mirror121.levelAsked(key);
        if (made != null) cir.setReturnValue(made);
    }

    /** The level Horizon gives the player (an operator's, or with cheats on). */
    @Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true)
    private void horizon$permissions(com.mojang.authlib.GameProfile profile, CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(dev.horizonlab.platform121.Mirror121.permission(profile.getId()));
    }
}
