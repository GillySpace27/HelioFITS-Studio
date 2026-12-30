package org.helioviewer.jhv.io;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.movie.ProcessingRecord;
import org.helioviewer.jhv.movie.Provenance;
import org.helioviewer.jhv.view.uri.FrameValues;
import org.helioviewer.jhv.wcs.WcsHeader;
import org.helioviewer.jhv.wcs.WcsProjection;

import org.json.JSONArray;
import org.json.JSONObject;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;

/**
 * The layers of the scene as one array on one sky grid, for Python: a FITS file per movie frame whose
 * primary array is layers x rows x columns (or, flat, rows x columns), ready for imshow.
 *
 * <p><b>The grid</b> is the plane of the sky through Sun centre, in solar radii, solar north up and
 * west to the right: the frame the HPC and Helioradial projections draw in. A point of that plane is
 * turned into angles with each layer's own observer distance and then into a pixel with the layer's
 * own header, exactly as sampleWarpedHpcColor in imageCommon.frag does it, so a limb seen from L1
 * and one seen from Earth lie on top of each other. The file's celestial axes describe that same
 * plane as an HPLN/HPLT-TAN image from the first layer's observer.
 *
 * <p><b>The values</b> are {@link FrameValues}: the decoder's physical values, no colour table, range,
 * filter or RHEF. Where an output pixel covers several source pixels it is the mean of those under
 * it; where it is finer it is interpolated between the four nearest. So this is a resampled product,
 * not a substitute for the original frames in photometry. NaN means no data: off the image, a bad
 * pixel, or outside the masks the layer is drawn with (its occulter radii and the user's own).
 *
 * <p>Nothing here touches the scene: {@link org.helioviewer.jhv.gui.SkyArrayExport} reads that on the
 * event thread and hands over plain values.
 */
public final class SkyArray {

    /** Up to this many samples along one axis of an output pixel, there are several to a source pixel; past it still one at least, so none is passed over. */
    private static final int FINE_SAMPLES = 256;

    /** An output pixel is data when at least this part of it is. */
    private static final double MIN_COVER = 0.5;

    /** Rows resampled together: only their corners are held, not the whole grid's. */
    private static final int BAND = 8;

    /**
     * Images from places further apart than this, in degrees about the Sun, do not share a plane of the
     * sky. A judgement: Earth, Earth orbit and L1 are well inside it, the STEREO and Solar Orbiter
     * vantage points usually well outside.
     */
    public static final double MAX_VANTAGE_DEG = 2;

    /** The grid: width x height square pixels of {@code pixel} solar radii, the first one's outer corner at (xMin, yMin). */
    public record Grid(int width, int height, double xMin, double yMin, double pixel) {
        public Grid {
            if (width < 1 || height < 1 || !(pixel > 0) || !Double.isFinite(pixel) || !Double.isFinite(xMin) || !Double.isFinite(yMin))
                throw new IllegalArgumentException("not a usable grid: " + width + " x " + height + " pixels of " + pixel + " solar radii");
        }

        /** The grid over a field, its longer side {@code longSide} pixels. */
        public static Grid of(double xMin, double xMax, double yMin, double yMax, int longSide) {
            double w = xMax - xMin, h = yMax - yMin, pixel = Math.max(w, h) / longSide;
            return new Grid((int) Math.max(1, Math.round(w / pixel)), (int) Math.max(1, Math.round(h / pixel)), xMin, yMin, pixel);
        }

        /** xmin, xmax, ymin, ymax in solar radii, as imshow's extent takes them. */
        double[] extent() {
            return new double[]{xMin, xMin + width * pixel, yMin, yMin + height * pixel};
        }
    }

