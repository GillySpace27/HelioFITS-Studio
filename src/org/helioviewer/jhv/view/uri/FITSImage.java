package org.helioviewer.jhv.view.uri;

import java.io.File;
import java.io.IOException;
import java.nio.Buffer;
import java.util.Arrays;
import java.util.List;

import javax.annotation.Nullable;

import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.FrameBackground;
import org.helioviewer.jhv.io.LascoBackground;
import org.helioviewer.jhv.view.ClipSet;

import com.google.common.escape.Escaper;
import com.google.common.xml.XmlEscapers;

import nom.tam.fits.BasicHDU;
import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.HeaderCard;
import nom.tam.fits.ImageHDU;
import nom.tam.fits.header.Standard;
import nom.tam.image.compression.hdu.CompressedImageHDU;
import nom.tam.util.Cursor;

public final class FITSImage {

    private static final int BAD_PIXEL = Integer.MIN_VALUE;

    private FITSImage() {}

    public static URIView.SourceInfo readInfo(File file, int plane) throws Exception {
        return readInfo(file, plane, true);
    }

    /** @param subtractBackground take a LASCO frame's monthly background off; the clip set is sampled after it */
    public static URIView.SourceInfo readInfo(File file, int plane, boolean subtractBackground) throws Exception {
        return readInfo(file, plane, subtractBackground, LascoBackground.Choice.DEFAULT);
    }

    /** @param background where that background comes from: NRL's monthly images or the user's own files */
    public static URIView.SourceInfo readInfo(File file, int plane, boolean subtractBackground, LascoBackground.Choice background) throws Exception {
        return readInfo(file, plane, subtractBackground, background, "");
    }

    /** @param derived "" or "opB": see {@link #polarPlanes} */
    public static URIView.SourceInfo readInfo(File file, int plane, boolean subtractBackground, LascoBackground.Choice background, String derived) throws Exception {
        FITSData data = readData(file, plane, subtractBackground, background, derived);
        return new URIView.SourceInfo(getHeaderAsXML(data.header()), data.width(), data.height(), null,
                data.calculateClipSet(), planeLabels(data.header()), data.pixels() instanceof byte[]);
    }

    /** The names of the images the file holds, header only; empty for a single image. */
    public static List<String> planeNames(File file) throws Exception {
        try (Fits f = new Fits(file)) {
            return planeLabels(imageHeader(findHDU(f)));
        }
    }

    public static ImageBuffer decode(File file, ImageFilter filter, ImageProcessingSettings.FITSParameters state, @Nullable ClipSet.Range clipRange) throws Exception {
        return readData(file, state.plane(), state.subtractBackground(), state.background(), state.derived()).decode(filter, state, clipRange);
    }

    /** As decode, with the frame reduced by exact f x f block means (BlockMean); filtered: the filter runs first, on the full grid. */
    public static ImageBuffer decode(File file, ImageFilter filter, ImageProcessingSettings.FITSParameters state, @Nullable ClipSet.Range clipRange,
                                     int blockFactor, boolean filtered) throws Exception {
        return readData(file, state.plane(), state.subtractBackground(), state.background(), state.derived())
                .decode(filter, state, clipRange, blockFactor, filtered);
    }

    static FITSData readData(File file, int plane) throws Exception { // package-private for FrameBench's stage timing
        return readData(file, plane, true);
    }

    static FITSData readData(File file, int plane, boolean subtractBackground) throws Exception {
        return readData(file, plane, subtractBackground, LascoBackground.Choice.DEFAULT);
    }

    static FITSData readData(File file, int plane, boolean subtractBackground, LascoBackground.Choice background) throws Exception {
        return readData(file, plane, subtractBackground, background, "");
    }

