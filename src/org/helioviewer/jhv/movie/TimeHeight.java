package org.helioviewer.jhv.movie;

import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.DisplaySettings;
import org.helioviewer.jhv.io.FitsExport;
import org.helioviewer.jhv.io.FitsHeaderContainer;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.MetaDataContainer;
import org.helioviewer.jhv.metadata.SkyGeometry;

/**
 * A time-height map: for each frame of a layer, the mean physical value of the pixels in a range of
 * position angle, binned by height. Physical values come from the FITS files themselves (the same
 * reader as Send to Python), so no colour table, filter, clipping or RHEF is in them, and each
 * pixel is placed on the sky by its own header (see {@link SkyGeometry} for the conventions). Every
 * pixel inside the wedge counts once, in the bin its centre falls in; NaN and infinite pixels are
 * left out and the count of those used is kept beside each mean.
 */
public final class TimeHeight {

    public enum Axis {
        RSUN("R_sun", "plane-of-sky height"),
        ELONGATION("deg", "elongation");

        public final String unit, label;

        Axis(String _unit, String _label) {
            unit = _unit;
            label = _label;
        }
    }

    /**
     * The wedge and the bins. The position-angle range runs counter-clockwise from {@code paFrom}
     * to {@code paTo}, in degrees; {@code paFrom > paTo} wraps through north. Heights from
     * {@code hMin} to {@code hMax} in {@code bins} equal bins, in the axis's unit.
     */
    public record Spec(double paFrom, double paTo, double hMin, double hMax, int bins, Axis axis) {
        public Spec {
            if (!(hMax > hMin) || bins < 1)
                throw new IllegalArgumentException("need hMax > hMin and at least one bin");
            paFrom = norm(paFrom);
            paTo = norm(paTo);
        }

        public boolean containsPa(double pa) {
            pa = norm(pa);
            return paFrom <= paTo ? pa >= paFrom && pa <= paTo : pa >= paFrom || pa <= paTo;
        }

        public double binWidth() {
            return (hMax - hMin) / bins;
        }

        public double binCentre(int i) {
            return hMin + (i + 0.5) * binWidth();
        }

        /** The bin of a height, or -1 outside the range (or NaN). */
        public int bin(double h) {
            if (!(h >= hMin && h < hMax))
                return -1;
            return Math.min(bins - 1, (int) ((h - hMin) / binWidth()));
        }

        private static double norm(double pa) {
            double p = pa % 360;
            return p < 0 ? p + 360 : p;
        }
    }

    /** One frame's column of the map: the mean per bin (NaN where no pixel counted) and the count. */
    public record Frame(long timeMs, String source, double[] mean, int[] count) {}

    /** The map. {@code unit} is the data's BUNIT, or "unknown"; {@code rsunKm} the first frame's solar radius in km. */
    public record Result(Spec spec, List<Frame> frames, String unit, double rsunKm, List<String> notes) {
        public double[] heights() {
            double[] h = new double[spec.bins()];
            for (int i = 0; i < h.length; i++)
                h[i] = spec.binCentre(i);
            return h;
        }
    }

    /**
     * A least-squares fit of height against time, h(t) = h0 + v (t - t0) + a (t - t0)^2 / 2, with
     * t0 the mean of the times: so v is the speed at t0, the middle of the points, for a quadratic.
     * Linear fits have a = 0 and sigmaA = NaN. Uncertainties are 1-sigma from the covariance
     * s^2 (X^T X)^-1, s^2 the residual variance; NaN with no degrees of freedom left. Units: the
     * height axis's unit, and seconds.
     */
    public record HeightFit(int order, int n, double t0, double h0, double v, double a,
                            double sigmaH0, double sigmaV, double sigmaA, double rms) {
        /** Speed in km/s, for heights in solar radii of {@code rsunKm} km. */
        public double velocityKms(double rsunKm) {
            return v * rsunKm;
        }

        public double sigmaVKms(double rsunKm) {
            return sigmaV * rsunKm;
        }

        /** Acceleration in m/s^2, for heights in solar radii of {@code rsunKm} km. */
        public double accelerationMs2(double rsunKm) {
            return a * rsunKm * 1000;
        }

        public double sigmaAMs2(double rsunKm) {
            return sigmaA * rsunKm * 1000;
        }

        public double at(double t) {
            double d = t - t0;
            return h0 + v * d + a * d * d / 2;
        }
    }

