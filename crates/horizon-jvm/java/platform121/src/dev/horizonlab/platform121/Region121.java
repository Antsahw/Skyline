package dev.horizonlab.platform121;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;

/**
 * What a feature is placed in: vanilla's is always a {@code WorldGenRegion}, and mods take it for one (Biomes O' Plenty's
 * cobwebs ask it where they may write). Allocated, never constructed; the level answers everything.
 */
final class Region121 extends WorldGenRegion {
    private ServerLevel level;
    private ChunkPos center;

    private Region121() {
        super(null, null, null, null);
    }

    static Region121 of(ServerLevel level, int chunkX, int chunkZ) {
        var region = Mirror121.make(Region121.class);
        region.level = level;
        region.center = new ChunkPos(chunkX, chunkZ);
        // How far from its chunk a feature may write, asked of its step.
        Client121.put(region, WorldGenRegion.class, net.minecraft.world.level.chunk.status.ChunkStep.class,
                net.minecraft.world.level.chunk.status.ChunkPyramid.GENERATION_PYRAMID.getStepTo(net.minecraft.world.level.chunk.status.ChunkStatus.FEATURES));
        return region;
    }

    @Override
    public boolean isOldChunkAround(net.minecraft.world.level.ChunkPos p0, int p1) {
        return false;
    }

    @Override
    public net.minecraft.world.level.ChunkPos getCenter() {
        return center;
    }

    @Override
    public void setCurrentlyGenerating(java.util.function.Supplier<java.lang.String> p0) {}

    @Override
    public net.minecraft.world.level.chunk.ChunkAccess getChunk(int p0, int p1) {
        return level.getChunk(p0, p1);
    }

    @Override
    public net.minecraft.world.level.chunk.ChunkAccess getChunk(int p0, int p1, net.minecraft.world.level.chunk.status.ChunkStatus p2, boolean p3) {
        return level.getChunk(p0, p1, p2, p3);
    }

    @Override
    public boolean hasChunk(int p0, int p1) {
        return level.hasChunk(p0, p1);
    }

