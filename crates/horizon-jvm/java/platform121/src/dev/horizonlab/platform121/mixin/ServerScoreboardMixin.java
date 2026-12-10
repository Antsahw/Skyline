package dev.horizonlab.platform121.mixin;

import net.minecraft.server.ServerScoreboard;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Score;
import net.minecraft.world.scores.ScoreHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * What the mods' code does to the scoreboard (an objective added, a score set) told to Horizon,
 * whose scoreboard is the world's.
 */
@Mixin(ServerScoreboard.class)
public abstract class ServerScoreboardMixin {
    @Inject(method = "onObjectiveAdded", at = @At("TAIL"))
    private void horizon$objective(Objective objective, CallbackInfo ci) {
        dev.horizonlab.platform121.Mirror121.emit("objective", new Object[] {
            objective.getName(), objective.getCriteria().getName()
        });
    }

    @Inject(method = "onScoreChanged", at = @At("TAIL"))
    private void horizon$score(ScoreHolder holder, Objective objective, Score score, CallbackInfo ci) {
        dev.horizonlab.platform121.Mirror121.emit("score", new Object[] {
            holder.getScoreboardName(), objective.getName(), score.value()
        });
    }
}
