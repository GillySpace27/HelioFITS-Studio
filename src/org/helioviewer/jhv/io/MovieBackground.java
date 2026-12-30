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
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.IntConsumer;

import javax.annotation.Nullable;

import org.helioviewer.jhv.thread.ParallelRange;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import nom.tam.fits.Fits;
import nom.tam.fits.FitsException;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsFile;

/**
 * A background built from the movie's own frames: at each centre time, a per-pixel statistic
 * ({@link BackgroundMethod}) over the frames within half a window of it, written as a FITS file
 * in the frames' physical values (LASCO's in DN per second, as Studio shows LASCO). A frame is later taken off with the two centres around its time,
 * blended by time ({@link FrameBackground}), as LASCO's interpolated background is.
 *
 * <p>Three scopes: STRIDE builds a centre every {@code strideMillis} and interpolates between them
 * (the default; cheap); EVERY_FRAME builds one at each frame's own time (exact, the cost of one
 * statistic per frame); WHOLE_VIDEO builds one over every frame and uses it for all of them.
 *
 * <p>PCA has no centres: the set is the mean image, one image per component and each frame's weights,
 * and a frame's background is the mean plus its weighted components.
 *
 * <p>Memory is bounded by reading the frames in strips of rows: a window of n frames of w x h pixels
 * is never held whole, only {@code STRIP_BYTES} of it at a time. The price is one read of each
 * window frame per strip.
 */
public final class MovieBackground {

    public enum Scope { STRIDE, EVERY_FRAME, WHOLE_VIDEO }

    public record Source(File file, long milli) {}

    /** {@code channel}: which plane, or opB, of a cube each frame contributes (feedback #39). */
    public record Recipe(BackgroundMethod method, double value, long windowMillis, long strideMillis, Scope scope, FrameBackground.Channel channel) {
        public Recipe {
            method.check(value);
        }

        public Recipe(BackgroundMethod method, double value, long windowMillis, long strideMillis, Scope scope) {
            this(method, value, windowMillis, strideMillis, scope, FrameBackground.Channel.PLAIN);
        }

        private JSONObject toJson() {
            JSONObject jo = new JSONObject().put("statistic", method.name()).put("value", value).put("percentile_rule", "nearest-rank");
            return method == BackgroundMethod.PCA ? jo : jo.put("min_valid", 1).put("window_ms", windowMillis)
                    .put("stride_ms", strideMillis).put("scope", scope.name());
        }
    }

    /**
     * A built set, read back from its manifest: a time per file, or, when there are weights (PCA), a
     * time per frame, with file 0 the mean and file 1 + k component k.
     */
    public record Series(long[] milli, String[] names, File dir, @Nullable double[][] weights, @Nullable String note) {
        File file(int i) {
            return new File(dir, names[i]);
        }

        /** The background at time t; {@code load} reads a file of the set, whose array is not modified. */
        float[] at(long t, Function<File, float[]> load) {
            int after = 0;
            while (after < milli.length && milli[after] < t)
                after++;
            int before = Math.max(0, after - 1);
            after = Math.min(after, milli.length - 1);
            double w = before == after ? 0 : LascoBackground.weight(milli[before], milli[after], t);
            if (weights == null) {
                float[] a = load.apply(file(w == 1 ? after : before));
                return w == 0 || w == 1 ? a : LascoBackground.mix(a, load.apply(file(after)), w);
            }
            float[] out = load.apply(file(0)).clone();
            for (int k = 1; k < names.length; k++) {
                float[] component = load.apply(file(k));
                float weight = (float) (weights[before][k - 1] * (1 - w) + weights[after][k - 1] * w);
                for (int i = 0; i < out.length; i++)
                    out[i] += weight * component[i];
            }
            return out;
        }
    }

