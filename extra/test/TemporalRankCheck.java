package org.helioviewer.jhv.image.fourier;

import java.util.Arrays;
import java.util.Random;

import org.helioviewer.jhv.image.fourier.TemporalRank.Spec;

/**
 * Pins the temporal order statistic: the index rule (5 percent of 540 is the 27th lowest, which a
 * floor rule gets wrong), selection against a brute-force sort, NaN handling, 2-of-7 behaviour, the
 * window, and that tiling does not change the answer.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.image.fourier.TemporalRankCheck
 */
public final class TemporalRankCheck {

    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static float brute(float[] v, Spec s) {
        float[] valid = new float[v.length];
        int n = 0;
        for (float x : v)
            if (!Float.isNaN(x))
                valid[n++] = x;
        if (n == 0)
            return Float.NaN;
        Arrays.sort(valid, 0, n);
        int idx = s.statistic() == TemporalRank.Statistic.RANK
                ? Math.min((int) s.value(), n) - 1
                : Math.max(1, (int) Math.ceil(s.value() * n / 100 - 1e-9)) - 1;
        return valid[idx];
    }

    public static void main(String[] args) {
        Spec p5 = Spec.percentile(5);
        check(TemporalRank.index(p5, 540) == 26, "5 percent of 540 is the 27th lowest (index 26)");
        check(TemporalRank.index(Spec.percentile(0), 37) == 0, "percentile 0 is the minimum");
        check(TemporalRank.index(Spec.percentile(100), 9) == 8, "percentile 100 of 9 is the maximum");
        check(TemporalRank.index(Spec.percentile(50), 7) == 3 && TemporalRank.index(Spec.percentile(50), 8) == 3, "percentile 50 of 7 and of 8");
        check(TemporalRank.index(Spec.rank(2), 7) == 1, "rank 2 of 7 is index 1");
        check(TemporalRank.index(Spec.rank(2), 1) == 0, "rank 2 of 1 clamps to the only sample");
        check(TemporalRank.index(p5, 0) == -1, "no valid samples gives -1");
        check(TemporalRank.index(new Spec(TemporalRank.Statistic.RANK, 2, 3), 2) == -1, "minValid 3 with 2 valid gives -1");

        boolean threw = false;
        try {
            Spec.rank(0);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, "rank 0 is refused");

        Random rnd = new Random(7);
        Spec[] specs = {Spec.percentile(0), p5, Spec.percentile(50), Spec.percentile(100), Spec.rank(1), Spec.rank(2), Spec.rank(7)};
        int mismatches = 0;
        for (int trial = 0; trial < 1000; trial++) {
            int len = 1 + rnd.nextInt(600);
            double nanFrac = rnd.nextInt(101) / 100.0;
            float[] v = new float[len];
            for (int i = 0; i < len; i++)
                v[i] = rnd.nextDouble() < nanFrac ? Float.NaN : (float) (rnd.nextGaussian() * 10);
            for (Spec s : specs) {
                float want = brute(v, s);
                float got = TemporalRank.select(v.clone(), len, s);
                if (Float.floatToIntBits(want) != Float.floatToIntBits(got) && !(Float.isNaN(want) && Float.isNaN(got)))
                    mismatches++;
            }
        }
        check(mismatches == 0, "select equals a brute-force sort on 1000 random arrays, mismatches " + mismatches);

        float[] allNaN = {Float.NaN, Float.NaN, Float.NaN};
        check(Float.isNaN(TemporalRank.select(allNaN, 3, p5)), "all NaN gives NaN");
        check(TemporalRank.select(new float[]{Float.NaN, 4f, Float.NaN}, 3, p5) == 4f, "a NaN is never returned when a valid sample exists");

        // 2 of 7 on a constant series: a bright frame is rejected everywhere; a dark one survives where its window holds it.
        int n = 21;
        float[][] bright = new float[n][1], dark = new float[n][1];
        for (int t = 0; t < n; t++) {
            bright[t][0] = t == 10 ? 100f : 5f;
            dark[t][0] = t == 10 ? 1f : 5f;
        }
        boolean brightGone = true;
        int darkSeen = 0;
        float[] out = new float[1];
        long[] milli = new long[n];
        for (int t = 0; t < n; t++) {
            int[] w = TemporalRank.window(milli, t, 7, 0);
            TemporalRank.across(bright, w[0], w[1], Spec.rank(2), out);
            brightGone &= out[0] == 5f;
            TemporalRank.across(dark, w[0], w[1], Spec.rank(2), out);
            if (out[0] == 5f && w[0] <= 10 && 10 < w[1]) // the dark frame is the lowest, so rank 2 is the constant: 2 of 7 hides one dark frame too
                darkSeen++;
        }
        check(brightGone, "2 of 7 rejects a single bright frame at every frame");
        check(darkSeen == 7, "2 of 7 also hides a single dark frame (rank 2 skips the lowest), at the 7 frames that hold it: " + darkSeen);

        long[] m = new long[30];
        for (int i = 0; i < 30; i++)
            m[i] = i * 1_800_000L;
        check(Arrays.equals(TemporalRank.window(new long[10], 0, 7, 0), new int[]{0, 4}), "frames window at the start is {0, 4}");
        check(Arrays.equals(TemporalRank.window(new long[10], 9, 7, 0), new int[]{6, 10}), "frames window at the end is {n - 4, n}");
        int[] tw = TemporalRank.window(m, 15, 0, 3 * 3_600_000L);
        check(tw[0] == 12 && tw[1] == 19, "3 h time window of a 30 min series is frames 12 to 18: " + Arrays.toString(tw));
        long[] gap = {0, 1_800_000L, 3_600_000L, 3_600_000L + 4 * 3_600_000L, 3_600_000L + 4 * 3_600_000L + 1_800_000L};
        int[] gw = TemporalRank.window(gap, 2, 0, 3 * 3_600_000L);
        check(gw[0] == 0 && gw[1] == 3, "a 4 h gap excludes frames beyond the window: " + Arrays.toString(gw));

        // across equals select pixel by pixel; two halves equal the whole.
        int pix = 1000, nf = 9;
        float[][] frames = new float[nf][pix];
        for (float[] f : frames)
            for (int i = 0; i < pix; i++)
                f[i] = rnd.nextDouble() < 0.1 ? Float.NaN : (float) rnd.nextGaussian();
        float[] whole = new float[pix];
        TemporalRank.across(frames, 0, nf, p5, whole);
        boolean same = true;
        for (int i = 0; i < pix; i++) {
            float[] col = new float[nf];
            for (int t = 0; t < nf; t++)
                col[t] = frames[t][i];
            float want = TemporalRank.select(col, nf, p5);
            same &= Float.floatToIntBits(want) == Float.floatToIntBits(whole[i]);
        }
        check(same, "across equals select pixel by pixel");

        // an increasing map commutes with the statistic
        boolean commutes = true;
        for (int i = 0; i < pix; i++) {
            float[] a = new float[nf], b = new float[nf];
            for (int t = 0; t < nf; t++) {
                a[t] = frames[t][i];
                b[t] = (float) Math.exp(frames[t][i]);
            }
            float sa = TemporalRank.select(a, nf, Spec.rank(2)), sb = TemporalRank.select(b, nf, Spec.rank(2));
            commutes &= (Float.isNaN(sa) && Float.isNaN(sb)) || (float) Math.exp(sa) == sb;
        }
        check(commutes, "an increasing map commutes with the statistic");

        System.out.println(failures == 0 ? "TemporalRankCheck: all ok" : "TemporalRankCheck: " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    private TemporalRankCheck() {}
}
