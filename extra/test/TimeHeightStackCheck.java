package org.helioviewer.jhv.movie;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;

import org.helioviewer.jhv.io.FitsHeaderContainer;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.metadata.SkyGeometry;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * HS-14: the time-height sampler against values computed with astropy, independently of Studio's
 * code, by extra/tools/make_timeheight_fixtures.py (timeheight-expected.json).
 *
 * <ul>
 * <li>Geometry on a real header (COR2, TAN with a rotated PC matrix and CRVAL off centre):
 *     helioprojective position, position angle, elongation and plane-of-sky height of ten pixels.</li>
 * <li>The map of three synthetic frames (one stored as scaled int16 with BLANK, NaN pixels in all):
 *     time order, per-bin pixel counts and means.</li>
 * <li>A position-angle range that wraps through north; a file that is not FITS left out with a note.</li>
 * </ul>
 */
public class TimeHeightStackCheck {

    private static final Path DATA = Path.of("extra/test/data");
    private static int failed;

    public static void main(String[] args) throws Exception {
        JSONObject doc = new JSONObject(Files.readString(DATA.resolve("timeheight-expected.json")));
        geometry(doc.getJSONObject("cor2"));
        stack(doc);
        wrap();
        if (failed > 0) {
            System.out.println("TimeHeightStackCheck: " + failed + " failed");
            System.exit(1);
        }
    }

    private static void geometry(JSONObject cor2) throws Exception {
        Header header;
        try (Fits f = new Fits(DATA.resolve(cor2.getString("file")).toFile())) {
            header = f.readHDU().getHeader();
        }
        SkyGeometry g = SkyGeometry.of(new FitsHeaderContainer(header));
        check(g.rsunSource.equals("RSUN"), "COR2 solar radius from RSUN (got " + g.rsunSource + ")");
        JSONArray px = cor2.getJSONArray("pixels");
        double worstPos = 0, worstPa = 0, worstElong = 0, worstH = 0;
        for (int i = 0; i < px.length(); i++) {
            JSONObject p = px.getJSONObject(i);
            Vec2 hp = g.helioprojective(p.getInt("col"), p.getInt("row"));
            double tx = Math.toDegrees(hp.x) * 3600, ty = Math.toDegrees(hp.y) * 3600;
            worstPos = Math.max(worstPos, Math.hypot(tx - p.getDouble("txArcsec"), ty - p.getDouble("tyArcsec")));
            worstPa = Math.max(worstPa, angleDiff(SkyGeometry.positionAngle(hp.x, hp.y), p.getDouble("paDeg")));
            double e = SkyGeometry.elongation(hp.x, hp.y);
            worstElong = Math.max(worstElong, Math.abs(Math.toDegrees(e) - p.getDouble("elongDeg")));
            worstH = Math.max(worstH, Math.abs(g.heightRsun(e) / p.getDouble("heightRsun") - 1));
        }
        check(worstPos < 1e-3, "COR2 pixel to (Tx, Ty) within 0.001 arcsec of astropy (worst " + worstPos + " arcsec)");
        check(worstPa < 1e-3, "COR2 position angle within 0.001 deg of astropy (worst " + worstPa + " deg)");
        check(worstElong < 1e-6, "COR2 elongation within 1e-6 deg of astropy (worst " + worstElong + " deg)");
        check(worstH < 1e-6, "COR2 plane-of-sky height within 1e-6 relative (worst " + worstH + ")");
    }

