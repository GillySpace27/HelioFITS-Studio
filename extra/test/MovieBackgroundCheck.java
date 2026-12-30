package org.helioviewer.jhv.io;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.helioviewer.jhv.time.TimeUtils;
import org.json.JSONObject;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsOutputStream;

/**
 * A background built from the movie's own frames: the centres each scope makes, the statistic
 * that rejects a transient, strips that give the same answer as one pass, the blend of the two
 * centres around a frame, and what the manifest says about how it was made.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.io.MovieBackgroundCheck
 */
public final class MovieBackgroundCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static final int W = 6, H = 4, N = 12;
    private static final long MIN = 60_000;

    private static String date(int k) {
        return String.format("2026-01-01T00:%02d:00", k);
    }

    /** Pixel value: a static pattern, a drift of 0.1 per frame, and a transient at pixel (1, 2) in frame 7 only. */
    private static float value(int k, int j, int i) {
        float v = 10 + j * 0.5f + i * 0.25f + 0.1f * k;
        return (k == 7 && j == 1 && i == 2) ? v + 100 : v;
    }

    private static File frame(File dir, int k) throws Exception {
        float[][] data = new float[H][W];
        for (int j = 0; j < H; j++)
            for (int i = 0; i < W; i++)
                data[j][i] = value(k, j, i);
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(data);
        hdu.getHeader().addValue("DATE-OBS", date(k), "obs");
        hdu.getHeader().addValue("BUNIT", "MSB", "unit");
        File file = new File(dir, String.format("f%02d.fits", k));
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(file.toPath()))) {
            fits.addHDU(hdu);
            fits.write(out);
        }
        return file;
    }

    private static float[] pixels(File file) {
        return FrameBackground.read(file).values();
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("moviebg").toFile();
        List<MovieBackground.Source> sources = new ArrayList<>();
        long t0 = TimeUtils.parse(date(0));
        for (int k = 0; k < N; k++)
            sources.add(new MovieBackground.Source(frame(dir, k), t0 + k * MIN));
        long[] milli = sources.stream().mapToLong(MovieBackground.Source::milli).toArray();

        BackgroundMethod low = BackgroundMethod.MINIMUM;
        MovieBackground.Recipe stride = new MovieBackground.Recipe(low, 0, 6 * MIN, 4 * MIN, MovieBackground.Scope.STRIDE);
        MovieBackground.Recipe every = new MovieBackground.Recipe(low, 0, 6 * MIN, 0, MovieBackground.Scope.EVERY_FRAME);
        MovieBackground.Recipe whole = new MovieBackground.Recipe(low, 0, 0, 0, MovieBackground.Scope.WHOLE_VIDEO);

        expect("stride centres: every 4 minutes and the last frame", java.util.Arrays.equals(MovieBackground.centres(milli, stride),
                new long[]{t0, t0 + 4 * MIN, t0 + 8 * MIN, t0 + 11 * MIN}));
        expect("every-frame centres: one per frame", MovieBackground.centres(milli, every).length == N);
        expect("whole-video centres: one, mid-series", MovieBackground.centres(milli, whole).length == 1);
        expect("a centre at minute 4 with a 6 minute window draws on frames 1 to 7",
                java.util.Arrays.equals(MovieBackground.window(milli, t0 + 4 * MIN, stride), new int[]{1, 8}));

        File built = MovieBackground.build(sources, stride, new File(dir, "set"), n -> {});
        MovieBackground.Series series = MovieBackground.readManifest(built.getPath());
        expect("the manifest lists the four centres", series.milli().length == 4);
        float[] c4 = pixels(series.file(1));
        // pixel (1,2): lowest of frames 1..7 is frame 1; the transient in frame 7 is not it
        expect("the lowest of the window is the earliest frame here, not the transient", Math.abs(c4[1 * W + 2] - value(1, 1, 2)) < 1e-4);

        // the second lowest sees through a single transient too, and differs from the lowest
        File second = MovieBackground.build(sources, new MovieBackground.Recipe(BackgroundMethod.RANK, 2, 6 * MIN, 4 * MIN,
                MovieBackground.Scope.STRIDE), new File(dir, "set2"), n -> {});
        float[] s4 = pixels(MovieBackground.readManifest(second.getPath()).file(1));
        expect("2 of 7 is the second-lowest frame", Math.abs(s4[1 * W + 2] - value(2, 1, 2)) < 1e-4);

        // strips of one row give the same answer as one pass
        int[] w4 = MovieBackground.window(milli, t0 + 4 * MIN, stride);
        float[] onePass = MovieBackground.statistic(sources, w4[0], w4[1], W, H, stride, 256L << 20);
        float[] oneRow = MovieBackground.statistic(sources, w4[0], w4[1], W, H, stride, (long) 7 * W * Float.BYTES);
        expect("strips of one row equal one pass, and equal the built centre", java.util.Arrays.equals(oneRow, onePass) && java.util.Arrays.equals(onePass, c4));

        // a frame between two centres is taken off with their blend
        Header h;
        try (Fits f = new Fits(sources.get(6).file())) {
            h = f.readHDU().getHeader();
        }
        LascoBackground.Result r = FrameBackground.resolve(h, W, H, new LascoBackground.Choice(LascoBackground.Mode.MOVIE_SERIES, built.getPath(), ""));
        float[] a = pixels(series.file(1)), b = pixels(series.file(2));
        expect("frame 6 gets the blend of the minute 4 and minute 8 centres, weight 1/2", Math.abs(r.perSecond()[5] - (a[5] + b[5]) / 2) < 1e-4);
        expect("same BUNIT: no note", r.note() == null);
        long before = TimeUtils.parse(date(0));
        Header h0;
        try (Fits f = new Fits(sources.get(0).file())) {
            h0 = f.readHDU().getHeader();
        }
        expect("a frame at the first centre gets that centre alone", before == t0 && java.util.Arrays.equals(
                FrameBackground.resolve(h0, W, H, new LascoBackground.Choice(LascoBackground.Mode.MOVIE_SERIES, built.getPath(), "")).perSecond(),
                pixels(series.file(0))));

        // whole video: one file, the lowest of all twelve
        File w = MovieBackground.build(sources, whole, new File(dir, "set4"), n -> {});
        expect("whole-video background is the lowest of every frame", Math.abs(pixels(MovieBackground.readManifest(w.getPath()).file(0))[1 * W + 2] - value(0, 1, 2)) < 1e-4);

        // the methods, on one pixel's samples: 10 frames of 5, a bright eruption, one dark dropout, one missing frame
        float[] samples = {5.1f, 4.9f, 5, 5.02f, 5, 4.98f, 5, 30, 40, 35, 20, 0, Float.NaN};
        expect("minimum takes the dropout", method(BackgroundMethod.MINIMUM, 0, samples) == 0);
        expect("the 2nd lowest passes over it", method(BackgroundMethod.RANK, 2, samples) == 4.9f);
        expect("median", method(BackgroundMethod.MEDIAN, 0, samples) == 5);
        expect("least change finds the quiet stretch, not the lowest or the brightest", Math.abs(method(BackgroundMethod.QUIETEST, 30, samples) - 5) < 0.01);
        expect("and finds it when the movie starts and ends busy", Math.abs(method(BackgroundMethod.QUIETEST, 30, new float[]{9, 2, 14, 6, 6, 6.01f, 6, 1, 8, 3}) - 6) < 0.01);
        expect("the clipped mean drops one far sample", Math.abs(method(BackgroundMethod.CLIPPED_MEAN, 2, new float[]{5, 5.1f, 4.9f, 5, 5, 5.1f, 4.9f, 100}) - 5) < 0.01);
        boolean everyMethodRefusesNothing = true;
        for (BackgroundMethod m : BackgroundMethod.values())
            if (m != BackgroundMethod.PCA)
                everyMethodRefusesNothing &= Float.isNaN(method(m, m.defaultValue, new float[]{Float.NaN, Float.NaN})) && method(m, m.defaultValue, new float[]{7}) == 7;
        expect("every method: no samples give NaN, one sample gives itself", everyMethodRefusesNothing);
        boolean refusedValue = false;
        try {
            new MovieBackground.Recipe(BackgroundMethod.PCA, 1.5, 0, 0, MovieBackground.Scope.WHOLE_VIDEO);
        } catch (IllegalArgumentException e) {
            refusedValue = true;
        }
        expect("half a component is refused", refusedValue);

        // PCA: the drift is one pattern shared by every pixel, so mean + 1 component gives each frame back, the transient left over
        File p = MovieBackground.build(sources, new MovieBackground.Recipe(BackgroundMethod.PCA, 1, 0, 0, MovieBackground.Scope.WHOLE_VIDEO),
                new File(dir, "pca"), n -> {});
        MovieBackground.Series ps = MovieBackground.readManifest(p.getPath());
        expect("PCA writes the mean, one component and a weight per frame", ps.names().length == 2 && ps.milli().length == N && ps.weights()[0].length == 1);
        double[][] w2 = MovieBackground.leading(new float[][]{{3, 0, 1}, {-3, 0, 1}, {0, 1, 1}, {0, -1, 1}}, 2);
        expect("the leading eigenvectors are the strongest patterns, in order", Math.abs(Math.abs(w2[0][0]) - Math.sqrt(.5)) < 1e-6
                && Math.abs(w2[2][0]) < 1e-6 && Math.abs(Math.abs(w2[2][1]) - Math.sqrt(.5)) < 1e-6);
        List<MovieBackground.Source> calm = new ArrayList<>(sources);
        calm.remove(7); // without the transient the movie is exactly mean + one pattern
        MovieBackground.Series cs = MovieBackground.readManifest(MovieBackground.build(calm, new MovieBackground.Recipe(BackgroundMethod.PCA, 1, 0, 0,
                MovieBackground.Scope.WHOLE_VIDEO), new File(dir, "pca2"), n -> {}).getPath());
        float[] at3 = cs.at(t0 + 3 * MIN, MovieBackgroundCheck::pixels), at7 = cs.at(t0 + 7 * MIN, MovieBackgroundCheck::pixels);
        expect("PCA gives a frame's own drift", Math.abs(at3[0] - value(3, 0, 0)) < 1e-4 && Math.abs(at3[W * H - 1] - value(3, H - 1, W - 1)) < 1e-4);
        expect("and, at a frame it never saw, the drift without the transient", Math.abs(at7[1 * W + 2] - (value(7, 1, 2) - 100)) < 1e-3);

        // LASCO: built in DN per second with the bias off, and taken off through LASCO's own path
        List<MovieBackground.Source> lasco = new ArrayList<>();
        for (int k = 0; k < 3; k++)
            lasco.add(new MovieBackground.Source(lasco(dir, k, 10 + k), 0));
        File ls = MovieBackground.build(lasco, new MovieBackground.Recipe(low, 0, 0, 0, MovieBackground.Scope.WHOLE_VIDEO),
                new File(dir, "lasco"), n -> {});
        LascoBackground.Request request = LascoBackground.Request.of(BackgroundFiles.header(lasco.get(1).file()), W, H);
        LascoBackground.Result lr = request.resolve(new LascoBackground.Choice(LascoBackground.Mode.MOVIE_SERIES, ls.getPath(), ""));
        expect("LASCO frames of 10, 11 and 12 s with bias 300 and 2 DN/s of sky give 2 DN/s", Math.abs(lr.perSecond()[5] - 2) < 1e-5);
        expect("and are described by the set's name", request.describe(new LascoBackground.Choice(LascoBackground.Mode.MOVIE_SERIES, ls.getPath(), "")).equals("background.json"));
        List<MovieBackground.Source> mixed = List.of(sources.get(0), new MovieBackground.Source(lasco(dir, 5, 10), 1), new MovieBackground.Source(lasco(dir, 6, 20), 2));
        expect("frames of different exposure are said to be", String.valueOf(MovieBackground.readManifest(MovieBackground.build(mixed, whole,
                new File(dir, "mixed"), n -> {}).getPath()).note()).contains("exposures of 10"));

        // a set is whole or absent, and never replaced
        long made = ls.lastModified();
        ls.setLastModified(made - 5000);
        int[] steps = {0};
        expect("asking again returns the finished set untouched", MovieBackground.build(lasco, new MovieBackground.Recipe(low, 0, 0, 0,
                MovieBackground.Scope.WHOLE_VIDEO), new File(dir, "lasco"), n -> steps[0]++).lastModified() == ls.lastModified() && ls.lastModified() < made && steps[0] == 0);
        String stopped = "";
        try {
            MovieBackground.build(sources, new MovieBackground.Recipe(BackgroundMethod.PCA, 1, 0, 0, MovieBackground.Scope.WHOLE_VIDEO), new File(dir, "stopped"), n -> {
                if (n > N) // the mean is written, the component is not
                    throw new java.util.concurrent.CancellationException("stop");
            });
        } catch (java.util.concurrent.CancellationException e) {
            stopped = e.getMessage();
        }
        expect("a stopped build leaves nothing behind", stopped.equals("stop") && dir.list((d, n) -> n.startsWith("stopped")).length == 0);
        String full = "";
        try {
            MovieBackground.requireSpace(500, 2048 * 2048, 9_000_000_000L);
        } catch (java.io.IOException e) {
            full = e.getMessage();
        }
        expect("a set that would fill the disk is refused: " + full, full.contains("8.4 GB"));
        MovieBackground.requireSpace(500, 2048 * 2048, 20_000_000_000L);
        String weightsBroken = edited(dir, p, "weights"), milliBroken = edited(dir, p, "milli");
        expect("a PCA manifest with a short row of weights is refused", refused(() -> MovieBackground.readManifest(weightsBroken)));
        expect("and one out of time order", refused(() -> MovieBackground.readManifest(milliBroken)));

        // missing pixels and times
        ImageHDU shorts = (ImageHDU) Fits.makeHDU(new short[][]{{5, -999}, {7, 8}});
        shorts.getHeader().addValue("BLANK", -999, "");
        shorts.getHeader().addValue("DATE-OBS", "2026-01-01T00:00:00", "");
        shorts.getHeader().addValue("DATE-AVG", "2026-01-01T00:00:18.5", "");
        File blank = new File(dir, "blank.fits");
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(blank.toPath()))) {
            fits.addHDU(shorts);
            fits.write(out);
        }
        FrameBackground.Loaded bl = FrameBackground.read(blank);
        expect("a BLANK pixel is missing, its neighbours are not", Float.isNaN(bl.values()[1]) && bl.values()[0] == 5 && bl.values()[2] == 7);
        expect("a frame's time is DATE-AVG, as on the timeline", bl.milli() == org.helioviewer.jhv.time.TimeUtils.parse("2026-01-01T00:00:18.5"));

        // the manifest and the file cards say how it was made
        JSONObject recipe = new JSONObject(Files.readString(built.toPath())).getJSONObject("recipe");
        expect("manifest records scope, stride and window", recipe.getString("scope").equals("STRIDE") && recipe.getLong("stride_ms") == 4 * MIN
                && recipe.getLong("window_ms") == 6 * MIN && recipe.getString("statistic").equals("MINIMUM"));
        try (Fits f = new Fits(series.file(1))) {
            Header cards = f.readHDU().getHeader();
            expect("each file carries HFB cards", "STRIDE".equals(cards.getStringValue("HFBSCOPE")) && cards.getIntValue("HFBNIN") == 7
                    && "MSB".equals(cards.getStringValue("BUNIT")));
        }

        expect("a missing set is refused with a reason", refused(() -> MovieBackground.readManifest(new File(dir, "none.json").getPath())));
        expect("a file that is not a set is refused", refused(() -> MovieBackground.readManifest(sources.get(0).file().getPath())));

        System.out.println(failures == 0 ? "MovieBackgroundCheck: PASS" : "MovieBackgroundCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** A copy of a manifest whose first weight row is empty, or whose first time is the latest. */
    private static String edited(File dir, File manifest, String what) throws Exception {
        org.json.JSONObject json = new org.json.JSONObject(Files.readString(manifest.toPath()));
        json.getJSONArray(what).put(0, what.equals("weights") ? new org.json.JSONArray() : (Object) Long.MAX_VALUE);
        File out = new File(dir, what + ".json");
        Files.writeString(out.toPath(), json.toString());
        return out.getPath();
    }

    private static float method(BackgroundMethod m, double value, float[] samples) {
        float[][] strip = new float[samples.length][1];
        for (int t = 0; t < samples.length; t++)
            strip[t][0] = samples[t];
        float[] out = new float[1];
        m.across(strip, samples.length, value, out);
        return out[0];
    }

    /** A C3 frame of 2 DN per second over a bias of 300. */
    private static File lasco(File dir, int k, double exposure) throws Exception {
        float[][] data = new float[H][W];
        for (float[] row : data)
            java.util.Arrays.fill(row, (float) (300 + 2 * exposure));
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(data);
        Header h = hdu.getHeader();
        h.addValue("TELESCOP", "SOHO", "");
        h.addValue("DETECTOR", "C3", "");
        h.addValue("FILTER", "Clear", "");
        h.addValue("POLAR", "Clear", "");
        h.addValue("DATE-OBS", "2026/01/01", "");
        h.addValue("TIME-OBS", String.format("00:%02d:00.000", k), "");
        h.addValue("EXPTIME", exposure, "");
        h.addValue("OFFSET", 300, "");
        h.addValue("BUNIT", "DN", "");
        File file = new File(dir, "lasco" + k + ".fts");
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(file.toPath()))) {
            fits.addHDU(hdu);
            fits.write(out);
        }
        return file;
    }

    private static boolean refused(Runnable r) {
        try {
            r.run();
            return false;
        } catch (LascoBackground.Refused e) {
            return true;
        }
    }

    private MovieBackgroundCheck() {}
}
