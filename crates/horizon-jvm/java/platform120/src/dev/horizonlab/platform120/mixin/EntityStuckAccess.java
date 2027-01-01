package dev.horizonlab.platform120.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What part of its next move an entity makes, in a block that holds it (`makeStuckInBlock`): zero for all of it. */
@Mixin(Entity.class)
public interface EntityStuckAccess {
    @Accessor("stuckSpeedMultiplier")
    Vec3 horizon$stuck();
}
