package org.helioviewer.jhv.movie;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import nom.tam.fits.BasicHDU;
import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.image.compression.hdu.CompressedImageHDU;

import org.helioviewer.jhv.app.DisplaySettings;
import org.helioviewer.jhv.image.RegionStats;
import org.helioviewer.jhv.io.FitsHeaderContainer;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.SkyGeometry;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * HS-14 audit: the analysis tools against values computed without Studio's code, by a different
 * route than the first fixtures (extra/tools/make_hs14_audit_fixtures.py, hs14-audit-expected.json):
 *
 * <ul>
 * <li>Plane-of-sky distance in km on seven real headers (COR2, HI1, CCOR-2, PUNCH, WISPR, AIA, EUI),
 *     against the point where sunpy puts each pixel's line of sight through the plane of the sky:
 *     the km a speed is made of. Position angle and (Tx, Ty) too.</li>
 * <li>The observation time of each real header, and a LASCO-style date (slashes, TIME-OBS apart).</li>
 * <li>Statistics of the real AIA sample, decoded by astropy; a COR2 time-height column.</li>
 * <li>The physical reader behind Send to Python and these tools, on the two quantized float
 *     fixtures (PUNCH L3, CCOR-2): pixel values and null pixels as astropy decodes them.</li>
 * <li>Infinite pixels kept out of means; a note when many counted pixels are 0 (PUNCH L3 writes
 *     0 where it has no data) or when exposures differ and BUNIT is not per second.</li>
 * <li>A skipped movie frame (HS-20) left out while the time mode is Sun, where the movie's frame
 *     times are not the header's.</li>
 * <li>Speed and acceleration in km/s and m/s^2 against scipy's curve_fit.</li>
 * </ul>
 */
public class Hs14AuditCheck {

    private static final Path DATA = Path.of("extra/test/data");
    private static int failed;

    public static void main(String[] args) throws Exception {
        // DisplaySettings.setTimeMode writes a setting: never into the real home
        System.setProperty("user.home", Files.createTempDirectory("hfs-hs14-audit").toString());
        JSONObject doc = new JSONObject(Files.readString(DATA.resolve("hs14-audit-expected.json")));
        reader(doc.getJSONObject("reader"));
        geometry(doc.getJSONArray("geometry"));
        times(doc.getJSONArray("times"), doc.getJSONObject("synthetic"));
        kinematics(doc.getJSONObject("kinematics"));
        aia(doc.getJSONObject("aia"));
        cor2(doc.getJSONObject("cor2Map"));
        infinities(doc.getJSONObject("infRegion"), doc.getJSONObject("synthetic").getJSONObject("inf"));
        zerosAndExposure(doc.getJSONObject("synthetic").getJSONObject("exptime"), doc.getJSONObject("punchZeros"));
        timeMode();
        if (failed > 0) {
            System.out.println("Hs14AuditCheck: " + failed + " failed");
            System.exit(1);
        }
    }

    static Header header(File f) throws Exception {
        try (Fits fits = new Fits(f)) {
            for (BasicHDU<?> hdu : fits.read()) {
                if (hdu instanceof CompressedImageHDU c)
                    return c.getImageHeader();
                if (hdu instanceof ImageHDU i && i.getAxes() != null && i.getAxes().length >= 2)
                    return i.getHeader();
            }
        }
        throw new IllegalArgumentException("no image in " + f);
    }

