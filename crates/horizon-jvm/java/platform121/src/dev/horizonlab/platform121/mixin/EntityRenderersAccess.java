package dev.horizonlab.platform121.mixin;

import java.util.Map;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.world.entity.EntityType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The entity renderers' providers, which mods (and Fabric's registry) add to. */
@Mixin(EntityRenderers.class)
public interface EntityRenderersAccess {
    @Accessor("PROVIDERS")
    static Map<EntityType<?>, EntityRendererProvider<?>> horizon$providers() {
        throw new AssertionError();
    }
}
