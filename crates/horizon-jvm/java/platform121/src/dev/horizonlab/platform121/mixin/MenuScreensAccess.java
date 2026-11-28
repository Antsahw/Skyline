package dev.horizonlab.platform121.mixin;

import java.util.Map;
import net.minecraft.client.gui.screens.MenuScreens;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The screens registered for menu types (vanilla's, and the mods' own). */
@Mixin(MenuScreens.class)
public interface MenuScreensAccess {
    @Accessor("SCREENS")
    static Map<net.minecraft.world.inventory.MenuType<?>, ?> horizon$screens() {
        throw new AssertionError();
    }
}
