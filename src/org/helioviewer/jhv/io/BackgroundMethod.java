package org.helioviewer.jhv.io;

import java.util.Arrays;

import org.helioviewer.jhv.image.fourier.TemporalRank;
import org.helioviewer.jhv.thread.ParallelRange;

/**
 * How a background is isolated from a movie's own frames ({@link MovieBackground}). Every method
 * but PCA works on one pixel's samples through time; PCA works on the whole stack and gives each
 * frame its own background. NaN is a missing sample, never a value. The names are saved in the
 * manifest, so they are never renamed.
 */
public enum BackgroundMethod {
    PERCENTILE("Percentile", "Percentile", 5, 0.5, 100, 0.5,
            "The value this percentage of the frames lie at or below (nearest rank). 5 is the PUNCH movie recipe."),
    MINIMUM("Minimum", "", 0, 0, 0, 1,
            "The darkest value each pixel takes. Simple, but one bad dark frame leaves its mark."),
    RANK("k-th lowest", "k, counting from the lowest", 2, 1, 1000, 1,
            "As Minimum, but passes over the k - 1 darkest frames, such as dropouts."),
    MEDIAN("Median", "", 0, 0, 0, 1,
            "The middle value. Safe against dark and bright outliers; a structure there for half the movie is taken off too."),
    CLIPPED_MEAN("Mean, outliers dropped", "Drop beyond, standard deviations", 3, 1, 20, 0.5,
            "The mean after dropping, again and again, the samples far from it. Least noisy; slow eruptions leak in."),
    QUIETEST("Least change", "Length of the quiet stretch, % of frames", 20, 5, 100, 5,
            "Each pixel's mean over the stretch of consecutive frames in which it changed least: what is there when nothing is happening."),
    PCA("Principal components", "Components", 1, 1, 6, 1,
            "The mean plus the strongest patterns shared by all frames, weighted frame by frame, so it follows glare that varies. "
                    + "Uses every frame. More components follow more, and start to take off the corona itself.");

    /** The shortest quiet stretch: a variance over fewer samples says nothing. */
    private static final int MIN_RUN = 3;
    private static final int MAX_CLIPS = 10;

    public final String label, valueLabel, description;
    public final double defaultValue, min, max, step;

    /** {@code valueLabel} is empty for a method that takes no value. */
    BackgroundMethod(String _label, String _valueLabel, double _defaultValue, double _min, double _max, double _step, String _description) {
        label = _label;
        valueLabel = _valueLabel;
        defaultValue = _defaultValue;
        min = _min;
        max = _max;
        step = _step;
        description = _description;
    }

    @Override
    public String toString() {
        return label;
    }

    public boolean takesValue() {
        return !valueLabel.isEmpty();
    }

    /** Throws when the value is outside what the method takes; a whole number is asked of RANK and PCA. */
    void check(double value) {
        if (takesValue() && !(value >= min && value <= max))
            throw new IllegalArgumentException(String.format(java.util.Locale.US, "%s takes a value from %s to %s: %s", label, min, max, value));
        if ((this == RANK || this == PCA) && value != Math.rint(value))
            throw new IllegalArgumentException(label + " takes a whole number: " + value);
    }

    /** out[i] = this method's value of strip[0..count)[i]. Not for PCA, which is not per pixel. */
    void across(float[][] strip, int count, double value, float[] out) {
        TemporalRank.Spec spec = switch (this) {
            case PERCENTILE -> TemporalRank.Spec.percentile(value);
            case MINIMUM -> TemporalRank.Spec.rank(1);
            case RANK -> TemporalRank.Spec.rank((int) value);
            case MEDIAN -> TemporalRank.Spec.percentile(50);
            default -> null;
        };
        if (spec != null) {
            TemporalRank.across(strip, 0, count, spec, out);
            return;
        }
        if (this == PCA)
            throw new IllegalArgumentException("PCA is not a per-pixel statistic");
        ParallelRange.run(out.length, (lo, hi) -> {
            float[] samples = new float[count];
            for (int i = lo; i < hi; i++) {
                int n = 0;
                for (int t = 0; t < count; t++)
                    if (!Float.isNaN(strip[t][i]))
                        samples[n++] = strip[t][i];
                out[i] = n == 0 ? Float.NaN : this == QUIETEST ? quietest(samples, n, value) : clippedMean(samples, n, value);
            }
        });
    }

    /** The mean of the {@code percent} of consecutive samples with the smallest variance; the first of equals. */
    static float quietest(float[] v, int n, double percent) {
        int run = Math.min(n, Math.max(MIN_RUN, (int) Math.round(n * percent / 100)));
        double base = v[0], sum = 0, squares = 0; // offsets from the first sample, so a small change on a bright pixel survives
        double best = Double.POSITIVE_INFINITY, mean = 0;
        for (int i = 0; i < n; i++) {
            double x = v[i] - base;
            sum += x;
            squares += x * x;
            if (i >= run) {
                double gone = v[i - run] - base;
                sum -= gone;
                squares -= gone * gone;
            }
            if (i >= run - 1) {
                double spread = squares - sum * sum / run;
                if (spread < best) {
                    best = spread;
                    mean = sum / run;
                }
            }
        }
        return (float) (base + mean);
    }

    /** Reorders the samples. */
    static float clippedMean(float[] v, int n, double sigmas) {
        Arrays.sort(v, 0, n);
        int lo = 0, hi = n;
        double mean = 0;
        for (int pass = 0; pass <= MAX_CLIPS; pass++) {
            double sum = 0, squares = 0;
            for (int i = lo; i < hi; i++) {
                double x = v[i] - (double) v[0];
                sum += x;
                squares += x * x;
            }
            int count = hi - lo;
            mean = v[0] + sum / count;
            double limit = sigmas * Math.sqrt(Math.max(0, squares / count - sum / count * (sum / count))) + 1e-6 * Math.abs(mean);
            int from = lo, to = hi;
            while (to - from > 1 && v[from] < mean - limit)
                from++;
            while (to - from > 1 && v[to - 1] > mean + limit)
                to--;
            if (from == lo && to == hi)
                break;
            lo = from;
            hi = to;
        }
        return (float) mean;
    }
}