    static FITSData readData(File file, int plane, boolean subtractBackground, LascoBackground.Choice background, String derived) throws IOException {
        org.helioviewer.jhv.activity.Activity.event(org.helioviewer.jhv.activity.Activity.Kind.DISK, "fits", "read " + file.getName() + " plane " + plane);
        try (Fits f = new Fits(file)) {
            BasicHDU<?> hdu = findHDU(f);
            Header header = imageHeader(hdu);
            int[] axes = imageAxes(header);
            // A plane out of range is a stale setting (a cube's layer count remembered against a
            // plain image, or a different product), not a reason to refuse the file.
            int planes = planeCount(header);
            Object pixels = readFlatPixels(hdu, axes, plane < 0 || plane >= planes ? 0 : plane);
            boolean hasBlank = header.containsKey(Standard.BLANK);
            long blank = hasBlank ? header.getLongValue(Standard.BLANK) : 0;
            double bzero = header.getDoubleValue(Standard.BZERO, 0);
            double bscale = header.getDoubleValue(Standard.BSCALE, 1);
            if (!(pixels instanceof byte[]) && (!Double.isFinite(bzero) || !Double.isFinite(bscale)))
                throw new IOException("Invalid FITS BZERO/BSCALE");

            int[] polar = ImageProcessingSettings.OPB.equals(derived) ? polarPlanes(header) : null;
            if (polar != null) {
                // opB = sqrt(pB^2 + pB'^2), from the two planes the file names, in physical values.
                // The planes are found by OBSLAYR name and never by position, and a pixel that is
                // blank, NaN or infinite in either is bad in the result.
                Object a = readFlatPixels(hdu, axes, polar[0]), b = readFlatPixels(hdu, axes, polar[1]);
                int count = axes[0] * axes[1];
                float[] opB = new float[count];
                for (int i = 0; i < count; i++) {
                    double x = rawAt(a, i), y = rawAt(b, i);
                    if (Double.isNaN(x) || Double.isNaN(y) || (hasBlank && (x == blank || y == blank))) {
                        opB[i] = BAD_PIXEL;
                        continue;
                    }
                    x = bzero + x * bscale;
                    y = bzero + y * bscale;
                    double v = Math.sqrt(x * x + y * y);
                    opB[i] = Double.isFinite(v) ? (float) v : BAD_PIXEL;
                }
                pixels = opB;
                hasBlank = false; // bad pixels already carry the BAD_PIXEL sentinel
                bzero = 0;
                bscale = 1;
            }

            // The background comes off here, in DN and before anything is normalized, because that is
            // the only place the numbers still mean what the instrument measured. Doing it later, on
            // display values each frame scaled to its own min and max, would subtract a different
            // quantity from every frame. The result is DN per second, so the frames of a movie are
            // also finally on one photometric footing.
            // The layer can turn it off (its Background section), and then the frame is the archive's
            // product as served, in DN; the request rides along either way so the switch and the
            // preview know there is a background to speak of.
            LascoBackground.Request request = LascoBackground.Request.of(header, axes[1], axes[0]);
            boolean provisional = false;
            boolean subtracted = false;
            String note = null;
            if (request != null && subtractBackground) {
                try {
                    LascoBackground.Result result = request.resolve(background);
                    Object minus = result == null ? null : subtractBackground(header, pixels, request, hasBlank, blank, bzero, bscale, result.perSecond());
                    if (minus != null) {
                        pixels = minus;
                        hasBlank = false; // blank pixels already carry the BAD_PIXEL sentinel
                        bzero = 0;
                        bscale = 1;
                        subtracted = true;
                        note = result.note();
                    }
                } catch (LascoBackground.Unavailable e) {
                    // Decode the frame as it is so the layer keeps showing, but say so on the buffer: a
                    // frame missing a correction it should have had must not be cached as finished.
                    provisional = true;
                } catch (LascoBackground.Refused e) {
                    // A local file that cannot be used: shown as served, and cached, since reading it
                    // again gives the same answer. Choosing another file changes the key.
                    note = e.getMessage();
                }
            }

            // Any other FITS frame can have a background of the user's own file or dated pair, one built
            // from the movie, or its archive's taken off, in the frame's physical values. Only an explicit
            // choice does anything here: the default is LASCO's, which means nothing for another frame.
            if (request == null && subtractBackground && !(pixels instanceof byte[]) && (background.mode() == LascoBackground.Mode.ARCHIVE || background.mode().local() && !background.fileA().isEmpty())) {
                try {
                    LascoBackground.Result result = FrameBackground.resolve(header, axes[1], axes[0], background);
                    pixels = subtractPlain(pixels, axes[0] * axes[1], hasBlank, blank, bzero, bscale, result.perSecond());
                    hasBlank = false; // blank pixels already carry the BAD_PIXEL sentinel
                    bzero = 0;
                    bscale = 1;
                    subtracted = true;
                    note = result.note();
                } catch (LascoBackground.Unavailable e) {
                    provisional = true; // as for LASCO above
                } catch (LascoBackground.Refused e) {
                    note = e.getMessage(); // shown as served; the cache key changes with the choice
                }
            }

            float min = header.getFloatValue("HV_DMIN", Float.MAX_VALUE);
            float max = header.getFloatValue("HV_DMAX", Float.MAX_VALUE);
            ClipSet.Range headerRange = min == Float.MAX_VALUE || max == Float.MAX_VALUE ? null : new ClipSet.Range(min, max);
            return new FITSData(header, pixels, axes[1], axes[0], hasBlank, blank, bzero, bscale, headerRange, provisional,
                    new FITSData.Background(request, subtracted, background.mode().local(), note));
        }
    }

