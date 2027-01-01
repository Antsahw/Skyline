package dev.horizonlab.platform121.mixin;

import dev.horizonlab.platform121.Mirror121;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A mirror level's blocks are Horizon's (Mirror121): reads ask Horizon, writes go back to it.
 * Server levels only; a level the game makes itself keeps vanilla's.
 */
@Mixin(Level.class)
public abstract class LevelMixin {
    private boolean horizon$mirror() {
        return Mirror121.isMirror((Level) (Object) this);
    }

    /** The mirror level a stand-in client level reads (Client121.level), or null. */
    private net.minecraft.server.level.ServerLevel horizon$server() {
        return dev.horizonlab.platform121.Client121.serverFor((Level) (Object) this);
    }

    /** A chunk of a client level: its mirror level's stand-in. */
    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At("HEAD"), cancellable = true)
    private void horizon$chunk(int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load,
            CallbackInfoReturnable<net.minecraft.world.level.chunk.ChunkAccess> cir) {
        var server = horizon$server();
        if (server != null) cir.setReturnValue(server.getChunk(x, z, status, load));
    }

    @Inject(method = "getLightEngine", at = @At("HEAD"), cancellable = true)
    private void horizon$light(CallbackInfoReturnable<net.minecraft.world.level.lighting.LevelLightEngine> cir) {
        var server = horizon$server();
        if (server != null) cir.setReturnValue(server.getLightEngine());
    }

    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void horizon$blockState(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        var server = horizon$server();
        if (server != null) {
            cir.setReturnValue(server.getBlockState(pos));
            return;
        }
        if (horizon$mirror()) cir.setReturnValue(Mirror121.blockState((Level) (Object) this, pos));
    }

    /**
     * The local difficulty (a spawn egg's mob, a spawner's): the world's, without the chunk's
     * inhabited time, which the mirror has no chunk to keep.
     */
    @Inject(method = "getCurrentDifficultyAt", at = @At("HEAD"), cancellable = true)
    private void horizon$difficulty(BlockPos pos, CallbackInfoReturnable<net.minecraft.world.DifficultyInstance> cir) {
        if (!horizon$mirror()) return;
        Level level = (Level) (Object) this;
        cir.setReturnValue(new net.minecraft.world.DifficultyInstance(level.getDifficulty(), level.getDayTime(), 0L, level.getMoonBrightness()));
    }

    @Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
    private void horizon$fluidState(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        var server = horizon$server();
        if (server != null) {
            cir.setReturnValue(server.getFluidState(pos));
            return;
        }
        if (horizon$mirror()) cir.setReturnValue(Mirror121.blockState((Level) (Object) this, pos).getFluidState());
    }

    @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD"), cancellable = true)
    private void horizon$setBlock(BlockPos pos, BlockState state, int flags, int recursion, CallbackInfoReturnable<Boolean> cir) {
        if (horizon$mirror()) cir.setReturnValue(Mirror121.setBlock((Level) (Object) this, pos, state, flags));
    }

    /** A column's height, as Horizon's heightmaps say it (a feature's placement asks). */
    @Inject(method = "getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I",
            at = @At("HEAD"), cancellable = true)
    private void horizon$height(net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z,
            CallbackInfoReturnable<Integer> cir) {
        var server = horizon$server();
        if (server != null) {
            cir.setReturnValue(server.getHeight(type, x, z));
            return;
        }
        if (horizon$mirror()) cir.setReturnValue(Mirror121.height((Level) (Object) this, type, x, z));
    }

    /** The biome manager (never made here): over this level, whose biomes are Horizon's. */
    @Inject(method = "getBiomeManager", at = @At("HEAD"), cancellable = true)
    private void horizon$biomes(CallbackInfoReturnable<net.minecraft.world.level.biome.BiomeManager> cir) {
        var server = horizon$server();
        if (server != null) {
            cir.setReturnValue(server.getBiomeManager());
            return;
        }
        if (horizon$mirror()) {
            Level level = (Level) (Object) this;
            cir.setReturnValue(new net.minecraft.world.level.biome.BiomeManager(
                    (qx, qy, qz) -> Mirror121.biome(level, qx << 2, qy << 2, qz << 2), 0L));
        }
    }

    @Inject(method = "isLoaded", at = @At("HEAD"), cancellable = true)
    private void horizon$isLoaded(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        var server = horizon$server();
        if (server != null) {
            cir.setReturnValue(server.isLoaded(pos));
            return;
        }
        if (horizon$mirror()) {
            var level = (Level) (Object) this;
            cir.setReturnValue(!level.isOutsideBuildHeight(pos) && Mirror121.chunkLoaded(level, pos.getX() >> 4, pos.getZ() >> 4));
        }
    }

    /**
     * What an entity moving through a mirror level collides with: the level itself, whose blocks
     * are Horizon's. The chunk vanilla asks for is none here, which would let it fall through.
     */
    @Inject(method = "getChunkForCollisions", at = @At("HEAD"), cancellable = true)
    private void horizon$collisions(int x, int z, CallbackInfoReturnable<net.minecraft.world.level.BlockGetter> cir) {
        var server = horizon$server();
        if (server != null) {
            cir.setReturnValue((Level) (Object) this);
            return;
        }
        if (horizon$mirror()) cir.setReturnValue((Level) (Object) this);
    }

    /** No profiler: the constructor that sets it never ran. */
    @Inject(method = "getProfiler", at = @At("HEAD"), cancellable = true)
    private void horizon$profiler(CallbackInfoReturnable<net.minecraft.util.profiling.ProfilerFiller> cir) {
        if (horizon$mirror() || horizon$server() != null) cir.setReturnValue(net.minecraft.util.profiling.InactiveProfiler.INSTANCE);
    }

    /** What a mob's goal selectors read the profiler through (the field was never set). */
    @Inject(method = "getProfilerSupplier", at = @At("HEAD"), cancellable = true)
    private void horizon$profilerSupplier(CallbackInfoReturnable<java.util.function.Supplier<net.minecraft.util.profiling.ProfilerFiller>> cir) {
        if (horizon$mirror() || horizon$server() != null) cir.setReturnValue(() -> net.minecraft.util.profiling.InactiveProfiler.INSTANCE);
    }

    /** Neighbour updates are Horizon's to run. */
    @Inject(method = "neighborShapeChanged", at = @At("HEAD"), cancellable = true)
    private void horizon$shapeChanged(net.minecraft.core.Direction side, BlockState state, BlockPos pos, BlockPos from,
            int flags, int depth, CallbackInfo ci) {
        if (horizon$mirror()) ci.cancel();
    }

    @Inject(method = "updateNeighborsAt", at = @At("HEAD"), cancellable = true)
    private void horizon$neighbours(BlockPos pos, net.minecraft.world.level.block.Block block, CallbackInfo ci) {
        if (horizon$mirror()) ci.cancel();
    }

    @Inject(method = "updateNeighbourForOutputSignal", at = @At("HEAD"), cancellable = true)
    private void horizon$outputSignal(BlockPos pos, net.minecraft.world.level.block.Block block, CallbackInfo ci) {
        if (horizon$mirror()) ci.cancel();
    }

    /** Block entities are Horizon's too: loaded from its NBT, one object per call. */
    @Inject(method = "getBlockEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$blockEntity(BlockPos pos, CallbackInfoReturnable<net.minecraft.world.level.block.entity.BlockEntity> cir) {
        var server = horizon$server();
        if (server != null) {
            cir.setReturnValue(dev.horizonlab.platform121.Client121.blockEntity(server, pos));
            return;
        }
        if (horizon$mirror()) cir.setReturnValue(Mirror121.blockEntity((Level) (Object) this, pos));
    }

    /** setChanged: vanilla marks a chunk unsaved; what changed goes to Horizon when the call ends. */
    @Inject(method = "blockEntityChanged", at = @At("HEAD"), cancellable = true)
    private void horizon$blockEntityChanged(BlockPos pos, CallbackInfo ci) {
        if (horizon$mirror()) ci.cancel();
    }

    @Inject(method = "setBlockEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$setBlockEntity(net.minecraft.world.level.block.entity.BlockEntity entity, CallbackInfo ci) {
        if (horizon$mirror()) {
            Mirror121.addBlockEntity((Level) (Object) this, entity);
            ci.cancel();
        }
    }

    @Inject(method = "removeBlockEntity", at = @At("HEAD"), cancellable = true)
    private void horizon$removeBlockEntity(BlockPos pos, CallbackInfo ci) {
        if (horizon$mirror()) {
            Mirror121.removeBlockEntity((Level) (Object) this, pos);
            ci.cancel();
        }
    }

    /** The data packs' registries: a mirror level's own, loaded by Server121. */
    @Inject(method = "registryAccess", at = @At("HEAD"), cancellable = true)
    private void horizon$registries(CallbackInfoReturnable<net.minecraft.core.RegistryAccess> cir) {
        if (horizon$mirror()) cir.setReturnValue(Mirror121.registries());
    }

    /** A mirror level has no level data: spawn is the origin. */
    @Inject(method = "getSharedSpawnPos", at = @At("HEAD"), cancellable = true)
    private void horizon$spawn(CallbackInfoReturnable<BlockPos> cir) {
        if (horizon$mirror()) cir.setReturnValue(BlockPos.ZERO);
    }

    @Inject(method = "getSharedSpawnAngle", at = @At("HEAD"), cancellable = true)
    private void horizon$spawnAngle(CallbackInfoReturnable<Float> cir) {
        if (horizon$mirror()) cir.setReturnValue(0.0f);
    }

    // What a block's client code shows and plays while it runs over a mirror level (Mirror121.animateTicks). A particle
    // added with a velocity is the packet's count 0 (its spread times the speed is the velocity).
    @Inject(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$client0(net.minecraft.core.particles.ParticleOptions options, boolean far, double x, double y, double z,
            double vx, double vy, double vz, CallbackInfo ci) {
        horizon$shown(options, x, y, z, vx, vy, vz, ci);
    }

    @Inject(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$client1(net.minecraft.core.particles.ParticleOptions options, double x, double y, double z,
            double vx, double vy, double vz, CallbackInfo ci) {
        horizon$shown(options, x, y, z, vx, vy, vz, ci);
    }

    @Inject(method = "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$client2(net.minecraft.core.particles.ParticleOptions options, double x, double y, double z,
            double vx, double vy, double vz, CallbackInfo ci) {
        horizon$shown(options, x, y, z, vx, vy, vz, ci);
    }

    @Inject(method = "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V", at = @At("HEAD"), cancellable = true)
    private void horizon$client3(net.minecraft.core.particles.ParticleOptions options, boolean far, double x, double y, double z,
            double vx, double vy, double vz, CallbackInfo ci) {
        horizon$shown(options, x, y, z, vx, vy, vz, ci);
    }

    private void horizon$shown(net.minecraft.core.particles.ParticleOptions options, double x, double y, double z,
            double vx, double vy, double vz, CallbackInfo ci) {
        if (!(Mirror121.effects() && horizon$mirror())) return;
        Mirror121.particles((Level) (Object) this, options, x, y, z, 0, vx, vy, vz, 1.0);
        ci.cancel();
    }

    @Inject(method = "playLocalSound(DDDLnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V", at = @At("HEAD"), cancellable = true)
    private void horizon$played(double x, double y, double z, net.minecraft.sounds.SoundEvent sound,
            net.minecraft.sounds.SoundSource source, float volume, float pitch, boolean delayed, CallbackInfo ci) {
        if (!Mirror121.effects() || !horizon$mirror()) return;
        Mirror121.sound((Level) (Object) this, x, y, z,
                net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), source, volume, pitch);
        ci.cancel();
    }
}