    @Override
    public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos p0) {
        return level.getBlockState(p0);
    }

    @Override
    public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos p0) {
        return level.getFluidState(p0);
    }

    @Override
    public net.minecraft.world.entity.player.Player getNearestPlayer(double p0, double p1, double p2, double p3, java.util.function.Predicate<net.minecraft.world.entity.Entity> p4) {
        return level.getNearestPlayer(p0, p1, p2, p3, p4);
    }

    @Override
    public int getSkyDarken() {
        return level.getSkyDarken();
    }

    @Override
    public net.minecraft.world.level.biome.BiomeManager getBiomeManager() {
        return level.getBiomeManager();
    }

    @Override
    public net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> getUncachedNoiseBiome(int p0, int p1, int p2) {
        return level.getUncachedNoiseBiome(p0, p1, p2);
    }

    @Override
    public float getShade(net.minecraft.core.Direction p0, boolean p1) {
        return level.getShade(p0, p1);
    }

    @Override
    public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
        return level.getLightEngine();
    }

    @Override
    public boolean destroyBlock(net.minecraft.core.BlockPos p0, boolean p1, net.minecraft.world.entity.Entity p2, int p3) {
        return level.destroyBlock(p0, p1, p2, p3);
    }

    @Override
    public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos p0) {
        return level.getBlockEntity(p0);
    }

    @Override
    public boolean ensureCanWrite(net.minecraft.core.BlockPos p0) {
        return level.isInWorldBounds(p0);
    }

    @Override
    public boolean setBlock(net.minecraft.core.BlockPos p0, net.minecraft.world.level.block.state.BlockState p1, int p2, int p3) {
        return level.setBlock(p0, p1, p2, p3);
    }

    @Override
    public boolean addFreshEntity(net.minecraft.world.entity.Entity p0) {
        return level.addFreshEntity(p0);
    }

    @Override
    public boolean removeBlock(net.minecraft.core.BlockPos p0, boolean p1) {
        return level.removeBlock(p0, p1);
    }

    @Override
    public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
        return level.getWorldBorder();
    }

    @Override
    public boolean isClientSide() {
        return level.isClientSide();
    }

    @Override
    public net.minecraft.server.level.ServerLevel getLevel() {
        return level;
    }

    @Override
    public net.minecraft.core.RegistryAccess registryAccess() {
        return level.registryAccess();
    }

    @Override
    public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
        return level.enabledFeatures();
    }

    @Override
    public net.minecraft.world.level.storage.LevelData getLevelData() {
        return level.getLevelData();
    }

    @Override
    public net.minecraft.world.DifficultyInstance getCurrentDifficultyAt(net.minecraft.core.BlockPos p0) {
        return level.getCurrentDifficultyAt(p0);
    }

    @Override
    public net.minecraft.server.MinecraftServer getServer() {
        return level.getServer();
    }

    @Override
    public net.minecraft.world.level.chunk.ChunkSource getChunkSource() {
        return level.getChunkSource();
    }

    @Override
    public long getSeed() {
        return level.getSeed();
    }

    @Override
    public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.block.Block> getBlockTicks() {
        return level.getBlockTicks();
    }

    @Override
    public net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.material.Fluid> getFluidTicks() {
        return level.getFluidTicks();
    }

    @Override
    public int getSeaLevel() {
        return level.getSeaLevel();
    }

    @Override
    public net.minecraft.util.RandomSource getRandom() {
        return level.getRandom();
    }

    @Override
    public int getHeight(net.minecraft.world.level.levelgen.Heightmap.Types p0, int p1, int p2) {
        return level.getHeight(p0, p1, p2);
    }

    @Override
    public void playSound(net.minecraft.world.entity.player.Player p0, net.minecraft.core.BlockPos p1, net.minecraft.sounds.SoundEvent p2, net.minecraft.sounds.SoundSource p3, float p4, float p5) {
        level.playSound(p0, p1, p2, p3, p4, p5);
    }

    @Override
    public void addParticle(net.minecraft.core.particles.ParticleOptions p0, double p1, double p2, double p3, double p4, double p5, double p6) {
        level.addParticle(p0, p1, p2, p3, p4, p5, p6);
    }

    @Override
    public void levelEvent(net.minecraft.world.entity.player.Player p0, int p1, net.minecraft.core.BlockPos p2, int p3) {
        level.levelEvent(p0, p1, p2, p3);
    }

    @Override
    public void gameEvent(net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> p0, net.minecraft.world.phys.Vec3 p1, net.minecraft.world.level.gameevent.GameEvent.Context p2) {
        level.gameEvent(p0, p1, p2);
    }

    @Override
    public net.minecraft.world.level.dimension.DimensionType dimensionType() {
        return level.dimensionType();
    }

    @Override
    public boolean isStateAtPosition(net.minecraft.core.BlockPos p0, java.util.function.Predicate<net.minecraft.world.level.block.state.BlockState> p1) {
        return level.isStateAtPosition(p0, p1);
    }

    @Override
    public boolean isFluidAtPosition(net.minecraft.core.BlockPos p0, java.util.function.Predicate<net.minecraft.world.level.material.FluidState> p1) {
        return level.isFluidAtPosition(p0, p1);
    }

    @Override
    public <T extends net.minecraft.world.entity.Entity> java.util.List<T> getEntities(net.minecraft.world.level.entity.EntityTypeTest<net.minecraft.world.entity.Entity, T> p0, net.minecraft.world.phys.AABB p1, java.util.function.Predicate<? super T> p2) {
        return level.getEntities(p0, p1, p2);
    }

    @Override
    public java.util.List<net.minecraft.world.entity.Entity> getEntities(net.minecraft.world.entity.Entity p0, net.minecraft.world.phys.AABB p1, java.util.function.Predicate<? super net.minecraft.world.entity.Entity> p2) {
        return level.getEntities(p0, p1, p2);
    }

    @Override
    public java.util.List<net.minecraft.world.entity.player.Player> players() {
        return java.util.List.of();
    }

    @Override
    public int getMinBuildHeight() {
        return level.getMinBuildHeight();
    }

    @Override
    public int getHeight() {
        return level.getHeight();
    }

    @Override
    public long nextSubTickCount() {
        return level.nextSubTickCount();
    }
}
