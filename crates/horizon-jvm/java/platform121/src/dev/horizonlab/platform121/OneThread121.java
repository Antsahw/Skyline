package dev.horizonlab.platform121;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * The thread that waits for a reload as the game's own thread is in one: what the reload has done there is done here, one
 * after the other. SimpleReloadInstance counts its listeners off in a plain HashSet there; counted off by several workers at
 * once, one was lost now and then, and the reload never ended.
 */
final class OneThread121 {
    private OneThread121() {}

    /** What `work` gives, `work` handed this thread as the game's executor. */
    static <T> T await(Function<Executor, CompletableFuture<T>> work) throws InterruptedException, ExecutionException {
        var tasks = new LinkedBlockingQueue<Runnable>();
        var result = work.apply(tasks::add);
        result.whenComplete((value, error) -> tasks.add(() -> {}));
        while (!result.isDone()) {
            var task = tasks.poll(60, TimeUnit.SECONDS);
            if (task != null) task.run();
            else System.out.println("OneThread121: the mods' data is still loading, nothing done for a minute");
        }
        return result.get();
    }
}
