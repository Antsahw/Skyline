package dev.horizonlab.platform121.mixin;

import java.util.Map;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The block entity renderers' providers, which mods (and Fabric's registry) add to. */
@Mixin(BlockEntityRenderers.class)
public interface BlockEntityRenderersAccess {
    @Accessor("PROVIDERS")
    static Map<BlockEntityType<?>, BlockEntityRendererProvider<?>> horizon$providers() {
        throw new AssertionError();
    }
}
