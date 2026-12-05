package org.helioviewer.jhv.display;

import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;

/**
 * cmeTrack's hold_after: past the hold, the solve pins the front radius it had at the hold, so the
 * view stops widening, while the marker keeps the real front and runs off the field with it.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.display.TrackerHoldCheck
 */
public final class TrackerHoldCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        AppInit.loadSpice();

        SwingUtilities.invokeAndWait(() -> {
            CMETracker.setMode(CMETracker.Mode.CROP);
            CMETracker.track(milli -> 2 + milli / 3_600_000.0, milli -> 250); // 1 R_sun an hour from 2 R_sun
            CMETracker.setHold(10 * 3_600_000.0);
            expect("before the hold the solve follows the front (" + CMETracker.solveRadius(5 * 3_600_000.0) + ")",
                    CMETracker.solveRadius(5 * 3_600_000.0) == 7);
            expect("after the hold the solve keeps the front at the hold (" + CMETracker.solveRadius(20 * 3_600_000.0) + ")",
                    CMETracker.solveRadius(20 * 3_600_000.0) == 12);
            CMETracker.track(milli -> 2 + milli / 3_600_000.0, milli -> 250);
            expect("a new track starts without a hold", CMETracker.solveRadius(20 * 3_600_000.0) == 22);
            CMETracker.cancel();
        });
        System.out.println(failures == 0 ? "TrackerHoldCheck: all passed" : "TrackerHoldCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
