package org.helioviewer.jhv.view.uri;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;

import javax.annotation.Nullable;

import org.helioviewer.jhv.image.BlockMean;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.LascoBackground;
import org.helioviewer.jhv.math.MathUtils;
import org.helioviewer.jhv.thread.ParallelRange;
import org.helioviewer.jhv.view.ClipSet;

import nom.tam.fits.Header;

record FITSData(Header header, Object pixels, int width, int height, boolean hasBlank, long blank,
                double bzero, double bscale, @Nullable ClipSet.Range headerRange, boolean provisional,
                Background background) {

    /**
     * What happened to the frame's LASCO background.
     *
     * @param request    the background it has, null when none is published for it
     * @param subtracted whether it came off the pixels
     * @param local      whether it was the user's own file rather than NRL's
     * @param note       what the Background section should say beyond that (a refusal, a mismatch), or null
     */
    record Background(@Nullable LascoBackground.Request request, boolean subtracted, boolean local, @Nullable String note) {
        static final Background NONE = new Background(null, false, false, null);
    }

    private static final int BAD_PIXEL = Integer.MIN_VALUE;
    private static final int SAMPLE = 4;
    private static final int MIN_SAMPLES = 10;
    private static final int SCALE_LOOKUP_SIZE = 1 << 16;
    private static final int RAW_SHORT_LOOKUP_SIZE = 1 << Short.SIZE;
    private static final short HALF_FLOAT_ZERO = Float.floatToFloat16(0f);
    private static final short HALF_FLOAT_ONE = Float.floatToFloat16(1f);

    // Data above the display range used to be clamped to 1 here, which is the hard plateau every
    // bright region shows at the top of the range. The texture is half float, so the value is
    // kept instead: above 1 it is the physical ratio to the range's top (continuous with the
    // stretched value at 1), capped where no panel can follow. The colour table still clamps, so
    // the SDR picture is unchanged; the EDR canvas can show what lies beyond.
    static final float OVER_RANGE_CEILING = 16;

    @Nullable
    ClipSet calculateClipSet() throws Exception {
        if (pixels instanceof byte[] || headerRange != null)
            return null;
        SampleBuffer sample = sampleImage();
        if (sample.length() < MIN_SAMPLES)
            return new ClipSet(null, null);
        Arrays.sort(sample.values(), 0, sample.length());
        return new ClipSet(percentileRange(sample, ImageProcessingSettings.ClippingMode.Percentile001.percentile()),
                percentileRange(sample, ImageProcessingSettings.ClippingMode.Percentile05.percentile()));
    }

    /**
     * The frame reduced by {@code factor} with exact block means (plan D), then decoded as usual.
     *
     * <p>Unfiltered, the mean is taken on the physical values, before clipping and stretch, so a
     * reduced pixel is the stretch of the mean, not the mean of stretched values. With a filter on,
     * the filter runs on the full grid first and its output is averaged ({@link BlockMean#reduceDisplay}).
     * Eight-bit data is left alone: in FITS it is a mask or a category, not a measurement.
     */
    ImageBuffer decode(ImageFilter filter, ImageProcessingSettings.FITSParameters state, @Nullable ClipSet.Range clipRange,
                       int factor, boolean filtered) throws Exception {
        if (factor <= 1 || pixels instanceof byte[])
            return decode(filter, state, clipRange);
        if (!filtered)
            return reduced(factor).decode(filter, state, clipRange);
        ImageBuffer full = decode(filter, state, clipRange);
        ImageBuffer small = BlockMean.reduceDisplay(full, factor);
        if (small != full) {
            small.setPhysicalScale(full.physicalScale());
            markProvisional(small);
        }
        return small;
    }

    /** The physical values, missing pixels as NaN, block-averaged by {@code factor} without allocating a full-size float[]. */
    FITSData reduced(int factor) throws Exception {
        if (!(pixels instanceof short[] || pixels instanceof int[] || pixels instanceof long[] || pixels instanceof float[] || pixels instanceof double[]))
            throw new Exception("Unknown pixel type: " + pixels.getClass().getSimpleName());
        int ow = BlockMean.reducedSize(width, factor);
        int oh = BlockMean.reducedSize(height, factor);
        float[] small = new float[ow * oh];
        final boolean identity = bzero == 0.0 && bscale == 1.0;
        ParallelRange.run(oh, (from, to) -> {
            double[] sum = new double[ow];
            int[] valid = new int[ow];
            for (int oy = from; oy < to; oy++) {
                Arrays.fill(sum, 0);
                Arrays.fill(valid, 0);
                int y0 = oy * factor;
                int y1 = Math.min(height, y0 + factor);
                switch (pixels) {
                    case short[] in -> {
                        short blk = (short) blank;
                        for (int y = y0; y < y1; y++) {
                            int line = y * width;
                            int x = 0;
                            for (int ox = 0; ox < ow; ox++) {
                                int xEnd = Math.min(width, x + factor);
                                double s = 0;
                                int vCnt = 0;
                                for (; x < xEnd; x++) {
                                    short raw = in[line + x];
                                    if (hasBlank && raw == blk)
                                        continue;
                                    float v = identity ? (float) raw : (float) (bzero + raw * bscale);
                                    if (Float.isFinite(v)) {
                                        s += v;
                                        vCnt++;
                                    }
                                }
                                sum[ox] += s;
                                valid[ox] += vCnt;
                            }
                        }
                    }
                    case int[] in -> {
                        int blk = (int) blank;
                        for (int y = y0; y < y1; y++) {
                            int line = y * width;
                            int x = 0;
                            for (int ox = 0; ox < ow; ox++) {
                                int xEnd = Math.min(width, x + factor);
                                double s = 0;
                                int vCnt = 0;
                                for (; x < xEnd; x++) {
                                    int raw = in[line + x];
                                    if (hasBlank && raw == blk)
                                        continue;
                                    float v = identity ? (float) raw : (float) (bzero + raw * bscale);
                                    if (Float.isFinite(v)) {
                                        s += v;
                                        vCnt++;
                                    }
                                }
                                sum[ox] += s;
                                valid[ox] += vCnt;
                            }
                        }
                    }
                    case long[] in -> {
                        for (int y = y0; y < y1; y++) {
                            int line = y * width;
                            int x = 0;
                            for (int ox = 0; ox < ow; ox++) {
                                int xEnd = Math.min(width, x + factor);
                                double s = 0;
                                int vCnt = 0;
                                for (; x < xEnd; x++) {
                                    long raw = in[line + x];
                                    if (hasBlank && raw == blank)
                                        continue;
                                    float v = identity ? (float) raw : (float) (bzero + raw * bscale);
                                    if (Float.isFinite(v)) {
                                        s += v;
                                        vCnt++;
                                    }
                                }
                                sum[ox] += s;
                                valid[ox] += vCnt;
                            }
                        }
                    }
                    case float[] in -> {
                        for (int y = y0; y < y1; y++) {
                            int line = y * width;
                            int x = 0;
                            for (int ox = 0; ox < ow; ox++) {
                                int xEnd = Math.min(width, x + factor);
                                double s = 0;
                                int vCnt = 0;
                                if (identity) {
                                    for (; x < xEnd; x++) {
                                        float v = in[line + x];
                                        if (v != BAD_PIXEL && Float.isFinite(v)) {
                                            s += v;
                                            vCnt++;
                                        }
                                    }
                                } else {
                                    for (; x < xEnd; x++) {
                                        float raw = in[line + x];
                                        if (raw == BAD_PIXEL)
                                            continue;
                                        float v = (float) (bzero + raw * bscale);
                                        if (Float.isFinite(v)) {
                                            s += v;
                                            vCnt++;
                                        }
                                    }
                                }
                                sum[ox] += s;
                                valid[ox] += vCnt;
                            }
                        }
                    }
                    case double[] in -> {
                        for (int y = y0; y < y1; y++) {
                            int line = y * width;
                            int x = 0;
                            for (int ox = 0; ox < ow; ox++) {
                                int xEnd = Math.min(width, x + factor);
                                double s = 0;
                                int vCnt = 0;
                                for (; x < xEnd; x++) {
                                    float v = (float) (bzero + in[line + x] * bscale);
                                    if (Float.isFinite(v)) {
                                        s += v;
                                        vCnt++;
                                    }
                                }
                                sum[ox] += s;
                                valid[ox] += vCnt;
                            }
                        }
                    }
                    default -> throw new IllegalStateException("checked in reduced()");
                }
                int rows = y1 - y0;
                int outRow = oy * ow;
                for (int ox = 0; ox < ow; ox++) {
                    int count = rows * (Math.min(width, (ox + 1) * factor) - ox * factor);
                    small[outRow + ox] = 2 * valid[ox] < count ? Float.NaN : (float) (sum[ox] / valid[ox]);
                }
            }
        });
        return new FITSData(header, small, ow, oh, false, 0, 0, 1, headerRange, provisional, background);
    }

    ImageBuffer decode(ImageFilter filter, ImageProcessingSettings.FITSParameters state, @Nullable ClipSet.Range clipRange) throws Exception {
        if (pixels instanceof byte[] inData) {
            ImageBuffer.WriteBuffer outBuffer = ImageBuffer.createWriteBuffer(width, height, ImageBuffer.Format.Gray8, filter);
            ByteBuffer outData = outBuffer.byteBuffer();
            for (int j = 0; j < height; j++) {
                outData.put(width * (height - 1 - j), inData, width * j, width);
            }
            return markProvisional(outBuffer.finish());
        }

        ClipSet.Range range = headerRange != null ? headerRange : clipRange;
        if (range == null)
            return markProvisional(ImageBuffer.createWriteBuffer(width, height, ImageBuffer.Format.Gray8, filter).clearPixels().finish());
        float min = range.lower();
        float max = range.upper();
        if (min >= max)
            max = min + 1;

        ImageBuffer.WriteBuffer outBuffer = ImageBuffer.createWriteBuffer(width, height, ImageBuffer.Format.Gray16F, filter);
        convertPixels(outBuffer.shortBuffer(), min, max, state);
        ImageBuffer result = outBuffer.finish();
        // min/max are already BZERO/BSCALE-corrected physical values (see sampleImage and
        // rawShortToHalfFloat), so no further un-baking is needed once the stretch itself is inverted.
        float span = max - min;
        result.setPhysicalScale(new ImageBuffer.PhysicalScale(min, max,
                inverseMapping(state, span), stretchName(state, span), normalizedMapping(state, span)));
        return markProvisional(result);
    }

    // A frame whose LASCO background could not be fetched decodes and displays, but is flagged so
    // the caller does not cache it as finished. Whether the background came off, and which one it
    // would be, go on the buffer too: the readout's label and the Background section read them there.
    private ImageBuffer markProvisional(ImageBuffer buffer) {
        if (provisional)
            buffer.markProvisional();
        buffer.setBackground(background.request(), background.subtracted(), background.local(), background.note());
        return buffer;
    }

    private SampleBuffer sampleImage() throws Exception {
        int stepW = Math.max(SAMPLE * width / 1024, 1);
        int stepH = Math.max(SAMPLE * height / 1024, 1);
        int sampleRows = (height + stepH - 1) / stepH;
        int sampleCols = (width + stepW - 1) / stepW;
        float[] samples = new float[sampleRows * sampleCols];
        int sampleLen = 0;
        switch (pixels) {
            case short[] inData -> {
                for (int j = 0; j < height; j += stepH) {
                    int line = width * j;
                    for (int i = 0; i < width; i += stepW) {
                        short raw = inData[line + i];
                        float v = (hasBlank && raw == (short) blank) ? BAD_PIXEL : (float) (bzero + raw * bscale);
                        if (v != BAD_PIXEL && v != Float.MAX_VALUE) {
                            samples[sampleLen++] = v;
                        }
                    }
                }
            }
            case int[] inData -> {
                for (int j = 0; j < height; j += stepH) {
                    int line = width * j;
                    for (int i = 0; i < width; i += stepW) {
                        int raw = inData[line + i];
                        float v = (hasBlank && raw == (int) blank) ? BAD_PIXEL : (float) (bzero + raw * bscale);
                        if (v != BAD_PIXEL && v != Float.MAX_VALUE) {
                            samples[sampleLen++] = v;
                        }
                    }
                }
            }
            case long[] inData -> {
                for (int j = 0; j < height; j += stepH) {
                    int line = width * j;
                    for (int i = 0; i < width; i += stepW) {
                        long raw = inData[line + i];
                        float v = (hasBlank && raw == blank) ? BAD_PIXEL : (float) (bzero + raw * bscale);
                        if (v != BAD_PIXEL && v != Float.MAX_VALUE) {
                            samples[sampleLen++] = v;
                        }
                    }
                }
            }
            case float[] inData -> {
                for (int j = 0; j < height; j += stepH) {
                    int line = width * j;
                    for (int i = 0; i < width; i += stepW) {
                        float v = floatPixel(inData[line + i], bzero, bscale);
                        if (v != BAD_PIXEL && v != Float.MAX_VALUE) {
                            samples[sampleLen++] = v;
                        }
                    }
                }
            }
            case double[] inData -> {
                for (int j = 0; j < height; j += stepH) {
                    int line = width * j;
                    for (int i = 0; i < width; i += stepW) {
                        float v = floatPixel(inData[line + i], bzero, bscale);
                        if (v != BAD_PIXEL && v != Float.MAX_VALUE) {
                            samples[sampleLen++] = v;
                        }
                    }
                }
            }
            default -> throw new Exception("Unknown pixel type: " + pixels.getClass().getSimpleName());
        }
        return new SampleBuffer(samples, sampleLen);
    }

    private short[] rawShortToHalfFloat(float min, double toUnit, DoubleUnaryOperator mapping) {
        short[] values = new short[RAW_SHORT_LOOKUP_SIZE];

        for (int i = 0; i < values.length; i++) {
            short raw = (short) i;
            float v = (hasBlank && raw == (short) blank) ? BAD_PIXEL : (float) (bzero + raw * bscale);
            // sampling may have missed extremes
            values[i] = mapNormalizedToHalfFloat((v - min) * toUnit, mapping);
        }
        return values;
    }

    private void convertPixels(ShortBuffer outData, float min, float max, ImageProcessingSettings.FITSParameters state) throws Exception {
        float range = max - min;
        double toUnit = 1. / range;
        double toIndex = SCALE_LOOKUP_SIZE / (double) range;
        DoubleUnaryOperator mapping = normalizedMapping(state, range);

        final boolean identity = bzero == 0.0 && bscale == 1.0; // hope HotSpot can generate a fast path
        switch (pixels) {
            case short[] inData -> {
                short[] values = rawShortToHalfFloat(min, toUnit, mapping);
                ParallelRange.run(height, (from, to) -> {
                    short[] row = new short[width];
                    for (int j = from; j < to; j++) {
                        int inLine = width * j;
                        int outLine = width * (height - 1 - j);
                        for (int i = 0; i < width; i++)
                            row[i] = values[inData[inLine + i] & 0xFFFF];
                        outData.put(outLine, row, 0, width);
                    }
                });
            }
            case int[] inData -> {
                NormalizedLookup lookup = normalizedLookup(mapping);
                ParallelRange.run(height, (from, to) -> {
                    short[] row = new short[width];
                    for (int j = from; j < to; j++) {
                        int inLine = width * j;
                        int outLine = width * (height - 1 - j);
                        for (int i = 0; i < width; i++) {
                            int raw = inData[inLine + i];
                            float v = (hasBlank && raw == (int) blank) ? BAD_PIXEL : identity ? (float) raw : (float) (bzero + raw * bscale);
                            row[i] = lookup.mapIndex((v - min) * toIndex);
                        }
                        outData.put(outLine, row, 0, width);
                    }
                });
            }
            case long[] inData -> {
                NormalizedLookup lookup = normalizedLookup(mapping);
                ParallelRange.run(height, (from, to) -> {
                    short[] row = new short[width];
                    for (int j = from; j < to; j++) {
                        int inLine = width * j;
                        int outLine = width * (height - 1 - j);
                        for (int i = 0; i < width; i++) {
                            long raw = inData[inLine + i];
                            float v = (hasBlank && raw == blank) ? BAD_PIXEL : identity ? (float) raw : (float) (bzero + raw * bscale);
                            row[i] = lookup.mapIndex((v - min) * toIndex);
                        }
                        outData.put(outLine, row, 0, width);
                    }
                });
            }
            case float[] inData -> {
                NormalizedLookup lookup = normalizedLookup(mapping);
                ParallelRange.run(height, (from, to) -> {
                    short[] row = new short[width];
                    if (identity) {
                        for (int j = from; j < to; j++) {
                            int inLine = width * j;
                            int outLine = width * (height - 1 - j);
                            for (int i = 0; i < width; i++) {
                                float raw = inData[inLine + i];
                                float v = Float.isNaN(raw) ? BAD_PIXEL : Float.isInfinite(raw) ? Float.MAX_VALUE : raw;
                                row[i] = lookup.mapIndex((v - min) * toIndex);
                            }
                            outData.put(outLine, row, 0, width);
                        }
                    } else {
                        for (int j = from; j < to; j++) {
                            int inLine = width * j;
                            int outLine = width * (height - 1 - j);
                            for (int i = 0; i < width; i++) {
                                float raw = inData[inLine + i];
                                float v = Float.isNaN(raw) ? BAD_PIXEL : Float.isInfinite(raw) ? Float.MAX_VALUE : (float) (bzero + raw * bscale);
                                row[i] = lookup.mapIndex((v - min) * toIndex);
                            }
                            outData.put(outLine, row, 0, width);
                        }
                    }
                });
            }
            case double[] inData -> {
                NormalizedLookup lookup = normalizedLookup(mapping);
                ParallelRange.run(height, (from, to) -> {
                    short[] row = new short[width];
                    for (int j = from; j < to; j++) {
                        int inLine = width * j;
                        int outLine = width * (height - 1 - j);
                        for (int i = 0; i < width; i++) {
                            double raw = inData[inLine + i];
                            float v = Double.isNaN(raw) ? BAD_PIXEL : Double.isInfinite(raw) ? Float.MAX_VALUE : identity ? (float) raw : (float) (bzero + raw * bscale);
                            row[i] = lookup.mapIndex((v - min) * toIndex);
                        }
                        outData.put(outLine, row, 0, width);
                    }
                });
            }
            default -> throw new Exception("Unknown pixel type: " + pixels.getClass().getSimpleName());
        }
    }

    private static float floatPixel(double v, double bzero, double bscale) {
        if (Double.isNaN(v)) {
            return BAD_PIXEL;
        } else if (Double.isInfinite(v)) {
            return Float.MAX_VALUE;
        } else {
            return (float) (bzero + v * bscale);
        }
    }

    private record SampleBuffer(float[] values, int length) {}

    private static ClipSet.Range percentileRange(SampleBuffer sample, double percentile) {
        int length = sample.length();
        float lower = sample.values()[Math.clamp((int) (percentile * length), 0, length - 1)];
        float upper = sample.values()[Math.clamp((int) ((1 - percentile) * length), 0, length - 1)];
        return new ClipSet.Range(lower, upper);
    }

    private record NormalizedLookup(short[] values) {
        private short mapIndex(double index) {
            if (!(index > 0)) {
                return HALF_FLOAT_ZERO;
            }
            if (index >= SCALE_LOOKUP_SIZE) {
                return Double.isInfinite(index) ? HALF_FLOAT_ONE
                        : Float.floatToFloat16((float) Math.min(index / SCALE_LOOKUP_SIZE, OVER_RANGE_CEILING));
            }
            return values[(int) index];
        }
    }

    private static NormalizedLookup normalizedLookup(DoubleUnaryOperator mapping) {
        short[] values = new short[SCALE_LOOKUP_SIZE];

        for (int i = 0; i < values.length; i++) {
            double x = (i + .5) / SCALE_LOOKUP_SIZE;
            values[i] = mapNormalizedToHalfFloat(x, mapping);
        }
        return new NormalizedLookup(values);
    }

    static DoubleUnaryOperator normalizedMapping(ImageProcessingSettings.FITSParameters state, float range) {
        return switch (state.scalingMode()) {
            case Gamma -> {
                double gamma = state.gamma();
                yield x -> Math.pow(x, gamma);
            }
            case Beta -> {
                double k = range * state.beta();
                double scale = 1. / MathUtils.asinh(k);
                yield x -> scale * MathUtils.asinh(x * k);
            }
            case Alpha -> {
                double alpha = state.alpha();
                double scale = 1. / Math.log1p(alpha);
                yield x -> scale * Math.log1p(x * alpha);
            }
        };
    }

    // Inverse of normalizedMapping, for recovering a physical value from a displayed one (colorbar
    // hover). y is the stretched [0,1] value; the result is the pre-stretch normalized (v-min)/range
    // that produced it. Mirrors each case above algebraically; keep the two in sync.
    static DoubleUnaryOperator inverseMapping(ImageProcessingSettings.FITSParameters state, float range) {
        return switch (state.scalingMode()) {
            case Gamma -> {
                double gamma = state.gamma();
                yield y -> Math.pow(y, 1. / gamma);
            }
            case Beta -> {
                double k = range * state.beta();
                double asinhK = MathUtils.asinh(k);
                yield y -> Math.sinh(y * asinhK) / k;
            }
            case Alpha -> {
                double alpha = state.alpha();
                double log1pAlpha = Math.log1p(alpha);
                yield y -> Math.expm1(y * log1pAlpha) / alpha;
            }
        };
    }

    // The forward map inverseMapping undoes, written for a reader of the export's header.
    static String stretchName(ImageProcessingSettings.FITSParameters state, float range) {
        return switch (state.scalingMode()) {
            case Gamma -> state.gamma() == 1 ? "Y = t" : "Y = t^" + state.gamma();
            case Beta -> "Y = asinh(k t) / asinh(k), k = " + (range * state.beta());
            case Alpha -> "Y = log1p(a t) / log1p(a), a = " + state.alpha();
        };
    }

    private static short mapNormalizedToHalfFloat(double x, DoubleUnaryOperator mapping) {
        if (!(x > 0)) {
            return HALF_FLOAT_ZERO;
        }
        if (x >= 1) {
            return Double.isInfinite(x) ? HALF_FLOAT_ONE : Float.floatToFloat16((float) Math.min(x, OVER_RANGE_CEILING));
        }
        return Float.floatToFloat16((float) Math.clamp(mapping.applyAsDouble(x), 0, 1));
    }
}