    private TimeHeight() {}

    /** Fit of order 1 (linear) or 2 (quadratic); null with too few points or all at one time. */
    @Nullable
    public static HeightFit fit(double[] t, double[] h, int order) {
        if (order != 1 && order != 2)
            throw new IllegalArgumentException("order 1 or 2");
        int n = t.length, m = order + 1;
        if (h.length != n || n < m)
            return null;
        double t0 = 0;
        for (double v : t)
            t0 += v / n;
        double[][] xtx = new double[m][m];
        double[] xty = new double[m];
        for (int i = 0; i < n; i++) {
            double[] row = basis(t[i] - t0, m);
            for (int j = 0; j < m; j++) {
                xty[j] += row[j] * h[i];
                for (int k = 0; k < m; k++)
                    xtx[j][k] += row[j] * row[k];
            }
        }
        double[][] inv = invert(xtx);
        if (inv == null)
            return null;
        double[] c = new double[m];
        for (int j = 0; j < m; j++)
            for (int k = 0; k < m; k++)
                c[j] += inv[j][k] * xty[k];
        double rss = 0;
        for (int i = 0; i < n; i++) {
            double[] row = basis(t[i] - t0, m);
            double pred = 0;
            for (int j = 0; j < m; j++)
                pred += row[j] * c[j];
            rss += (h[i] - pred) * (h[i] - pred);
        }
        double s2 = n > m ? rss / (n - m) : Double.NaN;
        double rms = Math.sqrt(rss / n);
        return new HeightFit(order, n, t0, c[0], c[1], m > 2 ? c[2] : 0,
                Math.sqrt(s2 * inv[0][0]), Math.sqrt(s2 * inv[1][1]), m > 2 ? Math.sqrt(s2 * inv[2][2]) : Double.NaN, rms);
    }

    private static double[] basis(double d, int m) {
        return m == 2 ? new double[]{1, d} : new double[]{1, d, d * d / 2};
    }

    /** Gauss-Jordan with partial pivoting; null when singular. */
    @Nullable
    static double[][] invert(double[][] a) {
        int m = a.length;
        double[][] w = new double[m][2 * m];
        double scale = 0;
        for (int i = 0; i < m; i++) {
            System.arraycopy(a[i], 0, w[i], 0, m);
            w[i][m + i] = 1;
            for (double v : a[i])
                scale = Math.max(scale, Math.abs(v));
        }
        for (int col = 0; col < m; col++) {
            int p = col;
            for (int r = col + 1; r < m; r++)
                if (Math.abs(w[r][col]) > Math.abs(w[p][col]))
                    p = r;
            if (!(Math.abs(w[p][col]) > 1e-12 * scale))
                return null;
            double[] tmp = w[p];
            w[p] = w[col];
            w[col] = tmp;
            double d = w[col][col];
            for (int k = 0; k < 2 * m; k++)
                w[col][k] /= d;
            for (int r = 0; r < m; r++) {
                if (r == col)
                    continue;
                double f = w[r][col];
                for (int k = 0; k < 2 * m; k++)
                    w[r][k] -= f * w[col][k];
            }
        }
        double[][] inv = new double[m][m];
        for (int i = 0; i < m; i++)
            System.arraycopy(w[i], m, inv[i], 0, m);
        return inv;
    }

    /** For each pixel, row-major ({@code row * width + col}), its bin, or -1 outside the wedge or range. */
    public static int[] binIndex(SkyGeometry g, Spec spec) {
        int w = g.width;
        int[] index = new int[w * g.height];
        IntStream.range(0, g.height).parallel().forEach(row -> {
            for (int col = 0; col < w; col++) {
                Vec2 hp = g.helioprojective(col, row);
                int b = -1;
                if (Double.isFinite(hp.x) && Double.isFinite(hp.y) && spec.containsPa(SkyGeometry.positionAngle(hp.x, hp.y))) {
                    double e = SkyGeometry.elongation(hp.x, hp.y);
                    b = spec.bin(spec.axis() == Axis.RSUN ? g.heightRsun(e) : Math.toDegrees(e));
                }
                index[row * w + col] = b;
            }
        });
        return index;
    }

