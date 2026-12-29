package dev.horizonlab.platform121;

import net.minecraft.world.level.Level;

/** The world a Fabric mod's model draws in: with the block entities' render data by its older name, which models cast it to. */
final class AttachedView121 extends Models121.View implements net.fabricmc.fabric.api.rendering.data.v1.RenderAttachedBlockView {
    AttachedView121(Level level) {
        super(level);
    }
}
