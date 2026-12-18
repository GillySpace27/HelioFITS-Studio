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
}
