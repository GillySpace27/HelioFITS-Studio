package org.helioviewer.jhv.io;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.json.JSONObject;

import nom.tam.fits.Fits;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsOutputStream;

/**
 * The API picks the image of a multi-image FITS file itself (PlaneChoice), so no modal is needed:
 * an index or a name pins it; none, or a miss, fails at once listing the choices.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.io.PlaneChoiceCheck
 */
public final class PlaneChoiceCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static String refusal(File f, Object image) throws Exception {
        try {
            PlaneChoice.imageParams(f.toURI(), image);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static File write(File dir, String name, int planes) throws Exception {
        File file = new File(dir, name);
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(new float[planes][3][4]);
        String[] names = {"Polar_tB", "Polar_pB", "Polar_pBp"};
        if (planes > 1)
            for (int i = 0; i < planes; i++)
                hdu.getHeader().addValue("OBSLAYR" + (i + 1), names[i], "layer");
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(file.toPath()))) {
            fits.addHDU(hdu);
            fits.write(out);
        }
        return file;
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("planechoice").toFile();
        File cube = write(dir, "cube.fits", 3), plain = write(dir, "plain.fits", 1);

        String none = refusal(cube, null);
        expect("no image on a cube refuses: " + none, none != null && none.contains("1. Polar_tB") && none.contains("3. Polar_pBp"));
        String miss = refusal(cube, "Nope");
        expect("an unknown name refuses and lists: " + miss, miss != null && miss.contains("'Nope'") && miss.contains("2. Polar_pB"));
        expect("an index past the end refuses", refusal(cube, 4) != null);
        expect("index 0 refuses (indexes count from 1)", refusal(cube, 0) != null);

        JSONObject byIndex = PlaneChoice.imageParams(cube.toURI(), 2);
        expect("index 2 is plane 1 (0-based)", byIndex != null && byIndex.getInt("plane") == 1);
        JSONObject byName = PlaneChoice.imageParams(cube.toURI(), "polar_pbp");
        expect("a name matches ignoring case", byName != null && byName.getInt("plane") == 2);
        expect("the params carry the file's names, so the loader sees the product as chosen",
                byName != null && byName.getJSONArray("planes").toList().equals(List.of("Polar_tB", "Polar_pB", "Polar_pBp")));
        expect("a numeric string is an index too", PlaneChoice.imageParams(cube.toURI(), "3").getInt("plane") == 2);
        expect("a single-image file needs no image", PlaneChoice.imageParams(plain.toURI(), null) == null);

        System.out.println(failures == 0 ? "PlaneChoiceCheck: ok" : "PlaneChoiceCheck: " + failures + " FAIL");
        System.exit(failures == 0 ? 0 : 1);
    }
}
