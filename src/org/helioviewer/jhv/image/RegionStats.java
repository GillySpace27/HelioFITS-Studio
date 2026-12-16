package org.helioviewer.jhv.image;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

import javax.annotation.Nullable;

import org.helioviewer.jhv.io.FitsExport;
import org.helioviewer.jhv.io.FitsHeaderContainer;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.metadata.SkyGeometry;
import org.helioviewer.jhv.movie.TimeHeight;

import org.json.JSONObject;

/**
 * Statistics of the physical values in a region of the sky, per frame: a light curve. Values come
 * from the FITS files (the Send to Python reader), so no colour table, filter, clipping or RHEF is
 * in them. A region is given on the sky, not on the screen, and each frame's own header places
 * its pixels (see {@link SkyGeometry}): a pixel is in the region when its centre is. NaN and
 * infinite pixels are left out and counted apart.
 */
public final class RegionStats {

    /** A region of the sky. Angles in arcsec of helioprojective (Tx, Ty); heights in plane-of-sky solar radii. */
    public sealed interface Region {
        boolean contains(SkyGeometry g, Vec2 hp);

        JSONObject toJson();

        String describe();

        static Region fromJson(JSONObject j) {
            return switch (j.getString("shape")) {
                case "rectangle" -> new Rect(j.getDouble("tx_min"), j.getDouble("tx_max"), j.getDouble("ty_min"), j.getDouble("ty_max"));
                case "circle" -> new Circle(j.getDouble("tx"), j.getDouble("ty"), j.getDouble("radius"));
                case "sector" -> new Sector(j.getDouble("pa_from"), j.getDouble("pa_to"), j.getDouble("h_min"), j.getDouble("h_max"));
                default -> throw new IllegalArgumentException("shape is rectangle, circle or sector, not " + j.getString("shape"));
            };
        }
    }

    /** Tx from txMin to txMax and Ty from tyMin to tyMax, arcsec, ends included. */
    public record Rect(double txMin, double txMax, double tyMin, double tyMax) implements Region {
        public Rect {
            if (!(txMax > txMin) || !(tyMax > tyMin))
                throw new IllegalArgumentException("a rectangle needs tx_max > tx_min and ty_max > ty_min");
        }

        @Override
        public boolean contains(SkyGeometry g, Vec2 hp) {
            double tx = arcsec(hp.x), ty = arcsec(hp.y);
            return tx >= txMin && tx <= txMax && ty >= tyMin && ty <= tyMax;
        }

        @Override
        public JSONObject toJson() {
            return new JSONObject().put("shape", "rectangle").put("tx_min", txMin).put("tx_max", txMax).put("ty_min", tyMin).put("ty_max", tyMax);
        }

        @Override
        public String describe() {
            return String.format(java.util.Locale.ROOT, "rectangle Tx %.1f to %.1f arcsec, Ty %.1f to %.1f arcsec", txMin, txMax, tyMin, tyMax);
        }
    }

    /** Within {@code radius} arcsec (angular separation) of (tx, ty) arcsec, edge included. */
    public record Circle(double tx, double ty, double radius) implements Region {
        public Circle {
            if (!(radius > 0))
                throw new IllegalArgumentException("a circle needs a radius above 0");
        }

        @Override
        public boolean contains(SkyGeometry g, Vec2 hp) {
            double cx = Math.toRadians(tx / 3600), cy = Math.toRadians(ty / 3600);
            // Vincenty's formula, as astropy's angular_separation
            double dl = hp.x - cx;
            double num1 = Math.cos(hp.y) * Math.sin(dl);
            double num2 = Math.cos(cy) * Math.sin(hp.y) - Math.sin(cy) * Math.cos(hp.y) * Math.cos(dl);
            double den = Math.sin(cy) * Math.sin(hp.y) + Math.cos(cy) * Math.cos(hp.y) * Math.cos(dl);
            return arcsec(Math.atan2(Math.hypot(num1, num2), den)) <= radius;
        }

        @Override
        public JSONObject toJson() {
            return new JSONObject().put("shape", "circle").put("tx", tx).put("ty", ty).put("radius", radius);
        }

        @Override
        public String describe() {
            return String.format(java.util.Locale.ROOT, "circle of %.1f arcsec about Tx %.1f, Ty %.1f arcsec", radius, tx, ty);
        }
    }

