package org.helioviewer.jhv.app;

import java.lang.management.ManagementFactory;

/**
 * One share of the machine's memory for everything HelioFITS Studio caches, split between the Java
 * heap (JPIP bins) and the decoded frames, which live outside it.
 *
 * <p>Before this the two had separate budgets that did not know about each other: decoded frames
 * took 40% of physical memory on their own and the heap defaulted to 25%, so together they
 * outgrew the machine and went to swap. The share is a Setting, 50% by default, because a larger
 * cache keeps more of a movie ready to loop and a smaller one leaves room for other programs.
 */
public final class MemoryBudget {

    public static final String SHARE_KEY = "memory.sharePercent";
    public static final String GPU_CACHE_MB_KEY = "memory.gpuTextureCacheMB";
    public static final int DEFAULT_SHARE = 50;
    private static final long FLOOR = 256L << 20; // below this a single frame's bins would not fit
    private static final long DECODED_FLOOR = 512L << 20; // a few 32 MiB frames, so the viewer still works on a tiny share
    private static final long GPU_CACHE_MIN = 128L << 20;
    private static final long GPU_CACHE_MAX = 4L << 30;
    private static final java.util.concurrent.atomic.AtomicReference<CachedShare> CACHED_SHARE = new java.util.concurrent.atomic.AtomicReference<>();

    private record CachedShare(long version, int sharePercent, long gpuCacheBytes) {}

    /** A quarter of the share goes to the heap, the rest to decoded frames. */
    private static final int HEAP_PART = 4;

    private static CachedShare cached() {
        long v = Settings.version();
        CachedShare cur = CACHED_SHARE.get();
        if (cur != null && cur.version() == v)
            return cur;
        int share = DEFAULT_SHARE;
        try {
            String raw = Settings.getProperty(SHARE_KEY);
            if (raw != null && !raw.isBlank())
                share = Math.clamp(Integer.parseInt(raw.trim()), 10, 90);
        } catch (RuntimeException e) { // unset or not a number: the default, never a reason to fail
        }
        long gpuBytes = parseGpuCacheBytes(decodedBytes(total(physical(), share)));
        CachedShare built = new CachedShare(v, share, gpuBytes);
        CACHED_SHARE.set(built);
        return built;
    }

    private static long parseGpuCacheBytes(long decoded) {
        String prop = System.getProperty("jhv.gpuTextureCacheMB");
        if (prop != null && !prop.isBlank()) {
            try {
                long mb = Long.parseLong(prop.trim());
                return mb <= 0 ? 0L : mb << 20;
            } catch (RuntimeException ignored) {
            }
        }
        String setting = Settings.getProperty(GPU_CACHE_MB_KEY);
        if (setting != null && !setting.isBlank()) {
            try {
                long mb = Long.parseLong(setting.trim());
                return mb <= 0 ? 0L : mb << 20;
            } catch (RuntimeException ignored) {
            }
        }
        return Math.clamp(decoded / 16, GPU_CACHE_MIN, GPU_CACHE_MAX);
    }

    public static int sharePercent() {
        return cached().sharePercent();
    }

    /** Byte cap for the GPU texture LRU cache; 0 disables multi-frame GPU texture caching. */
    public static long gpuTextureBytes() {
        return cached().gpuCacheBytes();
    }

    public static long physical() {
        return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize();
    }

    /** Heap plus decoded frames, in bytes. */
    public static long total() {
        return total(physical(), sharePercent());
    }

    /** What JPIP data bins may hold: half the heap's part, since the rest of the heap is the program itself. */
    public static long binBytes() {
        long override = Long.getLong("jhv.binBudgetMB", 0) << 20; // for tests and diagnosis: forces the eviction path on a small movie
        return override > 0 ? override : binBytes(total());
    }

    /** What decoded frames may hold, in native memory. */
    public static long decodedBytes() {
        return decodedBytes(total());
    }

    static long total(long physical, int percent) {
        return physical * percent / 100;
    }

    static long binBytes(long total) {
        return Math.max(FLOOR, total / HEAP_PART / 2);
    }

    static long decodedBytes(long total) {
        return Math.max(DECODED_FLOOR, total - total / HEAP_PART);
    }

    private MemoryBudget() {}

}
