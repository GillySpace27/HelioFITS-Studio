package org.helioviewer.jhv.opengl.angle;

import java.awt.Canvas;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

@SuppressWarnings("restricted")
public final class MacAngleBridge {
    public record Host(long handle, long layer) {}

    private static final Arena ARENA = Arena.ofShared();
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LOOKUP = SymbolLookup.libraryLookup(
            AngleLibraries.libraryPath("libjhvmetalhost.dylib"), ARENA);

    private static final MethodHandle CREATE = downcall("jhv_metal_host_create",
            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
    private static final MethodHandle GET_LAYER = downcall("jhv_metal_host_get_layer",
            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
    private static final MethodHandle SET_SCALE = downcall("jhv_metal_host_set_scale",
            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_DOUBLE));
    private static final MethodHandle SET_VISIBLE = downcall("jhv_metal_host_set_visible",
            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    private static final MethodHandle DESTROY = downcall("jhv_metal_host_destroy",
            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
    private static final MethodHandle PREPARE_DEEP = downcall("jhv_metal_host_prepare_deep",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    private static final MethodHandle RESET_DEEP = downcall("jhv_metal_host_reset_deep",
            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
    private static final MethodHandle DEEP_CANVAS_CREATE = downcall("jhv_deep_canvas_create",
            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
    private static final MethodHandle DEEP_CANVAS_RELEASE = downcall("jhv_deep_canvas_release",
            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
    private static final MethodHandle PRESENT_DEEP = downcall("jhv_metal_host_present_deep",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
    private static final MethodHandle EDR_HEADROOM = downcall("jhv_metal_host_edr_headroom",
            FunctionDescriptor.of(ValueLayout.JAVA_DOUBLE, ValueLayout.ADDRESS));
    private static final MethodHandle EDR_POTENTIAL = downcall("jhv_metal_host_edr_potential",
            FunctionDescriptor.of(ValueLayout.JAVA_DOUBLE, ValueLayout.ADDRESS));

    // The HDR projector mirror is an extra: a library built before it (the committed one can be older
    // than these sources) must cost that feature, not the whole canvas. Null when the symbol is missing.
    private static final MethodHandle MIRROR_PREPARE = optional("jhv_mirror_prepare",
            FunctionDescriptor.of(ValueLayout.JAVA_DOUBLE, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    private static final MethodHandle MIRROR_HEADROOM = optional("jhv_mirror_headroom",
            FunctionDescriptor.of(ValueLayout.JAVA_DOUBLE));
    private static final MethodHandle MIRROR_POTENTIAL = optional("jhv_mirror_potential",
            FunctionDescriptor.of(ValueLayout.JAVA_DOUBLE));
    private static final MethodHandle MIRROR_PRESENT = optional("jhv_mirror_present",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

    // Optional Metal compute image filters (MGN, exact FP16 RHEF, fused MGN+RHEF). Null when an
    // older dylib lacks them, so callers fall back cleanly to the CPU implementation.
    private static final MethodHandle FILTERS_AVAILABLE = optional("jhv_metal_filters_available",
            FunctionDescriptor.of(ValueLayout.JAVA_INT));
    private static final MethodHandle FILTER_MGN_F32 = optional("jhv_metal_filter_mgn_f32",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
    private static final MethodHandle FILTER_MGN_F16 = optional("jhv_metal_filter_mgn_f16_to_f16",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
    private static final MethodHandle FILTER_RHEF_F16 = optional("jhv_metal_filter_rhef_f16",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));
    private static final MethodHandle FILTER_MGN_RHEF_F16 = optional("jhv_metal_filter_mgn_rhef_f16",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE));

    // Optional live macOS hardware left/right modifier flags (CGEventSourceFlagsState).
    private static final MethodHandle MODIFIER_SIDES = optional("jhv_macos_modifier_sides",
            FunctionDescriptor.of(ValueLayout.JAVA_INT));

    public static void prewarm() {
        // Force class initialization and native symbol resolution before the first canvas attach.
    }

    public static Host create(Canvas canvas, double x, double y, double width, double height) {
        return AngleJAWT.withPlatformInfo(canvas, platformInfo -> {
            if (platformInfo == 0L)
                return null;

            long handle = 0L;
            try {
                MemorySegment surfaceLayers = MemorySegment.ofAddress(platformInfo);
                handle = ((MemorySegment) CREATE.invokeExact(surfaceLayers, x, y, width, height)).address();
                if (handle == 0L)
                    return null;

                MemorySegment metalHost = MemorySegment.ofAddress(handle);
                long layer = ((MemorySegment) GET_LAYER.invokeExact(metalHost)).address();
                if (layer == 0L)
                    throw new IllegalStateException("Metal host did not expose a CAMetalLayer");
                return new Host(handle, layer);
            } catch (Throwable t) {
                if (handle != 0L)
                    destroy(handle);
                throw new RuntimeException("Failed to create Metal host layer", t);
            }
        });
    }

    public static void setScale(long handle, double scale) {
        try {
            MemorySegment metalHost = MemorySegment.ofAddress(handle);
            SET_SCALE.invokeExact(metalHost, scale);
        } catch (Throwable t) {
            throw new RuntimeException("Failed to scale Metal host layer", t);
        }
    }

    public static void setVisible(long handle, boolean visible) {
        try {
            MemorySegment metalHost = MemorySegment.ofAddress(handle);
            SET_VISIBLE.invokeExact(metalHost, visible ? 1 : 0);
        } catch (Throwable t) {
            throw new RuntimeException("Failed to change Metal host visibility", t);
        }
    }

    public static void destroy(long handle) {
        if (handle == 0L)
            return;

        try {
            MemorySegment metalHost = MemorySegment.ofAddress(handle);
            DESTROY.invokeExact(metalHost);
        } catch (Throwable t) {
            throw new RuntimeException("Failed to destroy Metal host layer", t);
        }
    }

    // Switch the CAMetalLayer to the deep format: 10-bit unorm, or RGBA16Float tagged linear with
    // EDR requested.
    public static boolean prepareDeepLayer(long layer, boolean edr) {
        try {
            return (int) PREPARE_DEEP.invokeExact(MemorySegment.ofAddress(layer), edr ? 1 : 0) != 0;
        } catch (Throwable t) {
            throw new RuntimeException("Failed to prepare deep-colour layer", t);
        }
    }

    // Undo prepareDeepLayer's flip before ANGLE takes the layer back as a window surface.
    public static void resetDeepLayer(long layer) {
        try {
            RESET_DEEP.invokeExact(MemorySegment.ofAddress(layer));
        } catch (Throwable t) {
            throw new RuntimeException("Failed to reset deep-colour layer", t);
        }
    }

    // An RGB10_A2 (or, for EDR, RGBA16F) IOSurface for the canvas; 0 on failure. Release with deepCanvasRelease.
    public static long deepCanvasCreate(int width, int height, boolean edr) {
        try {
            return ((MemorySegment) DEEP_CANVAS_CREATE.invokeExact(width, height, edr ? 1 : 0)).address();
        } catch (Throwable t) {
            throw new RuntimeException("Failed to create deep-colour canvas IOSurface", t);
        }
    }

    public static void deepCanvasRelease(long ioSurface) {
        if (ioSurface == 0L)
            return;
        try {
            DEEP_CANVAS_RELEASE.invokeExact(MemorySegment.ofAddress(ioSurface));
        } catch (Throwable t) {
            throw new RuntimeException("Failed to release deep-colour canvas IOSurface", t);
        }
    }

    // Carry the rendered IOSurface into the layer's drawable and present it. Call after glFinish.
    public static boolean presentDeep(long layer, long ioSurface, int width, int height, boolean edr) {
        try {
            return (int) PRESENT_DEEP.invokeExact(MemorySegment.ofAddress(layer),
                    MemorySegment.ofAddress(ioSurface), width, height, edr ? 1 : 0) != 0;
        } catch (Throwable t) {
            throw new RuntimeException("Failed to present deep-colour canvas", t);
        }
    }

    // The screen's EDR headroom in SDR whites, as of the last EDR present (1 before any).
    public static double edrHeadroom(long layer) {
        return call("Failed to read EDR headroom", () -> (double) EDR_HEADROOM.invokeExact(MemorySegment.ofAddress(layer)));
    }

    // What the screen could offer once EDR content is on it; 1 on a display without EDR.
    public static double edrPotential(long layer) {
        return call("Failed to read EDR potential headroom", () -> (double) EDR_POTENTIAL.invokeExact(MemorySegment.ofAddress(layer)));
    }

    // Make a projector window's layer an EDR layer; returns its screen's potential headroom
    // (above 1: that screen can show HDR now).
    public static double mirrorPrepare(long layer, int displayId) {
        if (MIRROR_PREPARE == null || MIRROR_HEADROOM == null || MIRROR_POTENTIAL == null || MIRROR_PRESENT == null)
            return 1; // no mirror in this library: HdrMirror falls back to the SDR one
        return call("Failed to prepare the projector mirror layer",
                () -> (double) MIRROR_PREPARE.invokeExact(MemorySegment.ofAddress(layer), displayId));
    }

    // The projector screen's headroom and potential, as of the last mirror present.
    public static double mirrorHeadroom() {
        return call("Failed to read the projector's EDR headroom", () -> (double) MIRROR_HEADROOM.invokeExact());
    }

    public static double mirrorPotential() {
        return call("Failed to read the projector's EDR potential", () -> (double) MIRROR_POTENTIAL.invokeExact());
    }

    // Draw the canvas IOSurface's region (x, y, w, h; GL rows) into the mirror layer, fitted in a
    // drawable of dw x dh. Call after presentDeep.
    public static boolean mirrorPresent(long layer, long ioSurface, int sw, int sh, int x, int y, int w, int h, int dw, int dh) {
        return call("Failed to present the projector mirror", () -> (int) MIRROR_PRESENT.invokeExact(MemorySegment.ofAddress(layer),
                MemorySegment.ofAddress(ioSurface), sw, sh, x, y, w, h, dw, dh)) != 0;
    }

    /** True when the bundled Metal library has compiled compute filter pipelines ready on this Mac. */
    public static boolean metalFiltersAvailable() {
        if (FILTERS_AVAILABLE == null || FILTER_MGN_F32 == null || FILTER_MGN_F16 == null
                || FILTER_RHEF_F16 == null || FILTER_MGN_RHEF_F16 == null)
            return false;
        return call("Failed to probe Metal compute filters", () -> (int) FILTERS_AVAILABLE.invokeExact()) != 0;
    }

    public static boolean metalFilterMgnF32(MemorySegment in, MemorySegment out, int width, int height) {
        if (FILTER_MGN_F32 == null)
            return false;
        return call("Metal MGN f32 failed", () -> (int) FILTER_MGN_F32.invokeExact(in, out, width, height)) != 0;
    }

    public static boolean metalFilterMgnF16(MemorySegment in, MemorySegment out, int width, int height) {
        if (FILTER_MGN_F16 == null)
            return false;
        return call("Metal MGN f16 failed", () -> (int) FILTER_MGN_F16.invokeExact(in, out, width, height)) != 0;
    }

    public static boolean metalFilterRhefF16(MemorySegment in, MemorySegment out, int width, int height,
                                             double pixX, double pixY, double llx, double lly) {
        if (FILTER_RHEF_F16 == null)
            return false;
        return call("Metal RHEF f16 failed", () -> (int) FILTER_RHEF_F16.invokeExact(in, out, width, height, pixX, pixY, llx, lly)) != 0;
    }

    public static boolean metalFilterMgnRhefF16(MemorySegment in, MemorySegment out, int width, int height,
                                                double pixX, double pixY, double llx, double lly) {
        if (FILTER_MGN_RHEF_F16 == null)
            return false;
        return call("Metal MGN+RHEF f16 failed", () -> (int) FILTER_MGN_RHEF_F16.invokeExact(in, out, width, height, pixX, pixY, llx, lly)) != 0;
    }

    /** Live macOS left/right modifier bitmask (bits 0..7), or -1 if the symbol is unavailable. */
    public static int modifierSides() {
        if (MODIFIER_SIDES == null)
            return -1;
        return call("Failed to query macOS modifier sides", () -> (int) MODIFIER_SIDES.invokeExact());
    }

    private interface NativeCall<T> {
        T run() throws Throwable;
    }

    // A downcall's checked Throwable as a RuntimeException naming what failed: the one catch every
    // wrapper here shares, rather than one per wrapper.
    private static <T> T call(String what, NativeCall<T> c) {
        try {
            return c.run();
        } catch (Throwable t) {
            throw new RuntimeException(what, t);
        }
    }

    private static MethodHandle optional(String symbol, FunctionDescriptor descriptor) {
        return LOOKUP.find(symbol).map(function -> LINKER.downcallHandle(function, descriptor)).orElse(null);
    }

    private static MethodHandle downcall(String symbol, FunctionDescriptor descriptor) {
        MemorySegment function = LOOKUP.find(symbol).orElseThrow(() -> new UnsatisfiedLinkError(symbol));
        return LINKER.downcallHandle(function, descriptor);
    }

    private MacAngleBridge() {}
}
