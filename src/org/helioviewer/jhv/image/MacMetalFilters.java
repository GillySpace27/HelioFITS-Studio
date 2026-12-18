package org.helioviewer.jhv.image;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ShortBuffer;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.opengl.angle.MacAngleBridge;
import org.lwjgl.system.MemoryUtil;

/**
 * macOS Metal compute offload for heavy per-frame image filters (MGN, exact FP16 RHEF, and fused
 * MGN -> RHEF 100%). Uses reusable off-heap staging segments and writes directly into LWJGL
 * {@link ShortBuffer} outputs with zero Java heap churn. Falls back cleanly to CPU on non-macOS,
 * when disabled via {@code -Djhv.metalFilters=false}, or when Metal is unavailable.
 */
final class MacMetalFilters {

    // Tiny images (e.g. unit-test grids) stay on CPU to avoid command-buffer submission overhead.
    static final int MIN_GPU_PIXELS = 65_536; // 256 x 256

    private static final MacMetalFilters INSTANCE = new MacMetalFilters();

    private final boolean enabled;
    private volatile int availability = -1; // -1 unknown, 0 unavailable, 1 available
    private Arena stageArena;
    private MemorySegment inStage;
    private MemorySegment outStage;
    private long stageBytes;

    private MacMetalFilters() {
        enabled = Platform.isMacOS() && !"false".equalsIgnoreCase(System.getProperty("jhv.metalFilters", "true"));
    }

    static boolean available() {
        return INSTANCE.isAvailable();
    }

    private boolean isAvailable() {
        if (!enabled)
            return false;
        int state = availability;
        if (state != -1)
            return state == 1;
        synchronized (this) {
            if (availability != -1)
                return availability == 1;
            try {
                boolean ok = MacAngleBridge.metalFiltersAvailable();
                availability = ok ? 1 : 0;
                if (ok)
                    Log.info("Metal GPU compute filters active (MGN, RHEF, MGN+RHEF)");
                return ok;
            } catch (RuntimeException | UnsatisfiedLinkError e) {
                Log.warn("Metal GPU compute filters unavailable; using CPU fallback", e);
                availability = 0;
                return false;
            }
        }
    }

    private void ensureStaging(long bytes) {
        if (bytes <= stageBytes && inStage != null && outStage != null)
            return;
        if (stageArena != null)
            stageArena.close();
        stageArena = Arena.ofShared();
        inStage = stageArena.allocate(bytes, 64);
        outStage = stageArena.allocate(bytes, 64);
        stageBytes = bytes;
    }

    static boolean mgnFloat(float[] in, float[] out, int width, int height) {
        return INSTANCE.runMgnFloat(in, out, width, height);
    }

    private synchronized boolean runMgnFloat(float[] in, float[] out, int width, int height) {
        if (!isAvailable())
            return false;
        long pixels = (long) width * height;
        long bytes = pixels * Float.BYTES;
        ensureStaging(bytes);
        MemorySegment.copy(in, 0, inStage, ValueLayout.JAVA_FLOAT, 0, (int) pixels);
        if (!MacAngleBridge.metalFilterMgnF32(inStage, outStage, width, height))
            return false;
        MemorySegment.copy(outStage, ValueLayout.JAVA_FLOAT, 0, out, 0, (int) pixels);
        return true;
    }

    static boolean mgnHalfToBuffer(short[] in, ShortBuffer dst, int width, int height) {
        return INSTANCE.runMgnHalfToBuffer(in, dst, width, height);
    }

    private synchronized boolean runMgnHalfToBuffer(short[] in, ShortBuffer dst, int width, int height) {
        if (!isAvailable() || !dst.isDirect())
            return false;
        long pixels = (long) width * height;
        ensureStaging(pixels * Short.BYTES);
        MemorySegment.copy(in, 0, inStage, ValueLayout.JAVA_SHORT, 0, (int) pixels);
        MemorySegment outAddr = MemorySegment.ofAddress(MemoryUtil.memAddress(dst));
        return MacAngleBridge.metalFilterMgnF16(inStage, outAddr, width, height);
    }

    static boolean rhefHalfToBuffer(short[] in, ShortBuffer dst, int width, int height,
                                    double pixX, double pixY, double llx, double lly) {
        return INSTANCE.runRhefHalfToBuffer(in, dst, width, height, pixX, pixY, llx, lly);
    }

    private synchronized boolean runRhefHalfToBuffer(short[] in, ShortBuffer dst, int width, int height,
                                                     double pixX, double pixY, double llx, double lly) {
        if (!isAvailable() || !dst.isDirect())
            return false;
        long pixels = (long) width * height;
        ensureStaging(pixels * Short.BYTES);
        MemorySegment.copy(in, 0, inStage, ValueLayout.JAVA_SHORT, 0, (int) pixels);
        MemorySegment outAddr = MemorySegment.ofAddress(MemoryUtil.memAddress(dst));
        return MacAngleBridge.metalFilterRhefF16(inStage, outAddr, width, height, pixX, pixY, llx, lly);
    }

    static boolean mgnRhefHalfToBuffer(short[] in, ShortBuffer dst, int width, int height,
                                       double pixX, double pixY, double llx, double lly) {
        return INSTANCE.runMgnRhefHalfToBuffer(in, dst, width, height, pixX, pixY, llx, lly);
    }

    private synchronized boolean runMgnRhefHalfToBuffer(short[] in, ShortBuffer dst, int width, int height,
                                                        double pixX, double pixY, double llx, double lly) {
        if (!isAvailable() || !dst.isDirect())
            return false;
        long pixels = (long) width * height;
        ensureStaging(pixels * Short.BYTES);
        MemorySegment.copy(in, 0, inStage, ValueLayout.JAVA_SHORT, 0, (int) pixels);
        MemorySegment outAddr = MemorySegment.ofAddress(MemoryUtil.memAddress(dst));
        return MacAngleBridge.metalFilterMgnRhefF16(inStage, outAddr, width, height, pixX, pixY, llx, lly);
    }
}
