package org.helioviewer.jhv.thread;

import java.util.concurrent.ForkJoinPool;
import java.util.stream.IntStream;

public final class ParallelRange {
    // Its own pool, two short of the machine. On the common pool, with the prefetch threads joining
    // in, a filter switch ran about 24 computing threads on 16 cores and the interface froze while it
    // waited for Java2D's render thread to get a core. A caller from outside only waits, so this width
    // is the whole of the filtering, however many frames are being filtered at once.
    private static final ForkJoinPool POOL = new ForkJoinPool(Math.max(1, Runtime.getRuntime().availableProcessors() - 2));

    @FunctionalInterface
    public interface Task {
        void run(int from, int to);
    }

    public static void run(int length, Task task) {
        if (length <= 0)
            return;

        int chunks = Math.min(POOL.getParallelism(), length);
        POOL.submit(() -> IntStream.range(0, chunks).parallel().forEach(chunk -> {
            int from = chunk * length / chunks;
            int to = (chunk + 1) * length / chunks;
            task.run(from, to);
        })).join();
    }

    private ParallelRange() {}
}
