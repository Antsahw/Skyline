package dev.horizonlab.platform121;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;

/**
 * A mirror level's light: Horizon's (sky light in the high four bits, block light in the low), asked
 * for and kept for the call as a block is. Made without its constructor (Mirror121.make): it has
 * no threads or storage, only answers.
 */
public final class Light121 extends ThreadedLevelLightEngine {
    private Level level;

    private Light121() {
        super(null, null, false, null, null);
    }

    public static Light121 of(Level level) {
        Light121 engine = Mirror121.make(Light121.class);
        engine.level = level;
        return engine;
    }

    private int sky(BlockPos pos) { return Mirror121.light(level, pos) >> 4; }
    private int block(BlockPos pos) { return Mirror121.light(level, pos) & 15; }

    @Override
    public int getRawBrightness(BlockPos pos, int darken) {
        return Math.max(sky(pos) - darken, block(pos));
    }

    @Override
    public LayerLightEventListener getLayerListener(LightLayer layer) {
        boolean sky = layer == LightLayer.SKY;
        return new LayerLightEventListener() {
            @Override public DataLayer getDataLayerData(SectionPos pos) { return null; }
            @Override public int getLightValue(BlockPos pos) { return sky ? sky(pos) : block(pos); }
            @Override public void checkBlock(BlockPos pos) {}
            @Override public boolean hasLightWork() { return false; }
            @Override public int runLightUpdates() { return 0; }
            @Override public void updateSectionStatus(SectionPos pos, boolean empty) {}
            @Override public void setLightEnabled(ChunkPos pos, boolean enabled) {}
            @Override public void propagateLightSources(ChunkPos pos) {}
        };
    }

    @Override public void checkBlock(BlockPos pos) {}
    @Override public boolean hasLightWork() { return false; }
    @Override public int runLightUpdates() { return 0; }
}
