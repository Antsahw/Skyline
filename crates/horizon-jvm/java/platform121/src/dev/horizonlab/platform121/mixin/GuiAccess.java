package dev.horizonlab.platform121.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Vanilla's own bars, run for what mods draw injected into them (Hud121). */
@Mixin(Gui.class)
public interface GuiAccess {
    @Accessor("tickCount")
    void horizon$setTickCount(int ticks);

    @Invoker("renderHotbarAndDecorations")
    void horizon$renderHotbarAndDecorations(GuiGraphics graphics, DeltaTracker time);
}
