package org.helioviewer.jhv.image.fourier;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;

import org.helioviewer.jhv.image.DecodedImage;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.view.View;

/**
 * One run of {@link TemporalParams}: for each output frame, the statistic over the frames of its
 * window, held as a sliding window (only the frames the current window needs are in memory).
 * REPLACE fills a pixel that is missing in the frame itself when the window has enough valid
 * samples. SUBTRACT writes frame minus statistic, NaN when either is NaN, packed on one linear
 * scale for the whole movie so frames do not strobe.
 *
 * <p>The frames are the decoded ones: clipped and stretched, with pixels at or below the clip
 * minimum or above the maximum missing. For faint structure set the layer's clip mode first.
 */
final class TemporalJob implements SequenceJob {

    private final TemporalParams params;

    TemporalJob(TemporalParams _params) {
        params = _params;
    }

    /** Bytes of float frames a window of that many frames holds. */
    static long windowBytes(int frames, int w, int h) {
        return (long) frames * w * h * 4;
    }

    /** The output for window[self] given the whole window (each a physical frame). Pure arithmetic, no view. */
    static float[] output(float[][] window, int self, TemporalParams p) {
        float[] stat = new float[window[0].length];
        TemporalRank.across(window, 0, window.length, p.spec(), stat);
        if (p.output() == TemporalParams.Output.REPLACE)
            return stat;
        float[] own = window[self];
        float[] out = new float[stat.length];
        for (int i = 0; i < out.length; i++)
            out[i] = own[i] - stat[i]; // NaN when either is NaN
        return out;
    }

    @Override
    public DecodedImage[] run(View source, Consumer<String> status, DoubleConsumer progress) throws Exception {
        int n = source.getMaximumFrameNumber() + 1;
        long[] milli = new long[n];
        for (int k = 0; k < n; k++)
            milli[k] = source.getFrameTime(k).milli;
        FrameStack.Frame first = FrameStack.frame(source, 0);
        if (first == null)
            throw new Exception("the source cannot provide whole frames");
        int w = first.width(), h = first.height();
        long windowMillis = (long) (params.windowSeconds() * 1000);

        int widest = 0;
        for (int i = 0; i < n; i++) {
            int[] win = TemporalRank.window(milli, i, params.windowFrames(), windowMillis);
            widest = Math.max(widest, win[1] - win[0]);
        }
        long need = windowBytes(widest, w, h);
        long limit = Runtime.getRuntime().maxMemory() / 2;
        if (need > limit)
            throw new Exception(String.format("a window of %d frames of %d x %d needs %.1f GB, over the half of the heap (%.1f GB) this filter may use; "
                    + "use a shorter window, or Background, Build from this movie, for a long one", widest, w, h, need / 1e9, limit / 1e9));

        Map<Integer, float[]> held = new HashMap<>();
        float lo = 0, hi = 1;
        if (params.output() == TemporalParams.Output.SUBTRACT) {
            // One linear scale for the whole movie, from the outputs of the first, middle and last frames.
            // A narrow percentile range (0.01 to 99.99) keeps a hot pixel from crushing the scale; the
            // range is then widened by a quarter of itself each side so a feature brighter than any seen
            // there is not clipped at once.
            int[] probes = {0, n / 2, n - 1};
            float[] pool = new float[0];
            for (int probe : probes) {
                float[] sample = sampled(windowOutput(source, held, milli, probe, windowMillis), w, h);
                float[] joined = java.util.Arrays.copyOf(pool, pool.length + sample.length);
                System.arraycopy(sample, 0, joined, pool.length, sample.length);
                pool = joined;
            }
            float[] range = pool.length == 0 ? new float[]{-1, 1}
                    : new float[]{TemporalRank.select(pool.clone(), pool.length, TemporalRank.Spec.percentile(0.01)),
                            TemporalRank.select(pool, pool.length, TemporalRank.Spec.percentile(99.99))};
            float pad = 0.25f * (range[1] - range[0]);
            lo = range[0] - pad;
            hi = range[1] + pad;
            if (!(hi > lo)) {
                lo = -1;
                hi = 1;
            }
            held.clear();
        }

        DecodedImage[] out = new DecodedImage[n];
        for (int i = 0; i < n; i++) {
            if (Thread.currentThread().isInterrupted())
                throw new InterruptedException();
            float[] values = windowOutput(source, held, milli, i, windowMillis);
            FrameStack.Frame f = FrameStack.frame(source, i);
            if (f == null)
                throw new Exception("frame " + i + " unavailable");
            ImageBuffer buffer = params.output() == TemporalParams.Output.SUBTRACT
                    ? FrameStack.packLinear(f, values, lo, hi)
                    : FrameStack.packLike(f, values);
            out[i] = new DecodedImage(buffer, f.decoded().region());
            status.accept("Temporal filter: " + (i + 1) + "/" + n);
            progress.accept((i + 1.0) / n);
        }
        return out;
    }

    private float[] windowOutput(View source, Map<Integer, float[]> held, long[] milli, int i, long windowMillis) throws Exception {
        int[] win = TemporalRank.window(milli, i, params.windowFrames(), windowMillis);
        held.keySet().removeIf(k -> k < win[0] || k >= win[1]);
        float[][] frames = new float[win[1] - win[0]][];
        for (int k = win[0]; k < win[1]; k++) {
            float[] p = held.get(k);
            if (p == null) {
                if (Thread.currentThread().isInterrupted())
                    throw new InterruptedException();
                FrameStack.Frame f = FrameStack.frame(source, k);
                if (f == null)
                    throw new Exception("frame " + k + " unavailable");
                p = FrameStack.physical(f);
                held.put(k, p);
            }
            frames[k - win[0]] = p;
        }
        return output(frames, i - win[0], params);
    }

    /** The valid values at every second pixel in x and y. */
    private static float[] sampled(float[] v, int w, int h) {
        float[] s = new float[((w + 1) / 2) * ((h + 1) / 2)];
        int n = 0;
        for (int y = 0; y < h; y += 2)
            for (int x = 0; x < w; x += 2) {
                float a = v[y * w + x];
                if (!Float.isNaN(a))
                    s[n++] = a;
            }
        return java.util.Arrays.copyOf(s, n);
    }

}
