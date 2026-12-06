package org.helioviewer.jhv.view.uri;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.LascoBackground;
import org.json.JSONObject;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.fits.header.Compression;
import nom.tam.image.compression.hdu.CompressedImageHDU;
import nom.tam.util.FitsOutputStream;

/**
 * The derived channel opB = sqrt(pB^2 + pB'^2) of a PUNCH polarized cube: planes are found by their
 * OBSLAYR names (never by position), the result is the root of the sum of squares of the two planes
 * read one at a time, a pixel bad in either plane is bad, and a file without those names ignores the
 * request.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.view.uri.OpBPlaneCheck
 */
public final class OpBPlaneCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static final int W = 6, H = 5;

    /** B, pB (negative values, one NaN), pBp, in the order named by labels. */
    private static float[][][] cube(String[] labels) {
        float[][][] data = new float[3][H][W];
        for (int p = 0; p < 3; p++)
            for (int j = 0; j < H; j++)
                for (int i = 0; i < W; i++) {
                    float v = switch (labels[p]) {
                        case "Polar_B" -> 50 + j + i;
                        case "Polar_pB" -> -3 - j * 0.5f + i * 0.25f;
                        default -> 2 + 0.75f * j - i * 0.125f;
                    };
                    data[p][j][i] = v;
                }
        for (int p = 0; p < 3; p++)
            if (labels[p].equals("Polar_pB"))
                data[p][1][1] = Float.NaN;
        return data;
    }

    private static File write(File dir, String name, String[] labels, boolean named, boolean compressed) throws Exception {
        File file = new File(dir, name);
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(cube(labels));
        if (named)
            for (int p = 0; p < 3; p++)
                hdu.getHeader().addValue("OBSLAYR" + (p + 1), labels[p], "layer");
        Fits fits = new Fits();
        if (compressed) {
            CompressedImageHDU c = CompressedImageHDU.fromImageHDU(hdu, W, H, 1);
            c.setCompressAlgorithm(Compression.ZCMPTYPE_GZIP_1);
            c.compress();
            fits.addHDU(c);
        } else {
            fits.addHDU(hdu);
        }
        try (FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(file.toPath()))) {
            fits.write(out);
        }
        fits.close();
        return file;
    }

    private static float[] pixels(FITSData d) {
        return (float[]) d.pixels();
    }

    private static boolean sameBits(float a, float b) {
        return Float.floatToIntBits(a) == Float.floatToIntBits(b);
    }

    /** opB equals sqrt(pB^2 + pBp^2) of the planes read one at a time, bit for bit; BAD where either is NaN. */
    private static boolean opBMatches(File f, int pb, int pbp) throws Exception {
        LascoBackground.Choice c = LascoBackground.Choice.DEFAULT;
        float[] opB = pixels(FITSImage.readData(f, pb, false, c, "opB"));
        float[] a = pixels(FITSImage.readData(f, pb, false, c, "")), b = pixels(FITSImage.readData(f, pbp, false, c, ""));
        for (int i = 0; i < a.length; i++) {
            if (Float.isNaN(a[i]) || Float.isNaN(b[i])) {
                if (opB[i] != Integer.MIN_VALUE)
                    return false;
            } else if (!sameBits(opB[i], (float) Math.sqrt((double) a[i] * a[i] + (double) b[i] * b[i]))) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("hfs-opb").toFile();
        String[] ordered = {"Polar_B", "Polar_pB", "Polar_pBp"}, shuffled = {"Polar_pBp", "Polar_B", "Polar_pB"};
        File plain = write(dir, "a.fits", ordered, true, false);
        File swapped = write(dir, "b.fits", shuffled, true, false);
        File unnamed = write(dir, "c.fits", ordered, false, false);
        File zipped = write(dir, "d.fits", ordered, true, true);

        expect("polarPlanes by name: A is {1, 2}", java.util.Arrays.equals(FITSImage.polarPlanes(headerOf(plain)), new int[]{1, 2}));
        expect("polarPlanes by name: shuffled planes are {2, 0}", java.util.Arrays.equals(FITSImage.polarPlanes(headerOf(swapped)), new int[]{2, 0}));
        expect("polarPlanes: no OBSLAYR cards is null", FITSImage.polarPlanes(headerOf(unnamed)) == null);

        expect("opB equals sqrt(pB^2 + pBp^2) bit for bit, with the NaN pixel bad (named in order)", opBMatches(plain, 1, 2));
        expect("the same for planes in another order", opBMatches(swapped, 2, 0));
        expect("the same through the tile-compressed route", opBMatches(zipped, 1, 2));

        LascoBackground.Choice c = LascoBackground.Choice.DEFAULT;
        float[] viaOpB = pixels(FITSImage.readData(unnamed, 1, false, c, "opB")), plane1 = pixels(FITSImage.readData(unnamed, 1, false, c, ""));
        boolean ignored = viaOpB.length == plane1.length;
        for (int i = 0; ignored && i < plane1.length; i++)
            ignored = sameBits(viaOpB[i], plane1[i]);
        expect("a file without the names ignores derived and gives plane 1", ignored);

        boolean nonNegative = true;
        for (float v : pixels(FITSImage.readData(plain, 1, false, c, "opB")))
            nonNegative &= v >= 0 || v == Integer.MIN_VALUE;
        boolean planeNegative = false;
        for (float v : pixels(FITSImage.readData(plain, 1, false, c, "")))
            planeNegative |= v < 0;
        expect("opB has no negative value while the pB plane does", nonNegative && planeNegative);

        ImageProcessingSettings s = new ImageProcessingSettings(() -> {});
        ImageProcessingSettings.FITSParameters before = s.fitsParameters();
        s.setDerived("opB");
        expect("two parameter sets that differ only in derived are not equal", !before.equals(s.fitsParameters()));
        JSONObject plainJson = new JSONObject();
        new ImageProcessingSettings(() -> {}).serialize(plainJson);
        expect("serialize writes no derived key by default", !plainJson.has("derived"));
        JSONObject json = new JSONObject();
        s.serialize(json);
        ImageProcessingSettings back = new ImageProcessingSettings(() -> {});
        back.fromJson(json);
        expect("opB round-trips", json.optString("derived").equals("opB") && back.fitsParameters().derived().equals("opB"));
        back.fromJson(new JSONObject().put("derived", "nonsense"));
        expect("anything else reads as empty", back.fitsParameters().derived().isEmpty());

        System.out.println(failures == 0 ? "OpBPlaneCheck: all ok" : "OpBPlaneCheck: " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static Header headerOf(File f) throws Exception {
        try (Fits fits = new Fits(f)) {
            var hdus = fits.read();
            for (var h : hdus)
                if (h instanceof CompressedImageHDU c)
                    return c.getImageHeader();
            for (var h : hdus)
                if (h instanceof ImageHDU i && i.getAxes() != null)
                    return i.getHeader();
        }
        throw new IllegalStateException("no image");
    }

    private OpBPlaneCheck() {}
}
