package org.helioviewer.jhv.movie;

import java.io.File;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleUnaryOperator;

import javax.annotation.Nullable;

import org.helioviewer.jhv.display.CmeFronts;
import org.helioviewer.jhv.io.FitsExport;
import org.helioviewer.jhv.io.FitsHeaderContainer;
import org.helioviewer.jhv.io.NetFileCache;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.metadata.SkyGeometry;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Finds a CME's front in each coronagraph frame, starting from a guess of its height against time.
 *
 * <p>Values are the FITS files' own (as {@link TimeHeight}): no filter, colour table or clipping.
 * Each frame becomes a polar map of the mean value per sector and height. At each height, the frames
 * taken before the guess says the front gets there give a normal value and its scatter. The front
 * is the outer end of the highest solid stretch, near the guess, that is brighter than normal by
 * {@code sigma} times the scatter. A second pass repeats this round the first pass's own path. A
 * frame where nothing stands out, or where the front has reached the edge of the field, gives no
 * point: none is ever filled in from the guess. The track ends where it stops advancing.
 *
 * <p>Heights are plane-of-sky (projected), not 3-D distances from the Sun.
 */
public final class FrontMeasure {

    /** One frame of a layer; milli is the time the viewer shows it at. */
    public record Input(File file, long milli) {}

    public record Point(long milli, double rsun, String source) {}

    /** @param points what was measured, one per frame at most
     *  @param path the smoothed track through them, for a circle or a view to follow
     *  @param fit height (solar radii) against time (s after the first point): a line, or null */
    public record Result(List<Point> points, List<CmeFronts.Height> path, @Nullable TimeHeight.HeightFit fit, double rsunKm, List<String> notes) {

        /** As a ring and a timeline curve: the path to follow, and the measurements as its dots. */
        public CmeFronts.Front front(String name, double paDeg) {
            return new CmeFronts.Front(name, paDeg, path, points.stream().map(p -> new CmeFronts.Height(p.milli, p.rsun)).toList());
        }

        public String summary() {
            return fit == null ? "The front could not be measured: " + String.join("; ", notes)
                    : String.format(Locale.ROOT, "Measured in %d frames, %.1f to %.1f solar radii: %.0f km/s on average", points.size(),
                    points.getFirst().rsun, points.getLast().rsun, fit.velocityKms(rsunKm));
        }

        /** speed_error_km_s is the line fit's 1-sigma scatter alone, not the choice of sigma or the projection. */
        public JSONObject toJson() {
            JSONArray ja = new JSONArray();
            for (Point p : points)
                ja.put(new JSONObject().put("time", TimeUtils.format(p.milli)).put("rsun", p.rsun).put("layer", p.source));
            JSONObject jo = new JSONObject().put("measured", fit != null).put("points", ja).put("notes", new JSONArray(notes));
            if (fit != null)
                jo.put("speed_km_s", fit.velocityKms(rsunKm)).put("speed_error_km_s", fit.sigmaVKms(rsunKm));
            return jo;
        }
    }

    public static final double HALF_WIDTH = 7, SIGMA = 3; // degrees of position angle each side; times the scatter

    private static final int SECTORS = 180, BINS = 220; // 2 degrees; heights evenly spaced in log(height)
    private static final double MIN_FIELD = 2.5; // a layer that ends below this is a disk imager, not a coronagraph
    private static final int SMOOTH = 5, RUN = 9; // bins: the running mean along height, and the shortest solid stretch
    private static final int QUIET_MIN = 4, QUIET_MAX = 30; // undisturbed frames a height needs, and the most it uses
    private static final long EARLY = 90 * 60_000L; // how far ahead of the guess a front is looked for
    private static final long STALL = 90 * 60_000L;
    private static final int MIN_POINTS = 8; // real frames in shuffled order gave tracks of 5 to 7 in 4 tries of 72 (LASCO, 2025-09-21)

    private FrontMeasure() {}

