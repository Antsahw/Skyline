package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A recording GuiGraphics' pose: screens translate to their own corner before drawing. */
@Mixin(GuiGraphics.class)
public interface GuiGraphicsAccess {
    @Mutable
    @Accessor("pose")
    void horizon$setPose(PoseStack pose);

    @Mutable
    @Accessor("minecraft")
    void horizon$setMinecraft(Minecraft minecraft);
}
