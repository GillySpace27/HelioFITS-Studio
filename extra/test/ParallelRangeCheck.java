package org.helioviewer.jhv.thread;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

// Image filters must run on ParallelRange's own pool, never on the common pool or the caller: that is
// what keeps a filter switch from taking every core and freezing the interface.
public class ParallelRangeCheck {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws InterruptedException {
        AtomicIntegerArray hits = new AtomicIntegerArray(1000);
        AtomicBoolean elsewhere = new AtomicBoolean();
        Thread caller = Thread.currentThread();
        ParallelRange.run(1000, (from, to) -> {
            Thread t = Thread.currentThread();
            if (t == caller || (t instanceof java.util.concurrent.ForkJoinWorkerThread w && w.getPool() == ForkJoinPool.commonPool()))
                elsewhere.set(true);
            ParallelRange.run(to - from, (a, b) -> { // nested must not deadlock
                for (int i = from + a; i < from + b; i++)
                    hits.incrementAndGet(i);
            });
        });
        boolean once = true;
        for (int i = 0; i < hits.length(); i++)
            once &= hits.get(i) == 1;
        check(once, "every index runs once, nested calls included");
        check(!elsewhere.get(), "work stays off the caller and the common pool");

        // many callers at once, as the prefetch threads are: together they stay inside one pool's width
        int width = Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
        AtomicInteger busy = new AtomicInteger(), peak = new AtomicInteger();
        Thread[] callers = new Thread[8];
        for (int c = 0; c < callers.length; c++) {
            callers[c] = new Thread(() -> ParallelRange.run(64, (from, to) -> {
                peak.accumulateAndGet(busy.incrementAndGet(), Math::max);
                java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
                busy.decrementAndGet();
            }));
            callers[c].start();
        }
        for (Thread t : callers)
            t.join();
        check(peak.get() <= width, "concurrent calls share the width " + width + ", peak " + peak.get());
        System.exit(failures == 0 ? 0 : 1);
    }

}