    /** The polar maps of one layer's frames, in time order: v[frame][sector * BINS + bin], NaN where there is no pixel. */
    record Maps(String name, double field, long[] milli, float[][] v) {
        double height(double bin) {
            return Math.exp((bin + 0.5) * Math.log(field) / BINS);
        }
    }

    /** A layer as read, for as long as there is memory to spare: reading takes minutes, and another CME, angle or sigma needs the same maps. */
    private record Kept(@Nullable Maps maps, double rsunKm, List<String> notes) {}

    private static final Map<List<Input>, SoftReference<Kept>> KEPT = new ConcurrentHashMap<>();

    /** Which cell of the polar map each pixel of a frame of this geometry goes to. */
    private record Table(Object key, int[] index) {}

    /** Null when the layer is not a coronagraph (its field ends below MIN_FIELD). Files that cannot be read are named in notes. */
    @Nullable
    static Maps read(String name, List<Input> frames, List<String> notes, double[] rsunKm, BooleanSupplier cancelled) throws IOException {
        List<Input> in = frames.stream().sorted(Comparator.comparingLong(Input::milli)).toList();
        if (in.isEmpty())
            return null;
        AtomicReference<Table> latest = new AtomicReference<>(); // the frames of a LASCO layer mostly share one geometry
        double field;
        try {
            SkyGeometry g = SkyGeometry.of(new FitsHeaderContainer(FitsExport.readPhysical(in.getFirst().file).header()));
            field = field(g);
            rsunKm[0] = g.rsunKm;
        } catch (IOException | RuntimeException e) { // FitsException is a RuntimeException here
            notes.add(name + " left out: " + e.getMessage());
            return null;
        }
        if (field < MIN_FIELD)
            return null;
        float[][] v = new float[in.size()][];
        // A few frames at once: a PUNCH mosaic is over 100 MB as doubles, so one per 2 GB of heap and half the processors at most
        ExecutorService pool = Executors.newFixedThreadPool((int) Math.clamp(Math.min(Runtime.getRuntime().maxMemory() >> 31, Runtime.getRuntime().availableProcessors() / 2), 1, 6));
        try {
            List<Future<float[]>> jobs = new ArrayList<>();
            for (Input i : in)
                jobs.add(pool.submit(() -> {
                    if (cancelled.getAsBoolean())
                        return null;
                    FitsExport.Physical p = FitsExport.readPhysical(i.file);
                    FitsHeaderContainer m = new FitsHeaderContainer(p.header());
                    Table table = latest.get();
                    if (table == null || !table.key.equals(SkyGeometry.key(m))) // made side by side: every PUNCH mosaic has its own
                        latest.set(table = new Table(SkyGeometry.key(m), index(SkyGeometry.of(m), field)));
                    return polar(p.data(), table.index);
                }));
            for (int i = 0; i < v.length; i++) {
                try {
                    v[i] = jobs.get(i).get();
                } catch (ExecutionException e) {
                    notes.add(in.get(i).file.getName() + " left out: " + e.getCause().getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("cancelled", e);
                }
                if (cancelled.getAsBoolean())
                    throw new IOException("cancelled");
            }
        } finally {
            pool.shutdownNow();
        }
        List<Integer> good = new ArrayList<>();
        for (int i = 0; i < v.length; i++)
            if (v[i] != null)
                good.add(i);
        return new Maps(name, field, good.stream().mapToLong(i -> in.get(i).milli).toArray(), good.stream().map(i -> v[i]).toArray(float[][]::new));
    }

    /** The largest circle round the Sun that is wholly in the image, in solar radii. */
    private static double field(SkyGeometry g) {
        double r = Double.POSITIVE_INFINITY;
        for (int i = 0; i < g.width; i += 8)
            r = Math.min(r, Math.min(height(g, i, 0), height(g, i, g.height - 1)));
        for (int i = 0; i < g.height; i += 8)
            r = Math.min(r, Math.min(height(g, 0, i), height(g, g.width - 1, i)));
        return r;
    }

    private static double height(SkyGeometry g, int col, int row) {
        Vec2 hp = g.helioprojective(col, row);
        double h = g.heightRsun(SkyGeometry.elongation(hp.x, hp.y));
        return Double.isFinite(h) ? h : Double.POSITIVE_INFINITY; // an all-sky corner has no plane-of-sky height
    }

    private static int[] index(SkyGeometry g, double field) {
        int[] index = new int[g.width * g.height];
        double perLog = BINS / Math.log(field);
        for (int row = 0; row < g.height; row++)
            for (int col = 0; col < g.width; col++) {
                Vec2 hp = g.helioprojective(col, row);
                double h = g.heightRsun(SkyGeometry.elongation(hp.x, hp.y));
                int s = (int) (SkyGeometry.positionAngle(hp.x, hp.y) / 360 * SECTORS) % SECTORS;
                index[row * g.width + col] = h >= 1 && h < field ? s * BINS + Math.min(BINS - 1, (int) (Math.log(h) * perLog)) : -1;
            }
        return index;
    }

    private static float[] polar(double[][] data, int[] index) {
        double[] sum = new double[SECTORS * BINS];
        int[] n = new int[sum.length];
        double zero = TimeHeight.zeroTolerance(data); // some products write 0 where they have no data
        for (int row = 0, i = 0; row < data.length; row++)
            for (double d : data[row]) {
                int b = index[i++];
                if (b >= 0 && Double.isFinite(d) && Math.abs(d) > zero) {
                    sum[b] += d;
                    n[b]++;
                }
            }
        float[] out = new float[sum.length];
        for (int i = 0; i < out.length; i++)
            out[i] = n[i] == 0 ? Float.NaN : (float) (sum[i] / n[i]);
        return out;
    }

    /**
     * Takes out each frame's overall brightness (exposure, gain): its median ratio to the layer's
     * median map. Left alone where the ratios do not agree among themselves, as in a product with its
     * background taken off, whose values sit round 0.
     */
    static void level(Maps m) {
        int cells = SECTORS * BINS;
        double[] base = new double[cells], t = new double[m.v.length];
        for (int c = 0; c < cells; c++) {
            for (int f = 0; f < t.length; f++)
                t[f] = m.v[f][c];
            base[c] = median(t);
        }
        double[] ratio = new double[cells];
        for (float[] frame : m.v) {
            for (int c = 0; c < cells; c++)
                ratio[c] = base[c] > 0 ? frame[c] / base[c] : Double.NaN;
            double scale = median(ratio);
            for (int c = 0; c < cells; c++)
                ratio[c] = Math.abs(ratio[c] / scale - 1);
            if (scale > 0 && median(ratio) < 0.1)
                for (int c = 0; c < cells; c++)
                    frame[c] /= (float) scale;
        }
    }

    /** Where to look at a time: the guess, never below the limb, and as far each way as the pass allows. Null too long before it. */
    @Nullable
    private static double[] window(DoubleUnaryOperator guess, long milli, double slack) {
        if (guess.applyAsDouble(milli + EARLY) < 1)
            return null;
        double g = Math.max(1, guess.applyAsDouble(milli)), w = Math.max(2 * slack + 0.5, slack * g);
        return new double[]{g - w, g + w};
    }

    /** The front in each of a layer's frames, near the guess. */
    static List<Point> detect(Maps m, DoubleUnaryOperator guess, double paDeg, double halfWidthDeg, double sigma, double slack) {
        int frames = m.v.length;
        double[][] profile = new double[frames][BINS];
        List<Integer> wedge = new ArrayList<>();
        for (int s = 0; s < SECTORS; s++) {
            double off = Math.abs(((s + 0.5) * 360 / SECTORS - paDeg) % 360);
            if (Math.min(off, 360 - off) <= halfWidthDeg)
                wedge.add(s);
        }
        double[] t = new double[wedge.size()];
        for (int f = 0; f < frames; f++) {
            for (int b = 0; b < BINS; b++) {
                for (int s = 0; s < t.length; s++)
                    t[s] = m.v[f][wedge.get(s) * BINS + b];
                profile[f][b] = median(t);
            }
            profile[f] = smooth(profile[f]);
        }
        double[][] windows = new double[frames][];
        for (int f = 0; f < frames; f++)
            windows[f] = window(guess, m.milli[f], slack);

        double[] normal = new double[BINS], scatter = new double[BINS];
        for (int b = 0; b < BINS; b++) {
            double h = m.height(b);
            double[] quiet = new double[QUIET_MAX]; // the last frames before the front can be here
            Arrays.fill(quiet, Double.NaN);
            int n = 0;
            for (int f = 0; f < frames && (windows[f] == null || windows[f][1] < h); f++)
                if (Double.isFinite(profile[f][b]))
                    quiet[n++ % QUIET_MAX] = profile[f][b];
            normal[b] = n < QUIET_MIN ? Double.NaN : median(quiet);
            double ss = 0;
            for (double q : quiet)
                if (Double.isFinite(q))
                    ss += (q - normal[b]) * (q - normal[b]);
            scatter[b] = Math.sqrt(ss / (Math.min(n, QUIET_MAX) - 1));
        }
        double[] level = new double[BINS]; // the scatter's own median along height: a few frames give a rough one
        for (int b = 0; b < BINS; b++)
            level[b] = Math.max(scatter[b], median(Arrays.copyOfRange(scatter, Math.max(0, b - 10), Math.min(BINS, b + 11))));

        List<Point> out = new ArrayList<>();
        for (int f = 0; f < frames; f++) {
            if (windows[f] == null)
                continue;
            int top = -1;
            for (int b = 0, run = 0; b < BINS; b++) {
                double h = m.height(b);
                run = h >= windows[f][0] && h <= windows[f][1] && profile[f][b] - normal[b] > sigma * level[b] ? run + 1 : 0;
                if (run >= RUN)
                    top = b;
            }
            if (top < 0)
                continue;
            double r = m.height(top + 0.5);
            if (r > 0.95 * m.field)
                break; // it has reached the edge: from here on this layer only shows the front's wake
            if (r < 0.97 * windows[f][1]) // ran into the end of the window: not an edge that was seen
                out.add(new Point(m.milli[f], r, m.name));
        }
        return out;
    }

    /** Both passes over all the layers, which are levelled already. */
    static Result measure(List<Maps> layers, DoubleUnaryOperator guess, double paDeg, double halfWidthDeg, double sigma, double rsunKm, List<String> notes) {
        List<Point> points = pass(layers, guess, paDeg, halfWidthDeg, sigma, 0.5);
        List<CmeFronts.Height> path = path(points);
        if (path.size() >= 2) {
            CmeFronts.Front first = new CmeFronts.Front("", paDeg, path, List.of());
            List<Point> again = pass(layers, t -> first.height((long) t), paDeg, halfWidthDeg, sigma, 0.2);
            if (again.size() >= points.size() / 2) {
                points = again;
                path = path(points);
            }
        }
        if (points.size() < MIN_POINTS || path.size() < 2)
            return none(rsunKm, notes, "no front stood out from its surroundings in enough frames near the guess");
        long t0 = points.getFirst().milli;
        TimeHeight.HeightFit fit = TimeHeight.fit(points.stream().mapToDouble(p -> (p.milli - t0) / 1000.).toArray(),
                points.stream().mapToDouble(Point::rsun).toArray(), 1);
        if (fit == null || !(fit.v() > 3 * fit.sigmaV()))
            return none(rsunKm, notes, "what stood out near the guess did not clearly move outward");
        return new Result(points, path, fit, rsunKm, notes);
    }

    private static Result none(double rsunKm, List<String> notes, String why) {
        notes.add(why);
        return new Result(List.of(), List.of(), null, rsunKm, notes);
    }

    private static List<Point> pass(List<Maps> layers, DoubleUnaryOperator guess, double paDeg, double halfWidthDeg, double sigma, double slack) {
        List<Point> all = new ArrayList<>();
        for (Maps m : layers)
            all.addAll(untilStall(keepTrack(detect(m, guess, paDeg, halfWidthDeg, sigma, slack))));
        all.sort(Comparator.comparingLong(Point::milli));
        return keepTrack(all);
    }

    /**
     * Ends the track where, over the next STALL, it gains less than 3% in height or less than a third of
     * what its average speed so far would give: a front that has faded leaves the outer limit of what can
     * still be seen, which stands still or creeps and is not the front.
     */
    static List<Point> untilStall(List<Point> points) {
        for (int i = 0; i < points.size(); i++) {
            Point p = points.get(i);
            List<Point> ahead = points.stream().filter(q -> q.milli > p.milli && q.milli <= p.milli + STALL).toList();
            Point first = points.getFirst();
            double usual = i < 3 ? 0 : (p.rsun - first.rsun) / (p.milli - first.milli) * STALL;
            if (ahead.size() >= 3 && ahead.stream().mapToDouble(Point::rsun).max().orElse(0) - p.rsun < Math.max(0.03 * p.rsun, usual / 3))
                return points.subList(0, i + 1);
        }
        return points;
    }

    /** Drops points that stand off the line through their neighbours by far more than the points usually do. */
    static List<Point> keepTrack(List<Point> points) {
        List<Point> kept = points;
        for (int round = 0; round < 3 && kept.size() >= MIN_POINTS; round++) {
            List<Point> now = kept;
            double[] off = now.stream().mapToDouble(p -> Math.abs(p.rsun / local(now, p.milli) - 1)).toArray();
            double limit = Math.max(0.05, 3 * 1.4826 * median(off));
            List<Point> next = new ArrayList<>();
            for (int i = 0; i < off.length; i++)
                if (off[i] <= limit)
                    next.add(now.get(i));
            if (next.size() == kept.size())
                break;
            kept = next;
        }
        return kept;
    }

    /** The height at a time on the median-slope (Theil-Sen) line through the 9 points nearest it in time. */
    static double local(List<Point> points, long milli) {
        List<Point> near = points.stream().sorted(Comparator.comparingLong(p -> Math.abs(p.milli - milli))).limit(9).toList();
        List<Double> slopes = new ArrayList<>();
        for (Point a : near)
            for (Point b : near)
                if (a.milli < b.milli)
                    slopes.add((b.rsun - a.rsun) / (b.milli - a.milli));
        double slope = slopes.isEmpty() ? 0 : median(slopes.stream().mapToDouble(d -> d).toArray());
        return median(near.stream().mapToDouble(p -> p.rsun + slope * (milli - p.milli)).toArray());
    }

    /** At most 25 heights, evenly spaced in time, never falling: carrying on past the last two must not follow one frame's scatter. */
    static List<CmeFronts.Height> path(List<Point> points) {
        List<CmeFronts.Height> out = new ArrayList<>();
        if (points.size() < MIN_POINTS)
            return out;
        long a = points.getFirst().milli, b = points.getLast().milli;
        int n = Math.clamp(points.size() / 2, 2, 25);
        double last = 1;
        for (int i = 0; i < n && b > a; i++) {
            long t = a + (b - a) * i / (n - 1);
            last = Math.max(last, local(points, t));
            out.add(new CmeFronts.Height(t, last));
        }
        return out;
    }

    /** The visible layers' frames that are FITS files on this computer, at the times the viewer gives them. On the event thread. */
    public static Map<String, List<Input>> inputs() {
        Map<String, List<Input>> out = new LinkedHashMap<>();
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (!layer.isEnabled() || !layer.hasPixels() || !layer.getView().hasFITS())
                continue;
            View view = layer.getView();
            List<Input> frames = new ArrayList<>();
            for (int i = 0; i <= view.getMaximumFrameNumber(); i++) {
                String key = view.frameKey(i);
                long milli = view.getFrameTime(i).milli;
                if (key == null || layer.getSkippedFrames().contains(milli))
                    continue;
                // a computed view puts its recipe after a bar, and a file of several images the image after a hash
                for (File f : FitsExport.fitsFiles(List.of(URI.create(key.split("[|#]")[0])), NetFileCache::cachedFile))
                    frames.add(new Input(f, milli));
            }
            if (!frames.isEmpty())
                out.computeIfAbsent(layer.getName(), k -> new ArrayList<>()).addAll(frames);
        }
        return out;
    }