    private static void reader(JSONObject e) throws Exception {
        File ccor = DATA.resolve("CCOR2_1A_20260902T211514_V00_NC.fits").toFile(), punch = DATA.resolve("PUNCH_L3_CAM_20260425001600_v0k.fits").toFile();
        int nan = 0;
        for (double[] row : org.helioviewer.jhv.io.FitsExport.readPhysical(ccor).data())
            for (double v : row)
                if (Double.isNaN(v))
                    nan++;
        check(nan == e.getInt("ccorNaN"), "CCOR-2 null pixels read as NaN: decoded " + nan + ", astropy " + e.getInt("ccorNaN"));
        double[][] d = org.helioviewer.jhv.io.FitsExport.readPhysical(punch).data();
        // and what Send to Python writes for the same file
        Path out = Files.createTempDirectory("hfs-hs14-export");
        org.helioviewer.jhv.io.FitsExport.export(List.of(punch), out, new JSONObject(), n -> {});
        double[][] x;
        try (Fits fits = new Fits(out.resolve(org.helioviewer.jhv.io.FitsExport.outputName(punch)).toFile())) {
            x = (double[][]) fits.readHDU().getKernel();
        }
        JSONArray px = e.getJSONArray("punch");
        for (int i = 0; i < px.length(); i++) {
            JSONObject p = px.getJSONObject(i);
            double want = p.getDouble("value"), got = d[p.getInt("y")][p.getInt("x")], sent = x[p.getInt("y")][p.getInt("x")];
            // float32 is what the file stores: 2e-7 relative; a value written as 0 decodes to within 1e-24 of it
            double tol = want == 0 ? 1e-24 : 2e-7 * Math.abs(want);
            check(Math.abs(got - want) <= tol && Math.abs(sent - want) <= tol, "PUNCH L3 pixel (" + p.getInt("x") + ", " + p.getInt("y")
                    + "): read " + got + ", sent to Python " + sent + ", astropy " + want);
        }
    }

    private static void geometry(JSONArray files) throws Exception {
        for (int i = 0; i < files.length(); i++) {
            JSONObject e = files.getJSONObject(i);
            String name = e.getString("file");
            SkyGeometry g = SkyGeometry.of(new FitsHeaderContainer(header(DATA.resolve(name).toFile())));
            double dsunKm = e.getDouble("dsunM") / 1000;
            double apparentR = dsunKm * Math.sin(Math.toRadians(g.rsunArcsec / 3600)); // the radius the heights are in
            double worstPos = 0, worstPa = 0, worstFormula = 0, worstKm = 0;
            JSONArray px = e.getJSONArray("pixels");
            for (int k = 0; k < px.length(); k++) {
                JSONObject p = px.getJSONObject(k);
                Vec2 hp = g.helioprojective(p.getInt("col"), p.getInt("row"));
                worstPos = Math.max(worstPos, Math.hypot(Math.toDegrees(hp.x) * 3600 - p.getDouble("txArcsec"),
                        Math.toDegrees(hp.y) * 3600 - p.getDouble("tyArcsec")));
                double pa = SkyGeometry.positionAngle(hp.x, hp.y), d = Math.abs(pa - p.getDouble("paDeg")) % 360;
                worstPa = Math.max(worstPa, Math.min(d, 360 - d));
                double h = g.heightRsun(SkyGeometry.elongation(hp.x, hp.y)), km = p.getDouble("planeOfSkyKm");
                worstFormula = Math.max(worstFormula, Math.abs(h * apparentR / km - 1));
                worstKm = Math.max(worstKm, Math.abs(h * g.rsunKm / km - 1));
            }
            check(worstPos < 0.05, name + ": pixel to (Tx, Ty) within 0.05 arcsec of sunpy (worst " + fmt(worstPos) + " arcsec)");
            check(worstPa < 1e-4, name + ": position angle within 1e-4 deg of sunpy's Heliocentric angle (worst " + fmt(worstPa) + " deg)");
            check(worstFormula < 1e-6, name + ": height x D sin(apparent radius) is sunpy's ray through the plane of the sky (worst "
                    + fmt(worstFormula) + " relative)");
            // what a speed in km/s is made of: height x R, R = RSUN_REF or the IAU nominal radius
            check(worstKm < 2e-3, name + ": height x R (" + g.rsunKm + " km) within 0.2% of sunpy's km (worst " + fmt(worstKm)
                    + " relative; R from the apparent radius and DSUN_OBS would be " + fmt(apparentR) + " km)");
        }
    }

