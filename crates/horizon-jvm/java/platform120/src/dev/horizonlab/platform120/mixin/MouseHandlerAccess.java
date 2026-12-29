package dev.horizonlab.platform120.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Where the mouse is, for screens that ask the client's mouse rather than take it, and what the window tells it (Inputs120). */
@Mixin(MouseHandler.class)
public interface MouseHandlerAccess {
    @Accessor("xpos")
    void horizon$setX(double x);

    @Accessor("ypos")
    void horizon$setY(double y);

    @Invoker("onPress")
    void horizon$press(long window, int button, int action, int mods);

    @Invoker("onScroll")
    void horizon$scroll(long window, double x, double y);
}
