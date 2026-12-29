package dev.horizonlab.platform120.mixin;

import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What the headless client's resource manager reads from (made empty: Models120 fills it). */
@Mixin(ReloadableResourceManager.class)
public interface ReloadableResourceManagerAccess {
    @Accessor("resources")
    void horizon$setResources(CloseableResourceManager resources);
}