    /** What a measured CME is called: its guessed onset and angle. */
    public static String name(long onsetMilli, double paDeg) {
        return String.format(Locale.ROOT, "CME %s PA %.0f", TimeUtils.format(onsetMilli).substring(5, 16).replace('T', ' '), paDeg);
    }

    /** Measures in the background, then on the event thread adds the front, when one was found, as a ring and a timeline curve of this name. */
    public static void start(String name, DoubleUnaryOperator guess, double paDeg, double halfWidthDeg, double sigma,
                             BooleanSupplier cancelled, Consumer<Result> done, Consumer<Throwable> failed) {
        Map<String, List<Input>> layers = inputs();
        Task.submitBackground(() -> run(layers, guess, paDeg, halfWidthDeg, sigma, cancelled), r -> {
            if (!r.path.isEmpty() && !cancelled.getAsBoolean())
                CmeFronts.put(r.front(name, paDeg));
            done.accept(r);
        }, failed);
    }

    /** Reads the layers (name to frames) and measures. The guess is height in solar radii for a time in ms. */
    public static Result run(Map<String, List<Input>> layers, DoubleUnaryOperator guess, double paDeg, double halfWidthDeg, double sigma,
                             BooleanSupplier cancelled) throws IOException {
        List<String> notes = new ArrayList<>();
        List<Maps> maps = new ArrayList<>();
        double[] rsunKm = {SkyGeometry.NOMINAL_RSUN_KM};
        for (Map.Entry<String, List<Input>> e : layers.entrySet()) {
            SoftReference<Kept> ref = KEPT.get(e.getValue());
            Kept kept = ref == null ? null : ref.get();
            if (kept == null) {
                List<String> own = new ArrayList<>();
                double[] radius = {rsunKm[0]};
                Maps m = read(e.getKey(), e.getValue(), own, radius, cancelled);
                if (m != null)
                    level(m);
                kept = new Kept(m, radius[0], own);
                KEPT.values().removeIf(k -> k.get() == null);
                KEPT.put(e.getValue(), new SoftReference<>(kept));
            }
            notes.addAll(kept.notes);
            if (kept.maps != null && kept.maps.v.length > QUIET_MIN) {
                rsunKm[0] = kept.rsunKm;
                maps.add(kept.maps);
            }
        }
        if (maps.isEmpty())
            throw new IOException("no coronagraph layer with FITS files on this computer to measure" + (notes.isEmpty() ? "" : ": " + String.join("; ", notes)));
        return measure(maps, guess, paDeg, halfWidthDeg, sigma, rsunKm[0], notes);
    }

    /** NaN left out; NaN when nothing is left. Works on a copy. */
    static double median(double[] a) {
        double[] s = Arrays.stream(a).filter(Double::isFinite).sorted().toArray();
        return s.length == 0 ? Double.NaN : s.length % 2 == 1 ? s[s.length / 2] : (s[s.length / 2 - 1] + s[s.length / 2]) / 2;
    }

    private static double[] smooth(double[] a) {
        double[] out = new double[a.length];
        for (int i = 0; i < a.length; i++) {
            double sum = 0;
            int n = 0;
            for (int j = Math.max(0, i - SMOOTH / 2); j <= Math.min(a.length - 1, i + SMOOTH / 2); j++)
                if (Double.isFinite(a[j])) {
                    sum += a[j];
                    n++;
                }
            out[i] = n == 0 ? Double.NaN : sum / n;
        }
        return out;
    }
}
