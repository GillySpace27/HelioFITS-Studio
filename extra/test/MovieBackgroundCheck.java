package org.helioviewer.jhv.io;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.helioviewer.jhv.image.fourier.TemporalRank;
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

        TemporalRank.Spec low = TemporalRank.Spec.rank(1);
        MovieBackground.Recipe stride = new MovieBackground.Recipe(low, 6 * MIN, 4 * MIN, MovieBackground.Scope.STRIDE);
        MovieBackground.Recipe every = new MovieBackground.Recipe(low, 6 * MIN, 0, MovieBackground.Scope.EVERY_FRAME);
        MovieBackground.Recipe whole = new MovieBackground.Recipe(low, 0, 0, MovieBackground.Scope.WHOLE_VIDEO);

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
        File second = MovieBackground.build(sources, new MovieBackground.Recipe(TemporalRank.Spec.rank(2), 6 * MIN, 4 * MIN,
                MovieBackground.Scope.STRIDE), new File(dir, "set2"), n -> {});
        float[] s4 = pixels(MovieBackground.readManifest(second.getPath()).file(1));
        expect("2 of 7 is the second-lowest frame", Math.abs(s4[1 * W + 2] - value(2, 1, 2)) < 1e-4);

        // strips of one row give the same answer as one pass
        int[] w4 = MovieBackground.window(milli, t0 + 4 * MIN, stride);
        float[] onePass = MovieBackground.statistic(sources, w4[0], w4[1], W, H, low, 256L << 20);
        float[] oneRow = MovieBackground.statistic(sources, w4[0], w4[1], W, H, low, (long) 7 * W * Float.BYTES);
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

        // the manifest and the file cards say how it was made
        JSONObject recipe = new JSONObject(Files.readString(built.toPath())).getJSONObject("recipe");
        expect("manifest records scope, stride and window", recipe.getString("scope").equals("STRIDE") && recipe.getLong("stride_ms") == 4 * MIN
                && recipe.getLong("window_ms") == 6 * MIN && recipe.getString("statistic").equals("RANK"));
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