    private static void times(JSONArray real, JSONObject synthetic) throws Exception {
        for (int i = 0; i < real.length(); i++) {
            JSONObject e = real.getJSONObject(i);
            long got = TimeHeight.time(new FitsHeaderContainer(header(DATA.resolve(e.getString("file")).toFile())));
            check(got == e.getLong("unixMs"), e.getString("file") + ": time from " + e.getString("key") + ", decoded "
                    + java.time.Instant.ofEpochMilli(got) + ", expected " + java.time.Instant.ofEpochMilli(e.getLong("unixMs"))
                    + " (DATE-OBS - DATE-AVG = " + e.getDouble("dateObsMinusAvgS") + " s)");
        }
        JSONObject lasco = synthetic.getJSONObject("lascoDate");
        long want = lasco.getLong("unixMs");
        try {
            long got = TimeHeight.time(new FitsHeaderContainer(header(DATA.resolve(lasco.getString("file")).toFile())));
            check(got == want, "LASCO-style DATE-OBS '2026/01/02' with TIME-OBS: decoded " + java.time.Instant.ofEpochMilli(got)
                    + ", expected " + java.time.Instant.ofEpochMilli(want));
        } catch (RuntimeException ex) {
            check(false, "LASCO-style DATE-OBS '2026/01/02' with TIME-OBS: expected " + java.time.Instant.ofEpochMilli(want)
                    + ", got " + ex);
        }
    }

    private static void kinematics(JSONObject k) {
        JSONArray fits = k.getJSONArray("fits");
        for (int i = 0; i < fits.length(); i++) {
            JSONObject e = fits.getJSONObject(i);
            int order = e.getInt("order");
            double[] t = toArray(e.getJSONArray("t")), h = toArray(e.getJSONArray("h"));
            TimeHeight.HeightFit f = TimeHeight.fit(t, h, order);
            double r = e.getDouble("rsunKm");
            close(f.velocityKms(r), e.getDouble("vKms"), 1e-6, "order " + order + " speed km/s vs scipy curve_fit");
            close(f.sigmaVKms(r), e.getDouble("sigmaVKms"), 1e-5, "order " + order + " 1-sigma speed km/s vs scipy curve_fit");
            if (order == 2) {
                close(f.accelerationMs2(r), e.getDouble("aMs2"), 1e-5, "acceleration m/s^2 vs scipy curve_fit");
                close(f.sigmaAMs2(r), e.getDouble("sigmaAMs2"), 1e-5, "1-sigma acceleration m/s^2 vs scipy curve_fit");
            }
        }
    }

    private static void aia(JSONObject aia) throws Exception {
        File f = DATA.resolve(aia.getString("file")).toFile();
        JSONArray regions = aia.getJSONArray("regions");
        for (int i = 0; i < regions.length(); i++) {
            JSONObject e = regions.getJSONObject(i);
            RegionStats.Region region = RegionStats.Region.fromJson(e.getJSONObject("region"));
            RegionStats.Statistics s = RegionStats.lightCurve(List.of(f), region, n -> {}, () -> false).rows().getFirst().stats();
            int dp = Math.abs(s.pixels() - e.getInt("pixels"));
            check(dp <= 2, "AIA " + region.describe() + ": pixels decoded/expected " + s.pixels() + "/" + e.getInt("pixels"));
            double tol = dp == 0 ? 1e-9 : 1e-4;
            close(s.mean(), e.getDouble("mean"), tol, "AIA " + e.getJSONObject("region").getString("shape") + " mean");
            close(s.median(), e.getDouble("median"), tol, "AIA " + e.getJSONObject("region").getString("shape") + " median");
            close(s.std(), e.getDouble("std"), tol, "AIA " + e.getJSONObject("region").getString("shape") + " std");
            close(s.min(), e.getDouble("min"), 0, "AIA " + e.getJSONObject("region").getString("shape") + " min");
            close(s.max(), e.getDouble("max"), 0, "AIA " + e.getJSONObject("region").getString("shape") + " max");
        }
    }

