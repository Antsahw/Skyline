package dev.horizonlab.platform120.mixin;

import net.minecraft.CrashReport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A failure some mod makes a report of and tells nobody (REI's list): in the log while a developer traces (HORIZON_SCREEN_DUMP). */
@Mixin(CrashReport.class)
public abstract class CrashReportMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void horizon$said(String title, Throwable why, CallbackInfo ci) {
        dev.horizonlab.platform120.Mirror120.reported(title, why);
    }
}