    /**
     * Where a layer is drawn, in solar radii and radians: between {@code inner} and {@code outer}, inside
     * the square of half-side {@code cutOff} turned by (cutOffX, cutOffY) when that is not negative
     * (LASCO C2), and not in the sector of half-width {@code sectorHalf} about {@code sector} when that is above 0,
     * nor in the one the file itself hides.
     */
    public record Mask(double inner, double outer, double cutOffX, double cutOffY, double cutOff, double sector, double sectorHalf,
                       double fileSector, double fileSectorHalf) {

        /** Without a sector from the file. */
        public Mask(double inner, double outer, double cutOffX, double cutOffY, double cutOff, double sector, double sectorHalf) {
            this(inner, outer, cutOffX, cutOffY, cutOff, sector, sectorHalf, 0, 0);
        }

        public static final Mask NONE = new Mask(0, Double.POSITIVE_INFINITY, 0, 0, -1, 0, 0);

        /** The file's own radii, tightened by the layer's sliders, as GLSLImage.applyFilters combines them. */
        static Mask of(FitsMetaData m, Mask user) {
            double from = m.getSector0(), to = m.getSector1(); // the file shows from..to and hides the rest, as GLSLImage reads it
            double half = from == to ? 0 : Math.PI + (from - to) / 2;
            return new Mask(Math.max(m.getInnerRadius(), user.inner), Math.min(m.getOuterRadius(), user.outer),
                    m.getCutOffX(), m.getCutOffY(), m.getCutOffValue(), user.sector, user.sectorHalf, half == 0 ? 0 : to + half, half);
        }

        /** clipPlanarMasks of imageCommon.frag. */
        boolean shows(double x, double y) {
            double r2 = x * x + y * y;
            if (r2 > outer * outer || r2 < inner * inner)
                return false;
            if (cutOff >= 0 && (Math.abs(x * cutOffX + y * cutOffY) > cutOff || Math.abs(-x * cutOffY + y * cutOffX) > cutOff))
                return false;
            if (!(sectorHalf > 0) && !(fileSectorHalf > 0))
                return true;
            double angle = Math.atan2(y, x);
            return outside(angle, sector, sectorHalf) && outside(angle, fileSector, fileSectorHalf);
        }

        private static boolean outside(double angle, double centre, double half) {
            return !(half > 0) || Math.abs(Math.IEEEremainder(angle - centre, 2 * Math.PI)) >= half;
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject().put("inner_rsun", inner).put("outer_rsun", Double.isFinite(outer) && outer < 1e6 ? outer : JSONObject.NULL);
            if (cutOff >= 0)
                o.put("square_half_side_rsun", cutOff);
            if (sectorHalf > 0)
                o.put("hidden_sector_centre_deg", Math.toDegrees(sector)).put("hidden_sector_width_deg", 2 * Math.toDegrees(sectorHalf));
            if (fileSectorHalf > 0)
                o.put("file_hidden_sector_centre_deg", Math.toDegrees(fileSector)).put("file_hidden_sector_width_deg", 2 * Math.toDegrees(fileSectorHalf));
            return o;
        }
    }

    /** An image's place on the sky: its WCS in the plane units of {@code region}, its size and the distance it was seen from, in solar radii. */
    record Geometry(WcsHeader wcs, Region region, int width, int height, double distance) {

        static Geometry of(FitsMetaData m, int width, int height) {
            if (m.getWcsHeader().projection.isSurfaceMap())
                throw new IllegalArgumentException("a map of the solar surface, not an image of the sky");
            return new Geometry(m.getWcsHeader(), m.getPhysicalRegion(), width, height, m.getViewpoint().distance);
        }

        /** The array position (column, row), pixel centres at whole numbers, of a plane-of-sky point; NaN when it has none. */
        void pixel(double x, double y, double[] out, int at) {
            double lon = Math.atan2(x, distance), lat = Math.atan2(y, Math.hypot(x, distance));
            Vec2 p = WcsProjection.helioprojectiveToPlane(wcs, lon, lat);
            out[at] = p == null ? Double.NaN : (p.x - region.llx) / region.width * width - 0.5;
            out[at + 1] = p == null ? Double.NaN : (p.y - region.lly) / region.height * height - 0.5;
        }
    }

    /** One image on the grid, row-major, row 0 at the bottom (south). */
    static float[] resample(float[] data, Geometry g, Mask mask, Grid grid) {
        int w = grid.width, h = grid.height;
        float[] out = new float[w * h];
        // The source position is exact at every corner of every output pixel and linear between them.
        IntStream.range(0, (h + BAND - 1) / BAND).parallel().forEach(band -> {
            double[] lo = corners(g, grid, band * BAND);
            for (int j = band * BAND; j < Math.min(h, (band + 1) * BAND); j++) {
                double[] hi = corners(g, grid, j + 1);
                for (int i = 0; i < w; i++)
                    out[j * w + i] = sample(data, g.width, g.height, mask, grid.xMin + i * grid.pixel, grid.yMin + j * grid.pixel, grid.pixel,
                            lo[2 * i], lo[2 * i + 1], lo[2 * i + 2], lo[2 * i + 3], hi[2 * i], hi[2 * i + 1], hi[2 * i + 2], hi[2 * i + 3]);
                lo = hi;
            }
        });
        return out;
    }

