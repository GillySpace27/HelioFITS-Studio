package org.helioviewer.jhv.io;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleBinaryOperator;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;

import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.SkyArray.Frame;
import org.helioviewer.jhv.io.SkyArray.Geometry;
import org.helioviewer.jhv.io.SkyArray.Grid;
import org.helioviewer.jhv.io.SkyArray.Layer;
import org.helioviewer.jhv.io.SkyArray.Mask;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.MetaData;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Array for Python ({@link SkyArray}): an image put on its own grid comes back exactly; a feature at one
 * place in the plane of the sky lands on one grid pixel whatever the distance, roll, pointing and plate
 * scale it was seen with; coarser grids average; masks, gaps, units, count rates and the flat array.
 *
 * <p>The exports go to extra/test-classes/sky-array/&lt;case&gt;/ with expect.json, where
 * extra/test/test_sky_array.py runs the generated code and compares positions and values with astropy's
 * reading of the source files. The synthetic files need nothing; the real ones are extra/test/data's.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.io.SkyArrayCheck
 */
public final class SkyArrayCheck {

    private static final double AU = 1.496e11;
    private static final Path OUT = Path.of("extra", "test-classes", "sky-array").toAbsolutePath();
    private static final JSONObject SESSION = new JSONObject().put("writer", "HelioFITS Studio test").put("buildId", "b1").put("commit", "abc")
            .put("created", "2026-12-29T00:00:00Z");
    private static int failures;
    private static Path dir;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    /** One synthetic observer and pointing. crpix from 1, roll in degrees, crval and cdelt in arcsec. */
    private record Shot(int w, int h, double cdelt, double crpix1, double crpix2, double crval1, double crval2, double roll, double dsun) {
        /** The plane-of-sky point (solar radii) under array pixel (i, j), written out here and not with Studio's WCS code: TAN about crval, small enough angles kept exact. */
        double[] sky(double i, double j) {
            double r = Math.toRadians(roll), x = (i + 1 - crpix1) * cdelt, y = (j + 1 - crpix2) * cdelt;
            double px = Math.toRadians((Math.cos(r) * x - Math.sin(r) * y) / 3600), py = Math.toRadians((Math.sin(r) * x + Math.cos(r) * y) / 3600);
            double a0 = Math.toRadians(crval1 / 3600), d0 = Math.toRadians(crval2 / 3600);
            double rho = Math.hypot(px, py), c = Math.atan(rho);
            double lat = rho == 0 ? d0 : Math.asin(Math.cos(c) * Math.sin(d0) + py * Math.sin(c) * Math.cos(d0) / rho);
            double lon = a0 + Math.atan2(px * Math.sin(c), rho * Math.cos(d0) * Math.cos(c) - py * Math.sin(d0) * Math.sin(c));
            if (rho == 0)
                lon = a0;
            double d = dsun / Sun.RadiusMeter; // the sight line meets the plane through Sun centre at d tan(lon), d tan(lat) / cos(lon)
            return new double[]{d * Math.tan(lon), d * Math.tan(lat) / Math.cos(lon)};
        }
    }

    private static File write(String name, Shot s, DoubleBinaryOperator value, Object... cards) throws Exception {
        float[][] pixels = new float[s.h][s.w];
        for (int j = 0; j < s.h; j++)
            for (int i = 0; i < s.w; i++) {
                double[] p = s.sky(i, j);
                pixels[j][i] = (float) value.applyAsDouble(p[0], p[1]);
            }
        return write(name, s, pixels, cards);
    }

    private static File write(String name, Shot s, Object pixels, Object... cards) throws Exception {
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(pixels);
        Header h = hdu.getHeader();
        h.addValue("CTYPE1", "HPLN-TAN", null);
        h.addValue("CTYPE2", "HPLT-TAN", null);
        h.addValue("CUNIT1", "arcsec", null);
        h.addValue("CUNIT2", "arcsec", null);
        h.addValue("CDELT1", s.cdelt, null);
        h.addValue("CDELT2", s.cdelt, null);
        h.addValue("CRPIX1", s.crpix1, null);
        h.addValue("CRPIX2", s.crpix2, null);
        h.addValue("CRVAL1", s.crval1, null);
        h.addValue("CRVAL2", s.crval2, null);
        double r = Math.toRadians(s.roll);
        h.addValue("PC1_1", Math.cos(r), null);
        h.addValue("PC1_2", -Math.sin(r), null);
        h.addValue("PC2_1", Math.sin(r), null);
        h.addValue("PC2_2", Math.cos(r), null);
        h.addValue("DSUN_OBS", s.dsun, null);
        h.addValue("HGLN_OBS", 0., null);
        h.addValue("HGLT_OBS", 0., null);
        boolean instrument = false, date = false;
        for (int i = 0; i < cards.length; i += 2) {
            instrument |= cards[i].equals("INSTRUME");
            date |= cards[i].equals("DATE-OBS");
            if (cards[i + 1] instanceof Double d)
                h.addValue((String) cards[i], d, null);
            else
                h.addValue((String) cards[i], (String) cards[i + 1], null);
        }
        if (!instrument)
            h.addValue("INSTRUME", "SYNTHETIC", null);
        if (!date)
            h.addValue("DATE-OBS", "2026-03-01T00:00:00", null);
        File out = dir.resolve(name).toFile();
        try (Fits f = new Fits()) {
            f.addHDU(hdu);
            f.write(out);
        }
        return out;
    }

