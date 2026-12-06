package org.helioviewer.jhv.view.uri;

import java.io.File;
import java.nio.file.Files;

import org.helioviewer.jhv.io.LascoBackground;

import nom.tam.fits.Fits;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsOutputStream;

/**
 * A background file taken off a frame that is not LASCO: one file, or a dated pair blended in time.
 * Frames are small synthetic float images with DATE-OBS and BUNIT and no LASCO cards.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.view.uri.FrameBackgroundCheck
 */
public final class FrameBackgroundCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static final int W = 6, H = 4;

    private static File write(File dir, String name, int w, int h, float base, String date, String bunit, boolean nan) throws Exception {
        float[][] data = new float[h][w];
        for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++)
                data[j][i] = base + j * 0.5f + i * 0.25f;
        if (nan)
            data[1][2] = Float.NaN;
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(data);
        if (date != null)
            hdu.getHeader().addValue("DATE-OBS", date, "obs");
        if (bunit != null)
            hdu.getHeader().addValue("BUNIT", bunit, "unit");
        File f = new File(dir, name);
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(Files.newOutputStream(f.toPath()))) {
            fits.addHDU(hdu);
            fits.write(out);
        }
        return f;
    }

    private static FITSData read(File frame, LascoBackground.Choice c, boolean on) throws Exception {
        return FITSImage.readData(frame, 0, on, c);
    }

    private static float[] px(FITSData d) {
        return (float[]) d.pixels();
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("hfs-framebg").toFile();
        File frame = write(dir, "frame.fits", W, H, 100, "2026-04-21T12:00:00", "W", true);
        File bg = write(dir, "bg.fits", W, H, 40, "2026-04-21T00:00:00", "W", false);
        LascoBackground.Choice file = new LascoBackground.Choice(LascoBackground.Mode.LOCAL_FILE, bg.getPath(), "");

        float[] plain = px(read(frame, LascoBackground.Choice.DEFAULT, true)), sub = px(read(frame, file, true));
        boolean exact = true;
        for (int j = 0; j < H; j++)
            for (int i = 0; i < W; i++) {
                int k = j * W + i;
                float want = k == 1 * W + 2 ? Integer.MIN_VALUE : (float) ((100 + j * 0.5f + i * 0.25f) - (40 + j * 0.5f + i * 0.25f));
                exact &= Float.floatToIntBits(sub[k]) == Float.floatToIntBits(want);
            }
        expect("frame minus background bit for bit, a NaN in the frame is the bad-pixel sentinel", exact);

        float[] off = px(read(frame, file, false));
        boolean same = true;
        for (int k = 0; k < plain.length; k++)
            same &= Float.floatToIntBits(plain[k]) == Float.floatToIntBits(off[k]) || (Float.isNaN(plain[k]) && Float.isNaN(off[k]));
        expect("the default choice, and subtraction off, give the frame as it is", same && plain[3] == 100.75f);

        File small = write(dir, "small.fits", 3, 3, 40, "2026-04-21T00:00:00", "W", false);
        FITSData wrong = read(frame, new LascoBackground.Choice(LascoBackground.Mode.LOCAL_FILE, small.getPath(), ""), true);
        expect("a background of another size is not subtracted, and the note names both sizes",
                px(wrong)[3] == 100.75f && wrong.background().note() != null && wrong.background().note().contains("3 x 3") && wrong.background().note().contains("6 x 4"));

        File dayA = write(dir, "a.fits", W, H, 10, "2026-04-21T00:00:00", "W", false);
        File dayB = write(dir, "b.fits", W, H, 50, "2026-04-22T00:00:00", "W", false);
        File quarter = write(dir, "quarter.fits", W, H, 100, "2026-04-21T06:00:00", "W", false);
        LascoBackground.Choice pair = new LascoBackground.Choice(LascoBackground.Mode.LOCAL_PAIR, dayA.getPath(), dayB.getPath());
        float got = px(read(quarter, pair, true))[0];
        expect("a frame a quarter of the way along a pair gets 0.75 A + 0.25 B: " + got, Math.abs(got - (100 - (0.75f * 10 + 0.25f * 50))) < 1e-4);
        File before = write(dir, "before.fits", W, H, 100, "2026-04-20T00:00:00", "W", false);
        FITSData early = read(before, pair, true);
        expect("a frame before the pair gets the earlier file, and says so", Math.abs(px(early)[0] - (100 - 10)) < 1e-4 && early.background().note() != null);

        File odd = write(dir, "odd.fits", W, H, 40, "2026-04-21T00:00:00", "DN", false);
        FITSData unit = read(frame, new LascoBackground.Choice(LascoBackground.Mode.LOCAL_FILE, odd.getPath(), ""), true);
        expect("a BUNIT mismatch is said and still subtracted", unit.background().note() != null && unit.background().note().contains("BUNIT") && px(unit)[0] == 60f);

        System.out.println(failures == 0 ? "FrameBackgroundCheck: all ok" : "FrameBackgroundCheck: " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    private FrameBackgroundCheck() {}
}
