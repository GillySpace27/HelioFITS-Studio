package org.helioviewer.jhv.movie;

import java.util.List;
import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.display.CMETracker;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.time.JHVTime;

/**
 * seekTime with exact=true must land between two frames of the active layer, where setTime snaps
 * to the nearest one; and CMETracker.settle() must end the ease at once so a still never catches
 * the crop mid-way.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.movie.SeekExactCheck
 */
public final class SeekExactCheck {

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

        long t0 = new JHVTime("2012-08-31T19:00:00").milli;
        long half = 30 * 60_000L;
        SwingUtilities.invokeAndWait(() -> {
            // Placeholder frames at 30 min cadence, standing in for an active LASCO C3 layer.
            Layers.setPlaceholderMasterTimes(List.of(new JHVTime(t0), new JHVTime(t0 + half), new JHVTime(t0 + 2 * half)));
            long between = t0 + half + 8 * 60_000L;

            Player.setTime(new JHVTime(between));
            expect("setTime still snaps to the nearest frame", Player.getTime().milli == t0 + half);

            Player.setTimeExact(new JHVTime(between));
            expect("setTimeExact keeps a time between two frames (" + (Player.getTime().milli - t0) + ")",
                    Player.getTime().milli == between);

            Player.setTimeExact(new JHVTime(t0 + 10 * half));
            expect("setTimeExact clamps to the playback range", Player.getTime().milli == t0 + 2 * half);

            CMETracker.setMode(CMETracker.Mode.CROP); // Orthographic, the headless projection, can act on a crop
            CMETracker.track(milli -> 8, milli -> 0);
            Player.setTimeExact(new JHVTime(t0));
            Player.setTimeExact(new JHVTime(t0 + half));
            expect("the ease is mid-way after a seek (the setup is real)", CMETracker.isTracking() && !CMETracker.isSettled());
            CMETracker.settle();
            expect("settle() leaves animMilli at targetMilli", CMETracker.isSettled());
            CMETracker.cancel();
        });
        System.out.println(failures == 0 ? "PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