    private static Geometry geometry(File f, int w, int h) throws Exception {
        try (Fits in = new Fits(f)) {
            return Geometry.of(new FitsMetaData(new FitsHeaderContainer(in.getHDU(0).getHeader()), MetaData.UNKNOWN_SOURCE_URI), w, h);
        }
    }

    private static float[] flat(File f) throws Exception {
        try (Fits in = new Fits(f)) {
            float[][] a = (float[][]) in.getHDU(0).getKernel();
            float[] out = new float[a.length * a[0].length];
            for (int j = 0; j < a.length; j++)
                System.arraycopy(a[j], 0, out, j * a[0].length, a[0].length);
            return out;
        }
    }

    private static DoubleBinaryOperator blob(double x0, double y0, double sigma) {
        return (x, y) -> Math.exp(-((x - x0) * (x - x0) + (y - y0) * (y - y0)) / (2 * sigma * sigma));
    }

    /** Brightness-weighted centre of an image on the grid, solar radii, and the largest value. */
    private static double[] centre(float[] v, Grid g) {
        double s = 0, sx = 0, sy = 0, max = 0;
        for (int j = 0; j < g.height(); j++)
            for (int i = 0; i < g.width(); i++) {
                double x = v[j * g.width() + i];
                if (Double.isNaN(x))
                    continue;
                s += x;
                sx += x * (g.xMin() + (i + 0.5) * g.pixel());
                sy += x * (g.yMin() + (j + 0.5) * g.pixel());
                max = Math.max(max, x);
            }
        return new double[]{sx / s, sy / s, max};
    }

    private static final ImageProcessingSettings.FITSParameters DECODE = new ImageProcessingSettings(() -> {}).fitsParameters();

    private static Layer layer(String name, Mask mask, File... files) throws Exception {
        List<Frame> frames = new ArrayList<>();
        for (File f : files)
            try (Fits in = new Fits(f)) {
                Header h = in.getHDU(0).getHeader();
                if (h.getIntValue("NAXIS", 0) < 2)
                    h = in.getHDU(1).getHeader();
                frames.add(new Frame(FitsMetaData.observationTime(new FitsHeaderContainer(h)).milli, f));
            }
        return new Layer(new FitsExport.Layer(name.toLowerCase().replace(' ', '-'), name), DECODE, mask, frames);
    }

    private static JSONObject export(String name, SkyArray.Request r, JSONObject expect) throws Exception {
        Path out = OUT.resolve(name);
        JSONObject m = SkyArray.write(r, out, SESSION, n -> {}, () -> false);
        Files.writeString(out.resolve("snippet.py"), SkyArray.snippet(out, m), StandardCharsets.UTF_8);
        if (expect != null)
            Files.writeString(out.resolve("expect.json"), expect.toString(1), StandardCharsets.UTF_8);
        return m;
    }

    private static float[][][] cube(String name, String file) throws Exception {
        try (Fits in = new Fits(OUT.resolve(name).resolve(file).toFile())) {
            return (float[][][]) in.getHDU(0).getKernel();
        }
    }

    private static void deleteTree(Path p) throws Exception {
        if (!Files.exists(p))
            return;
        try (var walk = Files.walk(p)) {
            for (Path q : walk.sorted(java.util.Comparator.reverseOrder()).toList())
                Files.delete(q);
        }
    }

    // ------------------------------------------------------------------------------------------------