    private static void cor2(JSONObject c) throws Exception {
        JSONObject s = c.getJSONObject("spec");
        TimeHeight.Spec spec = new TimeHeight.Spec(s.getDouble("paFrom"), s.getDouble("paTo"), s.getDouble("hMin"), s.getDouble("hMax"),
                s.getInt("bins"), TimeHeight.Axis.valueOf(s.getString("axis")));
        TimeHeight.Frame f = TimeHeight.build(List.of(DATA.resolve(c.getString("file")).toFile()), spec, n -> {}, () -> false).frames().getFirst();
        JSONArray mean = c.getJSONArray("mean"), count = c.getJSONArray("count");
        int worstCount = 0;
        double worstMean = 0;
        for (int b = 0; b < spec.bins(); b++) {
            worstCount = Math.max(worstCount, Math.abs(f.count()[b] - count.getInt(b)));
            worstMean = Math.max(worstMean, Math.abs(f.mean()[b] / mean.getDouble(b) - 1));
        }
        check(worstCount <= 2, "COR2 time-height column: pixels per bin within 2 of numpy (worst " + worstCount + " of about "
                + count.getInt(0) + " to " + count.getInt(spec.bins() - 1) + ")");
        check(worstMean < 1e-3, "COR2 time-height column: mean per bin within 0.1% of numpy (worst " + fmt(worstMean) + ")");
    }

    private static void infinities(JSONObject e, JSONObject inf) throws Exception {
        File f = DATA.resolve(inf.getString("file")).toFile();
        RegionStats.Statistics s = RegionStats.lightCurve(List.of(f), RegionStats.Region.fromJson(e.getJSONObject("region")), n -> {}, () -> false)
                .rows().getFirst().stats();
        check(s.pixels() == e.getInt("pixels") && s.valid() == e.getInt("valid"), "a region with " + e.getInt("infInRegion")
                + " infinite pixels: pixels/valid decoded " + s.pixels() + "/" + s.valid() + ", expected " + e.getInt("pixels") + "/" + e.getInt("valid"));
        close(s.mean(), e.getDouble("mean"), 1e-9, "and the mean of its finite pixels");
        close(s.std(), e.getDouble("std"), 1e-9, "and their std");
        close(s.max(), e.getDouble("max"), 0, "and their max");
        TimeHeight.Spec spec = new TimeHeight.Spec(0, 359.999, 1, 4, 12, TimeHeight.Axis.RSUN);
        TimeHeight.Frame fr = TimeHeight.build(List.of(f), spec, n -> {}, () -> false).frames().getFirst();
        boolean finite = true;
        for (int b = 0; b < spec.bins(); b++)
            finite &= fr.count()[b] == 0 || Double.isFinite(fr.mean()[b]);
        check(finite, "a time-height map of a frame with infinite pixels has a finite mean in every bin with pixels: "
                + java.util.Arrays.toString(fr.mean()));
    }

    private static void zerosAndExposure(JSONObject ex, JSONObject punch) throws Exception {
        List<File> files = ex.getJSONArray("files").toList().stream().map(o -> DATA.resolve((String) o).toFile()).toList();
        RegionStats.Series s = RegionStats.lightCurve(files, new RegionStats.Rect(-1e5, 1e5, -1e5, 1e5), n -> {}, () -> false);
        check(s.notes().stream().anyMatch(n -> n.contains("EXPTIME")), "DN frames of 2 s and 4 s: a note that the values are not per second: " + s.notes());
        check(s.notes().stream().anyMatch(n -> n.contains("are 0 (to a millionth")), "a frame with " + ex.getInt("zerosInFrame1")
                + " pixels written as 0: a note says so: " + s.notes());
        TimeHeight.Result r = TimeHeight.build(files, new TimeHeight.Spec(0, 359.999, 0.1, 6, 10, TimeHeight.Axis.RSUN), n -> {}, () -> false);
        check(r.notes().stream().anyMatch(n -> n.contains("EXPTIME")) && r.notes().stream().anyMatch(n -> n.contains("are 0 (to a millionth")),
                "and the time-height map has both notes: " + r.notes());

        // PUNCH L3 CAM: at the window's default 2 to 15 R_sun every pixel is 0 (sunpy: fraction " + ...)
        TimeHeight.Result p = TimeHeight.build(List.of(DATA.resolve(punch.getString("file")).toFile()),
                new TimeHeight.Spec(0, 359.999, 2, 15, 13, TimeHeight.Axis.RSUN), n -> {}, () -> false);
        check(p.notes().stream().anyMatch(n -> n.contains("are 0 (to a millionth")), "PUNCH L3 at 2 to 15 R_sun (fraction of exact zeros there by numpy: "
                + punch.getDouble("zeroFraction2to15") + "): a note says the zeros are in the means: " + p.notes());
        TimeHeight.Result clean = TimeHeight.build(List.of(DATA.resolve("timeheight-frame-0.fits").toFile()),
                new TimeHeight.Spec(60, 120, 1, 4, 12, TimeHeight.Axis.RSUN), n -> {}, () -> false);
        check(clean.notes().stream().noneMatch(n -> n.contains("are 0 (to a millionth") || n.contains("EXPTIME")),
                "a frame with no zeros and no EXPTIME gets neither note: " + clean.notes());
    }

