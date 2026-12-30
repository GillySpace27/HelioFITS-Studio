package org.helioviewer.jhv.movie;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.DoubleUnaryOperator;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsOutputStream;

/**
 * A CME's front measured in the frames: a made-up front of known height is found from a guess that is
 * well off, at its own height and not the guess's; noise, a front that fades and one that stands still
 * give no false track; and FITS files go through the same way.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.movie.FrontMeasureCheck
 */
public final class FrontMeasureCheck {

    private static final long T0 = 1758488400000L, STEP = 12 * 60_000L; // 2025-09-21T21:00, LASCO's 12 minutes
    private static final int FRAMES = 70, BEFORE = 20, SECTORS = 180, BINS = 220;
    private static final double FIELD = 28, PA = 250;
    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    /** Speeds up: 2.4 solar radii at T0, then 1.2 an hour growing by 0.35 an hour each hour. */
    private static double truth(double milli) {
        double h = (milli - T0) / 3.6e6;
        return h < 0 ? 0 : 2.4 + 1.2 * h + 0.175 * h * h;
    }

    // A falling corona with 0.5% noise, exposures that differ by up to 30%, and a shell of 4% extra light
    // behind the front, within 20 degrees of PA.
    private static double value(double height, double pa, double front, Random noise) {
        double v = 1000 / (height * height);
        double off = Math.abs((pa - PA + 540) % 360 - 180);
        return v * (1 + 0.005 * noise.nextGaussian() + (off < 20 && height < front && height > 0.5 * front ? 0.04 : 0));
    }

    private static FrontMeasure.Maps maps(DoubleUnaryOperator front, long seed) {
        Random noise = new Random(seed);
        long[] milli = new long[FRAMES];
        float[][] v = new float[FRAMES][SECTORS * BINS];
        FrontMeasure.Maps m = new FrontMeasure.Maps("made up", FIELD, milli, v);
        for (int f = 0; f < FRAMES; f++) {
            milli[f] = T0 + (f - BEFORE) * STEP;
            double exposure = 1 + 0.3 * noise.nextDouble();
            for (int s = 0; s < SECTORS; s++)
                for (int b = 0; b < BINS; b++)
                    v[f][s * BINS + b] = (float) (exposure * value(m.height(b), 2 * s + 1, front.applyAsDouble(milli[f]), noise));
        }
        FrontMeasure.level(m);
        return m;
    }

    private static FrontMeasure.Result measure(FrontMeasure.Maps m, DoubleUnaryOperator guess, double pa) {
        return FrontMeasure.measure(List.of(m), guess, pa, 7, 3, 695700, new ArrayList<>());
    }

