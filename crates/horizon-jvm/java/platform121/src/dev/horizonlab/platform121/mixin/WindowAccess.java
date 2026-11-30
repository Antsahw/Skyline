package dev.horizonlab.platform121.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The stand-in window's size: screens lay themselves out by the GUI's scaled size (a backpack's rows). */
@Mixin(Window.class)
public interface WindowAccess {
    @Accessor("guiScaledWidth")
    void horizon$setGuiScaledWidth(int width);

    @Accessor("guiScaledHeight")
    void horizon$setGuiScaledHeight(int height);

    @Accessor("width")
    void horizon$setWidth(int width);

    @Accessor("height")
    void horizon$setHeight(int height);

    @Accessor("framebufferWidth")
    void horizon$setFramebufferWidth(int width);

    @Accessor("framebufferHeight")
    void horizon$setFramebufferHeight(int height);

    @Accessor("guiScale")
    void horizon$setGuiScale(double scale);
}
