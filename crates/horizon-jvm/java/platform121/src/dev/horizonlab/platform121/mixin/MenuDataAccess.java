package dev.horizonlab.platform121.mixin;

import java.util.List;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.DataSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The numbers a menu keeps in step with its client's (ClientMenus121). */
@Mixin(AbstractContainerMenu.class)
public interface MenuDataAccess {
    @Accessor("dataSlots")
    List<DataSlot> horizon$dataSlots();
}
