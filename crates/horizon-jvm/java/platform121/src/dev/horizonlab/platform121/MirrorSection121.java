package dev.horizonlab.platform121;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * A chunk section of a mirror level, for what writes blocks through one (an ore vein's
 * BulkSectionAccess): reads and writes go to the level's own blocks, which are Horizon's, at the
 * section's place.
 */
public final class MirrorSection121 extends LevelChunkSection {
    private final Level level;
    private final int x0, y0, z0;

    public MirrorSection121(Registry<Biome> biomes, Level level, BlockPos inside) {
        super(biomes);
        this.level = level;
        this.x0 = inside.getX() & ~15;
        this.y0 = inside.getY() & ~15;
        this.z0 = inside.getZ() & ~15;
    }

    @Override
    public BlockState getBlockState(int x, int y, int z) {
        return level.getBlockState(new BlockPos(x0 + x, y0 + y, z0 + z));
    }

    @Override
    public BlockState setBlockState(int x, int y, int z, BlockState state) {
        return setBlockState(x, y, z, state, true);
    }

    @Override
    public BlockState setBlockState(int x, int y, int z, BlockState state, boolean lock) {
        BlockPos pos = new BlockPos(x0 + x, y0 + y, z0 + z);
        BlockState old = level.getBlockState(pos);
        level.setBlock(pos, state, 2);
        return old;
    }

    @Override
    public void acquire() {}

    @Override
    public void release() {}
}
