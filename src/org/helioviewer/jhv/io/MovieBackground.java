package org.helioviewer.jhv.io;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

import org.helioviewer.jhv.image.fourier.TemporalRank;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import nom.tam.fits.Fits;
import nom.tam.fits.FitsException;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsFile;

/**
 * A background built from the movie's own frames: at each centre time, a per-pixel statistic (a low
 * percentile, or the k-th lowest) over the frames within half a window of it, written as a FITS file
 * in the frames' physical values. A frame is later taken off with the two centres around its time,
 * blended by time ({@link FrameBackground}), as LASCO's interpolated background is.
 *
 * <p>Three scopes: STRIDE builds a centre every {@code strideMillis} and interpolates between them
 * (the default; cheap); EVERY_FRAME builds one at each frame's own time (exact, the cost of one
 * statistic per frame); WHOLE_VIDEO builds one over every frame and uses it for all of them.
 *
 * <p>Memory is bounded by reading the frames in strips of rows: a window of n frames of w x h pixels
 * is never held whole, only {@code STRIP_BYTES} of it at a time. The price is one read of each
 * window frame per strip.
 */
public final class MovieBackground {

    public enum Scope { STRIDE, EVERY_FRAME, WHOLE_VIDEO }

    public record Source(File file, long milli) {}

    /** {@code channel}: which plane, or opB, of a cube each frame contributes (feedback #39). */
    public record Recipe(TemporalRank.Spec spec, long windowMillis, long strideMillis, Scope scope, FrameBackground.Channel channel) {
        public Recipe(TemporalRank.Spec spec, long windowMillis, long strideMillis, Scope scope) {
            this(spec, windowMillis, strideMillis, scope, FrameBackground.Channel.PLAIN);
        }
    }

    /** The centres of a built set, read back from its manifest. */
    public record Series(long[] milli, String[] names, File dir) {
        File file(int i) {
            return new File(dir, names[i]);
        }
    }

    public static final String FORMAT = "hfbackground-1";
    private static final long STRIP_BYTES = 256L << 20;

    /** The centre times for a series sorted by time: {@code milli} of each frame, thinned or collapsed by scope. */
    public static long[] centres(long[] milli, Recipe recipe) {
        if (milli.length == 0)
            return new long[0];
        return switch (recipe.scope()) {
            case EVERY_FRAME -> milli.clone();
            case WHOLE_VIDEO -> new long[]{milli[0] + (milli[milli.length - 1] - milli[0]) / 2};
            case STRIDE -> {
                long stride = Math.max(1, recipe.strideMillis());
                List<Long> out = new ArrayList<>();
                for (long t = milli[0]; t < milli[milli.length - 1]; t += stride)
                    out.add(t);
                out.add(milli[milli.length - 1]);
                yield out.stream().mapToLong(Long::longValue).toArray();
            }
        };
    }

    /** The frames, as {from, to) into the sorted series, that a centre at t draws on. */
    public static int[] window(long[] milli, long t, Recipe recipe) {
        if (recipe.scope() == Scope.WHOLE_VIDEO)
            return new int[]{0, milli.length};
        long half = recipe.windowMillis() / 2;
        int lo = 0, hi = milli.length;
        while (lo < hi && milli[lo] < t - half)
            lo++;
        while (hi > lo && milli[hi - 1] > t + half)
            hi--;
        return new int[]{lo, hi};
    }