    private static void timeMode() throws Exception {
        // the viewer's metadata reader needs SPICE (Earth's position) and a settings folder, as in CometMarksCheck
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createPersistentDirs();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.io.Directories.SETTINGS.getFile().mkdirs();
        try {
            org.helioviewer.jhv.app.AppInit.loadSpice();
        } catch (UnsatisfiedLinkError | ExceptionInInitializerError | NoClassDefFoundError e) {
            // one part only, so lowercase: the rest of the check has run (CLAUDE.md, CI timing convention)
            System.out.println("  skip time modes: SPICE natives are not available on this platform (" + e + ")");
            return;
        }
        TimeHeight.Spec spec = new TimeHeight.Spec(60, 120, 1, 4, 12, TimeHeight.Axis.RSUN);
        File other = DATA.resolve("timeheight-frame-1.fits").toFile();
        DisplaySettings.TimeMode before = DisplaySettings.getTimeMode();
        try {
            // a synthetic frame with no observer cards (at Earth) and COR2 on STEREO-A (DSUN_OBS 0.967 AU)
            for (String name : new String[]{"timeheight-frame-0.fits", "20241224_194245_d4c2A.fts"})
                for (DisplaySettings.TimeMode mode : DisplaySettings.TimeMode.values()) {
                    File f = DATA.resolve(name).toFile();
                    List<File> files = List.of(f, other);
                    DisplaySettings.setTimeMode(mode);
                    // the time the movie keys this frame by, and so the time a skip names: the viewer's own metadata
                    long viewTime = new FitsMetaData(new FitsHeaderContainer(header(f)), f.toURI()).getViewpoint().time.milli;
                    TimeHeight.Result r = TimeHeight.build(files, spec, Set.of(viewTime), n -> {}, () -> false, x -> {});
                    String what = name + ", time mode " + mode;
                    check(r.frames().size() == 1 && r.frames().getFirst().source().equals(other.getName()),
                            what + ": the skipped frame (movie time " + java.time.Instant.ofEpochMilli(viewTime) + ", header time "
                                    + java.time.Instant.ofEpochMilli(TimeHeight.time(new FitsHeaderContainer(header(f)))) + ") is left out of the map ("
                                    + r.frames().stream().map(TimeHeight.Frame::source).toList() + ")");
                    RegionStats.Series s = RegionStats.lightCurve(files, new RegionStats.Rect(-1e5, 1e5, -1e5, 1e5), Set.of(viewTime), n -> {}, () -> false);
                    check(s.rows().size() == 1, what + ": and out of the light curve (" + s.rows().size() + " rows)");
                    boolean headerTimes = true;
                    for (TimeHeight.Frame fr : r.frames())
                        headerTimes &= fr.timeMs() == TimeHeight.time(new FitsHeaderContainer(header(DATA.resolve(fr.source()).toFile())));
                    check(headerTimes, what + ": the map's times stay the header's observation times");
                }
        } finally {
            DisplaySettings.setTimeMode(before);
        }
    }

    private static double[] toArray(JSONArray a) {
        double[] out = new double[a.length()];
        for (int i = 0; i < out.length; i++)
            out[i] = a.getDouble(i);
        return out;
    }

    private static void close(double got, double want, double rel, String what) {
        boolean ok = Double.isFinite(got) && Math.abs(got - want) <= rel * Math.max(1e-300, Math.abs(want));
        check(ok, what + ": decoded " + got + ", expected " + want + " (tolerance " + rel + " relative)");
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3g", v);
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failed++;
    }
}
