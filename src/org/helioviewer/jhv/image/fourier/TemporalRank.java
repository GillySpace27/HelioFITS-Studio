package org.helioviewer.jhv.image.fourier;

import java.util.Arrays;

import org.helioviewer.jhv.thread.ParallelRange;

/**
 * The temporal order statistic behind running-minimum background subtraction and the running
 * k-of-n filter: per pixel, the k-th lowest (RANK) or the p-th percentile (PERCENTILE) of the valid
 * samples over a window of frames. NaN is a missing sample, never a value.
 *
 * <p>The percentile rule is fixed so a replay from a record is exact: the lowest valid sample whose
 * rank is at or above p percent of the valid count, no interpolation. "5 percent of 540" is the 27th
 * lowest; "2 of 7" is the 2nd lowest (the filter is one-sided, it passes a dark outlier and rejects a
 * bright one). Any increasing map of the samples commutes with the statistic, so it may be taken on
 * stretched or physical values alike.
 */
public final class TemporalRank {

    public enum Statistic { RANK, PERCENTILE }

    /** value: k (1-based, an integer) for RANK, p in [0, 100] for PERCENTILE. minValid: fewest valid samples that give a value. */
    public record Spec(Statistic statistic, double value, int minValid) {
        public Spec {
            if (statistic == Statistic.RANK && (Double.isNaN(value) || value < 1 || value != Math.rint(value)))
                throw new IllegalArgumentException("rank must be an integer >= 1: " + value);
            if (statistic == Statistic.PERCENTILE && !(value >= 0 && value <= 100))
                throw new IllegalArgumentException("percentile must be in [0, 100]: " + value);
            if (minValid < 1)
                throw new IllegalArgumentException("minValid must be >= 1: " + minValid);
        }

        public static Spec rank(int k) {
            return new Spec(Statistic.RANK, k, 1);
        }

        public static Spec percentile(double p) {
            return new Spec(Statistic.PERCENTILE, p, 1);
        }
    }

    /** 0-based index into the ascending valid samples, or -1 when there are fewer than minValid. */
    public static int index(Spec spec, int valid) {
        if (valid < spec.minValid() || valid < 1)
            return -1;
        if (spec.statistic() == Statistic.RANK)
            return (int) Math.min(spec.value(), valid) - 1;
        return Math.max(1, (int) Math.ceil(spec.value() * valid / 100 - 1e-9)) - 1;
    }

    /** The selected value of values[0..n); NaN entries are not samples. Reorders values. NaN when no value results. */
    public static float select(float[] values, int n, Spec spec) {
        int valid = 0;
        for (int i = 0; i < n; i++) {
            float v = values[i];
            if (!Float.isNaN(v))
                values[valid++] = v;
        }
        int idx = index(spec, valid);
        if (idx < 0)
            return Float.NaN;
        Arrays.sort(values, 0, valid);
        return values[idx];
    }

    /** out[i] = the statistic of frames[t][i] for t in [from, to). Parallel over pixels; frames are not modified. */
    public static void across(float[][] frames, int from, int to, Spec spec, float[] out) {
        int count = to - from;
        ParallelRange.run(out.length, (lo, hi) -> {
            float[] scratch = new float[count];
            for (int i = lo; i < hi; i++) {
                for (int t = 0; t < count; t++)
                    scratch[t] = frames[from + t][i];
                out[i] = select(scratch, count, spec);
            }
        });
    }

    /**
     * The window of frame i as {lo, hi}, hi exclusive, clipped to the series. windowFrames &gt; 0 (odd):
     * i - windowFrames / 2 through i + windowFrames / 2. Otherwise by time: every frame within
     * windowMillis / 2 of frame i.
     */
    public static int[] window(long[] milli, int i, int windowFrames, long windowMillis) {
        int n = milli.length;
        if (windowFrames > 0) {
            int half = windowFrames / 2;
            return new int[]{Math.max(0, i - half), Math.min(n, i + half + 1)};
        }
        long half = windowMillis / 2;
        int lo = i, hi = i + 1;
        while (lo > 0 && milli[i] - milli[lo - 1] <= half)
            lo--;
        while (hi < n && milli[hi] - milli[i] <= half)
            hi++;
        return new int[]{lo, hi};
    }

    private TemporalRank() {}
}
