package dev.horizonlab.platform121.mixin;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** An item being used (a bow drawn), which a player's tick goes on with; a mirror player has none (Mirror121.useHeld). */
@Mixin(LivingEntity.class)
public interface LivingEntityUseAccess {
    @Accessor("attackStrengthTicker")
    void horizon$setAttackStrength(int ticks);

    @Accessor("useItem")
    void horizon$setUseItem(ItemStack stack);

    @Invoker("updatingUsingItem")
    void horizon$updatingUsingItem();
}