    /** One frame's column: means and counts per bin from {@code data[row][col]} and a {@link #binIndex}. */
    public static Frame sampleFrame(double[][] data, int[] index, int bins, long timeMs, String source) {
        double[] sum = new double[bins];
        int[] count = new int[bins];
        int w = data.length == 0 ? 0 : data[0].length;
        for (int row = 0; row < data.length; row++) {
            double[] line = data[row];
            for (int col = 0; col < w; col++) {
                int b = index[row * w + col];
                double v = line[col];
                if (b >= 0 && Double.isFinite(v)) {
                    sum[b] += v;
                    count[b]++;
                }
            }
        }
        double[] mean = new double[bins];
        for (int b = 0; b < bins; b++)
            mean[b] = count[b] > 0 ? sum[b] / count[b] : Double.NaN;
        return new Frame(timeMs, source, mean, count);
    }

    /**
     * The observation time in ms (UTC), read as the viewer reads it ({@link FitsMetaData#observationTime}):
     * DATE-AVG first, then DATE_AVG, DATE_OBS and DATE-OBS; LASCO's slashed date with its TIME-OBS; a
     * date alone is midnight. Always the header's own time, whatever the display time mode.
     */
    public static long time(MetaDataContainer m) {
        return FitsMetaData.observationTime(m).milli;
    }

    /**
     * Whether the frame of file {@code f} is one the movie skips (HS-20). The movie keys its frames
     * by the viewer's frame time, which the display time mode (Sun, Earth) moves away from the
     * header's time by the light travel time, so the viewer's own metadata gives that time too. In
     * the Observer mode the two are the same.
     */
    public static boolean skipped(MetaDataContainer m, File f, long headerTime, Set<Long> skip) {
        if (skip.isEmpty())
            return false;
        if (skip.contains(headerTime))
            return true;
        if (DisplaySettings.getTimeMode() == DisplaySettings.TimeMode.Observer)
            return false;
        try {
            return skip.contains(new FitsMetaData(m, f.toURI()).getViewpoint().time.milli);
        } catch (RuntimeException e) { // a header the viewer cannot place has no other frame time to match
            return false;
        }
    }

    /** How many of the pixels counted ({@code index[i] >= 0}) are 0, to within {@link #zeroTolerance}. */
    public static long zeros(double[][] data, int[] index) {
        double tol = zeroTolerance(data);
        long n = 0;
        int w = data.length == 0 ? 0 : data[0].length;
        for (int row = 0; row < data.length; row++)
            for (int col = 0; col < w; col++)
                if (index[row * w + col] >= 0 && Math.abs(data[row][col]) <= tol)
                    n++;
        return n;
    }

    /**
     * What counts as 0 in a frame: a millionth of its largest finite |value|. A quantized float image
     * (PUNCH L3) decodes the 0 it was written with as a few 1e-25, not exactly 0, from the float
     * rounding of i * ZSCALE + ZZERO; its real values are 1e-15 and up.
     */
    public static double zeroTolerance(double[][] data) {
        double max = 0;
        for (double[] line : data)
            for (double v : line)
                if (Double.isFinite(v))
                    max = Math.max(max, Math.abs(v));
        return 1e-6 * max;
    }

    /**
     * Notes on what a map's or a light curve's values are made of, gathered frame by frame: zeros
     * among the pixels used (some products write 0 where they have no data), and raw counts (BUNIT
     * DN or counts, not per second) from frames of different exposure.
     */
    public static final class ValueNotes {
        private long used, zeros;
        private int exposures;
        private double expMin = Double.POSITIVE_INFINITY, expMax = Double.NEGATIVE_INFINITY;

        public void frame(MetaDataContainer m, long usedPixels, long zeroPixels) {
            used += usedPixels;
            zeros += zeroPixels;
            m.getDouble("EXPTIME").filter(e -> e > 0).ifPresent(e -> {
                exposures++;
                expMin = Math.min(expMin, e);
                expMax = Math.max(expMax, e);
            });
        }

        /** The notes, for values in {@code unit} (the first frame's BUNIT). */
        public List<String> notes(String unit) {
            List<String> out = new ArrayList<>();
            if (used > 0 && zeros >= 0.01 * used)
                out.add(String.format(java.util.Locale.ROOT, "%d of the %d pixels used (%.1f%%) are 0 (to a millionth of the frame's largest value), and are in the values;"
                        + " some products write 0 where they have no data (the PUNCH L3 sample does, inside its occulter and outside its field)",
                        zeros, used, 100. * zeros / used));
            if (exposures >= 2 && expMax > 1.01 * expMin && rawCounts(unit))
                out.add(String.format(java.util.Locale.ROOT, "EXPTIME differs between frames (%.4g to %.4g s) and BUNIT '%s' is not per second:"
                        + " the values are not normalised by exposure", expMin, expMax, unit));
            return out;
        }

