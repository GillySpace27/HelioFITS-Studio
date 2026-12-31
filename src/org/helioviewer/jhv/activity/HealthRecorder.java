package org.helioviewer.jhv.activity;

import java.awt.EventQueue;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.thread.AppThread;
import org.helioviewer.jhv.thread.DecodePool;

/**
 * Keeps the last five minutes of {@link Health}, one reading a second, on a thread of its own.
 *
 * <p>It always runs, so what led up to a problem is already there when somebody looks. It never waits
 * for the event thread: it posts one small task a second there, measures how long the answer takes, and
 * carries on, so a frozen window is recorded as it happens although it can only be drawn afterwards.
 * Free disk space is asked on another thread, since a network drive that has gone away can hold the
 * question for minutes.
 *
 * <p>Everything is a difference of running totals ({@link Activity}, {@link IoCounters}, the process's
 * processor time), so nothing is missed between readings.
 */
public final class HealthRecorder {

    public static final int SECONDS = 300;
    private static final int SPACE_EVERY_S = 30;

    private static final ArrayDeque<Health> ring = new ArrayDeque<>(SECONDS);
    private static final AtomicLong count = new AtomicLong();
    private static final AtomicBoolean started = new AtomicBoolean();

    // the event thread's answer
    private static final AtomicLong posted = new AtomicLong(); // nanoTime of the task not answered yet, 0 for none
    private static final AtomicReference<Double> answer = new AtomicReference<>(Double.NaN);
    private static final AtomicReference<Health.Facts> facts = new AtomicReference<>(Health.Facts.NONE);

    /** Free space last seen, and when: old news is not shown. */
    private record Space(double gb, String folder, long nanos) {}

    private static final AtomicReference<Space> space = new AtomicReference<>(new Space(Double.NaN, "", System.nanoTime()));

    /** The running totals at one moment. */
    private record Totals(long nanos, long cpuNanos, long net, long upload, long replaced, long read, long written) {
        static Totals now() {
            IoCounters.Sample io = Sampler.osCountersEnabled() ? IoCounters.sample() : null;
            long cpu = ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os ? os.getProcessCpuTime() : -1;
            return new Totals(System.nanoTime(), cpu, Activity.netBytesTotal(), Activity.gpuBytesTotal(), Activity.gpuReplacedTotal(),
                    io == null ? -1 : io.read(), io == null ? -1 : io.written());
        }
    }

    private static final AtomicReference<Totals> last = new AtomicReference<>();

    private HealthRecorder() {}

    /** Starts recording. {@code onEventThread} reads the facts that live there; it must be quick. */
    public static void start(Supplier<Health.Facts> onEventThread) {
        if (!started.compareAndSet(false, true))
            return;
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> AppThread.create(r, "HFS-Health"));
        timer.scheduleAtFixedRate(() -> {
            try {
                tick(onEventThread);
            } catch (RuntimeException e) { // a reading that fails is a gap; the recorder must not die
                Activity.event(Activity.Kind.LOG, "health", "Health reading: " + e);
            }
        }, 1, 1, TimeUnit.SECONDS);
        ScheduledExecutorService disks = Executors.newSingleThreadScheduledExecutor(r -> AppThread.create(r, "HFS-DiskSpace"));
        disks.scheduleWithFixedDelay(() -> space.set(freeSpace()), 0, SPACE_EVERY_S, TimeUnit.SECONDS);
    }

    static void tick(Supplier<Health.Facts> onEventThread) {
        long now = System.nanoTime(), waiting = posted.get();
        double window = waiting != 0 ? (now - waiting) / 1e6 : answer.get();
        if (waiting == 0) {
            posted.set(now);
            EventQueue.invokeLater(() -> {
                answer.set((System.nanoTime() - now) / 1e6);
                try {
                    facts.set(onEventThread.get());
                } finally {
                    posted.set(0);
                }
            });
        }
        Totals t = Totals.now(), was = last.getAndSet(t);
        if (was != null)
            add(reading(was, t, window, facts.get()));
    }

    private static Health reading(Totals was, Totals t, double window, Health.Facts f) {
        double dt = (t.nanos - was.nanos) / 1e9, cpuAll = Double.NaN, memory = Double.NaN;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            double load = os.getCpuLoad();
            cpuAll = load < 0 ? Double.NaN : load;
            memory = 1 - Machine.availableMemory() / (double) Math.max(1, os.getTotalMemorySize());
        }
        double cpu = t.cpuNanos < 0 || was.cpuNanos < 0 ? Double.NaN
                : Math.clamp((t.cpuNanos - was.cpuNanos) / 1e9 / dt / Runtime.getRuntime().availableProcessors(), 0, 1);
        MemoryHealth.Reading m = MemoryHealth.latest();
        Space s = space.get();
        return new Health(System.currentTimeMillis(), window, f.fps(), f.ask(),
                cpu, Double.isNaN(cpuAll) ? Double.NaN : Math.max(cpu, cpuAll), // two clocks: never show Studio above the whole
                m == null ? Double.NaN : m.heapAfterGc(), m == null ? Double.NaN : m.gcShare(), memory,
                mb(t.upload - was.upload, dt), mb(t.replaced - was.replaced, dt), Machine.gpuLoad(),
                mb(t.net - was.net, dt), Activity.level(Activity.Kind.NET),
                t.read < 0 || was.read < 0 ? Double.NaN : mb(t.read - was.read, dt), t.written < 0 || was.written < 0 ? Double.NaN : mb(t.written - was.written, dt),
                DecodePool.executor().getActiveCount() + DecodePool.executor().getQueue().size(),
                System.nanoTime() - s.nanos > 4L * SPACE_EVERY_S * 1_000_000_000L ? Double.NaN : s.gb, f.work(), f.detail());
    }

    private static double mb(long bytes, double seconds) {
        return Math.max(0, bytes) / 1e6 / seconds;
    }

    static void add(Health h) {
        synchronized (ring) {
            if (ring.size() == SECONDS)
                ring.removeFirst();
            ring.addLast(h);
        }
        count.incrementAndGet();
    }

    /** The readings held, oldest first. */
    public static List<Health> history() {
        synchronized (ring) {
            return List.copyOf(ring);
        }
    }

    /** Goes up with every reading: what is drawn from the same count need not be drawn again. */
    public static long count() {
        return count.get();
    }

    /** The folder on the disk that {@link Health#freeGb} speaks of. */
    public static String fullestFolder() {
        return space.get().folder;
    }

    private static Space freeSpace() {
        double least = Double.NaN;
        String where = "";
        for (Directories d : new Directories[]{Directories.EXPORTS, Directories.FILECACHE, Directories.JPEG2000}) {
            try {
                double gb = Files.getFileStore(Path.of(d.getPath())).getUsableSpace() / 1e9;
                if (!(gb >= least)) { // also when nothing has been read yet
                    least = gb;
                    where = d.getPath();
                }
            } catch (IOException | RuntimeException e) { // not there now, or a path this system refuses: the others still count
                continue;
            }
        }
        return new Space(least, where, System.nanoTime());
    }

}