    private static void geometryAndSampling() throws Exception {
        double d = AU / Sun.RadiusMeter;
        // Exactly the grid's own pixels: 0.05 solar radii at 1 au on a tangent plane about the Sun.
        double arcsec = Math.toDegrees(0.05 / d) * 3600;
        Shot own = new Shot(64, 48, arcsec, 32.5, 24.5, 0, 0, 0, AU);
        java.util.Random random = new java.util.Random(7);
        File noise = write("own.fits", own, (x, y) -> 1000 * random.nextDouble());
        float[] in = flat(noise);
        Geometry g = geometry(noise, 64, 48);
        Grid same = new Grid(64, 48, -1.6, -1.2, 0.05);
        expect("an image on its own grid comes back value for value", Arrays.equals(in, SkyArray.resample(in, g, Mask.NONE, same)));

        Grid coarse = new Grid(16, 12, -1.6, -1.2, 0.2);
        float[] means = SkyArray.resample(in, g, Mask.NONE, coarse);
        double worst = 0;
        for (int j = 0; j < 12; j++)
            for (int i = 0; i < 16; i++) {
                double sum = 0;
                for (int q = 0; q < 16; q++)
                    sum += in[(4 * j + q / 4) * 64 + 4 * i + q % 4];
                worst = Math.max(worst, Math.abs(sum / 16 - means[j * 16 + i]));
            }
        expect("four times coarser is the mean of each 4 x 4 block (worst " + worst + ")", worst < 1e-3);

        Grid wide = new Grid(32, 32, -3.2, -3.2, 0.2);
        float[] sparse = SkyArray.resample(in, g, Mask.NONE, wide);
        expect("off the image is NaN, on it is not", Float.isNaN(sparse[0]) && Float.isNaN(sparse[32 * 16 + 4]) && !Float.isNaN(sparse[32 * 16 + 16]));

        float[] holed = in.clone();
        holed[24 * 64 + 32] = Float.NaN;
        expect("a bad pixel is NaN on the same grid", Float.isNaN(SkyArray.resample(holed, g, Mask.NONE, same)[24 * 64 + 32]));
        double left = 0;
        for (int q = 0; q < 16; q++) {
            float v = holed[(24 + q / 4) * 64 + 32 + q % 4];
            left += Float.isNaN(v) ? 0 : v / 15.;
        }
        expect("and left out of the mean on a coarser one", Math.abs(SkyArray.resample(holed, g, Mask.NONE, coarse)[6 * 16 + 8] - left) < 1e-3);

        // One place in the plane of the sky, from L1 and from Earth, rolled, off-pointed, at three plate scales.
        double x0 = 2.31, y0 = -1.47;
        Grid grid = new Grid(400, 300, -4, -3, 0.02);
        Shot[] shots = {
                new Shot(512, 512, 16, 256.5, 256.5, 0, 0, 0, AU),
                new Shot(1024, 1024, 11.9, 510.2, 505.7, 0, 0, 178.4, 0.99 * AU),
                new Shot(700, 600, 5.3, 300, 350, 2000, -1500, 33, 1.016 * AU)};
        for (Shot s : shots) {
            File f = write("blob.fits", s, blob(x0, y0, 0.15));
            double[] c = centre(SkyArray.resample(flat(f), geometry(f, s.w, s.h), Mask.NONE, grid), grid);
            double off = Math.hypot(c[0] - x0, c[1] - y0) / grid.pixel();
            expect(String.format("a feature at (%.2f, %.2f) solar radii lands there from %.3f au, roll %.1f, %.1f arcsec pixels (%.4f grid pixels off, peak %.4f)",
                    x0, y0, s.dsun / AU, s.roll, s.cdelt, off, c[2]), off < 0.02 && c[2] > 0.95 && c[2] < 1.001);
        }
        // The bound above has to be able to fail: the same image read as if from 1 au moves.
        File f = write("blob.fits", shots[1], blob(x0, y0, 0.15));
        Geometry right = geometry(f, 1024, 1024), wrong = new Geometry(right.wcs(), right.region(), 1024, 1024, d);
        double[] c = centre(SkyArray.resample(flat(f), wrong, Mask.NONE, grid), grid);
        expect("(and with the wrong observer distance it does not)", Math.hypot(c[0] - x0, c[1] - y0) / grid.pixel() > 1);
    }