    public static final String FORMAT = "hfbackground-1";
    /** A set with weights; a Studio that knows only the first format refuses it instead of misreading it. */
    static final String FORMAT_PCA = "hfbackground-2";
    private static final String MANIFEST = "background.json";
    private static final long STRIP_BYTES = 256L << 20;
    private static final long SPACE_LEFT = 1L << 30;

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
     * Builds the set {@code dir} names and returns its manifest. A complete set already there is
     * returned as it is, so a dir must be named by what goes into it. A set is built in a folder of its
     * own beside {@code dir} and renamed when whole; a build that fails leaves nothing behind.
     *
     * @param progress told how many steps are done; what it throws stops the build
     * @throws IOException when a frame cannot be read or a file written
     */
    public static File build(List<Source> sources, Recipe asked, File dir, IntConsumer progress) throws IOException {
        if (sources.isEmpty())
            throw new IOException("No frames to build a background from");
        if (complete(dir))
            return new File(dir, MANIFEST);
        File own = new File(dir.getPath() + '_' + java.util.UUID.randomUUID());
        Files.createDirectories(own.toPath());
        boolean built = false;
        try {
            File manifest = buildInto(own, sources, asked, progress);
            built = true;
            if (own.renameTo(dir))
                return new File(dir, MANIFEST);
            if (!complete(dir))
                return manifest; // something else has the name: the set is good where it is
            built = false; // the same set was finished meanwhile
            return new File(dir, MANIFEST);
        } finally {
            if (!built)
                discard(own);
        }
    }

    private static boolean complete(File dir) {
        if (!new File(dir, MANIFEST).isFile())
            return false;
        try {
            Series s = readManifest(new File(dir, MANIFEST).getPath());
            return Arrays.stream(s.names()).allMatch(name -> new File(dir, name).isFile());
        } catch (LascoBackground.Refused e) {
            return false;
        }
    }

    /** Removes the folder of a build that did not finish. */
    private static void discard(File own) throws IOException {
        File[] files = own.listFiles();
        if (files != null)
            for (File f : files)
                Files.deleteIfExists(f.toPath());
        Files.deleteIfExists(own.toPath());
    }

    /** Refuses a set that would leave less than {@link #SPACE_LEFT} on the disk; 0 usable means the system does not say. */
    static void requireSpace(long images, long pixels, long usable) throws IOException {
        long bytes = images * pixels * Float.BYTES;
        if (usable > 0 && usable - bytes < SPACE_LEFT)
            throw new IOException(String.format(Locale.US, "This background set needs %.1f GB and the disk has %.1f GB free; use fewer hours between backgrounds"
                    + " or one for the whole movie", bytes / 1e9, usable / 1e9));
    }

    private static File buildInto(File dir, List<Source> sources, Recipe asked, IntConsumer progress) throws IOException {
        Recipe recipe = inFrameUnits(asked, sources.get(0).file());
        List<Source> sorted = new ArrayList<>(sources.size());
        String note = survey(sources, recipe.channel(), sorted);
        sorted.sort((a, b) -> Long.compare(a.milli(), b.milli()));
        long[] milli = sorted.stream().mapToLong(Source::milli).toArray();

        FrameBackground.Loaded first = FrameBackground.read(sorted.get(0).file(), recipe.channel());
        int width = first.width(), height = first.height();
        long pixels = (long) width * height;
        if (recipe.method() == BackgroundMethod.PCA) {
            requireSpace(1 + (int) recipe.value(), pixels, dir.getUsableSpace());
            return pca(sorted, milli, recipe, first, note, dir, progress);
        }
        long[] centres = centres(milli, recipe);
        requireSpace(centres.length, pixels, dir.getUsableSpace());
        JSONArray entries = new JSONArray();
        for (int c = 0; c < centres.length; c++) {
            int[] w = window(milli, centres[c], recipe);
            if (w[1] <= w[0]) { // a gap wider than the window: fall back to the nearest frame, never to nothing
                int near = nearest(milli, centres[c]);
                w = new int[]{near, near + 1};
            }
            float[] out = statistic(sorted, w[0], w[1], width, height, recipe, STRIP_BYTES);
            String name = String.format(Locale.US, "bg_%d.fits", centres[c]);
            write(new File(dir, name), out, width, height, centres[c], w[1] - w[0], recipe, first.bunit());
            entries.put(new JSONObject().put("milli", centres[c]).put("file", name).put("frames", w[1] - w[0]));
            progress.accept(c + 1);
        }
        return writeManifest(dir, new JSONObject().put("format", FORMAT).put("entries", entries), recipe, note);
    }