        /** Whether a BUNIT is counts that are not per second. */
        public static boolean rawCounts(String unit) {
            String u = unit.toLowerCase(java.util.Locale.ROOT).replace(" ", "");
            boolean perSecond = u.contains("/s") || u.contains("s-1") || u.contains("s^-1") || u.contains("s**-1")
                    || u.matches(".*sec(ond)?(\\^|\\*\\*)?-1.*") || u.contains("persec");
            return !perSecond && u.matches(".*\\b(dn|counts?|ct)\\b.*");
        }
    }

    /**
     * The map of a set of FITS files, in time order. A file that cannot be read or placed on the sky
     * is left out and named in the notes; the frames that share a geometry share one bin index.
     */
    public static Result build(List<File> files, Spec spec, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        return build(files, spec, Set.of(), progress, cancelled, r -> {});
    }

    /**
     * As above, in one pass: a file whose time (epoch ms) is in {@code skip}, a frame skipped in the
     * movie (HS-20), is left out, and {@code partial} gets the map so far, in time order, after each
     * frame is added, so a window can draw it column by column as the files are read.
     */
    public static Result build(List<File> files, Spec spec, Set<Long> skip, IntConsumer progress, BooleanSupplier cancelled,
                               Consumer<Result> partial) throws IOException {
        List<Frame> frames = new ArrayList<>();
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        String unit = null;
        boolean unitsDiffer = false;
        String key = null;
        int[] index = null;
        double rsunKm = SkyGeometry.NOMINAL_RSUN_KM;
        ValueNotes values = new ValueNotes();
        int done = 0;
        for (File f : files) {
            if (cancelled.getAsBoolean())
                throw new IOException("cancelled");
            progress.accept(++done);
            try {
                FitsExport.Physical p = FitsExport.readPhysical(f);
                FitsHeaderContainer m = new FitsHeaderContainer(p.header());
                long t = time(m);
                if (skipped(m, f, t, skip)) {
                    skipped++;
                    continue;
                }
                String k = SkyGeometry.key(m);
                if (!k.equals(key)) {
                    SkyGeometry g = SkyGeometry.of(m);
                    if (p.data().length != g.height || p.data()[0].length != g.width)
                        throw new IllegalArgumentException("data " + p.data()[0].length + "x" + p.data().length
                                + " does not match NAXIS " + g.width + "x" + g.height);
                    index = binIndex(g, spec);
                    key = k;
                    if (frames.isEmpty()) {
                        rsunKm = g.rsunKm;
                        notes.add("solar radius from " + g.rsunSource + " (" + String.format(java.util.Locale.ROOT, "%.2f", g.rsunArcsec) + " arcsec), R = "
                                + g.rsunKm + " km");
                    }
                }
                String u = m.getString("BUNIT").orElse("unknown");
                if (unit == null)
                    unit = u;
                else if (!unit.equals(u))
                    unitsDiffer = true;
                Frame frame = sampleFrame(p.data(), index, spec.bins(), t, f.getName());
                frames.add(frame);
                values.frame(m, java.util.Arrays.stream(frame.count()).asLongStream().sum(), zeros(p.data(), index));
                for (String s : p.steps())
                    if (s.startsWith("subtracted") && !notes.contains("LASCO OFFSET subtracted"))
                        notes.add("LASCO OFFSET subtracted");
                List<Frame> sofar = new ArrayList<>(frames);
                sofar.sort(Comparator.comparingLong(Frame::timeMs));
                partial.accept(new Result(spec, List.copyOf(sofar), unit, rsunKm, List.copyOf(notes)));
            } catch (IOException | RuntimeException e) { // FitsException is a RuntimeException here
                notes.add(f.getName() + " left out: " + e.getMessage());
            }
        }
        if (skipped > 0)
            notes.add(skipped + " skipped frame(s) left out");
        if (frames.isEmpty())
            throw new IOException("no frame could be read: " + String.join("; ", notes));
        if (unitsDiffer)
            notes.add("BUNIT differs between frames; the unit shown is the first frame's");
        notes.addAll(values.notes(unit));
        frames.sort(Comparator.comparingLong(Frame::timeMs));
        return new Result(spec, frames, unit, rsunKm, notes);
    }

}