    /** Position angle paFrom to paTo (degrees, as {@link TimeHeight.Spec}) and plane-of-sky height hMin to hMax R_sun. */
    public record Sector(double paFrom, double paTo, double hMin, double hMax) implements Region {
        public Sector {
            if (!(hMax > hMin))
                throw new IllegalArgumentException("a sector needs h_max > h_min");
        }

        @Override
        public boolean contains(SkyGeometry g, Vec2 hp) {
            TimeHeight.Spec spec = new TimeHeight.Spec(paFrom, paTo, hMin, hMax, 1, TimeHeight.Axis.RSUN);
            if (!spec.containsPa(SkyGeometry.positionAngle(hp.x, hp.y)))
                return false;
            double h = g.heightRsun(SkyGeometry.elongation(hp.x, hp.y));
            return h >= hMin && h <= hMax;
        }

        @Override
        public JSONObject toJson() {
            return new JSONObject().put("shape", "sector").put("pa_from", paFrom).put("pa_to", paTo).put("h_min", hMin).put("h_max", hMax);
        }

        @Override
        public String describe() {
            return String.format(java.util.Locale.ROOT, "sector at position angle %.1f to %.1f deg, %.2f to %.2f R_sun (plane of sky)", paFrom, paTo, hMin, hMax);
        }
    }

    /**
     * One frame's statistics over the valid (finite) pixels of the region: mean, median (the mean
     * of the two middle values when their number is even, as numpy), total, min, max, standard
     * deviation with ddof 0. {@code pixels} counts the region's pixels, NaN and infinite ones included. With no
     * valid pixel every statistic is NaN and {@code valid} is 0.
     */
    public record Statistics(double mean, double median, double total, double min, double max, double std, int valid, int pixels) {}

    public record Row(long timeMs, String source, Statistics stats) {}

    /** The light curve. {@code unit} is the data's BUNIT, or "unknown". */
    public record Series(Region region, List<Row> rows, String unit, List<String> notes) {}

    private RegionStats() {}

    private static double arcsec(double rad) {
        return Math.toDegrees(rad) * 3600;
    }

    /** For each pixel, row-major, whether its centre is in the region. */
    public static boolean[] mask(SkyGeometry g, Region region) {
        int w = g.width;
        boolean[] m = new boolean[w * g.height];
        IntStream.range(0, g.height).parallel().forEach(row -> {
            for (int col = 0; col < w; col++) {
                Vec2 hp = g.helioprojective(col, row);
                m[row * w + col] = Double.isFinite(hp.x) && Double.isFinite(hp.y) && region.contains(g, hp);
            }
        });
        return m;
    }

    /** Statistics of {@code data[row][col]} where {@code mask[row * width + col]}. */
    public static Statistics compute(double[][] data, boolean[] mask) {
        int w = data.length == 0 ? 0 : data[0].length;
        int pixels = 0, n = 0;
        double[] values = new double[16];
        for (int row = 0; row < data.length; row++)
            for (int col = 0; col < w; col++) {
                if (!mask[row * w + col])
                    continue;
                pixels++;
                double v = data[row][col];
                if (!Double.isFinite(v))
                    continue;
                if (n == values.length)
                    values = Arrays.copyOf(values, 2 * n);
                values[n++] = v;
            }
        if (n == 0)
            return new Statistics(Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0, pixels);
        Arrays.sort(values, 0, n);
        double total = 0;
        for (int i = 0; i < n; i++)
            total += values[i];
        double mean = total / n;
        double ss = 0;
        for (int i = 0; i < n; i++)
            ss += (values[i] - mean) * (values[i] - mean);
        double median = n % 2 == 1 ? values[n / 2] : (values[n / 2 - 1] + values[n / 2]) / 2;
        return new Statistics(mean, median, total, values[0], values[n - 1], Math.sqrt(ss / n), n, pixels);
    }

    /** How many pixels of the region are 0, to within {@link TimeHeight#zeroTolerance}. */
    static long zeros(double[][] data, boolean[] mask) {
        double tol = TimeHeight.zeroTolerance(data);
        long n = 0;
        int w = data.length == 0 ? 0 : data[0].length;
        for (int row = 0; row < data.length; row++)
            for (int col = 0; col < w; col++)
                if (mask[row * w + col] && Math.abs(data[row][col]) <= tol)
                    n++;
        return n;
    }

    /** The light curve of a set of FITS files, in time order; files that cannot be read are named in the notes. */
    public static Series lightCurve(List<File> files, Region region, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        return lightCurve(files, region, java.util.Set.of(), progress, cancelled);
    }