    /** The source positions of the pixel corners along the lower edge of row j. */
    private static double[] corners(Geometry g, Grid grid, int j) {
        double[] row = new double[2 * (grid.width + 1)];
        for (int i = 0; i <= grid.width; i++)
            g.pixel(grid.xMin + i * grid.pixel, grid.yMin + j * grid.pixel, row, 2 * i);
        return row;
    }

    /** Samples along one axis of an output pixel {@code size} source pixels across: a whole number to each source pixel when the ratio is whole. */
    static int samples(double size) {
        int each = Math.clamp((long) (FINE_SAMPLES / size), 1, 4);
        return (int) Math.min(1 << 15, Math.ceil(each * size - 1e-6)); // the small slack is for rounding in a ratio that is whole
    }

    /**
     * The value of the output pixel with its lower left corner at (x, y) solar radii, whose corners fall at these source
     * positions: a, b along the bottom, c, d along the top. A masked place counts as no data, for each sample of a mean
     * and for the pixel's centre when it is interpolated.
     */
    private static float sample(float[] data, int sw, int sh, Mask mask, double x, double y, double pixel, double ax, double ay, double bx, double by, double cx, double cy, double dx, double dy) {
        double size = Math.max(Math.max(Math.hypot(bx - ax, by - ay), Math.hypot(cx - ax, cy - ay)), Math.max(Math.hypot(dx - cx, dy - cy), Math.hypot(dx - bx, dy - by)));
        if (!Double.isFinite(size))
            return Float.NaN;
        if (size <= 1 + 1e-9)
            return !mask.shows(x + 0.5 * pixel, y + 0.5 * pixel) ? Float.NaN : bilinear(data, sw, sh, (ax + bx + cx + dx) / 4, (ay + by + cy + dy) / 4);
        if (Math.max(Math.max(ax, bx), Math.max(cx, dx)) < -0.5 || Math.min(Math.min(ax, bx), Math.min(cx, dx)) > sw - 0.5
                || Math.max(Math.max(ay, by), Math.max(cy, dy)) < -0.5 || Math.min(Math.min(ay, by), Math.min(cy, dy)) > sh - 0.5)
            return Float.NaN; // wholly off the image: most of the grid, for a small image in a wide field
        double area = Math.abs((dx - ax) * (cy - by) - (cx - bx) * (dy - ay)) / 2;
        if (area * MIN_COVER > (double) sw * sh)
            return Float.NaN; // so coarse that the whole image cannot cover enough of it
        // Each sample takes the pixel it falls in: the mean of what is underneath.
        int n = samples(size);
        double sum = 0;
        int count = 0;
        for (int q = 0; q < n; q++) {
            double v = (q + 0.5) / n;
            double x0 = ax + v * (cx - ax), y0 = ay + v * (cy - ay), x1 = bx + v * (dx - bx), y1 = by + v * (dy - by);
            for (int p = 0; p < n; p++) {
                double u = (p + 0.5) / n;
                long col = Math.round(x0 + u * (x1 - x0)), row = Math.round(y0 + u * (y1 - y0));
                if (col < 0 || row < 0 || col >= sw || row >= sh || !mask.shows(x + u * pixel, y + v * pixel))
                    continue;
                float s = data[(int) (row * sw + col)];
                if (Float.isFinite(s)) {
                    sum += s;
                    count++;
                }
            }
        }
        return count >= MIN_COVER * n * (double) n ? (float) (sum / count) : Float.NaN;
    }

    /** Between the four nearest pixel centres; NaN off the image or when one that counts is not data. */
    private static float bilinear(float[] data, int sw, int sh, double x, double y) {
        // Rounding in the mapping must not turn a position on a pixel centre into one a hair beside it.
        if (Math.abs(x - Math.rint(x)) < 1e-6)
            x = Math.rint(x);
        if (Math.abs(y - Math.rint(y)) < 1e-6)
            y = Math.rint(y);
        if (x < -0.5 || y < -0.5 || x > sw - 0.5 || y > sh - 0.5)
            return Float.NaN;
        x = Math.clamp(x, 0, sw - 1.);
        y = Math.clamp(y, 0, sh - 1.);
        int c = (int) x, r = (int) y;
        double u = x - c, v = y - r, sum = 0;
        for (int k = 0; k < 4; k++) {
            double weight = ((k & 1) == 0 ? 1 - u : u) * ((k & 2) == 0 ? 1 - v : v);
            if (weight == 0)
                continue;
            float s = data[(r + (k >> 1)) * sw + c + (k & 1)];
            if (!Float.isFinite(s))
                return Float.NaN;
            sum += weight * s;
        }
        return (float) sum;
    }

