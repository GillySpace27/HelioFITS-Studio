package org.helioviewer.jhv.image;

import org.helioviewer.jhv.thread.ParallelRange;

/**
 * Exact block reduction of a source grid: each output pixel is the mean of one f x f block of
 * source pixels, nothing interpolated (plan D, "Exact block reduction").
 *
 * <p>The rules, which extra/test/make_block_mean_fixture.py writes in numpy and BlockMeanCheck holds
 * this class to:
 * <ul>
 * <li>Blocks are aligned to the source grid's first row and column. A grid whose size is not a
 *     multiple of f ends in partial blocks: the output is ceil(w / f) x ceil(h / f), and an edge
 *     block holds only the source pixels that exist.</li>
 * <li>A pixel that is NaN or infinite is missing and left out of the mean.</li>
 * <li>A block with fewer than half of its pixels valid is missing (NaN); exactly half is kept.</li>
 * <li>Sums are in double, the result is rounded to float once.</li>
 * </ul>
 * So for a grid padded with NaN to a multiple of f, the mean is numpy's
 * {@code nanmean(a.reshape(h/f, f, w/f, f), axis=(1, 3))}, with the half rule counted against the
 * block's pixels inside the grid.
 */
public final class BlockMean {

    /** The fixed factors a layer can choose; Auto picks among these too. */
    public static final int[] FACTORS = {1, 2, 4, 8, 16};

    private BlockMean() {}

    public static int reducedSize(int n, int factor) {
        return (n + factor - 1) / factor;
    }

    /**
     * The f x f block means of a row-major {@code width x height} grid.
     *
     * @return a new grid of {@code reducedSize(width, f) x reducedSize(height, f)}, row-major, in the
     *         input's row order; the input itself when f is 1
     */
    public static float[] reduce(float[] in, int width, int height, int factor) {
        if (factor < 1)
            throw new IllegalArgumentException("factor " + factor);
        if (in.length < width * height)
            throw new IllegalArgumentException("grid holds " + in.length + " values, not " + width + " x " + height);
        if (factor == 1)
            return in;
        int ow = reducedSize(width, factor), oh = reducedSize(height, factor);
        float[] out = new float[ow * oh];
        ParallelRange.run(oh, (from, to) -> {
            double[] sum = new double[ow];
            int[] valid = new int[ow];
            for (int oy = from; oy < to; oy++) {
                java.util.Arrays.fill(sum, 0);
                java.util.Arrays.fill(valid, 0);
                int y1 = Math.min(height, (oy + 1) * factor);
                for (int y = oy * factor; y < y1; y++) {
                    int line = y * width;
                    for (int x = 0; x < width; x++) {
                        float v = in[line + x];
                        if (Float.isFinite(v)) {
                            sum[x / factor] += v;
                            valid[x / factor]++;
                        }
                    }
                }
                int rows = y1 - oy * factor;
                for (int ox = 0; ox < ow; ox++) {
                    int count = rows * (Math.min(width, (ox + 1) * factor) - ox * factor);
                    out[oy * ow + ox] = 2 * valid[ox] < count ? Float.NaN : (float) (sum[ox] / valid[ox]);
                }
            }
        });
        return out;
    }

    /**
     * The block means of a decoded half-float buffer, for a layer whose filter already ran on the
     * full grid (plan D: filters such as MGN first). The values are the filter's output, in display
     * units; its missing pixels were already written as 0 by the decoder, so they count as 0 here.
     * The buffer's rows are top-down while blocks are aligned to the bottom row, as the FITS grid's
     * are, so both paths reduce the same blocks.
     */
    public static ImageBuffer reduceDisplay(ImageBuffer full, int factor) {
        if (factor <= 1 || full.format != ImageBuffer.Format.Gray16F)
            return full;
        int w = full.width, h = full.height;
        java.nio.ShortBuffer in = (java.nio.ShortBuffer) full.buffer;
        float[] grid = new float[w * h]; // bottom-up, as the FITS grid
        for (int j = 0; j < h; j++) {
            int from = (h - 1 - j) * w;
            for (int i = 0; i < w; i++)
                grid[j * w + i] = Float.float16ToFloat(in.get(from + i));
        }
        float[] small = reduce(grid, w, h, factor);
        int ow = reducedSize(w, factor), oh = reducedSize(h, factor);
        ImageBuffer.WriteBuffer out = ImageBuffer.createWriteBuffer(ow, oh, ImageBuffer.Format.Gray16F, ImageFilter.NONE);
        java.nio.ShortBuffer shorts = out.shortBuffer();
        for (int j = 0; j < oh; j++)
            for (int i = 0; i < ow; i++) {
                float v = small[j * ow + i];
                shorts.put((oh - 1 - j) * ow + i, Float.floatToFloat16(Float.isNaN(v) ? 0 : v));
            }
        return out.finish();
    }

    /**
     * The factor Auto uses: the largest of {@link #FACTORS} that is no more than
     * {@code texelsPerPixel}, the source pixels across one output pixel where the view is least
     * dense. So a reduced pixel is never coarser than an output pixel; what is left over (a ratio
     * between two factors) is decimated as before, which the pixel-density overlay shows. A ratio
     * within AUTO_SLACK under a factor counts as that factor: a view set to exactly 4 source pixels
     * per output pixel computes 3.9999... through the camera's trigonometry and single-precision
     * metadata, and that round-off must not halve the block (it did, in the pixel-density end-to-end
     * test, 2026-12-14).
     */
    public static int autoFactor(double texelsPerPixel) {
        int best = 1;
        for (int f : FACTORS)
            if (f <= texelsPerPixel * (1 + AUTO_SLACK))
                best = f;
        return best;
    }

    private static final double AUTO_SLACK = 1e-4;
}
