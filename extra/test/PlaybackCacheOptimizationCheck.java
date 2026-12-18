package org.helioviewer.jhv.image;

import java.nio.ShortBuffer;
import java.util.Random;

import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeMap;

/**
 * Verifies exact parity and safety invariants for the playback/RAM/cache optimizations:
 * direct half-float RHEF matches the float path bit-for-bit, fused BlockMean.reduceDisplay
 * matches the reference reduction, pooled ImageBuffers keep distinct monotonic ids, and
 * TimeMap O(1) indexedValue/nearestValue match the map entries.
 */
public final class PlaybackCacheOptimizationCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        checkRhefDirectParity();
        checkReduceDisplayParity();
        checkNativePoolAndIds();
        checkTimeMapIndexedValues();
        checkTiledMgnAndChainedDirectHalf();
        checkMetalGpuFilterParity();

        System.out.println(failures == 0 ? "PlaybackCacheOptimizationCheck: PASS" : "PlaybackCacheOptimizationCheck: " + failures + " FAIL");
        if (failures != 0)
            System.exit(1);
    }

    private static void checkRhefDirectParity() {
        int w = 97, h = 83;
        short[] halves = new short[w * h];
        Random rng = new Random(42L);
        for (int i = 0; i < halves.length; i++) {
            int r = rng.nextInt(100);
            if (r < 5)
                halves[i] = Float.floatToFloat16(0f);
            else if (r < 8)
                halves[i] = Float.floatToFloat16(-0.25f);
            else if (r < 11)
                halves[i] = Float.floatToFloat16(2.5f);
            else if (r < 13)
                halves[i] = Float.floatToFloat16(Float.NaN);
            else if (r < 15)
                halves[i] = Float.floatToFloat16(Float.POSITIVE_INFINITY);
            else
                halves[i] = Float.floatToFloat16(rng.nextFloat() * 0.99f + 0.005f);
        }

        SunCenteredRegion centered = new SunCenteredRegion(new Region(-10, -10, 20, 20));
        FilterRHEF rhef = new FilterRHEF(centered);
        float[] refFloats = rhef.filterHalf(halves, w, h);
        ImageFilter filter = ImageFilter.of(ImageFilter.Type.RHEF, FilterChain.EMPTY, centered);
        ImageBuffer direct = ImageBuffer.fromShorts(w, h, ImageBuffer.Format.Gray16F, halves, filter);
        ShortBuffer got = (ShortBuffer) direct.buffer;

        int mismatches = 0;
        for (int i = 0; i < halves.length; i++) {
            short want = Float.floatToFloat16(Math.clamp(refFloats[i], 0f, 1f));
            short actual = got.get(i);
            boolean bothNan = Float.isNaN(Float.float16ToFloat(want)) && Float.isNaN(Float.float16ToFloat(actual));
            if (want != actual && !bothNan)
                mismatches++;
        }
        direct.releaseTransient();
        expect("RHEF direct half-float path matches float reference bit-for-bit (" + mismatches + " mismatches)", mismatches == 0);

        // Repeat with same geometry to exercise the Annuli cache hit path.
        ImageBuffer direct2 = ImageBuffer.fromShorts(w, h, ImageBuffer.Format.Gray16F, halves, filter);
        ShortBuffer got2 = (ShortBuffer) direct2.buffer;
        int mismatches2 = 0;
        for (int i = 0; i < halves.length; i++) {
            short want = Float.floatToFloat16(Math.clamp(refFloats[i], 0f, 1f));
            short actual = got2.get(i);
            boolean bothNan = Float.isNaN(Float.float16ToFloat(want)) && Float.isNaN(Float.float16ToFloat(actual));
            if (want != actual && !bothNan)
                mismatches2++;
        }
        direct2.releaseTransient();
        expect("RHEF Annuli cache hit matches bit-for-bit (" + mismatches2 + " mismatches)", mismatches2 == 0);
    }

    private static void checkReduceDisplayParity() {
        int w = 53, h = 47, factor = 4;
        short[] src = new short[w * h];
        Random rng = new Random(123L);
        for (int i = 0; i < src.length; i++) {
            int r = rng.nextInt(50);
            if (r == 0)
                src[i] = Float.floatToFloat16(Float.NaN);
            else if (r == 1)
                src[i] = Float.floatToFloat16(Float.POSITIVE_INFINITY);
            else
                src[i] = Float.floatToFloat16(rng.nextFloat());
        }
        ImageBuffer full = ImageBuffer.fromShorts(w, h, ImageBuffer.Format.Gray16F, src, ImageFilter.NONE);
        ImageBuffer reduced = BlockMean.reduceDisplay(full, factor);

        // Reference: bottom-up unpack -> BlockMean.reduce -> top-down pack
        float[] grid = new float[w * h];
        for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++)
                grid[j * w + i] = Float.float16ToFloat(src[(h - 1 - j) * w + i]);
        float[] ref = BlockMean.reduce(grid, w, h, factor);
        int ow = BlockMean.reducedSize(w, factor), oh = BlockMean.reducedSize(h, factor);
        ShortBuffer got = (ShortBuffer) reduced.buffer;

        int mismatches = 0;
        for (int j = 0; j < oh; j++) {
            for (int i = 0; i < ow; i++) {
                float v = ref[j * ow + i];
                short want = Float.floatToFloat16(Float.isNaN(v) ? 0f : v);
                if (got.get((oh - 1 - j) * ow + i) != want)
                    mismatches++;
            }
        }
        full.releaseTransient();
        reduced.releaseTransient();
        expect("fused BlockMean.reduceDisplay matches reference bit-for-bit (" + mismatches + " mismatches)", mismatches == 0);
    }

    private static void checkNativePoolAndIds() {
        short[] data = new short[256 * 256];
        ImageBuffer a = ImageBuffer.fromShorts(256, 256, ImageBuffer.Format.Gray16F, data, ImageFilter.NONE);
        long idA = a.id;
        a.releaseTransient(); // returns slab to NativePool
        ImageBuffer b = ImageBuffer.fromShorts(256, 256, ImageBuffer.Format.Gray16F, data, ImageFilter.NONE);
        long idB = b.id;
        b.releaseTransient();
        ImageBuffer.drainNativePool();
        expect("recycled native slab gets a strictly greater ImageBuffer.id", idB > idA);
    }

    private static void checkTimeMapIndexedValues() {
        TimeMap<String> map = new TimeMap<>();
        long t0 = 1_700_000_000_000L;
        for (int i = 0; i < 64; i++)
            map.put(new JHVTime(t0 + i * 60_000L), "f" + i);
        map.buildIndex();
        boolean ok = true;
        for (int i = 0; i < 64; i++) {
            ok &= ("f" + i).equals(map.indexedValue(i));
            ok &= ("f" + i).equals(map.nearestValue(new JHVTime(t0 + i * 60_000L + 10_000L)));
        }
        ok &= "f0".equals(map.indexedValue(-5));
        ok &= "f63".equals(map.indexedValue(999));
        expect("TimeMap O(1) indexedValue and nearestValue match entries and clamp bounds", ok);
    }

    private static void checkTiledMgnAndChainedDirectHalf() {
        int w = 137, h = 113; // non-multiple of V_TILE=32 tests partial strip handling
        Random rng = new Random(1234L);
        short[] halves = new short[w * h];
        for (int i = 0; i < halves.length; i++)
            halves[i] = Float.floatToFloat16(0.05f + rng.nextFloat() * 0.9f);

        SunCenteredRegion region = SunCenteredRegion.fromImageRegion(
                new Region(-w * 0.5, -h * 0.5, w, h), org.helioviewer.jhv.math.Vec2.ZERO);
        FilterChain rhef100 = FilterChain.EMPTY.add(new FilterChain.Stage(ImageFilter.Type.RHEF, 1f));
        ImageFilter mgnRhef = ImageFilter.of(ImageFilter.Type.MGN, rhef100, region);

        expect("MGN + RHEF (100%) supports direct half-float buffer output", mgnRhef.supportsDirectHalf());

        ImageBuffer direct = ImageBuffer.fromShorts(w, h, ImageBuffer.Format.Gray16F, halves, mgnRhef);
        float[] ref = mgnRhef.apply(halves, w, h);
        ShortBuffer got = (ShortBuffer) direct.buffer;
        int mismatches = 0;
        for (int i = 0; i < ref.length; i++) {
            short expected = Float.floatToFloat16(Math.clamp(ref[i], 0f, 1f));
            if (got.get(i) != expected)
                mismatches++;
        }
        direct.releaseTransient();
        expect("direct chained MGN+RHEF matches apply() bit-for-bit on odd 137x113 (" + mismatches + " mismatches)", mismatches == 0);
    }

    private static void checkMetalGpuFilterParity() {
        org.helioviewer.jhv.app.Platform.init();
        if (!MacMetalFilters.available()) {
            expect("Metal GPU filters unavailable on this host; CPU fallback active", !ImageFilter.usesGpuCompute());
            return;
        }
        int w = 301, h = 277; // odd dimensions above MIN_GPU_PIXELS (65536)
        int n = w * h;
        Random rng = new Random(777L);
        float[] fIn = new float[n];
        short[] finiteHalves = new short[n];
        short[] specialHalves = new short[n];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                double r = Math.hypot(x - w * 0.4, y - h * 0.45) + 1.0;
                float v = (float) (0.05 + 0.8 / (1.0 + r * 0.02) + 0.08 * Math.sin(x * 0.13) * Math.cos(y * 0.11) + rng.nextFloat() * 0.03);
                fIn[i] = v;
                finiteHalves[i] = Float.floatToFloat16(v);
                float sv = v;
                if (i % 997 == 0) sv = 0f;
                else if (i % 997 == 1) sv = -0.25f;
                else if (i % 997 == 2) sv = 1.75f;
                else if (i % 997 == 3) sv = Float.NaN;
                else if (i % 997 == 4) sv = Float.POSITIVE_INFINITY;
                else if (i % 997 == 5) sv = Float.NEGATIVE_INFINITY;
                else if (i % 997 == 6) sv = -0.0f;
                specialHalves[i] = Float.floatToFloat16(sv);
            }
        }

        // 1. MGN float32 GPU vs CPU
        float[] mgnGpu = new float[n];
        boolean ranMgnF32 = MacMetalFilters.mgnFloat(fIn, mgnGpu, w, h);
        float[] mgnCpu = FilterMGN.filterCpu(fIn, w, h);
        double maxMgnDiff = 0;
        for (int i = 0; i < n; i++)
            maxMgnDiff = Math.max(maxMgnDiff, Math.abs(mgnGpu[i] - mgnCpu[i]));
        expect("Metal GPU MGN float32 matches CPU within 1e-5 (maxDiff=" + String.format("%.2e", maxMgnDiff) + ")",
                ranMgnF32 && maxMgnDiff < 1e-5);

        // 2. RHEF half GPU vs CPU (including NaN, -0, +Inf, -Inf, negative, 0, off-center non-square region)
        SunCenteredRegion region = SunCenteredRegion.fromImageRegion(
                new Region(-110.3, -95.7, w * 0.85, h * 0.92), org.helioviewer.jhv.math.Vec2.ZERO);
        FilterRHEF rhef = new FilterRHEF(region);
        ImageFilter rhefFilter = ImageFilter.of(ImageFilter.Type.RHEF, FilterChain.EMPTY, region);
        ImageBuffer rhefGpuBuf = ImageBuffer.fromShorts(w, h, ImageBuffer.Format.Gray16F, specialHalves, rhefFilter);
        ShortBuffer gotRhef = (ShortBuffer) rhefGpuBuf.buffer;
        float[] rhefCpuRef = rhef.filterHalf(specialHalves, w, h);
        int rhefDiffs = 0;
        for (int i = 0; i < n; i++) {
            short want = Float.floatToFloat16(Math.clamp(rhefCpuRef[i], 0f, 1f));
            short actual = gotRhef.get(i);
            boolean bothNan = Float.isNaN(Float.float16ToFloat(want)) && Float.isNaN(Float.float16ToFloat(actual));
            if (want != actual && !bothNan)
                rhefDiffs++;
        }
        rhefGpuBuf.releaseTransient();
        expect("Metal GPU RHEF matches CPU bit-for-bit on odd 301x277 with specials (" + rhefDiffs + " diffs)", rhefDiffs == 0);

        // 3. Standalone MGN half GPU vs CPU
        ImageFilter mgnFilter = ImageFilter.of(ImageFilter.Type.MGN, FilterChain.EMPTY, region);
        ImageBuffer mgnGpuBuf = ImageBuffer.fromShorts(w, h, ImageBuffer.Format.Gray16F, finiteHalves, mgnFilter);
        ShortBuffer gotMgn = (ShortBuffer) mgnGpuBuf.buffer;
        float[] mgnFromHalfIn = new float[n];
        for (int i = 0; i < n; i++)
            mgnFromHalfIn[i] = Float.float16ToFloat(finiteHalves[i]);
        float[] mgnHalfCpuRef = FilterMGN.filterCpu(mgnFromHalfIn, w, h);
        int mgnMaxUlp = 0;
        for (int i = 0; i < n; i++) {
            int want = Float.floatToFloat16(Math.clamp(mgnHalfCpuRef[i], 0f, 1f)) & 0xFFFF;
            int actual = gotMgn.get(i) & 0xFFFF;
            mgnMaxUlp = Math.max(mgnMaxUlp, Math.abs(want - actual));
        }
        mgnGpuBuf.releaseTransient();
        expect("Metal GPU MGN half-float matches CPU within 1 ULP (maxUlp=" + mgnMaxUlp + ")", mgnMaxUlp <= 1);

        // 4. Fused MGN + RHEF (100%) GPU vs CPU
        FilterChain rhef100 = FilterChain.EMPTY.add(new FilterChain.Stage(ImageFilter.Type.RHEF, 1f));
        ImageFilter fusedFilter = ImageFilter.of(ImageFilter.Type.MGN, rhef100, region);
        ImageBuffer fusedGpuBuf = ImageBuffer.fromShorts(w, h, ImageBuffer.Format.Gray16F, finiteHalves, fusedFilter);
        ShortBuffer gotFused = (ShortBuffer) fusedGpuBuf.buffer;
        short[] midHalves = new short[n];
        for (int i = 0; i < n; i++)
            midHalves[i] = Float.floatToFloat16(mgnHalfCpuRef[i]);
        float[] fusedCpuRef = rhef.filterHalf(midHalves, w, h);
        double maxFusedAbs = 0;
        int fusedDiffs = 0;
        for (int i = 0; i < n; i++) {
            short want = Float.floatToFloat16(Math.clamp(fusedCpuRef[i], 0f, 1f));
            short actual = gotFused.get(i);
            if (want != actual) {
                fusedDiffs++;
                maxFusedAbs = Math.max(maxFusedAbs, Math.abs(Float.float16ToFloat(actual) - Float.float16ToFloat(want)));
            }
        }
        fusedGpuBuf.releaseTransient();
        expect("Metal GPU fused MGN+RHEF matches CPU closely (" + fusedDiffs + "/" + n + " diffs, maxAbs="
                + String.format("%.4f", maxFusedAbs) + ")", fusedDiffs < n / 100 && maxFusedAbs < 0.02);
    }
}