    private static void stack(JSONObject doc) throws Exception {
        JSONObject s = doc.getJSONObject("spec");
        TimeHeight.Spec spec = new TimeHeight.Spec(s.getDouble("paFrom"), s.getDouble("paTo"), s.getDouble("hMin"), s.getDouble("hMax"),
                s.getInt("bins"), TimeHeight.Axis.valueOf(s.getString("axis")));
        JSONArray frames = doc.getJSONArray("frames");
        List<File> files = new ArrayList<>();
        for (int i : new int[]{2, 0, 1}) // out of order, to prove the sort
            files.add(DATA.resolve(frames.getJSONObject(i).getString("file")).toFile());
        files.add(DATA.resolve("README.md").toFile());
        TimeHeight.Result r = TimeHeight.build(files, spec, n -> {}, () -> false);
        check(r.frames().size() == 3, "three frames read (got " + r.frames().size() + ")");
        check(r.unit().equals("MSB"), "unit from BUNIT (got " + r.unit() + ")");
        check(r.notes().stream().anyMatch(n -> n.startsWith("README.md left out")), "a file that is not FITS is left out with a note: " + r.notes());
        for (int i = 0; i < Math.min(3, r.frames().size()); i++) {
            JSONObject e = frames.getJSONObject(i);
            TimeHeight.Frame f = r.frames().get(i);
            check(f.source().equals(e.getString("file")), "frame " + i + " in time order is " + e.getString("file") + " (got " + f.source() + ")");
            long t = java.time.LocalDateTime.parse(e.getString("time")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
            check(f.timeMs() == t, "frame " + i + " time " + e.getString("time"));
            JSONArray mean = e.getJSONArray("mean"), count = e.getJSONArray("count");
            StringBuilder counts = new StringBuilder(), means = new StringBuilder();
            boolean countsOk = true, meansOk = true;
            for (int b = 0; b < spec.bins(); b++) {
                countsOk &= f.count()[b] == count.getInt(b);
                counts.append(f.count()[b]).append('/').append(count.getInt(b)).append(' ');
                double want = mean.isNull(b) ? Double.NaN : mean.getDouble(b);
                boolean ok = Double.isNaN(want) ? Double.isNaN(f.mean()[b]) : Math.abs(f.mean()[b] - want) <= 1e-9 * Math.max(1, Math.abs(want));
                meansOk &= ok;
                means.append(String.format(java.util.Locale.ROOT, "%.6g/%.6g ", f.mean()[b], want));
            }
            check(countsOk, "frame " + i + " pixels per bin, decoded/expected: " + counts.toString().trim());
            check(meansOk, "frame " + i + " mean per bin, decoded/expected: " + means.toString().trim());
        }

        // HS-20: a frame skipped in the movie stays out of the map. One pass: after each file the map so far, in time order.
        long middle = r.frames().get(1).timeMs();
        List<TimeHeight.Result> partials = new ArrayList<>();
        TimeHeight.Result s2 = TimeHeight.build(files, spec, java.util.Set.of(middle), n -> {}, () -> false, partials::add);
        check(s2.frames().size() == 2 && s2.frames().stream().noneMatch(f -> f.timeMs() == middle),
                "a skipped frame is left out (frames " + s2.frames().stream().map(TimeHeight.Frame::source).toList() + ")");
        check(s2.notes().contains("1 skipped frame(s) left out"), "and named in the notes: " + s2.notes());
        check(partials.size() == 2 && partials.get(0).frames().size() == 1 && partials.get(1).frames().size() == 2,
                "a partial map after each frame read, growing by one (sizes " + partials.stream().map(p -> p.frames().size()).toList() + ")");
        check(partials.getLast().frames().equals(s2.frames()), "the last partial map is the final one");
    }

    private static void wrap() {
        TimeHeight.Spec spec = new TimeHeight.Spec(300, 30, 1, 2, 1, TimeHeight.Axis.RSUN);
        check(spec.containsPa(350) && spec.containsPa(10) && spec.containsPa(-10), "a range from 300 to 30 deg contains 350, 10 and -10");
        check(!spec.containsPa(100) && !spec.containsPa(299), "and not 100 or 299");
        check(spec.bin(Double.NaN) == -1 && spec.bin(2) == -1 && spec.bin(1) == 0, "bins are [hMin, hMax), NaN in none");
    }

    private static double angleDiff(double a, double b) {
        double d = Math.abs(a - b) % 360;
        return Math.min(d, 360 - d);
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failed++;
    }
}
