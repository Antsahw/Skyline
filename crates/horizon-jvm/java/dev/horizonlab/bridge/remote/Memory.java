package dev.horizonlab.bridge.remote;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The runtime's memory, watched (docs/bridge-performance.md R1): the most live heap it had goes to
 * {@code HORIZON_REMOTE_HEAP_PEAK} (a file Horizon reads to size the next start's heap, R2), and
 * with {@code HORIZON_MEM=1} a line every 30 s says the heap used and committed, the metaspace,
 * the code cache and the threads. JDK types only.
 */
final class Memory {
    private Memory() {}

    private static boolean started;

    static synchronized void watch() {
        if (started) return;
        started = true;
        String peakFile = System.getenv("HORIZON_REMOTE_HEAP_PEAK");
        boolean say = "1".equals(System.getenv("HORIZON_MEM"));
        if ((peakFile == null || peakFile.isEmpty()) && !say) return;
        Thread thread = new Thread(() -> {
            var memory = ManagementFactory.getMemoryMXBean();
            var threads = ManagementFactory.getThreadMXBean();
            long peak = 0, written = 0, live = 0;
            // The heap's live data: the least it used over each minute (a collection ran in it, as it runs often
            // when the heap is short), or what the collector says it kept, the more of the two.
            long windowLeast = Long.MAX_VALUE;
            int tick = 0;
            while (true) {
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException e) {
                    return;
                }
                var heap = memory.getHeapMemoryUsage();
                peak = Math.max(peak, heap.getUsed());
                windowLeast = Math.min(windowLeast, heap.getUsed());
                long afterGc = 0;
                for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
                    if (pool.getType() == MemoryType.HEAP && pool.getCollectionUsage() != null) {
                        afterGc += pool.getCollectionUsage().getUsed();
                    }
                }
                if ((tick + 1) % 6 == 0) {
                    live = Math.max(live, Math.max(windowLeast, afterGc));
                    windowLeast = Long.MAX_VALUE;
                }
                if (peakFile != null && !peakFile.isEmpty() && live > written) {
                    written = live;
                    try {
                        Files.write(Path.of(peakFile), Long.toString(live >> 20).getBytes(StandardCharsets.UTF_8));
                    } catch (Exception ignored) {
                        // Only a hint for the next start.
                    }
                }
                if (say && (tick + 1) % 3 == 0) {
                    long meta = 0, code = 0;
                    for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
                        if (pool.getType() != MemoryType.NON_HEAP) continue;
                        String name = pool.getName();
                        if (name.contains("Metaspace")) meta += pool.getUsage().getCommitted();
                        else if (name.contains("CodeHeap") || name.contains("Code Cache")) code += pool.getUsage().getCommitted();
                    }
                    System.out.println("[horizon-mem] heap used " + (heap.getUsed() >> 20) + " MB (live about " + (live >> 20)
                            + " MB, peak " + (peak >> 20) + " MB), committed " + (heap.getCommitted() >> 20) + " MB of "
                            + (heap.getMax() >> 20) + " MB; metaspace " + (meta >> 20) + " MB; code " + (code >> 20)
                            + " MB; threads " + threads.getThreadCount());
                }
                tick++;
            }
        }, "Horizon memory");
        thread.setDaemon(true);
        thread.start();
    }
}
