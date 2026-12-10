package dev.horizonlab.platform121.mixin;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A criterion a mirror player met (a mod's own trigger: Farmer's Delight's cutting board, a
 * Create contraption): told to Horizon, which keeps the player's real advancements.
 */
@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementsMixin {
    @Shadow
    private ServerPlayer player;

    @Shadow
    public abstract net.minecraft.advancements.AdvancementProgress getOrStartProgress(AdvancementHolder advancement);

    @Inject(method = "award", at = @At("HEAD"))
    private void horizon$award(AdvancementHolder advancement, String criterion, CallbackInfoReturnable<Boolean> cir) {
        if (player == null) return;
        var progress = getOrStartProgress(advancement);
        var met = progress.getCriterion(criterion);
        if (met != null && met.isDone()) return;
        dev.horizonlab.platform121.Mirror121.emit("advancement", new Object[] {
            player.getUUID().toString(), advancement.id().toString(), criterion
        });
    }
}