    /** Output pixels much coarser than the source, and masks that cross them. */
    private static void coarse() throws Exception {
        double d = AU / Sun.RadiusMeter;
        Shot fine = new Shot(1280, 960, Math.toDegrees(0.0025 / d) * 3600, 640.5, 480.5, 0, 0, 0, AU);
        java.util.Random random = new java.util.Random(11);
        File f = write("fine.fits", fine, (x, y) -> random.nextInt(100) == 0 ? 1000 : 0); // rare bright pixels: a sampler that passes any over is wrong
        float[] in = flat(f);
        Geometry g = geometry(f, 1280, 960);
        for (int across : new int[]{80, 160, 320}) {
            Grid grid = new Grid(1280 / across, 960 / across, -1.6, -1.2, 0.0025 * across);
            float[] got = SkyArray.resample(in, g, Mask.NONE, grid);
            double worst = 0;
            for (int j = 0; j < grid.height(); j++)
                for (int i = 0; i < grid.width(); i++) {
                    double sum = 0;
                    for (int q = 0; q < across; q++)
                        for (int p = 0; p < across; p++)
                            sum += in[(j * across + q) * 1280 + i * across + p];
                    worst = Math.max(worst, Math.abs(sum / across / across - got[j * grid.width() + i]));
                }
            expect(across + " source pixels to one: the mean of every one of them (worst " + worst + ")", worst < 1e-3);
        }
        float[] whole = SkyArray.resample(in, g, Mask.NONE, new Grid(1, 1, -50, -50, 100));
        expect("a pixel the whole image cannot half cover is NaN", Float.isNaN(whole[0]));

        // Hidden pixels hold 1000 and shown ones 1, with a gap of a few source pixels between the step and the mask.
        File step = write("step.fits", fine, (x, y) -> Math.hypot(x, y) < 0.79 ? 1000 : 1);
        float[] held = SkyArray.resample(flat(step), g, new Mask(0.8, 100, 0, 0, -1, 0, 0), new Grid(32, 24, -1.6, -1.2, 0.1));
        int shown = 0, wrong = 0;
        for (float v : held)
            if (!Float.isNaN(v)) {
                shown++;
                wrong += v == 1 ? 0 : 1;
            }
        expect("nothing from behind a mask is averaged into the pixels it crosses (" + wrong + " of " + shown + " wrong)", shown > 400 && wrong == 0);
        expect("and pixels wholly behind it are NaN", Float.isNaN(held[12 * 32 + 16]));
    }

    /** One request for these layers, without the options a case does not need. */
    private static SkyArray.Request request(Grid grid, int reference, List<Long> times, boolean originals, Layer... layers) {
        return new SkyArray.Request(grid, List.of(layers), reference, times, false, true, originals, List.of());
    }

