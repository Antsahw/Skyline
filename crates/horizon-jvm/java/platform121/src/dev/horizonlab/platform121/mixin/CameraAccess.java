package dev.horizonlab.platform121.mixin;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Whose eyes a camera is at, which renderers ask (a thrown item right at the thrower's face isn't drawn). */
@Mixin(Camera.class)
public interface CameraAccess {
    @Accessor("entity")
    void horizon$setEntity(Entity entity);
}
