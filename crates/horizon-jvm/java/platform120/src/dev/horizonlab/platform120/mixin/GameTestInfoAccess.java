package dev.horizonlab.platform120.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** A game test put and begun by hand (GameTests120), with no runner. */
@Mixin(GameTestInfo.class)
public interface GameTestInfoAccess {
    @Invoker("setStructureBlockPos")
    void horizon$setStructureBlockPos(BlockPos pos);

    @Invoker("startExecution")
    void horizon$startExecution();
}
