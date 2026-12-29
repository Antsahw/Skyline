package dev.horizonlab.platform120;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

/**
 * A chunk of a mirror level, for code that asks for the chunk itself (whether it is loaded, or to
 * read many blocks of it): it holds nothing, and answers with what the level answers.
 */
final class StandInChunk120 extends LevelChunk {
    StandInChunk120(Level level, ChunkPos pos) {
        super(level, pos);
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return getLevel().getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getLevel().getFluidState(pos);
    }

    @Override
    public FluidState getFluidState(int x, int y, int z) {
        return getLevel().getFluidState(new BlockPos(getPos().getMinBlockX() + (x & 15), y, getPos().getMinBlockZ() + (z & 15)));
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos, EntityCreationType creation) {
        return getLevel().getBlockEntity(pos);
    }

    @Override
    public BlockState setBlockState(BlockPos pos, BlockState state, boolean moved) {
        BlockState before = getBlockState(pos);
        return getLevel().setBlock(pos, state, moved ? 64 | 2 : 2) ? before : null;
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        return Mirror120.height(getLevel(), type, getPos().getMinBlockX() + (x & 15), getPos().getMinBlockZ() + (z & 15)) - 1;
    }
}
