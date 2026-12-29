package dev.horizonlab.platform121.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** A container screen's own tick, without vanilla's check around it that the client's player still has the menu. */
@Mixin(AbstractContainerScreen.class)
public interface ContainerScreenAccess {
    @Invoker("containerTick")
    void horizon$containerTick();
}