    /**
     * LASCO frame minus its monthly background, in DN per second, or null to leave the frame alone.
     *
     * <p>Returns a float array so the existing float path does the sampling and normalization: the
     * background is a per-pixel offset in physical units, which is exactly what BZERO and BSCALE
     * have already been applied to produce.
     */
    @Nullable
    private static Object subtractBackground(Header header, Object pixels, LascoBackground.Request request,
                                             boolean hasBlank, long blank, double bzero, double bscale, float[] background) {
        double exposure = header.getDoubleValue("EXPTIME", 0);
        if (!(exposure > 0))
            return null;

        int count = request.width() * request.height();
        return subtractPerSecond(header, pixels, count, hasBlank, blank, bzero, bscale, exposure, background);
    }

    /**
     * The subtraction itself, given the background: DN per second, blank and NaN pixels as
     * BAD_PIXEL. Separate from subtractBackground so a check can run it on a synthetic header
     * without fetching a background from NRL.
     */
    static float[] subtractPerSecond(Header header, Object pixels, int count, boolean hasBlank, long blank,
                                     double bzero, double bscale, double exposure, float[] background) {
        // The CCD bias, in DN, as the header records it. The monthly backgrounds carry none, so without
        // this every subtracted frame kept OFFSET / EXPTIME as a pedestal (LascoBackgroundSubtractionCheck).
        double offset = header.getDoubleValue("OFFSET", 0);
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            double raw = rawAt(pixels, i);
            if (Double.isNaN(raw) || (hasBlank && raw == blank) || Float.isNaN(background[i])) {
                out[i] = BAD_PIXEL;
                continue;
            }
            out[i] = (float) lascoPerSecond(raw, bzero, bscale, offset, exposure, background[i]);
        }
        return out;
    }

    /** Frame minus background in the frame's physical values; a blank or NaN pixel in either is the bad-pixel sentinel. */
    static float[] subtractPlain(Object pixels, int count, boolean hasBlank, long blank, double bzero, double bscale, float[] background) {
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            double raw = rawAt(pixels, i);
            if (Double.isNaN(raw) || (hasBlank && raw == blank) || Float.isNaN(background[i])) {
                out[i] = BAD_PIXEL;
                continue;
            }
            out[i] = (float) (bzero + raw * bscale - background[i]);
        }
        return out;
    }

    /** One LASCO pixel in DN per second with its background removed: (BZERO + raw * BSCALE - OFFSET) / EXPTIME - background. */
    static double lascoPerSecond(double raw, double bzero, double bscale, double offset, double exposure, double background) {
        return (bzero + raw * bscale - offset) / exposure - background;
    }

    private static double rawAt(Object pixels, int i) {
        return switch (pixels) {
            case short[] p -> p[i];
            case int[] p -> p[i];
            case float[] p -> p[i];
            case double[] p -> p[i];
            default -> Double.NaN;
        };
    }

    /**
     * The indexes of the planes a PUNCH polarized cube names Polar_pB and Polar_pBp (OBSLAYRn), as
     * {pB, pBp}, or null when either name is absent. By name, never by position.
     */
    @Nullable
    public static int[] polarPlanes(Header header) {
        List<String> labels = planeLabels(header);
        int pb = labels.indexOf("Polar_pB"), pbp = labels.indexOf("Polar_pBp");
        return pb < 0 || pbp < 0 ? null : new int[]{pb, pbp};
    }

    /** True when the file is a PUNCH polarized cube that has both planes opB is built from. */
    public static boolean hasPolarPlanes(List<String> planeNames) {
        return planeNames.contains("Polar_pB") && planeNames.contains("Polar_pBp");
    }

    private static BasicHDU<?> findHDU(Fits fits) throws IOException {
        BasicHDU<?>[] hdus = fits.read();
        // this is cumbersome
        for (BasicHDU<?> hdu : hdus) {
            if (hdu instanceof CompressedImageHDU) {
                return hdu;
            }
        }
        for (BasicHDU<?> hdu : hdus) {
            if (hdu instanceof ImageHDU ihdu && ihdu.getAxes() != null /* might be an extension */) {
                return ihdu;
            }
        }
        throw new IOException("No image found");
    }

    private static Header imageHeader(BasicHDU<?> hdu) throws IOException {
        if (hdu instanceof CompressedImageHDU chdu) {
            return chdu.getImageHeader();
        } else {
            return hdu.getHeader();
        }
    }

    /**
     * The image's own two axes. Anything beyond them is a stack of such images; see {@link #planeCount}.
     *
     * <p>This used to insist on NAXIS == 2, which refused every polarized PUNCH product outright:
     * PTM and CTM are 4096 x 4096 x 3, the B / pB / pBp triplet, and the refusal arrived two
     * milliseconds after the file was opened.
     */
    private static int[] imageAxes(Header header) throws IOException {
        if (header.getIntValue("NAXIS", 0) < 2)
            throw new IOException("Not a FITS image: fewer than two axes");
        int[] axes = {header.getIntValue("NAXIS2", 0), header.getIntValue("NAXIS1", 0)};
        if (axes[0] <= 0 || axes[1] <= 0)
            throw new IOException("Unusable FITS image size: NAXIS1 x NAXIS2 = " + axes[1] + " x " + axes[0]);
        return axes;
    }

    /** How many images the file holds at that size: 1 for a plain image, NAXIS3 x NAXIS4 ... for a cube. */
    private static int planeCount(Header header) {
        int planes = 1;
        for (int axis = 3, nAxis = header.getIntValue("NAXIS", 0); axis <= nAxis; axis++)
            planes *= Math.max(1, header.getIntValue("NAXIS" + axis, 1));
        return planes;
    }

    /**
     * One label per plane, or an empty list when the file holds a single image.
     *
     * <p>PUNCH names the layers of its cubes: OBSLAYR1 = "Polar_B", OBSLAYR2 = "Polar_pB",
     * OBSLAYR3 = "Polar_pBp" (read from PUNCH_L3_PTM_20260421000230_v0l.fits). A file that names
     * nothing gets ordinals, which is still enough to choose by.
     */
    static List<String> planeLabels(Header header) {
        int planes = planeCount(header);
        if (planes < 2)
            return List.of();
        String[] labels = new String[planes];
        for (int i = 0; i < planes; i++) {
            String named = header.getStringValue("OBSLAYR" + (i + 1));
            labels[i] = named == null || named.isBlank() ? "Plane " + (i + 1) : named.trim();
        }
        return List.of(labels);
    }

    @SuppressWarnings("deprecation")
    private static Object readFlatPixels(BasicHDU<?> hdu, int[] axes, int plane) throws IOException {
        int count = axes[0] * axes[1];
        if (hdu instanceof CompressedImageHDU chdu) {
            // A compressed cube decompresses whole and flat, plane-major, so the requested plane is
            // a slice of it. Asking unwrap for one plane more than we want is also the bounds check.
            Object all = unwrapPixelBuffer(chdu.getUncompressedData(), count * (plane + 1));
            removeHalfQuantum(chdu, all, axes, plane);
            return plane == 0 && java.lang.reflect.Array.getLength(all) == count ? all : slice(all, plane * count, count);
        } else if (hdu instanceof ImageHDU ihdu) {
            int nAxis = ihdu.getHeader().getIntValue("NAXIS", 2);
            if (nAxis == 2)
                return ihdu.getData().getTiler().getTile(new int[]{0, 0}, axes);
            // ponytail: the tiler indexes the cube's axes slowest first, so one plane is a 1-deep
            // tile of a three-axis cube. Deeper uncompressed cubes are rejected rather than
            // guessed at; no instrument in hand writes one.
            if (nAxis > 3)
                throw new IOException("Uncompressed FITS cubes deeper than three axes are not supported (NAXIS = " + nAxis + ')');
            return ihdu.getData().getTiler().getTile(new int[]{plane, 0, 0}, new int[]{1, axes[0], axes[1]});
        } else {
            throw new IOException("Unsupported FITS HDU: " + hdu.getClass().getSimpleName());
        }
    }

    /**
     * nom-tam-fits 1.22.0 unquantizes a float image that is not dithered (ZQUANTIZ = NO_DITHER) as
     * (i + 0.5) * ZSCALE + ZZERO; the 0.5 belongs to subtractive dithering only. The FITS convention
     * (and astropy, cfitsio) give i * ZSCALE + ZZERO, so every such pixel came out half a quantum high.
     * Seen on PUNCH L3 (CAM, PTM), where the quantum is about 1e-16 on pixels of 1e-15 to 3e-11.
     * Only the requested plane is in {@code all} from index plane * count; tiles whose ZSCALE is 0
     * (lossless fallback rows) are left alone. Remove this when the library is fixed. FitsExport's
     * physical reader (Send to Python, the HS-14 analysis tools) corrects its pixels with this too.
     */
    public static void removeHalfQuantum(CompressedImageHDU chdu, Object all, int[] axes, int plane) throws nom.tam.fits.FitsException {
        Header th = chdu.getHeader();
        if (!(all instanceof float[]) && !(all instanceof double[]))
            return;
        String quantiz = th.getStringValue("ZQUANTIZ");
        if (quantiz != null && !quantiz.trim().equalsIgnoreCase("NO_DITHER"))
            return;
        int col = -1, zcol = -1;
        for (int i = 1, n = th.getIntValue("TFIELDS", 0); i <= n; i++) {
            String name = th.getStringValue("TTYPE" + i);
            if ("ZSCALE".equalsIgnoreCase(name))
                col = i - 1;
            else if ("ZZERO".equalsIgnoreCase(name))
                zcol = i - 1;
        }
        if (col < 0)
            return;
        double[] scale = (double[]) chdu.getData().getColumn(col);
        // Null pixels: the integer ZBLANK (or BLANK) dequantizes to NaN in astropy and cfitsio, but the
        // library returns it as a finite value ((blank + 0.5) * ZSCALE + ZZERO), so a CCOR2 image lost
        // every NaN. Match by value, within a quarter quantum, before the half quantum comes off.
        boolean hasBlank = zcol >= 0 && (th.containsKey("ZBLANK") || th.containsKey("BLANK"));
        double blank = th.containsKey("ZBLANK") ? th.getDoubleValue("ZBLANK") : th.getDoubleValue("BLANK", 0);
        double[] zero = hasBlank ? (double[]) chdu.getData().getColumn(zcol) : null;
        int h = axes[0], w = axes[1];
        int t1 = Math.max(1, th.getIntValue("ZTILE1", w)), t2 = Math.max(1, th.getIntValue("ZTILE2", 1)), t3 = Math.max(1, th.getIntValue("ZTILE3", 1));
        int nx = (w + t1 - 1) / t1, ny = (h + t2 - 1) / t2;
        long base = (long) plane * w * h;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int tile = (plane / t3) * nx * ny + (y / t2) * nx + x / t1;
                double q = tile < scale.length ? 0.5 * scale[tile] : 0;
                if (q == 0)
                    continue;
                int i = (int) (base + (long) y * w + x);
                if (hasBlank && tile < zero.length) {
                    double v = all instanceof float[] f ? f[i] : ((double[]) all)[i];
                    if (Math.abs(v - ((blank + 0.5) * scale[tile] + zero[tile])) < 0.5 * q) {
                        if (all instanceof float[] f)
                            f[i] = Float.NaN;
                        else
                            ((double[]) all)[i] = Double.NaN;
                        continue;
                    }
                }
                if (all instanceof float[] f) {
                    if (f[i] != 0) // exactly 0 is how the library returns a blank pixel; not a quantized value
                        f[i] = (float) (f[i] - q);
                } else if (((double[]) all)[i] != 0) {
                    ((double[]) all)[i] -= q;
                }
            }
        }
    }

    private static Object slice(Object all, int from, int count) throws IOException {
        return switch (all) {
            case byte[] p -> Arrays.copyOfRange(p, from, from + count);
            case short[] p -> Arrays.copyOfRange(p, from, from + count);
            case int[] p -> Arrays.copyOfRange(p, from, from + count);
            case long[] p -> Arrays.copyOfRange(p, from, from + count);
            case float[] p -> Arrays.copyOfRange(p, from, from + count);
            case double[] p -> Arrays.copyOfRange(p, from, from + count);
            default -> throw new IOException("Unsupported FITS pixel type: " + all.getClass().getSimpleName());
        };
    }

    private static Object unwrapPixelBuffer(Buffer buffer, int expectedPixels) throws IOException {
        if (!buffer.hasArray() || buffer.arrayOffset() != 0 || buffer.position() != 0 || buffer.remaining() < expectedPixels) {
            throw new IOException("Unsupported compressed FITS pixel buffer: " + buffer.getClass().getSimpleName());
        }
        return buffer.array();
    }

    private static final String nl = System.lineSeparator();
    private static final Escaper XML_CONTENT_ESCAPER = XmlEscapers.xmlContentEscaper();
    private static final Escaper XML_ATTRIBUTE_ESCAPER = XmlEscapers.xmlAttributeEscaper();

    private static String getHeaderAsXML(Header header) {
        StringBuilder builder = new StringBuilder("<meta>" + nl + "<fits>" + nl);

        for (Cursor<String, HeaderCard> iter = header.iterator(); iter.hasNext(); ) {
            HeaderCard headerCard = iter.next();
            String key = headerCard.getKey().trim();
            if ("END".equals(key))
                continue;
            key = key.isEmpty() ? "COMMENT" : key.replace("$", "-"); // allow illegal keyword character in FITS saved by IDL

            String value = headerCard.getValue();
            String val = value == null ? "" : XML_CONTENT_ESCAPER.escape(value);
            String comment = headerCard.getComment();
            String com = comment == null ? "" : " comment=\"" + XML_ATTRIBUTE_ESCAPER.escape(comment) + "\"";

            builder.append('<').append(key).append(com).append('>').append(val).append("</").append(key).append('>').append(nl);
        }
        builder.append("</fits>").append(nl).append("</meta>");
        return builder.toString();
    }
}