    private static double worst(List<FrontMeasure.Point> points, DoubleUnaryOperator truth) {
        return points.stream().mapToDouble(p -> Math.abs(p.rsun() / truth.applyAsDouble(p.milli()) - 1)).max().orElse(9);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        // 400 km/s from 40 minutes late: at 27 solar radii it is 9 radii short
        DoubleUnaryOperator guess = t -> 2.4 + 400 * (t - T0 - 2_400_000) / 695700e3;
        FrontMeasure.Result r = measure(maps(FrontMeasureCheck::truth, 1), guess, PA);
        double last = r.points().isEmpty() ? 0 : r.points().getLast().rsun();
        expect("a front is found in most frames: " + r.points().size() + ", out to " + last, r.points().size() >= 25 && last > 20);
        expect("each at its true height, within 5%: worst " + worst(r.points(), FrontMeasureCheck::truth), worst(r.points(), FrontMeasureCheck::truth) < 0.05);
        double off = r.points().isEmpty() ? 0 : Math.abs(guess.applyAsDouble(r.points().getLast().milli()) / truth(r.points().getLast().milli()) - 1);
        expect("where the guess had gone wrong by " + off, off > 0.2);
        expect("the path to follow is within 5% too: " + r.path().stream().mapToDouble(h -> Math.abs(h.rsun() / truth(h.milli()) - 1)).max().orElse(9),
                r.path().stream().allMatch(h -> Math.abs(h.rsun() / truth(h.milli()) - 1) < 0.05));
        expect("and its times differ, so a front can be made of it", r.path().size() >= 2 && r.front("a", PA).height(r.points().getFirst().milli()) > 1);

        expect("no front away from its position angle", measure(maps(FrontMeasureCheck::truth, 1), guess, 90).points().isEmpty());
        int hits = 0;
        for (int seed = 10; seed < 20; seed++)
            hits += measure(maps(t -> 0, seed), guess, PA).points().isEmpty() ? 0 : 1;
        expect("none in ten movies of noise: " + hits, hits == 0);
        FrontMeasure.Result still = measure(maps(t -> t < T0 ? 0 : 5, 3), guess, PA);
        expect("a brightening that stands still is not a front: " + still.notes(), still.points().isEmpty());

        long stop = T0 + 4 * 3_600_000L; // from here the outer limit of what can be seen stands still
        FrontMeasure.Result fades = measure(maps(t -> truth(Math.min(t, stop)), 4), guess, PA);
        expect("the track ends where the front stops advancing", !fades.points().isEmpty() && fades.points().getLast().milli() <= stop + 2 * STEP);

        Path dir = Files.createTempDirectory("frontmeasure");
        List<FrontMeasure.Input> in = new ArrayList<>();
        Random noise = new Random(5);
        for (int f = 0; f < 40; f++) {
            long t = T0 + (f - 12) * STEP;
            Path file = dir.resolve("f" + f + ".fits");
            write(file, truth(t), noise);
            in.add(new FrontMeasure.Input(file.toFile(), t));
        }
        FrontMeasure.Result files = FrontMeasure.run(Map.of("files", in), guess, PA, 7, 3, () -> false);
        expect("from FITS files: " + files.points().size() + " points, worst " + worst(files.points(), FrontMeasureCheck::truth) + " " + files.notes(),
                files.points().size() >= 10 && worst(files.points(), FrontMeasureCheck::truth) < 0.06);
        FrontMeasure.Result again = FrontMeasure.run(Map.of("files", in), guess, PA, 7, 3, () -> false);
        expect("a second measurement of the same frames gives the same points", again.points().equals(files.points()));
        try {
            FrontMeasure.run(Map.of("none", List.of()), guess, PA, 7, 3, () -> false);
            expect("nothing to measure is refused", false);
        } catch (java.io.IOException e) {
            expect("nothing to measure is refused: " + e.getMessage(), e.getMessage().contains("no coronagraph layer"));
        }
        System.out.println(failures == 0 ? "FrontMeasureCheck: all passed" : "FrontMeasureCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    // 400 x 400, 100 arcsec pixels, the Sun 960 arcsec in radius: the field ends at 20.8 solar radii. East is left.
    private static void write(Path file, double front, Random noise) throws Exception {
        int n = 400;
        float[][] data = new float[n][n];
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++) {
                double tx = (x + 0.5 - n / 2.) * 100, ty = (y + 0.5 - n / 2.) * 100, h = Math.hypot(tx, ty) / 960;
                data[y][x] = h < 2 ? 0 : (float) value(h, (Math.toDegrees(Math.atan2(-tx, ty)) + 360) % 360, front, noise);
            }
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(data);
        Header h = hdu.getHeader();
        h.addValue("CTYPE1", "HPLN-TAN", "");
        h.addValue("CTYPE2", "HPLT-TAN", "");
        h.addValue("CUNIT1", "arcsec", "");
        h.addValue("CUNIT2", "arcsec", "");
        h.addValue("CDELT1", 100., "");
        h.addValue("CDELT2", 100., "");
        h.addValue("CRPIX1", n / 2. + 0.5, "");
        h.addValue("CRPIX2", n / 2. + 0.5, "");
        h.addValue("CRVAL1", 0., "");
        h.addValue("CRVAL2", 0., "");
        h.addValue("RSUN_ARC", 960., "");
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(file))) {
            fits.addHDU(hdu);
            fits.write(out);
        }
    }
}