    /** As above, leaving out a file whose time (epoch ms) is in {@code skip}: a frame skipped in the movie (HS-20). */
    public static Series lightCurve(List<File> files, Region region, java.util.Set<Long> skip, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        List<Row> rows = new ArrayList<>();
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        String unit = null;
        boolean unitsDiffer = false;
        String key = null;
        boolean[] mask = null;
        TimeHeight.ValueNotes values = new TimeHeight.ValueNotes();
        int done = 0;
        for (File f : files) {
            if (cancelled.getAsBoolean())
                throw new IOException("cancelled");
            progress.accept(++done);
            try {
                FitsExport.Physical p = FitsExport.readPhysical(f);
                FitsHeaderContainer m = new FitsHeaderContainer(p.header());
                long t = TimeHeight.time(m);
                if (TimeHeight.skipped(m, f, t, skip)) {
                    skipped++;
                    continue;
                }
                String k = SkyGeometry.key(m);
                if (!k.equals(key)) {
                    SkyGeometry g = SkyGeometry.of(m);
                    if (p.data().length != g.height || p.data()[0].length != g.width)
                        throw new IllegalArgumentException("data does not match NAXIS");
                    mask = mask(g, region);
                    key = k;
                }
                String u = m.getString("BUNIT").orElse("unknown");
                if (unit == null)
                    unit = u;
                else if (!unit.equals(u))
                    unitsDiffer = true;
                Statistics s = compute(p.data(), mask);
                values.frame(m, s.valid(), zeros(p.data(), mask));
                if (s.pixels() == 0 && !notes.contains("the region holds no pixel of some frames"))
                    notes.add("the region holds no pixel of some frames");
                rows.add(new Row(t, f.getName(), s));
            } catch (IOException | RuntimeException e) { // FitsException is a RuntimeException here
                notes.add(f.getName() + " left out: " + e.getMessage());
            }
        }
        if (skipped > 0)
            notes.add(skipped + " skipped frame(s) left out");
        if (rows.isEmpty())
            throw new IOException("no frame could be read: " + String.join("; ", notes));
        if (unitsDiffer)
            notes.add("BUNIT differs between frames; the unit shown is the first frame's");
        notes.addAll(values.notes(unit));
        rows.sort(Comparator.comparingLong(Row::timeMs));
        return new Series(region, rows, unit, notes);
    }

    /** CSV: one row per frame, every statistic. */
    public static String csv(Series s) {
        StringBuilder sb = new StringBuilder();
        sb.append("# region statistics of physical values (").append(s.unit()).append("): ").append(s.region().describe())
                .append("; a pixel counts when its centre is in the region; NaN and infinite pixels left out; std with ddof 0\n");
        for (String n : s.notes())
            sb.append("# ").append(n).append('\n');
        sb.append("time_utc,mean,median,total,min,max,std,valid_pixels,region_pixels,source\n");
        for (Row r : s.rows()) {
            Statistics t = r.stats();
            sb.append(java.time.Instant.ofEpochMilli(r.timeMs())).append(',').append(num(t.mean())).append(',').append(num(t.median())).append(',')
                    .append(num(t.total())).append(',').append(num(t.min())).append(',').append(num(t.max())).append(',').append(num(t.std())).append(',')
                    .append(t.valid()).append(',').append(t.pixels()).append(',').append(r.source()).append('\n');
        }
        return sb.toString();
    }

    private static String num(double v) {
        return Double.isNaN(v) ? "" : String.valueOf(v);
    }

    /** A statistic by name (mean, median, total, min, max, std, valid), for plots and the API. */
    public static double pick(Statistics s, String name) {
        return switch (name) {
            case "mean" -> s.mean();
            case "median" -> s.median();
            case "total" -> s.total();
            case "min" -> s.min();
            case "max" -> s.max();
            case "std" -> s.std();
            case "valid" -> s.valid();
            default -> throw new IllegalArgumentException("statistic is mean, median, total, min, max, std or valid, not " + name);
        };
    }

    public static final List<String> STATISTICS = List.of("mean", "median", "total", "min", "max", "std", "valid");

    @Nullable
    public static Region parseOrNull(@Nullable String json) {
        if (json == null || json.isBlank())
            return null;
        try {
            return Region.fromJson(new JSONObject(json));
        } catch (RuntimeException e) { // a stale or hand-edited setting falls back to the default region
            return null;
        }
    }
}