    /** LASCO's background is taken off in DN per second, so it is built in that, whatever the caller knew of the layer. */
    private static Recipe inFrameUnits(Recipe r, File frame) throws IOException {
        Header h;
        try {
            h = BackgroundFiles.header(frame);
        } catch (FitsException e) {
            throw new IOException(frame.getName() + " could not be read: " + e.getMessage(), e);
        }
        boolean lasco = h != null && LascoBackground.Request.of(h, 0, 0) != null;
        return new Recipe(r.method(), r.value(), r.windowMillis(), r.strideMillis(), r.scope(),
                new FrameBackground.Channel(r.channel().plane(), r.channel().opB(), lasco));
    }

    private static File writeManifest(File dir, JSONObject manifest, Recipe recipe, @Nullable String note) throws IOException {
        manifest.put("recipe", recipe.toJson());
        if (note != null)
            manifest.put("note", note);
        File file = new File(dir, MANIFEST);
        File partial = new File(dir, MANIFEST + ".part");
        Files.writeString(partial.toPath(), manifest.toString(2), StandardCharsets.UTF_8);
        Files.move(partial.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return file;
    }

    /**
     * Fills {@code out} with the sources at the times their own headers give, which is what a frame is
     * looked up by, and says what makes the frames unlike each other: a statistic over a mix of
     * polarizer angles or exposures is not any one frame's background.
     */
    @Nullable
    private static String survey(List<Source> sources, FrameBackground.Channel channel, List<Source> out) throws IOException {
        TreeSet<String> polar = new TreeSet<>();
        double shortest = Double.POSITIVE_INFINITY, longest = 0;
        for (Source source : sources) {
            Header h;
            try {
                h = BackgroundFiles.header(source.file());
            } catch (FitsException e) {
                throw new IOException(source.file().getName() + " could not be read: " + e.getMessage(), e);
            }
            if (h == null)
                throw new IOException(source.file().getName() + " holds no image");
            long own = LocalBackground.date(h);
            out.add(own == 0 ? source : new Source(source.file(), own));
            Object angle = h.findCard("POLAR") == null ? null : h.findCard("POLAR").getValue();
            if (angle != null)
                polar.add(angle.toString().trim());
            double exposure = h.getDoubleValue("EXPTIME", 0);
            if (exposure > 0 && !channel.perSecond() && "DN".equalsIgnoreCase(String.valueOf(h.getStringValue("BUNIT")).trim())) {
                shortest = Math.min(shortest, exposure);
                longest = Math.max(longest, exposure);
            }
        }
        List<String> said = new ArrayList<>();
        if (polar.size() > 1)
            said.add("built from frames at " + polar.size() + " polarizer settings");
        if (longest > 1.05 * shortest)
            said.add(String.format(Locale.US, "built from exposures of %.3g to %.3g s", shortest, longest));
        return said.isEmpty() ? null : String.join("; ", said);
    }

    // PCA: the patterns' weights come from this many pixels, spread over the frame, or as many as fit in STRIP_BYTES
    private static final int PCA_PIXELS = 200_000;

    /**
     * The mean image and the strongest components. The weights are the leading eigenvectors of the
     * frames' covariance (frames x frames, small) over a sample of the pixels; the component images
     * then come from all pixels, one component at a time, so memory does not grow with their number; each
     * is another pass over the frames.
     */
    private static File pca(List<Source> sources, long[] milli, Recipe recipe, FrameBackground.Loaded first, @Nullable String note, File dir,
                            IntConsumer progress) throws IOException {
        int n = sources.size(), components = (int) recipe.value(), pixels = first.width() * first.height();
        if (n <= components)
            throw new IOException(components + " components need more than " + components + " frames");
        int step = Math.max(1, (int) Math.ceil(pixels / (double) Math.min(PCA_PIXELS, STRIP_BYTES / Float.BYTES / n)));
        if (step > 1 && first.width() % step == 0)
            step++; // not one column over and over
        float[][] sample = new float[n][(pixels + step - 1) / step];
        for (int t = 0; t < n; t++) {
            float[] v = frame(sources.get(t), first, recipe.channel());
            for (int s = 0; s < sample[t].length; s++)
                sample[t][s] = v[s * step];
        }
        double[][] weights = leading(sample, components);

        double[] mean = new double[pixels];
        int[] valid = new int[pixels];
        JSONArray entries = new JSONArray();
        for (int k = -1; k < components; k++) { // the mean, then each component
            int component = k;
            double[] sum = k < 0 ? mean : new double[pixels];
            for (int t = 0; t < n; t++) {
                float[] v = frame(sources.get(t), first, recipe.channel());
                double w = k < 0 ? 1 : weights[t][k];
                ParallelRange.run(pixels, (lo, hi) -> {
                    for (int i = lo; i < hi; i++) {
                        if (Float.isNaN(v[i])) // a missing sample counts as the mean, so it pulls no component
                            continue;
                        if (component < 0) {
                            sum[i] += v[i];
                            valid[i]++;
                        } else
                            sum[i] += w * (v[i] - mean[i]);
                    }
                });
                progress.accept((k + 1) * n + t + 1);
            }
            float[] flat = new float[pixels];
            for (int i = 0; i < pixels; i++) {
                if (k < 0)
                    mean[i] = valid[i] == 0 ? Double.NaN : sum[i] / valid[i];
                flat[i] = (float) sum[i];
            }
            String name = k < 0 ? "bg_mean.fits" : "bg_component" + (k + 1) + ".fits";
            write(new File(dir, name), flat, first.width(), first.height(), milli[0] + (milli[n - 1] - milli[0]) / 2, n, recipe, first.bunit());
            entries.put(new JSONObject().put("file", name).put("frames", n));
        }
        return writeManifest(dir, new JSONObject().put("format", FORMAT_PCA).put("entries", entries).put("milli", new JSONArray(milli))
                .put("weights", new JSONArray(weights)), recipe, note);
    }

    private static float[] frame(Source source, FrameBackground.Loaded like, FrameBackground.Channel channel) throws IOException {
        FrameBackground.Loaded frame = FrameBackground.read(source.file(), channel);
        if (frame.width() != like.width() || frame.height() != like.height())
            throw new IOException(String.format(Locale.US, "%s is %d x %d, the first frame %d x %d",
                    source.file().getName(), frame.width(), frame.height(), like.width(), like.height()));
        return frame.values();
    }

    /** [frame][component]: the unit eigenvectors of the largest eigenvalues of X X', X the samples less each pixel's mean. Modifies x. */
    static double[][] leading(float[][] x, int components) {
        int n = x.length;
        ParallelRange.run(x[0].length, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                double sum = 0;
                int valid = 0;
                for (float[] row : x)
                    if (!Float.isNaN(row[i])) {
                        sum += row[i];
                        valid++;
                    }
                double mean = valid == 0 ? 0 : sum / valid;
                for (float[] row : x)
                    row[i] = Float.isNaN(row[i]) ? 0 : (float) (row[i] - mean);
            }
        });
        double[][] gram = new double[n][n];
        java.util.stream.IntStream.range(0, n).parallel().forEach(a -> {
            for (int b = 0; b <= a; b++) {
                double dot = 0;
                for (int i = 0; i < x[a].length; i++)
                    dot += (double) x[a][i] * x[b][i];
                gram[a][b] = dot;
            }
        });
        for (int a = 0; a < n; a++)
            for (int b = 0; b < a; b++)
                gram[b][a] = gram[a][b];

