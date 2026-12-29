package dev.horizonlab.platform121.mixin;

import java.util.Queue;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The hollow server and client loop no thread of their own (they are allocated, their queue never
 * made): work a mod hands them (`server.execute`, `Minecraft.execute`: a payload's handler, Jade's
 * reload listener) runs at once, on the caller's thread, which is the one the mods run on.
 */
@Mixin(BlockableEventLoop.class)
public abstract class BlockableEventLoopMixin {
    @Shadow @Final private Queue<Runnable> pendingRunnables;

    @Inject(method = "execute", at = @At("HEAD"), cancellable = true)
    private void horizon$execute(Runnable task, CallbackInfo ci) {
        if (pendingRunnables == null) {
            task.run();
            ci.cancel();
        }
    }

    @Inject(method = "tell", at = @At("HEAD"), cancellable = true)
    private void horizon$tell(Runnable task, CallbackInfo ci) {
        if (pendingRunnables == null) {
            task.run();
            ci.cancel();
        }
    }

    /**
     * The mirror server's "thread" is whichever is calling, as its work runs on the call that asks (above): code
     * that hands work on to it unless it is on it already (PacketUtils) would do so for ever.
     */
    @Inject(method = "isSameThread", at = @At("HEAD"), cancellable = true)
    private void horizon$sameThread(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (pendingRunnables == null) cir.setReturnValue(true);
    }
}