    /** One frame of a layer: when it was taken (epoch ms) and its file. */
    public record Frame(long milli, File file) {}

    /** A layer, bottom to top in the order the scene draws them. {@code mask} holds only what the user's own sliders say. */
    public record Layer(FitsExport.Layer id, ImageProcessingSettings.FITSParameters decode, Mask mask, List<Frame> frames) {
        Frame nearest(long milli) {
            Frame best = frames.getFirst();
            for (Frame f : frames)
                if (Math.abs(f.milli - milli) < Math.abs(best.milli - milli))
                    best = f;
            return best;
        }
    }

    /**
     * What to write.
     *
     * @param times     the movie frames, epoch ms; every layer gives its frame nearest each
     * @param reference which of the layers times and the observer in the header come from
     * @param flat      one rows x columns array, the topmost layer that has data in each pixel, rather than one plane per layer
     * @param perSecond divide raw counts by the exposure time
     * @param originals also write each frame used, not resampled, as Send to Python does
     * @param leftOut   layers of the scene that are not in the array, and why
     */
    public record Request(Grid grid, List<Layer> layers, int reference, List<Long> times, boolean flat, boolean perSecond, boolean originals,
                          List<String> leftOut) {
        public Request {
            if (layers.isEmpty() || times.isEmpty())
                throw new IllegalArgumentException("an array needs a layer and a time");
            if (reference < 0 || reference >= layers.size())
                throw new IllegalArgumentException("layer " + reference + " of " + layers.size() + " cannot set the times");
            if (layers.stream().anyMatch(l -> l.frames.isEmpty()))
                throw new IllegalArgumentException("a layer has no frames");
        }
    }

    /**
     * The angle at Sun centre between two observers, degrees, each taken from Earth's place at its own time:
     * a Position's longitude is Carrington's, which turns 13 degrees a day, so two frames from Earth hours
     * apart would otherwise count as two places.
     */
    public static double apart(Position a, Position earthA, Position b, Position earthB) {
        double lonA = a.lon - earthA.lon, latA = a.lat - earthA.lat, lonB = b.lon - earthB.lon, latB = b.lat - earthB.lat;
        double cos = Math.sin(latA) * Math.sin(latB) + Math.cos(latA) * Math.cos(latB) * Math.cos(lonA - lonB);
        return Math.toDegrees(Math.acos(Math.clamp(cos, -1, 1)));
    }

    public static double apart(Position a, Position b) {
        return apart(a, Sun.getEarth(a.time), b, Sun.getEarth(b.time));
    }

    /** Bytes held at once for these arrays: every layer's plane, one being replaced, and the frame as it is written. The source images come on top. */
    static long memory(Grid grid, int layers, boolean flat) {
        return (long) (4. * grid.width * grid.height * (layers + 1 + (flat ? 1.5 : layers)));
    }

    private static void checkMemory(Request r) throws IOException {
        long needed = memory(r.grid, r.layers.size(), r.flat);
        Runtime rt = Runtime.getRuntime();
        if (needed > 0.8 * (rt.maxMemory() - rt.totalMemory() + rt.freeMemory()))
            System.gc(); // what is free counts what nobody has collected yet as taken
        long free = rt.maxMemory() - rt.totalMemory() + rt.freeMemory();
        if (needed > 0.8 * free)
            throw new IOException(String.format(Locale.ROOT, "%d x %d pixels of %d layer%s need about %.1f GB of memory, and Studio has %.1f GB free. Choose a smaller longer side, or fewer layers",
                    r.grid.width, r.grid.height, r.layers.size(), r.layers.size() == 1 ? "" : "s", needed / 1e9, free / 1e9));
    }

    /**
     * Writes the export into {@code outDir} and returns its manifest. {@code progress} hears 1..n as each movie frame starts.
     * When it fails or is cancelled, the files it had written are taken away again: what is in Exports is finished.
     */
    public static JSONObject write(Request r, Path outDir, JSONObject session, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        List<Path> written = new ArrayList<>();
        boolean done = false;
        try {
            Files.createDirectories(outDir);
            checkMemory(r);
            JSONObject manifest = write(r, outDir, session, progress, cancelled, written);
            done = true;
            return manifest;
        } finally {
            if (!done)
                undo(outDir, written);
        }
    }

