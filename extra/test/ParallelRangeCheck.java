package org.helioviewer.jhv.thread;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

// Image filters must run on ParallelRange's own pool, never on the common pool or the caller: that is
// what keeps a filter switch from taking every core and freezing the interface.
public class ParallelRangeCheck {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        AtomicInteger covered = new AtomicInteger();
        AtomicBoolean elsewhere = new AtomicBoolean();
        Thread caller = Thread.currentThread();
        ParallelRange.run(1000, (from, to) -> {
            Thread t = Thread.currentThread();
            if (t == caller || (t instanceof java.util.concurrent.ForkJoinWorkerThread w && w.getPool() == ForkJoinPool.commonPool()))
                elsewhere.set(true);
            ParallelRange.run(to - from, (a, b) -> covered.addAndGet(b - a)); // nested must not deadlock
        });
        check(covered.get() == 1000, "every index runs once, nested calls included");
        check(!elsewhere.get(), "work stays off the caller and the common pool");
        System.exit(failures == 0 ? 0 : 1);
    }

}
