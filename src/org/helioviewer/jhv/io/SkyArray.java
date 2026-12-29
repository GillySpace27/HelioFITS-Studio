package org.helioviewer.jhv.io;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

import javax.annotation.Nullable;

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

    /** The most samples per output pixel along one axis; a coarser grid than this skips source pixels. */
    private static final int MAX_SAMPLES = 256;

    /** An output pixel is data when at least this part of it is. */
    private static final double MIN_COVER = 0.5;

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
     * (LASCO C2), and not in the sector of half-width {@code sectorHalf} about {@code sector} when that is above 0.
     */
    public record Mask(double inner, double outer, double cutOffX, double cutOffY, double cutOff, double sector, double sectorHalf) {

        public static final Mask NONE = new Mask(0, Double.POSITIVE_INFINITY, 0, 0, -1, 0, 0);

        /** The file's own radii, tightened by the layer's sliders, as GLSLImage.applyFilters combines them. */
        static Mask of(FitsMetaData m, Mask user) {
            return new Mask(Math.max(m.getInnerRadius(), user.inner), Math.min(m.getOuterRadius(), user.outer),
                    m.getCutOffX(), m.getCutOffY(), m.getCutOffValue(), user.sector, user.sectorHalf);
        }

        /** clipPlanarMasks of imageCommon.frag. */
        boolean shows(double x, double y) {
            double r2 = x * x + y * y;
            if (r2 > outer * outer || r2 < inner * inner)
                return false;
            if (cutOff >= 0 && (Math.abs(x * cutOffX + y * cutOffY) > cutOff || Math.abs(-x * cutOffY + y * cutOffX) > cutOff))
                return false;
            return !(sectorHalf > 0) || Math.abs(Math.IEEEremainder(Math.atan2(y, x) - sector, 2 * Math.PI)) >= sectorHalf;
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject().put("inner_rsun", inner).put("outer_rsun", Double.isFinite(outer) && outer < 1e6 ? outer : JSONObject.NULL);
            if (cutOff >= 0)
                o.put("square_half_side_rsun", cutOff);
            if (sectorHalf > 0)
                o.put("hidden_sector_centre_deg", Math.toDegrees(sector)).put("hidden_sector_width_deg", 2 * Math.toDegrees(sectorHalf));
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
        double[][] corners = new double[h + 1][];
        IntStream.rangeClosed(0, h).parallel().forEach(j -> {
            double[] row = new double[2 * (w + 1)];
            for (int i = 0; i <= w; i++)
                g.pixel(grid.xMin + i * grid.pixel, grid.yMin + j * grid.pixel, row, 2 * i);
            corners[j] = row;
        });
        IntStream.range(0, h).parallel().forEach(j -> {
            double[] lo = corners[j], hi = corners[j + 1];
            for (int i = 0; i < w; i++) {
                int at = j * w + i;
                if (!mask.shows(grid.xMin + (i + 0.5) * grid.pixel, grid.yMin + (j + 0.5) * grid.pixel)) {
                    out[at] = Float.NaN;
                    continue;
                }
                out[at] = sample(data, g.width, g.height, lo[2 * i], lo[2 * i + 1], lo[2 * i + 2], lo[2 * i + 3],
                        hi[2 * i], hi[2 * i + 1], hi[2 * i + 2], hi[2 * i + 3]);
            }
        });
        return out;
    }

    /** The value of an output pixel whose corners fall at these source positions: a, b along the bottom, c, d along the top. */
    private static float sample(float[] data, int sw, int sh, double ax, double ay, double bx, double by, double cx, double cy, double dx, double dy) {
        double size = Math.max(Math.max(Math.hypot(bx - ax, by - ay), Math.hypot(cx - ax, cy - ay)), Math.max(Math.hypot(dx - cx, dy - cy), Math.hypot(dx - bx, dy - by)));
        if (!Double.isFinite(size))
            return Float.NaN;
        if (size <= 1 + 1e-9)
            return bilinear(data, sw, sh, (ax + bx + cx + dx) / 4, (ay + by + cy + dy) / 4);
        if (Math.max(Math.max(ax, bx), Math.max(cx, dx)) < -0.5 || Math.min(Math.min(ax, bx), Math.min(cx, dx)) > sw - 0.5
                || Math.max(Math.max(ay, by), Math.max(cy, dy)) < -0.5 || Math.min(Math.min(ay, by), Math.min(cy, dy)) > sh - 0.5)
            return Float.NaN; // wholly off the image: most of the grid, for a small image in a wide field
        // Four samples per source pixel along each axis at least, each taking the pixel it falls in: the mean of what
        // is underneath, exactly so when the ratio is whole (hence the small slack before rounding up).
        int n = (int) Math.min(MAX_SAMPLES, Math.ceil(4 * size - 1e-6));
        double sum = 0;
        int count = 0;
        for (int q = 0; q < n; q++) {
            double v = (q + 0.5) / n;
            double x0 = ax + v * (cx - ax), y0 = ay + v * (cy - ay), x1 = bx + v * (dx - bx), y1 = by + v * (dy - by);
            for (int p = 0; p < n; p++) {
                double u = (p + 0.5) / n;
                long col = Math.round(x0 + u * (x1 - x0)), row = Math.round(y0 + u * (y1 - y0));
                if (col < 0 || row < 0 || col >= sw || row >= sh)
                    continue;
                float s = data[(int) (row * sw + col)];
                if (Float.isFinite(s)) {
                    sum += s;
                    count++;
                }
            }
        }
        return count >= MIN_COVER * n * n ? (float) (sum / count) : Float.NaN;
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
                          List<String> leftOut) {}

    /** Writes the export into {@code outDir} and returns its manifest. {@code progress} hears 1..n as each movie frame starts. */
    public static JSONObject write(Request r, Path outDir, JSONObject session, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        Files.createDirectories(outDir);
        Grid grid = r.grid;
        int n = r.layers.size();
        JSONArray warnings = new JSONArray(r.leftOut);
        JSONArray frames = new JSONArray();
        Set<String> units = new LinkedHashSet<>();
        Placed[] placed = new Placed[n]; // a slow layer's frame serves several movie frames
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
                    if (placed[k].missing != null)
                        warnings.put(frame.file.getName() + ": no data in the array (" + placed[k].missing + ")");
                }
                units.add(placed[k].unit);
                entries.put(new JSONObject(placed[k].entry.toMap()).put("offset_seconds", (frame.milli - milli) / 1000.));
            }
            String name = String.format(Locale.ROOT, "frame-%04d.fits", f + 1);
            writeFrame(outDir.resolve(name), r, placed, milli, session);
            JSONObject entry = new JSONObject().put("file", name).put("time", Instant.ofEpochMilli(milli).toString()).put("layers", entries);
            if (r.flat)
                entry.put("layer_map", layerMap(name));
            frames.put(entry);
        }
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
            manifest.put("originals", writeOriginals(r, outDir, session, cancelled));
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
            if (v.header().getDoubleValue("EXPTIME", 0) > 0)
                entry.put("exptime", v.header().getDoubleValue("EXPTIME"));
            return new Placed(file, data, v.unit(), meta.getViewpoint(), entry, null);
        } catch (IOException | RuntimeException e) { // FitsException is a RuntimeException here; one unreadable frame is a gap in the movie, not the end of the export
            float[] none = new float[grid.width * grid.height];
            Arrays.fill(none, Float.NaN);
            String why = String.valueOf(e.getMessage());
            return new Placed(file, none, "", null, entry.put("unit", "").put("covered", 0).put("missing", why), why);
        }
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

    /** Each layer's frames that the array was made from, as Send to Python writes them, in originals/n-layer; the folders by layer. */
    private static JSONArray writeOriginals(Request r, Path outDir, JSONObject session, BooleanSupplier cancelled) throws IOException {
        JSONArray out = new JSONArray();
        for (int k = 0; k < r.layers.size(); k++) {
            if (cancelled.getAsBoolean())
                throw new IOException("cancelled");
            Layer layer = r.layers.get(k);
            List<File> used = new ArrayList<>(r.times.stream().map(t -> layer.nearest(t).file).distinct().toList());
            String folder = "originals/" + (k + 1) + "-" + layer.id.name().replaceAll("[^A-Za-z0-9+-]+", "_");
            FitsExport.export(used, outDir.resolve(folder), session, i -> {}, layer.id, ProcessingRecord.identities());
            out.put(folder);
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