    /**
     * Builds the set into {@code dir} (created) and returns its manifest. Each file is
     * written whole or not at all; the manifest is written last, so a stopped build leaves nothing
     * the app would pick up.
     *
     * @param progress told how many centres are done
     * @throws IOException when a frame cannot be read or a file written
     */
    public static File build(List<Source> sources, Recipe recipe, File dir, IntConsumer progress) throws IOException {
        if (sources.isEmpty())
            throw new IOException("No frames to build a background from");
        List<Source> sorted = new ArrayList<>(sources);
        sorted.sort((a, b) -> Long.compare(a.milli(), b.milli()));
        long[] milli = sorted.stream().mapToLong(Source::milli).toArray();
        Files.createDirectories(dir.toPath());

        FrameBackground.Loaded first = FrameBackground.read(sorted.get(0).file(), recipe.channel());
        int width = first.width(), height = first.height();
        long[] centres = centres(milli, recipe);
        JSONArray entries = new JSONArray();
        for (int c = 0; c < centres.length; c++) {
            int[] w = window(milli, centres[c], recipe);
            if (w[1] <= w[0]) { // a gap wider than the window: fall back to the nearest frame, never to nothing
                int near = nearest(milli, centres[c]);
                w = new int[]{near, near + 1};
            }
            float[] out = statistic(sorted, w[0], w[1], width, height, recipe.spec(), STRIP_BYTES, recipe.channel());
            String name = String.format(Locale.US, "bg_%d.fits", centres[c]);
            write(new File(dir, name), out, width, height, centres[c], w[1] - w[0], recipe, first.bunit());
            entries.put(new JSONObject().put("milli", centres[c]).put("file", name).put("frames", w[1] - w[0]));
            progress.accept(c + 1);
        }
        JSONObject manifest = new JSONObject().put("format", FORMAT).put("entries", entries)
                .put("recipe", new JSONObject().put("statistic", recipe.spec().statistic().name()).put("value", recipe.spec().value())
                        .put("min_valid", recipe.spec().minValid()).put("window_ms", recipe.windowMillis())
                        .put("stride_ms", recipe.strideMillis()).put("scope", recipe.scope().name())
                        .put("percentile_rule", "nearest-rank"));
        File file = new File(dir, "background.json");
        File partial = new File(dir, "background.json.part");
        Files.writeString(partial.toPath(), manifest.toString(2), StandardCharsets.UTF_8);
        Files.move(partial.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return file;
    }

    /** Of the frames [from, to), the statistic per pixel, read strip by strip. */
    static float[] statistic(List<Source> sources, int from, int to, int width, int height, TemporalRank.Spec spec, long stripBytes)
            throws IOException {
        return statistic(sources, from, to, width, height, spec, stripBytes, FrameBackground.Channel.PLAIN);
    }

    static float[] statistic(List<Source> sources, int from, int to, int width, int height, TemporalRank.Spec spec, long stripBytes,
                             FrameBackground.Channel channel) throws IOException {
        int count = to - from;
        float[] out = new float[width * height];
        int rows = (int) Math.max(1, Math.min(height, stripBytes / ((long) count * width * Float.BYTES)));
        float[][] strip = new float[count][];
        for (int y0 = 0; y0 < height; y0 += rows) {
            int y1 = Math.min(height, y0 + rows);
            for (int t = 0; t < count; t++) {
                FrameBackground.Loaded frame = FrameBackground.read(sources.get(from + t).file(), channel);
                if (frame.width() != width || frame.height() != height)
                    throw new IOException(String.format(Locale.US, "%s is %d x %d, the first frame %d x %d",
                            sources.get(from + t).file().getName(), frame.width(), frame.height(), width, height));
                strip[t] = Arrays.copyOfRange(frame.values(), y0 * width, y1 * width);
            }
            float[] part = new float[(y1 - y0) * width];
            TemporalRank.across(strip, 0, count, spec, part);
            System.arraycopy(part, 0, out, y0 * width, part.length);
        }
        return out;
    }

    private static int nearest(long[] milli, long t) {
        int best = 0;
        for (int i = 1; i < milli.length; i++)
            if (Math.abs(milli[i] - t) < Math.abs(milli[best] - t))
                best = i;
        return best;
    }

    private static void write(File file, float[] flat, int width, int height, long milli, int frames, Recipe recipe, String bunit)
            throws IOException {
        float[][] rows = new float[height][width];
        for (int j = 0; j < height; j++)
            System.arraycopy(flat, j * width, rows[j], 0, width);
        try (Fits fits = new Fits()) {
            ImageHDU hdu = (ImageHDU) Fits.makeHDU(rows);
            Header h = hdu.getHeader();
            h.addValue("DATE-OBS", DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS").format(Instant.ofEpochMilli(milli).atOffset(ZoneOffset.UTC)),
                    "centre of the window");
            if (!bunit.isEmpty())
                h.addValue("BUNIT", bunit, "as the frames");
            h.addValue("HFBMADE", true, "HelioFITS Studio: a background built from a movie");
            h.addValue("HFBSTAT", recipe.spec().statistic().name(), "per-pixel statistic");
            h.addValue("HFBVAL", recipe.spec().value(), "percentile, or the k of the k-th lowest");
            h.addValue("HFBSCOPE", recipe.scope().name(), "stride, every frame, or whole video");
            h.addValue("HFBWIN", recipe.windowMillis() / 1000.0, "window length, seconds");
            h.addValue("HFBSTRD", recipe.strideMillis() / 1000.0, "stride between centres, seconds");
            h.addValue("HFBNIN", frames, "frames in this window");
            File partial = new File(file.getPath() + ".part");
            try (FitsFile stream = new FitsFile(partial, "rw")) {
                fits.addHDU(hdu);
                fits.write(stream);
            }
            Files.move(partial.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (FitsException e) {
            throw new IOException("Cannot write " + file.getName() + ": " + e.getMessage(), e);
        }
    }

    /** The manifest of a built set. */
    public static Series readManifest(String path) {
        File manifest = new File(path);
        if (!manifest.isFile())
            throw new LascoBackground.Refused("Background set not found: " + manifest.getName());
        try {
            JSONObject json = new JSONObject(Files.readString(manifest.toPath(), StandardCharsets.UTF_8));
            if (!FORMAT.equals(json.optString("format")))
                throw new LascoBackground.Refused(manifest.getName() + " is not a background set");
            JSONArray entries = json.getJSONArray("entries");
            int n = entries.length();
            if (n == 0)
                throw new LascoBackground.Refused(manifest.getName() + " holds no backgrounds");
            long[] milli = new long[n];
            String[] names = new String[n];
            for (int i = 0; i < n; i++) {
                milli[i] = entries.getJSONObject(i).getLong("milli");
                names[i] = entries.getJSONObject(i).getString("file");
            }
            return new Series(milli, names, manifest.getAbsoluteFile().getParentFile());
        } catch (IOException | JSONException e) {
            throw new LascoBackground.Refused(manifest.getName() + " could not be read: " + e.getMessage());
        }
    }

    private MovieBackground() {}
}