    /** Removes these files, newest first, and then the folders under {@code outDir}, itself included, that are left empty. */
    private static void undo(Path outDir, List<Path> written) {
        for (Path p : written.reversed())
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                Log.warn("Array for Python: left behind " + p, e);
            }
        try (Stream<Path> walk = Files.walk(outDir)) {
            for (Path p : walk.filter(Files::isDirectory).sorted(Comparator.reverseOrder()).toList())
                if (isEmpty(p))
                    Files.delete(p);
        } catch (IOException e) {
            Log.warn("Array for Python: left behind " + outDir, e);
        }
    }

    private static boolean isEmpty(Path folder) throws IOException {
        try (Stream<Path> in = Files.list(folder)) {
            return in.findAny().isEmpty();
        }
    }

    private static JSONObject write(Request r, Path outDir, JSONObject session, IntConsumer progress, BooleanSupplier cancelled, List<Path> written) throws IOException {
        Grid grid = r.grid;
        int n = r.layers.size();
        JSONArray warnings = new JSONArray(r.leftOut);
        JSONArray frames = new JSONArray();
        Set<String> units = new LinkedHashSet<>();
        Placed[] placed = new Placed[n]; // a slow layer's frame serves several movie frames
        Set<File> unread = new LinkedHashSet<>();
        int[] away = new int[n];
        String why = null;
        boolean any = false;
        for (int f = 0; f < r.times.size(); f++) {
            if (cancelled.getAsBoolean())
                throw new IOException("cancelled");
            progress.accept(f + 1);
            long milli = r.times.get(f);
            JSONArray entries = new JSONArray();
            for (int k = 0; k < n; k++) {
                Layer layer = r.layers.get(k);
                Frame frame = layer.nearest(milli);
                if (placed[k] == null || !placed[k].file.equals(frame.file)) {
                    placed[k] = place(layer, frame.file, grid, r.perSecond);
                    if (placed[k].missing != null && unread.add(frame.file)) {
                        warnings.put(frame.file.getName() + ": no data in the array (" + placed[k].missing + ")");
                        why = why == null ? frame.file.getName() + ": " + placed[k].missing : why;
                    }
                    if (placed[k].entry.has("background_not_removed") && unread.add(frame.file))
                        warnings.put(frame.file.getName() + ": still has its background (" + placed[k].entry.getString("background_not_removed") + ")");
                }
            }
            // A spacecraft can move away during a movie, so this is asked of every frame and not only when the layers are chosen.
            Position from = observer(r, placed);
            Placed[] shown = placed.clone();
            for (int k = 0; k < n; k++) {
                Position at = placed[k].observer;
                double apart = at == null || from == null || at == from ? 0 : apart(from, at);
                if (apart > MAX_VANTAGE_DEG) {
                    away[k]++;
                    shown[k] = blank(placed[k].file, r.layers.get(k), grid, String.format(Locale.ROOT, "seen from %.1f degrees away from the selected layer", apart), at);
                }
                any |= shown[k].missing == null;
                units.add(shown[k].unit);
                entries.put(new JSONObject(shown[k].entry.toMap()).put("offset_seconds", (r.layers.get(k).nearest(milli).milli - milli) / 1000.));
            }
            String name = String.format(Locale.ROOT, "frame-%04d.fits", f + 1);
            written.add(outDir.resolve(name));
            written.add(outDir.resolve(layerMap(name)));
            writeFrame(outDir.resolve(name), r, shown, milli, session);
            JSONObject entry = new JSONObject().put("file", name).put("time", Instant.ofEpochMilli(milli).toString()).put("layers", entries);
            if (r.flat)
                entry.put("layer_map", layerMap(name));
            frames.put(entry);
        }
        if (!any) // an export of nothing but NaN would pass for one that worked
            throw new IOException("none of the frames could be read (" + why + ")");
        for (int k = 0; k < n; k++)
            if (away[k] > 0)
                warnings.put(String.format(Locale.ROOT, "%s: no data in %d of %d frames, where it was seen from more than %.0f degrees away from the selected layer",
                        r.layers.get(k).id.name(), away[k], r.times.size(), MAX_VANTAGE_DEG));
        units.remove("");
        if (r.flat && units.size() > 1)
            warnings.put("the flat array mixes layers in different units (" + String.join(", ", units) + "); the -layer file beside each array says which layer each pixel is from");

        JSONArray names = new JSONArray();
        r.layers.forEach(l -> names.put(l.id.name()));
        JSONObject manifest = new JSONObject()
                .put("exported", Instant.now().toString())
                .put("writer", session.optString("writer"))
                .put("buildId", session.optString("buildId"))
                .put("axes", new JSONArray(r.flat ? List.of("row", "column") : List.of("layer", "row", "column")))
                .put("shape", new JSONArray(r.flat ? List.of(grid.height, grid.width) : List.of(n, grid.height, grid.width)))
                .put("layers", names)
                .put("extent_rsun", new JSONArray(Arrays.stream(grid.extent()).boxed().toList()))
                .put("pixel_rsun", grid.pixel)
                .put("frames", frames)
                .put("warnings", warnings)
                .put("note", "Physical values resampled to one grid: the plane of the sky in solar radii, north up, first row at the bottom. NaN is no data."
                        + " No colour table, range, filter or RHEF. Measure brightness on the original frames.");
        if (r.originals)
            manifest.put("originals", writeOriginals(r, unread, outDir, session, cancelled, written));
        written.add(outDir.resolve("manifest.json"));
        Files.writeString(outDir.resolve("manifest.json"), manifest.toString(2), StandardCharsets.UTF_8);
        org.helioviewer.jhv.activity.Activity.event(org.helioviewer.jhv.activity.Activity.Kind.DISK, "export", "wrote an array for Python to " + outDir);
        return manifest;
    }

    /** A layer's frame on the grid, or all NaN with the reason in {@code missing}. */
    private record Placed(File file, float[] data, String unit, @Nullable Position observer, JSONObject entry, @Nullable String missing) {}

    private static Placed place(Layer layer, File file, Grid grid, boolean perSecond) {
        JSONObject entry = new JSONObject().put("layer", layer.id.name()).put("source", file.getName());
        try {
            FrameValues v = FrameValues.read(file, layer.decode, perSecond);
            FitsHeaderContainer cards = new FitsHeaderContainer(v.header());
            FitsMetaData meta = new FitsMetaData(cards, file.toURI());
            Mask mask = Mask.of(meta, layer.mask);
            float[] data = resample(v.data(), Geometry.of(meta, v.width(), v.height()), mask, grid);
            int covered = 0;
            for (float x : data)
                if (!Float.isNaN(x))
                    covered++;
            entry.put("time", Instant.ofEpochMilli(FitsMetaData.observationTime(cards).milli).toString())
                    .put("unit", v.unit()).put("steps", new JSONArray(v.steps())).put("mask", mask.toJson())
                    .put("covered", covered / (double) data.length);
            if (v.withBackground() != null)
                entry.put("background_not_removed", v.withBackground());
            if (v.header().getDoubleValue("EXPTIME", 0) > 0)
                entry.put("exptime", v.header().getDoubleValue("EXPTIME"));
            return new Placed(file, data, v.unit(), meta.getViewpoint(), entry, null);
        } catch (IOException | RuntimeException e) { // FitsException is a RuntimeException here; one unreadable frame is a gap in the movie, not the end of the export
            return blank(file, layer, grid, String.valueOf(e.getMessage()), null);
        }
    }

    private static Placed blank(File file, Layer layer, Grid grid, String why, @Nullable Position observer) {
        float[] none = new float[grid.width * grid.height];
        Arrays.fill(none, Float.NaN);
        return new Placed(file, none, "", observer, new JSONObject().put("layer", layer.id.name()).put("source", file.getName())
                .put("unit", "").put("covered", 0).put("missing", why), why);
    }

    private static void writeFrame(Path out, Request r, Placed[] placed, long milli, JSONObject session) throws IOException {
        Grid grid = r.grid;
        int n = placed.length, w = grid.width, h = grid.height;
        try (Fits fits = new Fits()) {
            ImageHDU hdu;
            short[][] which = null;
            if (r.flat) {
                float[][] top = new float[h][w];
                which = new short[h][w];
                for (int j = 0; j < h; j++)
                    for (int i = 0; i < w; i++) {
                        top[j][i] = Float.NaN;
                        for (int k = n - 1; k >= 0 && which[j][i] == 0; k--) // drawn last is on top
                            if (!Float.isNaN(placed[k].data[j * w + i])) {
                                top[j][i] = placed[k].data[j * w + i];
                                which[j][i] = (short) (k + 1);
                            }
                    }
                hdu = (ImageHDU) Fits.makeHDU(top);
            } else {
                float[][][] cube = new float[n][h][];
                for (int k = 0; k < n; k++)
                    for (int j = 0; j < h; j++)
                        cube[k][j] = Arrays.copyOfRange(placed[k].data, j * w, (j + 1) * w);
                hdu = (ImageHDU) Fits.makeHDU(cube);
            }
            header(hdu.getHeader(), r, placed, milli, session);
            fits.addHDU(hdu);
            fits.write(out.toFile());
            if (which == null)
                return;
            // A file of its own: as a second image in this one, sunpy.map.Map would try to make a map of it too.
            try (Fits beside = new Fits()) {
                ImageHDU map = (ImageHDU) Fits.makeHDU(which);
                Header h2 = map.getHeader();
                sky(h2, grid, observer(r, placed));
                for (int k = 0; k < n; k++)
                    h2.addValue("LAYER" + (k + 1), ascii(placed[k].entry.getString("layer")), null);
                history(h2, "The layer each pixel of " + out.getFileName() + " is from: n of LAYERn, 0 for none.");
                beside.addHDU(map);
                beside.write(out.resolveSibling(layerMap(out.getFileName().toString())).toFile());
            }
        }
    }

    private static String layerMap(String frame) {
        return frame.replace(".fits", "-layer.fits");
    }

    @Nullable
    private static Position observer(Request r, Placed[] placed) {
        Position observer = placed[r.reference].observer;
        for (int k = 0; observer == null && k < placed.length; k++)
            observer = placed[k].observer;
        return observer;
    }

    /** The grid as a helioprojective tangent-plane image from this observer. */
    private static void sky(Header h, Grid grid, @Nullable Position observer) {
        if (observer == null) // no layer could be read, so there is nobody to see it from
            return;
        // On a tangent plane x = tan(angle), and a plane-of-sky point X solar radii out is at tan(angle) = X / D.
        double arcsec = Math.toDegrees(grid.pixel / observer.distance) * 3600;
        h.addValue("CTYPE1", "HPLN-TAN", "helioprojective longitude, west to the right");
        h.addValue("CTYPE2", "HPLT-TAN", "helioprojective latitude, solar north up");
        h.addValue("CUNIT1", "arcsec", null);
        h.addValue("CUNIT2", "arcsec", null);
        h.addValue("CDELT1", arcsec, null);
        h.addValue("CDELT2", arcsec, null);
        h.addValue("CRPIX1", 0.5 - grid.xMin / grid.pixel, "Sun centre");
        h.addValue("CRPIX2", 0.5 - grid.yMin / grid.pixel, "Sun centre");
        h.addValue("CRVAL1", 0., null);
        h.addValue("CRVAL2", 0., null);
        h.addValue("DSUN_OBS", observer.distance * Sun.RadiusMeter, "[m] observer to Sun centre");
        h.addValue("CRLN_OBS", ((-Math.toDegrees(observer.lon)) % 360 + 360) % 360, "[deg] observer's Carrington longitude");
        h.addValue("CRLT_OBS", Math.toDegrees(observer.lat), "[deg] observer's heliographic latitude");
        h.addValue("RSUN_REF", Sun.RadiusMeter, "[m] the solar radius of the grid");
        h.addValue("RSUN_OBS", Math.toDegrees(Math.asin(1 / observer.distance)) * 3600, "[arcsec] the same, as seen");
    }

    private static void header(Header h, Request r, Placed[] placed, long milli, JSONObject session) {
        Grid grid = r.grid;
        sky(h, grid, observer(r, placed));
        if (!r.flat) {
            h.addValue("CTYPE3", "LAYER", "n of the LAYERn cards");
            h.addValue("CRPIX3", 1., null);
            h.addValue("CRVAL3", 1., null);
            h.addValue("CDELT3", 1., null);
        }
        h.addValue("DATE-OBS", utc(milli), "the movie frame; each layer's own is DATEn");
        h.addValue("XMIN", grid.xMin, "[solRad] left edge");
        h.addValue("YMIN", grid.yMin, "[solRad] bottom edge");
        h.addValue("PIXRSUN", grid.pixel, "[solRad] pixel size on the plane of the sky");
        Set<String> units = new LinkedHashSet<>();
        for (int k = 0; k < placed.length; k++) {
            JSONObject entry = placed[k].entry;
            h.addValue("LAYER" + (k + 1), ascii(entry.getString("layer")), null);
            h.addValue("LUNIT" + (k + 1), ascii(placed[k].unit), "unit of LAYER" + (k + 1));
            if (entry.has("time"))
                h.addValue("DATE" + (k + 1), entry.getString("time").replace("Z", ""), null);
            units.add(placed[k].unit);
        }
        if (units.size() == 1 && !placed[0].unit.isEmpty())
            h.addValue("BUNIT", ascii(placed[0].unit), null);
        h.addValue("ORIGIN", ProcessingRecord.suiteOrigin(), "software that wrote this file");
        for (int k = 0; k < placed.length; k++) {
            JSONObject entry = placed[k].entry;
            String steps = entry.has("missing") ? "no data: " + entry.getString("missing") : String.join("; ", entry.getJSONArray("steps").toList().stream().map(String::valueOf).toList());
            history(h, "layer " + (k + 1) + " from " + entry.getString("source") + (steps.isEmpty() ? "" : ": " + steps));
        }
        history(h, "Physical values resampled to one plane-of-sky grid. No colour table, range, filter or RHEF. Measure brightness on the original frames.");
        for (String line : Provenance.historyLines(session))
            h.insertHistory(line);
    }

    private static void history(Header h, String text) {
        for (String line : FitsExport.wrapWords(ascii(text)))
            h.insertHistory(line);
    }

    private static String ascii(String s) { // FITS headers hold nothing else
        return s.replaceAll("[^\\x20-\\x7E]", "?");
    }

    private static String utc(long milli) {
        return Instant.ofEpochMilli(milli).toString().replace("Z", "");
    }

    /**
     * Each layer's frames that the array was made from, as Send to Python writes them, in originals/n-layer; the folders by
     * layer. Files of one name from different places go to further folders, n-layer-2 and on, so that none replaces another.
     */
    private static JSONArray writeOriginals(Request r, Set<File> unread, Path outDir, JSONObject session, BooleanSupplier cancelled, List<Path> written) throws IOException {
        JSONArray out = new JSONArray();
        for (int k = 0; k < r.layers.size(); k++) {
            Layer layer = r.layers.get(k);
            List<File> left = new ArrayList<>(r.times.stream().map(t -> layer.nearest(t).file).distinct().filter(f -> !unread.contains(f)).toList());
            String name = "originals/" + (k + 1) + "-" + layer.id.name().replaceAll("[^A-Za-z0-9+-]+", "_");
            for (int part = 1; !left.isEmpty(); part++) {
                if (cancelled.getAsBoolean())
                    throw new IOException("cancelled");
                Set<String> names = new HashSet<>();
                List<File> now = left.stream().filter(f -> names.add(FitsExport.outputName(f).toLowerCase(Locale.ROOT))).toList();
                left.removeAll(now);
                String folder = part == 1 ? name : name + "-" + part;
                Path to = outDir.resolve(folder);
                try {
                    FitsExport.export(now, to, session, i -> {}, layer.id, ProcessingRecord.identities());
                } finally {
                    if (Files.isDirectory(to))
                        try (Stream<Path> made = Files.list(to)) {
                            written.addAll(made.toList());
                        }
                }
                out.put(folder);
            }
        }
        return out;
    }

    /** Paste-ready Python: the first frame's layers side by side, in solar radii, and how to go on to the rest. */
    public static String snippet(Path outDir, JSONObject manifest) {
        boolean flat = manifest.getJSONArray("axes").length() == 2;
        int n = manifest.getJSONArray("frames").length();
        StringBuilder py = new StringBuilder("import json\nfrom pathlib import Path\n\nimport astropy.io.fits\nimport matplotlib.pyplot as plt\nimport numpy as np\n\n")
                .append("folder = Path(r\"").append(outDir).append("\")\n")
                .append("manifest = json.loads((folder / \"manifest.json\").read_text(encoding=\"utf-8\"))\n")
                .append("frame = manifest[\"frames\"][0]");
        if (n > 1)
            py.append("  # the first of ").append(n).append(", in time order");
        py.append('\n');
        if (flat)
            py.append("image = astropy.io.fits.getdata(folder / frame[\"file\"])  # rows, columns\n")
                    .append("low, high = np.nanpercentile(image, [1, 99.5])\n")
                    .append("plt.imshow(image, origin=\"lower\", extent=manifest[\"extent_rsun\"], cmap=\"gray\", vmin=low, vmax=high)\n")
                    .append("plt.title(frame[\"time\"])\n");
        else
            py.append("stack = astropy.io.fits.getdata(folder / frame[\"file\"])  # layers, rows, columns\n")
                    .append("fig, axes = plt.subplots(1, len(stack), squeeze=False)\n")
                    .append("for ax, image, layer in zip(axes[0], stack, frame[\"layers\"]):\n")
                    .append("    if np.isfinite(image).any():\n")
                    .append("        low, high = np.nanpercentile(image, [1, 99.5])\n")
                    .append("        ax.imshow(image, origin=\"lower\", extent=manifest[\"extent_rsun\"], cmap=\"gray\", vmin=low, vmax=high)\n")
                    .append("    ax.set_title(f\"{layer['layer']} ({layer['unit']})\")\n");
        return py.append("plt.show()\n").toString();
    }

    private SkyArray() {}
}
