package org.helioviewer.jhv.io;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import nom.tam.fits.Fits;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsOutputStream;

/**
 * Build from this movie on a PUNCH-style cube (feedback #39: "is not a single 2-D image"). A 3-plane
 * cube 6 x 4 named Polar_B, Polar_pB, Polar_pBp, plane k holding 10^k at every pixel plus a row ramp.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.io.FrameBackgroundCubeCheck
 */
public final class FrameBackgroundCubeCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static final int W = 6, H = 4;

    private static File cube(File dir, String name, float scale) throws Exception {
        float[][][] data = new float[3][H][W];
        for (int k = 0; k < 3; k++)
            for (int j = 0; j < H; j++)
                for (int i = 0; i < W; i++)
                    data[k][j][i] = scale * (float) Math.pow(10, k) + j;
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(data);
        hdu.getHeader().addValue("DATE-OBS", "2025-09-21T20:02:29", "obs");
        hdu.getHeader().addValue("OBSLAYR1", "Polar_B", "");
        hdu.getHeader().addValue("OBSLAYR2", "Polar_pB", "");
        hdu.getHeader().addValue("OBSLAYR3", "Polar_pBp", "");
        File f = new File(dir, name);
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(f.toPath()))) {
            fits.addHDU(hdu);
            fits.write(out);
        }
        return f;
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("hfs-cubebg").toFile();
        File a = cube(dir, "PUNCH copy.fits", 1);

        FrameBackground.Loaded plain = FrameBackground.read(a);
        expect("a cube reads (it was refused as not a single 2-D image): " + plain.width() + " x " + plain.height(),
                plain.width() == W && plain.height() == H);
        expect("plane 0 by default: first pixel 1, last row +3", plain.values()[0] == 1f && plain.values()[(H - 1) * W] == 4f);
        expect("plane 1 is the second image", FrameBackground.read(a, new FrameBackground.Channel(1, false)).values()[0] == 10f);
        expect("plane 2 is the third image", FrameBackground.read(a, new FrameBackground.Channel(2, false)).values()[W * H - 1] == 103f);
        expect("a plane out of range falls back to plane 0", FrameBackground.read(a, new FrameBackground.Channel(9, false)).values()[0] == 1f);
        float want = (float) Math.sqrt(10.0 * 10.0 + 100.0 * 100.0);
        expect("opB is sqrt(pB^2 + pBp^2) from the named planes", Math.abs(FrameBackground.read(a, new FrameBackground.Channel(0, true)).values()[0] - want) < 1e-3);

        List<MovieBackground.Source> sources = new ArrayList<>();
        for (int k = 0; k < 3; k++)
            sources.add(new MovieBackground.Source(cube(dir, "f" + k + ".fits", 1 + k), 1_000_000L * k));
        MovieBackground.Recipe recipe = new MovieBackground.Recipe(org.helioviewer.jhv.image.fourier.TemporalRank.Spec.rank(1), 10_000_000L, 1_000_000L,
                MovieBackground.Scope.WHOLE_VIDEO, new FrameBackground.Channel(1, false));
        File manifest = MovieBackground.build(sources, recipe, new File(dir, "set"), n -> {});
        expect("a movie of cubes builds a set", manifest.isFile());
        MovieBackground.Series series = MovieBackground.readManifest(manifest.getPath());
        float v = FrameBackground.read(series.file(0)).values()[0];
        expect("the lowest of the frames' plane 1 (10, 20, 30) is 10: " + v, v == 10f);

        if (failures > 0)
            System.exit(1);
    }
}
