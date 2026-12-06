package org.helioviewer.jhv.image.fourier;

import java.nio.ShortBuffer;

import javax.annotation.Nullable;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.image.DecodedImage;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.metadata.BasicMetaData;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.view.View;
import org.json.JSONObject;

/**
 * The temporal filter (running minimum, 2 of 7): JSON, the arithmetic, the memory guard, the linear
 * packing, and the real job over a synthetic movie of a moving blob on a slowly brightening
 * background with one missing column.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.image.fourier.TemporalSequenceCheck
 */
public final class TemporalSequenceCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    static double background(int x, int y) {
        return 0.3 + 0.003 * (x + y);
    }

    /** 24 frames of 64 x 64: B(x, y) (1 + 0.0002 t) plus a blob of peak 0.2 B at (4 + 2t, 32); column 60 is missing. */
    private static final class Stub implements View {
        final int n = 24, size = 64;
        final long t0 = 1_700_000_000_000L;
        final MetaData meta = new BasicMetaData(size, size, "stub");
        final DecodedImage[] frames = new DecodedImage[n];
        int frameImageCalls, abolishCalls, decodeCalls;
        int current;
        ImageFilter.Type filter = ImageFilter.Type.None;
        DataHandler handler;

        Stub() {
            Region region = meta.roiToRegion(0, 0, size, size, 1, 1);
            for (int k = 0; k < n; k++) {
                short[] half = new short[size * size];
                for (int y = 0; y < size; y++)
                    for (int x = 0; x < size; x++) {
                        double b = background(x, y) * (1 + 0.0002 * k);
                        double blob = 0.2 * background(x, y) * Math.exp(-((x - (4 + 2 * k)) * (x - (4 + 2 * k)) + (y - 32) * (y - 32)) / 8.0);
                        half[y * size + x] = x == 60 ? 0 : Float.floatToFloat16((float) Math.clamp(b + blob, 0.01, 1));
                    }
                ImageBuffer buffer = ImageBuffer.fromShorts(size, size, ImageBuffer.Format.Gray16F, half, ImageFilter.of(ImageFilter.Type.None, region, meta));
                buffer.setPhysicalScale(new ImageBuffer.PhysicalScale(0, 1, y -> y, "Y = t", y -> y));
                frames[k] = new DecodedImage(buffer, region);
            }
        }

        @Nullable
        @Override
        public DecodedImage frameImage(int frame) {
            frameImageCalls++;
            return frames[frame];
        }
        @Override
        public void abolish() {
            abolishCalls++;
        }

        @Override
        public void decode(Position viewpoint, double pixFactor, float factor, org.helioviewer.jhv.view.ClipSet.Range clipRange) {
            decodeCalls++;
        }

        @Override
        public void setFilter(ImageFilter.Type t) {
            filter = t;
        }

        @Override
        public ImageFilter.Type getFilter() {
            return filter;
        }

        @Override
        public void setDataHandler(DataHandler dataHandler) {
            handler = dataHandler;
        }

        @Override
        public int getCurrentFrameNumber() {
            return current;
        }

        @Override
        public int getMaximumFrameNumber() {
            return n - 1;
        }

        @Override
        public boolean isMultiFrame() {
            return true;
        }

        @Override
        public JHVTime getFrameTime(int frame) {
            return new JHVTime(t0 + 60_000L * frame);
        }

        @Override
        public JHVTime getFirstTime() {
            return getFrameTime(0);
        }

        @Override
        public JHVTime getLastTime() {
            return getFrameTime(n - 1);
        }

        private int nearest(JHVTime time) {
            return Math.clamp((int) Math.round((time.milli - t0) / 60_000.), 0, n - 1);
        }

        @Override
        public boolean setNearestFrame(JHVTime time) {
            current = nearest(time);
            return true;
        }

        @Override
        public JHVTime getNearestTime(JHVTime time) {
            return getFrameTime(nearest(time));
        }

        @Override
        public JHVTime getLowerTime(JHVTime time) {
            return getFrameTime(Math.max(0, nearest(time) - 1));
        }

        @Override
        public JHVTime getHigherTime(JHVTime time) {
            return getFrameTime(Math.min(n - 1, nearest(time) + 1));
        }

        // One per frame time, so the published data says which frame it is, as a real layer's does.
        @Override
        public MetaData getMetaData(JHVTime time) {
            return new BasicMetaData(size, size, "stub") {
                {
                    viewpoint = new Position(time, 1, 0, 0);
                }
            };
        }
    }


    private static double physical(DecodedImage d, int x, int y) {
        ImageBuffer b = d.imageBuffer();
        return b.physicalScale().toPhysical(Float.float16ToFloat(((ShortBuffer) b.buffer).get(y * b.width + x)));
    }

    private static boolean stored0(DecodedImage d, int x, int y) {
        ImageBuffer b = d.imageBuffer();
        return ((ShortBuffer) b.buffer).get(y * b.width + x) == 0;
    }

    public static void main(String[] args) throws Exception {
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createPersistentDirs();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.app.AppInit.loadSpice();

        // 1. JSON
        TemporalParams two = TemporalParams.twoOfSeven(), run = TemporalParams.runningPercentile(5, 36);
        expect("2 of 7 round-trips through SequenceParams.fromJson", SequenceParams.fromJson(two.toJson()) instanceof TemporalParams t && t.equals(two));
        expect("5 percent over 36 h round-trips", SequenceParams.fromJson(run.toJson()) instanceof TemporalParams t && t.equals(run) && run.windowSeconds() == 129600);
        expect("another percentile rule is not misread", SequenceParams.fromJson(new JSONObject(run.toJson().toString()).put("percentileRule", "linear")) == null);
        expect("another alignment is not misread", SequenceParams.fromJson(new JSONObject(two.toJson().toString()).put("align", "trailing")) == null);
        boolean both = false, neither = false;
        try {
            new TemporalParams(TemporalRank.Spec.rank(2), 7, 60, TemporalParams.Output.REPLACE);
        } catch (IllegalArgumentException e) {
            both = true;
        }
        try {
            new TemporalParams(TemporalRank.Spec.rank(2), 0, 0, TemporalParams.Output.REPLACE);
        } catch (IllegalArgumentException e) {
            neither = true;
        }
        expect("both window fields, or neither, is refused", both && neither);
        expect("describe names the filter", two.describe().equals("temporal rank 2 over 7 frames") && run.describe().startsWith("temporal minus 5"));

        // 3. the arithmetic of 2 of 7
        float[][] flat = new float[7][4];
        for (float[] f : flat)
            java.util.Arrays.fill(f, 0.5f);
        float[] same = TemporalJob.output(flat, 3, two);
        boolean bits = true;
        for (float v : same)
            bits &= Float.floatToIntBits(v) == Float.floatToIntBits(0.5f);
        expect("a static movie comes back bit for bit", bits);
        flat[2][1] = 9f;
        expect("a single-frame bright pixel is gone", TemporalJob.output(flat, 3, two)[1] == 0.5f);
        flat[3][2] = Float.NaN;
        expect("a single-frame NaN pixel is filled from its neighbours", TemporalJob.output(flat, 3, two)[2] == 0.5f);

        // 4. the memory guard
        expect("540 frames of 4096 x 4096 hold 36 238 786 560 bytes", TemporalJob.windowBytes(540, 4096, 4096) == 36_238_786_560L);

        // 2, 5, 6. the real job on the stub
        Stub stub = new Stub();
        FrameStack.Frame f0 = FrameStack.frame(stub, 0);
        float[] edge = new float[64 * 64];
        edge[0] = -1f;
        edge[1] = 3f;
        edge[2] = Float.NaN;
        ImageBuffer p2 = FrameStack.packLinear(f0, edge, -1f, 3f);
        ShortBuffer sb = (ShortBuffer) p2.buffer;
        expect("packLinear: lo is the smallest positive, hi is 1, NaN is 0",
                sb.get(0) > 0 && Float.float16ToFloat(sb.get(0)) < 1e-5 && Float.float16ToFloat(sb.get(1)) == 1f && sb.get(2) == 0);

        TemporalParams sub = new TemporalParams(TemporalRank.Spec.percentile(5), 0, 100_000, TemporalParams.Output.SUBTRACT);
        DecodedImage[] out = sub.job().run(stub, s -> {}, p -> {});
        expect("the job returns one frame per source frame", out.length == stub.n);
        boolean peaks = true, far = true;
        for (int t = 2; t < stub.n - 2; t++) {
            int bx = 4 + 2 * t;
            if (bx > 50)
                break;
            double truth = 0.2 * background(bx, 32);
            double got = physical(out[t], bx, 32);
            peaks &= Math.abs(got - truth) < 0.05 * truth + 0.003 * background(bx, 32);
            double residual = Math.abs(physical(out[t], 5, 5));
            far &= residual < 0.02 * background(5, 5);
        }
        expect("the blob peak survives the subtraction within 5 percent at every frame", peaks);
        expect("away from the blob the residual is under 2 percent of the background", far);
        expect("the missing column stays missing", stored0(out[10], 60, 10));

        Stub s2 = new Stub();
        DecodedImage[] rep = TemporalParams.twoOfSeven().job().run(s2, s -> {}, p -> {});
        expect("2 of 7 returns one frame per source frame", rep.length == s2.n);
        expect("each frame is read for the window once, plus once for its output: " + s2.frameImageCalls + " reads",
                s2.frameImageCalls <= 2 * s2.n + 1);

        System.out.println(failures == 0 ? "TemporalSequenceCheck: all ok" : "TemporalSequenceCheck: " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    private TemporalSequenceCheck() {}
}
