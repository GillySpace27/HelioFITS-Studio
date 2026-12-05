package org.helioviewer.jhv.display;

import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;

/**
 * The tracking marker must wait at the limb before the extrapolated front leaves it. A radius
 * below zero would draw it on the opposite position angle, so it swept in across the Sun.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.display.TrackerMarkerCheck
 */
public final class TrackerMarkerCheck {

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
            CMETracker.track(milli -> -3.8, milli -> 250); // two hours before onset at 540 km/s
            expect("before onset the marker waits at the limb (" + CMETracker.markerRadius() + ")", CMETracker.markerRadius() == 1);
            expect("the marker keeps the tracked position angle", CMETracker.positionAngleDeg() == 250);
            CMETracker.cancel();
            CMETracker.track(milli -> 6.5, milli -> 250);
            expect("after the limb the marker rides the front (" + CMETracker.markerRadius() + ")", CMETracker.markerRadius() == 6.5);
            CMETracker.cancel();
        });
        System.out.println(failures == 0 ? "TrackerMarkerCheck: all passed" : "TrackerMarkerCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
