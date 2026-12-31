package org.helioviewer.jhv.activity;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandleProxies;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.thread.AppThread;

/**
 * Two things Java does not say about the computer: how much memory it could hand out, and how busy its
 * graphics card is.
 *
 * <p>Memory: Java's own "free" on macOS and Linux counts only pages nobody uses, and a healthy system
 * keeps few of those because it fills them with files it can drop at once. So this asks for what is
 * available: {@code MemAvailable} on Linux, {@code kern.memorystatus_level} (a percentage, the figure
 * {@code memory_pressure} prints) on macOS. Windows already reports it that way.
 *
 * <p>Graphics load has no common source: {@code ioreg} on macOS, {@code nvidia-smi} elsewhere, and
 * unknown without either. Both start a process, so they run on a thread of their own, every two seconds,
 * and only while {@link #wantGpu} keeps being called, which the open health panel does.
 */
public final class Machine {

    // A native call as a plain interface, as in IoCounters
    public interface SysctlByName {
        int call(MemorySegment name, MemorySegment old, MemorySegment oldSize, MemorySegment value, long size);
    }

    private interface Available {
        long bytes(long total);
    }

    private static final long GPU_EVERY_MS = 2000, GPU_WANTED_NANOS = 5_000_000_000L;
    private static final Pattern MAC_GPU = Pattern.compile("\"Device Utilization %\"\\s*=\\s*(\\d+)");

    private static final Available AVAILABLE = available();
    private static final AtomicReference<Double> gpu = new AtomicReference<>(Double.NaN);
    private static final AtomicLong gpuWanted = new AtomicLong(System.nanoTime() - GPU_WANTED_NANOS);
    private static final AtomicBoolean gpuRunning = new AtomicBoolean();

    private Machine() {}

    /** Memory the computer could give to a program now, in bytes; Java's own figure where the system does not say. */
    public static long availableMemory() {
        if (!(ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os))
            return 0;
        long bytes = AVAILABLE == null ? -1 : AVAILABLE.bytes(os.getTotalMemorySize());
        return bytes >= 0 ? bytes : os.getFreeMemorySize();
    }

    /** Whether {@link #availableMemory} has the system's own figure and not Java's. */
    static boolean knowsAvailable() {
        return AVAILABLE != null;
    }

    @Nullable
    private static Available available() {
        try {
            if (Platform.isLinux())
                return Machine::linuxAvailable;
            if (Platform.isMacOS())
                return mac();
        } catch (RuntimeException | LinkageError e) {
            Log.warn("Available memory is not known, using free memory: " + e);
        }
        return null;
    }

    /** In a container Java speaks of the container's share and /proc of the whole host: then Java's figures stay together. */
    private static long linuxAvailable(long total) {
        long all = -1, available = -1;
        try {
            for (String line : Files.readAllLines(Path.of("/proc/meminfo"))) {
                if (line.startsWith("MemTotal:"))
                    all = Long.parseLong(line.replaceAll("\\D", "")) << 10; // kB
                else if (line.startsWith("MemAvailable:"))
                    available = Long.parseLong(line.replaceAll("\\D", "")) << 10;
            }
        } catch (IOException | NumberFormatException e) {
            return -1;
        }
        return Math.abs(all - total) < total / 100 ? available : -1;
    }

    private static Available mac() {
        Linker linker = Linker.nativeLinker();
        MemorySegment fn = linker.defaultLookup().find("sysctlbyname").orElseThrow(() -> new UnsatisfiedLinkError("sysctlbyname"));
        SysctlByName call = MethodHandleProxies.asInterfaceInstance(SysctlByName.class, linker.downcallHandle(fn, FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)));
        MemorySegment name = Arena.global().allocateFrom("kern.memorystatus_level");
        return total -> {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment level = arena.allocate(ValueLayout.JAVA_INT);
                MemorySegment size = arena.allocateFrom(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT.byteSize());
                if (call.call(name, level, size, MemorySegment.NULL, 0) != 0)
                    return -1;
                int percent = level.get(ValueLayout.JAVA_INT, 0);
                return percent < 0 || percent > 100 ? -1 : total / 100 * percent;
            }
        };
    }

    /** Somebody is looking at the graphics load: keep reading it for the next few seconds. */
    public static void wantGpu() {
        gpuWanted.set(System.nanoTime());
        if (gpuRunning.compareAndSet(false, true))
            AppThread.create(Machine::readGpu, "HFS-GpuLoad").start();
    }

    /** The graphics card's load, 0 to 1; NaN when it is not known or nobody has asked lately. */
    public static double gpuLoad() {
        return gpu.get();
    }

    private static void readGpu() {
        try {
            while (System.nanoTime() - gpuWanted.get() < GPU_WANTED_NANOS) {
                double load = Platform.isMacOS() ? parseIoreg(run("ioreg", "-r", "-d", "1", "-w0", "-c", "IOAccelerator"))
                        : parseNvidia(run("nvidia-smi", "--query-gpu=utilization.gpu", "--format=csv,noheader,nounits"));
                gpu.set(load);
                if (Double.isNaN(load)) // no such tool or no such card: it will not appear while Studio runs
                    return; // gpuRunning stays set, so it is not tried again
                Thread.sleep(GPU_EVERY_MS);
            }
            gpu.set(Double.NaN);
            gpuRunning.set(false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static double parseIoreg(String out) {
        Matcher m = MAC_GPU.matcher(out);
        return m.find() ? Math.min(100, Integer.parseInt(m.group(1))) / 100. : Double.NaN;
    }

    static double parseNvidia(String out) {
        try {
            return Math.clamp(Double.parseDouble(out.strip().lines().findFirst().orElse("").strip()), 0, 100) / 100;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** The output of a system tool, or empty when it is missing, fails or takes more than two seconds. */
    private static String run(String... command) throws InterruptedException {
        Process p = null;
        try {
            Path out = Files.createTempFile("hfs-gpu", ".txt"); // a file, so a tool that hangs with its pipe open cannot hold the thread
            try {
                p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
                return p.waitFor(2, TimeUnit.SECONDS) && p.exitValue() == 0 ? Files.readString(out, StandardCharsets.ISO_8859_1) : "";
            } finally {
                Files.deleteIfExists(out);
            }
        } catch (IOException e) {
            return "";
        } finally {
            if (p != null)
                p.destroyForcibly();
        }
    }

}
