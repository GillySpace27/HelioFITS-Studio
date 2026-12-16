package org.helioviewer.jhv.image.fourier;

import java.util.Locale;

/**
 * The velocity filter's timing line, which is what HS-22 (velocity filter on the GPU) will be
 * judged on, says what it measured: each stage in seconds, the frames' bytes, and the R16F cube's
 * 2 bytes per cell without int overflow, with a decimal point whatever the machine's locale.
 * The scope doc's own example (docs/sequence-gpu-scope.md: a 1024 x 512 x 256 cube, "268 MB on
 * the GPU") is the reference for the cube size.
 *
 * <p>Run: java -cp bin:extra/test-classes org.helioviewer.jhv.image.fourier.FourierTimingCheck
 */
public final class FourierTimingCheck {

    private static int failures;

    public static void main(String[] args) {
        Locale.setDefault(Locale.GERMANY); // a comma decimal would break anyone parsing the log
        String line = FourierJob.timingLine(245, 1024, 512, 256, 1_400_000_000L, 200_000_000L,
                10_000_000_000L, 1_000_000_000L, 1_700_000_000L, 8_200_000_000L);
        System.out.println("  line: " + line);
        expect("names frames and grid", line.contains("245 frames, grid 1024 x 512 x 256"));
        expect("stages in seconds", line.contains("read and resample 1.40 s") && line.contains("transform 0.20 s")
                && line.contains("back-projection 10.00 s") && line.contains("NaN mask 1.00 s") && line.contains("packing 1.70 s"));
        expect("frames held 8200.0 MB", line.contains("frames held 8200.0 MB"));
        expect("R16F cube of 1024 x 512 x 256 is 268.4 MB (scope doc: 268 MB)", line.contains("R16F cube would be 268.4 MB"));
        String big = FourierJob.timingLine(2, 4096, 4096, 2048, 0, 0, 0, 0, 0, 0);
        expect("4096 x 4096 x 2048 does not overflow: " + big, big.contains("R16F cube would be 68719.5 MB"));
        System.out.println(failures == 0 ? "FourierTimingCheck: PASS" : "FourierTimingCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }
}
