package org.helioviewer.jhv.image;

import org.helioviewer.jhv.thread.ParallelRange;

class FilterMGN implements ImageFilter.Algorithm {

    // derived from https://dev.ipol.im/~getreuer/code/
    private static class GaussFilter {

        private static final int SII_MIN_K = 3;
        private static final int SII_MAX_K = 5;

        private static final double sigma0 = 100 / Math.PI;
        private static final short[][] radii0 = {
                {76, 46, 23, 0, 0},
                {82, 56, 37, 19, 0},
                {85, 61, 44, 30, 16}};
        private static final float[][] weights0 = {
                {0.1618f, 0.5502f, 0.9495f, 0, 0},
                {0.0976f, 0.3376f, 0.6700f, 0.9649f, 0},
                {0.0739f, 0.2534f, 0.5031f, 0.7596f, 0.9738f}};

        // Box weights
        private final float[] weights = new float[SII_MAX_K];
        // Box radii
        private final int[] radii = new int[SII_MAX_K];

        // Specialized for K=3
        GaussFilter(float sigma, int K) {
            int i = K - SII_MIN_K;
            float sum = 0;

            for (int k = 0; k < K; ++k) {
                radii[k] = (int) (radii0[i][k] * (sigma / sigma0) + 0.5);
                sum += weights0[i][k] * (2 * radii[k] + 1);
            }

            for (int k = 0; k < K; ++k)
                weights[k] = weights0[i][k] / sum;
        }

        private static int extension(int N, int n) {
            while (true) {
                if (n < 0)
                    n = -1 - n;         // Reflect over n = -1/2
                else if (n >= N)
                    n = 2 * N - 1 - n;  // Reflect over n = N - 1/2
                else
                    break;
            }
            return n;
        }

        private void gaussianConv3Horizontal(float[] dst, float[] src, int N, int offset, double[] scratch) {
            int r0 = radii[0], r1 = radii[1], r2 = radii[2];
            float w0 = weights[0], w1 = weights[1], w2 = weights[2];
            int pad = r0 + 1;
            double accum = 0;

            // Use double precision to preserve small differences between cumulative sums.
            // Compute cumulative sum of src over n = -pad,..., N + pad - 1
            for (int n = -pad; n < 0; ++n) {
                accum += src[offset + extension(N, n)];
                scratch[pad + n] = accum;
            }
            for (int n = 0; n < N; ++n) {
                accum += src[offset + n];
                scratch[pad + n] = accum;
            }
            for (int n = N; n < N + pad; ++n) {
                accum += src[offset + extension(N, n)];
                scratch[pad + n] = accum;
            }

            // Compute stacked box filters
            for (int n = 0; n < N; ++n) {
                int center = pad + n;
                dst[offset + n] = (float) (w0 * (scratch[center + r0] - scratch[center - r0 - 1]) +
                        w1 * (scratch[center + r1] - scratch[center - r1 - 1]) +
                        w2 * (scratch[center + r2] - scratch[center - r2 - 1]));
            }
        }

        // Column-strip tiled vertical pass: walks 32 adjacent columns row-by-row so every read and
        // write hits a contiguous 128-byte cache line instead of striding by width (which on 4096-wide
        // images hits the same L1/L2 cache set on every step). Computes the exact same per-column sums
        // in the exact same order, so output is bit-for-bit identical to the single-column loop.
        private static final int V_TILE = 32;

        private void gaussianConv3VerticalStrip(float[] dst, int width, int height, int x0, int cols, double[] scratch, double[] accum) {
            int r0 = radii[0], r1 = radii[1], r2 = radii[2];
            float w0 = weights[0], w1 = weights[1], w2 = weights[2];
            int pad = r0 + 1;
            for (int c = 0; c < cols; c++)
                accum[c] = 0;

            for (int n = -pad; n < 0; ++n) {
                int rowOff = extension(height, n) * width + x0;
                int scrOff = (pad + n) * V_TILE;
                for (int c = 0; c < cols; c++) {
                    double a = accum[c] + dst[rowOff + c];
                    accum[c] = a;
                    scratch[scrOff + c] = a;
                }
            }
            for (int n = 0; n < height; ++n) {
                int rowOff = n * width + x0;
                int scrOff = (pad + n) * V_TILE;
                for (int c = 0; c < cols; c++) {
                    double a = accum[c] + dst[rowOff + c];
                    accum[c] = a;
                    scratch[scrOff + c] = a;
                }
            }
            for (int n = height; n < height + pad; ++n) {
                int rowOff = extension(height, n) * width + x0;
                int scrOff = (pad + n) * V_TILE;
                for (int c = 0; c < cols; c++) {
                    double a = accum[c] + dst[rowOff + c];
                    accum[c] = a;
                    scratch[scrOff + c] = a;
                }
            }

            int r0pOff = r0 * V_TILE, r0mOff = (r0 + 1) * V_TILE;
            int r1pOff = r1 * V_TILE, r1mOff = (r1 + 1) * V_TILE;
            int r2pOff = r2 * V_TILE, r2mOff = (r2 + 1) * V_TILE;
            for (int n = 0; n < height; ++n) {
                int center = (pad + n) * V_TILE;
                int p0 = center + r0pOff, m0 = center - r0mOff;
                int p1 = center + r1pOff, m1 = center - r1mOff;
                int p2 = center + r2pOff, m2 = center - r2mOff;
                int dstOff = n * width + x0;
                for (int c = 0; c < cols; c++) {
                    dst[dstOff + c] = (float) (w0 * (scratch[p0 + c] - scratch[m0 + c]) +
                            w1 * (scratch[p1 + c] - scratch[m1 + c]) +
                            w2 * (scratch[p2 + c] - scratch[m2 + c]));
                }
            }
        }