        double[][] out = new double[n][components];
        for (int k = 0; k < components; k++) { // power iteration, each vector kept orthogonal to those found
            double[] v = new double[n];
            for (int t = 0; t < n; t++)
                v[t] = Math.cos((k + 1) * (t + 0.5) * Math.PI / n) + 1e-3 * ((t * 7919 + k) % 101);
            for (int pass = 0; pass < 1000; pass++) {
                double[] next = new double[n];
                for (int a = 0; a < n; a++)
                    for (int b = 0; b < n; b++)
                        next[a] += gram[a][b] * v[b];
                for (int j = 0; j < k; j++) {
                    double dot = 0;
                    for (int t = 0; t < n; t++)
                        dot += next[t] * out[t][j];
                    for (int t = 0; t < n; t++)
                        next[t] -= dot * out[t][j];
                }
                double norm = Math.sqrt(Arrays.stream(next).map(q -> q * q).sum()), change = 0;
                if (!(norm > 1e-12 * gram[0][0])) { // nothing left to explain
                    v = new double[n];
                    break;
                }
                for (int t = 0; t < n; t++) {
                    next[t] /= norm;
                    change = Math.max(change, Math.abs(next[t] - v[t]));
                }
                v = next;
                if (change < 1e-10)
                    break;
            }
            for (int t = 0; t < n; t++)
                out[t][k] = v[t];
        }
        return out;
    }

    /** Of the frames [from, to), the statistic per pixel, read strip by strip. */
    static float[] statistic(List<Source> sources, int from, int to, int width, int height, Recipe recipe, long stripBytes) throws IOException {
        int count = to - from;
        float[] out = new float[width * height];
        int rows = (int) Math.max(1, Math.min(height, stripBytes / ((long) count * width * Float.BYTES)));
        float[][] strip = new float[count][];
        for (int y0 = 0; y0 < height; y0 += rows) {
            int y1 = Math.min(height, y0 + rows);
            for (int t = 0; t < count; t++) {
                FrameBackground.Loaded frame = FrameBackground.read(sources.get(from + t).file(), recipe.channel());
                if (frame.width() != width || frame.height() != height)
                    throw new IOException(String.format(Locale.US, "%s is %d x %d, the first frame %d x %d",
                            sources.get(from + t).file().getName(), frame.width(), frame.height(), width, height));
                strip[t] = Arrays.copyOfRange(frame.values(), y0 * width, y1 * width);
            }
            float[] part = new float[(y1 - y0) * width];
            recipe.method().across(strip, count, recipe.value(), part);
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
            h.addValue("HFBSTAT", recipe.method().name(), "how the background was isolated");
            h.addValue("HFBVAL", recipe.value(), "the value that method takes");
            if (recipe.channel().perSecond())
                h.addValue("EXPTIME", 1.0, "the values are per second, bias removed");
            if (recipe.method() != BackgroundMethod.PCA) {
                h.addValue("HFBSCOPE", recipe.scope().name(), "stride, every frame, or whole video");
                h.addValue("HFBWIN", recipe.windowMillis() / 1000.0, "window length, seconds");
                h.addValue("HFBSTRD", recipe.strideMillis() / 1000.0, "stride between centres, seconds");
            }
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
            boolean weighted = FORMAT_PCA.equals(json.optString("format"));
            if (!weighted && !FORMAT.equals(json.optString("format")))
                throw new LascoBackground.Refused(manifest.getName() + " is not a background set");
            JSONArray entries = json.getJSONArray("entries");
            int n = entries.length();
            if (n == 0)
                throw new LascoBackground.Refused(manifest.getName() + " holds no backgrounds");
            JSONArray times = weighted ? json.getJSONArray("milli") : null;
            JSONArray rows = weighted ? json.getJSONArray("weights") : null;
            long[] milli = new long[weighted ? times.length() : n];
            if (milli.length == 0 || weighted && rows.length() != milli.length)
                throw new LascoBackground.Refused(manifest.getName() + " does not have a weight for each frame");
            String[] names = new String[n];
            for (int i = 0; i < n; i++)
                names[i] = entries.getJSONObject(i).getString("file");
            for (int i = 0; i < milli.length; i++)
                milli[i] = weighted ? times.getLong(i) : entries.getJSONObject(i).getLong("milli");
            double[][] weights = weighted ? new double[milli.length][n - 1] : null;
            for (int i = 0; weighted && i < milli.length; i++)
                if (rows.getJSONArray(i).length() != n - 1)
                    throw new LascoBackground.Refused(manifest.getName() + " does not have a weight for each component");
                else for (int k = 0; k < n - 1; k++)
                    weights[i][k] = rows.getJSONArray(i).getDouble(k);
            for (int i = 1; i < milli.length; i++)
                if (milli[i] < milli[i - 1])
                    throw new LascoBackground.Refused(manifest.getName() + " is not in time order");
            String note = json.optString("note", "");
            return new Series(milli, names, manifest.getAbsoluteFile().getParentFile(), weights, note.isEmpty() ? null : note);
        } catch (IOException | JSONException e) {
            throw new LascoBackground.Refused(manifest.getName() + " could not be read: " + e.getMessage());
        }
    }

    private MovieBackground() {}
}