    private static boolean refused(Runnable r) {
        try {
            r.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    /** What goes wrong on the way: spacecraft that move away, one name for two files, files that cannot be read, a stopped export. */
    private static void trouble() throws Exception {
        Shot earth = new Shot(64, 64, 120, 32.5, 32.5, 0, 0, 0, AU);
        Grid grid = Grid.of(-3, 3, -3, 3, 60);
        String first = "2026-03-01T00:00:00", second = "2026-03-02T00:00:00";
        List<Long> times = List.of(Instant.parse(first + "Z").toEpochMilli(), Instant.parse(second + "Z").toEpochMilli());
        File e1 = write("e1.fits", earth, (x, y) -> 1, "DATE-OBS", first), e2 = write("e2.fits", earth, (x, y) -> 2, "DATE-OBS", second);
        File s1 = write("s1.fits", earth, (x, y) -> 3, "DATE-OBS", first, "HGLN_OBS", 1.), s2 = write("s2.fits", earth, (x, y) -> 4, "DATE-OBS", second, "HGLN_OBS", 5.);
        Layer still = layer("Earth", Mask.NONE, e1, e2), leaving = layer("Leaving", Mask.NONE, s1, s2);
        JSONObject m = export("leaving", request(grid, 0, times, false, still, leaving), null);
        float[][][] a = cube("leaving", "frame-0001.fits"), b = cube("leaving", "frame-0002.fits");
        expect("a layer 1 degree away is there, and at 5 degrees it is not: " + m.getJSONArray("warnings"), a[1][30][30] == 3 && Float.isNaN(b[1][30][30]) && b[0][30][30] == 2
                && m.getJSONArray("warnings").toString().contains("Leaving: no data in 1 of 2 frames"));

        Path other = Files.createDirectories(dir.resolve("other"));
        File twin = other.resolve("e1.fits").toFile();
        Files.copy(e2.toPath(), twin.toPath());
        Layer twins = new Layer(new FitsExport.Layer("twins", "Twins"), DECODE, Mask.NONE, List.of(new Frame(times.getFirst(), e1), new Frame(times.getLast(), twin)));
        m = export("twins", request(grid, 0, times, true, twins), null);
        double[] kept = new double[2];
        for (int i = 0; i < 2; i++)
            try (Fits in = new Fits(OUT.resolve("twins").resolve(m.getJSONArray("originals").getString(i)).resolve("e1_phys.fits").toFile())) {
                kept[i] = ((double[][]) in.getHDU(0).getKernel())[5][5];
            }
        expect("two originals of one name are both kept: " + m.getJSONArray("originals"), kept[0] == 1 && kept[1] == 2);

        File broken = dir.resolve("broken2.fits").toFile();
        Files.writeString(broken.toPath(), "not a FITS file");
        Layer half = new Layer(new FitsExport.Layer("half", "Half"), DECODE, Mask.NONE, List.of(new Frame(times.getFirst(), e1), new Frame(times.getLast(), broken)));
        m = export("half", request(grid, 0, times, true, half), null);
        expect("an unreadable frame is a gap with the originals on too", m.getJSONArray("frames").length() == 2 && Files.isRegularFile(OUT.resolve("half/originals/1-Half/e1_phys.fits"))
                && m.getJSONArray("warnings").length() == 1);

        Layer none = new Layer(new FitsExport.Layer("none", "None"), DECODE, Mask.NONE, List.of(new Frame(times.getFirst(), broken)));
        String said = "";
        try {
            SkyArray.write(request(grid, 0, times, true, none), OUT.resolve("none"), SESSION, n -> {}, () -> false);
        } catch (java.io.IOException e) {
            said = e.getMessage();
        }
        expect("nothing readable at all is an error, not an array of NaN: " + said, said.contains("broken2.fits") && !Files.exists(OUT.resolve("none")));

        Path stopped = Files.createDirectories(OUT.resolve("stopped"));
        Files.writeString(stopped.resolve("mine.txt"), "not the export's");
        int[] asked = {0};
        said = "";
        try {
            SkyArray.write(request(grid, 0, times, true, still), stopped, SESSION, n -> {}, () -> ++asked[0] > 2); // after both arrays, before the originals
        } catch (java.io.IOException e) {
            said = e.getMessage();
        }
        try (var left = Files.list(stopped)) {
            expect("a stopped export takes its own files away and nothing else", said.equals("cancelled") && left.map(q -> q.getFileName().toString()).toList().equals(List.of("mine.txt")));
        }

        expect("a request needs layers, times, frames and a layer that sets the times", refused(() -> request(grid, 0, times, false)) && refused(() -> request(grid, 0, List.of(), false, still))
                && refused(() -> request(grid, 1, times, false, still)) && refused(() -> request(grid, 0, times, false, new Layer(still.id(), DECODE, Mask.NONE, List.of()))));
        long most = SkyArray.memory(Grid.of(-1, 1, -1, 1, 8192), 4, false);
        expect("four layers at the largest size are counted as 2.4 GB of planes: " + most, most == 9L * 4 * 8192 * 8192);

        File sector = write("sector.fits", earth, (x, y) -> 1, "HV_SECT0", 0., "HV_SECT1", 270.);
        export("sector", request(grid, 0, times.subList(0, 1), false, layer("Sector", Mask.NONE, sector)), null);
        float[][] v = cube("sector", "frame-0001.fits")[0];
        expect("the sector a file hides is NaN: from 270 to 360 degrees, lower right", Float.isNaN(v[15][45]) && v[45][45] == 1 && v[45][15] == 1 && v[15][15] == 1);

        // Pixels of 100 solar radii, half as wide as the way to the Sun: an increment of atan(pixel / distance) would be 0.3 pixels off at the edge.
        Grid huge = new Grid(8, 6, -400, -300, 100);
        export("huge", new SkyArray.Request(huge, List.of(layer("Vast", Mask.NONE, write("vast.fits", new Shot(200, 200, 2000, 100.5, 100.5, 0, 0, 0, AU), (x, y) -> 1))), 0,
                times.subList(0, 1), true, true, false, List.of()), null);
        Geometry own = geometry(OUT.resolve("huge/frame-0001.fits").toFile(), 8, 6);
        double off = 0;
        for (int j = 0; j < 6; j++)
            for (int i = 0; i < 8; i++) {
                double[] at = new double[2];
                own.pixel(huge.xMin() + (i + 0.5) * huge.pixel(), huge.yMin() + (j + 0.5) * huge.pixel(), at, 0);
                off = Math.max(off, Math.hypot(at[0] - i, at[1] - j));
            }
        expect("the header puts every pixel of a very wide grid where the grid does (worst " + off + " pixels)", off < 1e-6);

        String[] rates = {"DN/s", "DN/sec", "DN / s", "DN s-1", "DN s^-1", "DN sec-1", "counts sec^-1", "ct second**-1", "counts per sec"}, raw = {"DN", "counts", "ct", "DN/pixel"};
        expect("a unit already per second is not divided again, and raw counts are", Arrays.stream(rates).noneMatch(org.helioviewer.jhv.movie.TimeHeight.ValueNotes::rawCounts)
                && Arrays.stream(raw).allMatch(org.helioviewer.jhv.movie.TimeHeight.ValueNotes::rawCounts));
    }

    private static void masks() {
        Mask ring = new Mask(2, 6, 0, 0, -1, 0, 0);
        expect("radii: hidden inside the inner and outside the outer", !ring.shows(1.9, 0) && ring.shows(0, -2.1) && !ring.shows(5, 5));
        Mask square = new Mask(0, 100, 0, 1 / 0.9625, 6, 0, 0);
        expect("the C2 square is " + 6 * 0.9625 + " solar radii half-side", square.shows(5.7, 5.7) && !square.shows(5.8, 0) && !square.shows(0, -5.8));
        Mask sector = new Mask(0, 100, 0, 0, -1, Math.PI, Math.toRadians(10));
        expect("a sector is hidden across the wrap of the angle", !sector.shows(-1, 0.1) && !sector.shows(-1, -0.1) && sector.shows(1, 0) && sector.shows(0, 1));
        // The picture's own rule, so the two cannot drift: the radii the shader gets are these.
        expect("no mask shows everything", Mask.NONE.shows(0, 0) && Mask.NONE.shows(300, 300));
    }

    private static void field() throws Exception {
        Grid g = org.helioviewer.jhv.gui.SkyArrayFieldProbe.view(12, 1.5, 0.5, -0.25, 1800);
        expect("the view's field: 18 x 12 solar radii about (-0.5, 0.25), " + g, g.width() == 1800 && g.height() == 1200
                && Math.abs(g.xMin() + 9.5) < 1e-12 && Math.abs(g.yMin() + 5.75) < 1e-12 && Math.abs(g.pixel() - 0.01) < 1e-12);
        expect("observers 90 and 1 degrees apart are", Math.abs(org.helioviewer.jhv.gui.SkyArrayFieldProbe.apart(90) - 90) < 1e-6
                && Math.abs(org.helioviewer.jhv.gui.SkyArrayFieldProbe.apart(1) - 1) < 1e-2);
        Path first = org.helioviewer.jhv.gui.SkyArrayFieldProbe.folder(dir, "array-x"), second = org.helioviewer.jhv.gui.SkyArrayFieldProbe.folder(dir, "array-x");
        expect("two exports in one second get two folders", !first.equals(second) && Files.isDirectory(first) && Files.isDirectory(second));
        double later = org.helioviewer.jhv.gui.SkyArrayFieldProbe.earthLater(12);
        expect("Earth is one place twelve hours later (" + later + " degrees), though the Sun has turned under it", later < 1e-6);
    }

    private static void files() throws Exception {
        Shot earth = new Shot(128, 128, 60, 64.5, 64.5, 0, 0, 0, AU);
        Shot l1 = new Shot(100, 100, 110, 50.5, 50.5, 0, 0, 20, 0.99 * AU);
        short[][] counts = new short[128][128];
        for (short[] row : counts)
            Arrays.fill(row, (short) 600);
        File dn1 = write("dn1.fits", earth, counts, "BUNIT", "DN", "EXPTIME", 2., "DATE-OBS", "2026-03-01T00:00:00");
        File dn2 = write("dn2.fits", earth, counts, "BUNIT", "DN", "EXPTIME", 3., "DATE-OBS", "2026-03-01T00:10:00");
        File msb = write("msb.fits", l1, (x, y) -> 4e-9, "BUNIT", "MSB", "EXPTIME", 7., "DATE-OBS", "2026-03-01T00:08:00");
        Layer under = layer("Wide", Mask.NONE, msb), over = layer("Counts", new Mask(0, 1.5, 0, 0, -1, 0, 0), dn1, dn2);
        Grid grid = Grid.of(-4, 4, -3, 3, 80);
        List<Long> times = List.of(Instant.parse("2026-03-01T00:00:00Z").toEpochMilli(), Instant.parse("2026-03-01T00:10:00Z").toEpochMilli());

        JSONObject m = export("separate", new SkyArray.Request(grid, List.of(under, over), 1, times, false, true, true, List.of("Other is left out: a reason")),
                new JSONObject().put("axes", 3).put("units", new JSONArray(List.of("MSB", "DN/s"))));
        expect("separate: 2 layers x 60 rows x 80 columns, " + m.getJSONArray("shape"), m.getJSONArray("shape").toString().equals("[2,60,80]"));
        expect("two movie frames, named in time order", m.getJSONArray("frames").length() == 2 && m.getJSONArray("frames").getJSONObject(1).getString("file").equals("frame-0002.fits"));
        float[][][] a = cube("separate", "frame-0001.fits"), b = cube("separate", "frame-0002.fits");
        expect("raw counts become a rate with each frame's own exposure: " + a[1][30][40] + ", " + b[1][30][40], a[1][30][40] == 300 && b[1][30][40] == 200);
        expect("solar brightness is left alone though the header has an exposure time: " + a[0][30][40], a[0][30][40] == 4e-9f);
        expect("the layer's own mask makes NaN", Float.isNaN(a[1][30][79]) && !Float.isNaN(a[0][30][79]));
        JSONObject l0 = m.getJSONArray("frames").getJSONObject(0).getJSONArray("layers").getJSONObject(0);
        expect("each layer's time, and how far it is from the frame's: " + l0.getDouble("offset_seconds"), l0.getDouble("offset_seconds") == 480 && l0.getString("time").startsWith("2026-03-01T00:08"));
        expect("the manifest names the units", l0.getString("unit").equals("MSB") && m.getJSONArray("frames").getJSONObject(0).getJSONArray("layers").getJSONObject(1).getString("unit").equals("DN/s"));
        expect("and passes on what was left out", m.getJSONArray("warnings").toString().contains("Other is left out"));
        Path originals = OUT.resolve("separate").resolve("originals");
        expect("the original frames go beside it, by layer: " + m.getJSONArray("originals"), Files.isRegularFile(originals.resolve("1-Wide/msb_phys.fits"))
                && Files.isRegularFile(originals.resolve("2-Counts/dn1_phys.fits")) && Files.isRegularFile(originals.resolve("2-Counts/dn2_phys.fits")));
        try (Fits in = new Fits(originals.resolve("2-Counts/dn1_phys.fits").toFile())) {
            expect("unchanged: still counts", ((double[][]) in.getHDU(0).getKernel())[5][5] == 600);
        }
        try (Fits in = new Fits(OUT.resolve("separate/frame-0001.fits").toFile())) {
            Header h = in.getHDU(0).getHeader();
            expect("the header names layers and units, and gives no one unit for two", h.getStringValue("LAYER2").equals("Counts") && h.getStringValue("LUNIT1").equals("MSB") && !h.containsKey("BUNIT"));
        }

        m = export("counts", new SkyArray.Request(grid, List.of(over), 0, times.subList(0, 1), false, false, false, List.of()), null);
        expect("count rate off: the counts, in DN", cube("counts", "frame-0001.fits")[0][30][40] == 600
                && m.getJSONArray("frames").getJSONObject(0).getJSONArray("layers").getJSONObject(0).getString("unit").equals("DN") && !m.has("originals"));

        m = export("flat", new SkyArray.Request(grid, List.of(under, over), 1, times.subList(0, 1), true, true, false, List.of()),
                new JSONObject().put("axes", 2));
        String map = m.getJSONArray("frames").getJSONObject(0).getString("layer_map");
        try (Fits in = new Fits(OUT.resolve("flat/frame-0001.fits").toFile()); Fits beside = new Fits(OUT.resolve("flat").resolve(map).toFile())) {
            float[][] v = (float[][]) in.getHDU(0).getKernel();
            short[][] which = (short[][]) beside.getHDU(0).getKernel();
            expect("flat: the top layer where it has data, the one below elsewhere, and the -layer file says which", v[30][40] == 300 && which[30][40] == 2 && v[30][79] == 4e-9f && which[30][79] == 1);
        }
        expect("flat: mixed units are warned about", m.getJSONArray("warnings").toString().contains("different units"));

        File lasco = write("c2.fits", new Shot(128, 128, 95, 64.5, 64.5, 0, 0, 0, 0.99 * AU), counts, "INSTRUME", "LASCO", "DETECTOR", "C2", "EXPTIME", 25., "OFFSET", 400.,
                "DATE-OBS", "2026/03/01", "TIME-OBS", "00:00:12");
        ImageProcessingSettings asServed = new ImageProcessingSettings(() -> {});
        asServed.setSubtractBackground(false);
        Layer c2 = new Layer(new FitsExport.Layer("c2", "LASCO C2"), asServed.fitsParameters(), Mask.NONE, List.of(new Frame(times.getFirst(), lasco)));
        m = export("lasco", new SkyArray.Request(Grid.of(-8, 8, -8, 8, 80), List.of(c2), 0, times.subList(0, 1), false, true, false, List.of()), null);
        float[][] c2v = cube("lasco", "frame-0001.fits")[0];
        expect("LASCO as served: bias off, then per second: " + c2v[40][65], c2v[40][65] == 8 && m.getJSONArray("frames").getJSONObject(0).getJSONArray("layers").getJSONObject(0).getString("unit").equals("DN/s"));
        expect("LASCO: nothing inside the occulter Studio masks", Float.isNaN(c2v[40][40]));

        // Backgrounds: one taken off a layer comes off before the exposure time; one that cannot be is said to be still there.
        Shot shot = new Shot(128, 128, 95, 64.5, 64.5, 0, 0, 0, 0.99 * AU);
        float[][] stray = new float[128][128];
        for (float[] row : stray)
            Arrays.fill(row, 100);
        File raw = write("raw.fits", shot, counts, "BUNIT", "DN", "EXPTIME", 25.), ground = write("ground.fits", shot, stray, "BUNIT", "DN", "EXPTIME", 25.);
        ImageProcessingSettings own = new ImageProcessingSettings(() -> {});
        own.setSubtractBackground(true);
        own.setBackground(new LascoBackground.Choice(LascoBackground.Mode.LOCAL_FILE, ground.getPath(), ""));
        m = export("own", new SkyArray.Request(Grid.of(-8, 8, -8, 8, 80), List.of(new Layer(new FitsExport.Layer("raw", "Raw"), own.fitsParameters(), Mask.NONE, List.of(new Frame(times.getFirst(), raw)))), 0,
                times.subList(0, 1), false, true, false, List.of()), null);
        float cleared = cube("own", "frame-0001.fits")[0][40][65];
        expect("a background of your own comes off, then per second: " + cleared, cleared == (600 - 100) / 25f && m.getJSONArray("warnings").isEmpty());
        own.setBackground(new LascoBackground.Choice(LascoBackground.Mode.LOCAL_FILE, dir.resolve("nowhere.fits").toString(), ""));
        for (File f : List.of(raw, lasco)) {
            m = export("kept-" + f.getName(), new SkyArray.Request(Grid.of(-8, 8, -8, 8, 80), List.of(new Layer(new FitsExport.Layer("raw", "Raw"), own.fitsParameters(), Mask.NONE, List.of(new Frame(times.getFirst(), f)))), 0,
                    times.subList(0, 1), false, true, false, List.of()), null);
            expect(f.getName() + ": a background that could not come off is warned about: " + m.getJSONArray("warnings"), m.getJSONArray("warnings").toString().contains(f.getName() + ": still has its background"));
        }

        File broken = dir.resolve("broken.fits").toFile();
        Files.writeString(broken.toPath(), "not a FITS file");
        Layer gap = new Layer(new FitsExport.Layer("gap", "Gap"), DECODE, Mask.NONE, List.of(new Frame(times.getFirst(), broken)));
        m = export("gap", new SkyArray.Request(grid, List.of(gap, over), 1, times.subList(0, 1), false, true, false, List.of()), null);
        float[][][] g = cube("gap", "frame-0001.fits");
        expect("a frame that cannot be read is a NaN plane and a warning, and the rest is written", Float.isNaN(g[0][30][40]) && g[1][30][40] == 300 && m.getJSONArray("warnings").toString().contains("broken.fits"));
    }

    /** Real files on one grid each, for test_sky_array.py to compare with astropy's own reading of them. */
    private static void realFiles() throws Exception {
        String data = "extra/test/data/";
        Object[][] cases = {
                {"aia", "SDO/AIA 171", data + "sample.171.fits", 1.4, "DN/s"},
                {"punch", "PUNCH CAM", data + "PUNCH_L3_CAM_20260425001600_v0k.fits", 60., "2.009e+07 W/(m2 sr)"},
                {"cor2", "STEREO-A COR2", data + "20241224_194245_d4c2A.fts", 14., "DN/s"}};
        for (Object[] c : cases) {
            File f = new File((String) c[2]);
            double r = (Double) c[3];
            Layer l = layer((String) c[1], Mask.NONE, f);
            JSONObject m = export((String) c[0], new SkyArray.Request(Grid.of(-r, r, -r, r, 256), List.of(l), 0, List.of(l.frames().getFirst().milli()), false, true, false, List.of()),
                    new JSONObject().put("source", f.getAbsolutePath()).put("rsun_m", Sun.RadiusMeter));
            JSONObject e = m.getJSONArray("frames").getJSONObject(0).getJSONArray("layers").getJSONObject(0);
            expect(c[1] + ": " + e.getString("unit") + ", " + Math.round(100 * e.getDouble("covered")) + "% covered; " + e.getJSONArray("steps"),
                    e.getString("unit").equals(c[4]) && e.getDouble("covered") > 0.3);
            if (c[0].equals("punch")) { // the ring between Studio's 12 solar radius mask and where the mosaic starts, about 18, holds zeros
                float[][] v = cube("punch", "frame-0001.fits")[0];
                expect("PUNCH: 0 for no data is NaN, at 16 solar radii and not at 30", Float.isNaN(v[128][128 + 34]) && !Float.isNaN(v[128][128 + 64]));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        dir = Files.createTempDirectory("skyarray");
        // Building any FitsMetaData asks SPICE where Earth is, in a throwaway home (as PunchNameCheck).
        System.setProperty("user.home", dir.toString());
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.app.AppInit.loadSpice();
        deleteTree(OUT);
        try {
            geometryAndSampling();
            coarse();
            masks();
            field();
            files();
            trouble();
            realFiles();
        } finally {
            deleteTree(dir);
        }
        System.out.println(failures == 0 ? "sky array: all ok" : "sky array: " + failures + " failure(s)");
        if (failures > 0)
            System.exit(1);
    }
}