        void gaussianConvImage(float[] dst, float[] src, int width, int height) {
            int pad = radii[0] + 1;
            ParallelRange.run(height, (from, to) -> {
                double[] scratch = new double[width + 2 * pad];
                for (int y = from; y < to; y++)
                    gaussianConv3Horizontal(dst, src, width, width * y, scratch);
            });
            int strips = (width + V_TILE - 1) / V_TILE;
            ParallelRange.run(strips, (from, to) -> {
                double[] scratch = new double[(height + 2 * pad) * V_TILE];
                double[] accum = new double[V_TILE];
                for (int s = from; s < to; s++) {
                    int x0 = s * V_TILE;
                    gaussianConv3VerticalStrip(dst, width, height, x0, Math.min(V_TILE, width - x0), scratch, accum);
                }
            });
        }

    }

    private static final int K = 3;
    private static final float MIX_FACTOR = 0.97f;
    private static final float ONE_MINUS_MIX_FACTOR = 1f - MIX_FACTOR;
    private static final GaussFilter[] filters = {
            new GaussFilter(1, K), new GaussFilter(4, K), new GaussFilter(16, K), new GaussFilter(64, K)
    };
    private static final float[] weights = {0.125f, 0.25f, 0.5f, 1f};

    private static void gaussNormAccumulate(float[] data, int width, int height, float weight, GaussFilter filter,
                                            float[] conv, float[] conv2, float[] accum) {
        filter.gaussianConvImage(conv, data, width, height);
        ParallelRange.run(height, (from, to) -> {
            int end = to * width;
            for (int i = from * width; i < end; i++) {
                float v = data[i] - conv[i];
                conv[i] = v;
                conv2[i] = v * v;
            }
        });
        filter.gaussianConvImage(conv2, conv2, width, height);
        ParallelRange.run(height, (from, to) -> {
            int end = to * width;
            for (int i = from * width; i < end; i++) {
                accum[i] += conv2[i] == 0 ? 0 : weight * conv[i] / (float) Math.sqrt(conv2[i]);
            }
        });
    }

    @Override
    public float[] filter(float[] data, int width, int height) {
        if (width < 1 || height < 1)
            return data;

        int size = width * height;
        if ((long) width * height >= MacMetalFilters.MIN_GPU_PIXELS) {
            float[] gpuOut = new float[size];
            if (MacMetalFilters.mgnFloat(data, gpuOut, width, height))
                return gpuOut;
        }
        return filterCpu(data, width, height);
    }

    static float[] filterCpu(float[] data, int width, int height) {
        int size = width * height;
        float[] accum = new float[size];
        float[] conv = new float[size];
        float[] conv2 = new float[size];

        for (int i = 0; i < filters.length; i++) {
            gaussNormAccumulate(data, width, height, weights[i], filters[i], conv, conv2, accum);
        }

        ParallelRange.run(height, (from, to) -> {
            int end = to * width;
            for (int i = from * width; i < end; i++) {
                accum[i] = accum[i] * ONE_MINUS_MIX_FACTOR + data[i] * MIX_FACTOR;
            }
        });
        return accum;
    }

    /** Direct half-float-to-ShortBuffer GPU MGN when Metal compute is active; falls back to CPU path. */
    void filterHalfToBuffer(short[] halves, int width, int height, java.nio.ShortBuffer dst) {
        if (width >= 1 && height >= 1 && (long) width * height >= MacMetalFilters.MIN_GPU_PIXELS
                && MacMetalFilters.mgnHalfToBuffer(halves, dst, width, height))
            return;
        float[] out = filterHalf(halves, width, height);
        int length = width * height;
        for (int i = 0; i < length; i++)
            dst.put(i, Float.floatToFloat16(Math.clamp(out[i], 0f, 1f)));
    }

}
