package dev.horizonlab.platform120.mixin;

import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** What the window tells the client's keyboard handler (Inputs120). */
@Mixin(KeyboardHandler.class)
public interface KeyboardHandlerAccess {
    @Invoker("charTyped")
    void horizon$char(long window, int codePoint, int mods);
}
