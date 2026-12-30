package org.helioviewer.jhv.identify;

import java.util.List;

/**
 * When Identify's comets are looked up at JPL. While a layer loads, the movie starts and ends at the
 * current time (Player.getMovieStart), so its range is empty and moves with the clock; every step
 * counted as a new movie and was asked about at once, as fast as the last answer came back.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.identify.CometSkyAskCheck
 */
public final class CometSkyAskCheck {

    private static final long HOUR = 3_600_000L;

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        // 44 s of a movie that is loading while it plays: the current time steps on, JPL answers with a failure
        CometSky.State s = null;
        int asked = 0;
        for (long now = 0; now < 44_000; now += 600) {
            long current = now * 1000;
            if (CometSky.due(s, current, current, now)) {
                asked++;
                s = failed(current, current, now);
            }
        }
        expect("a loading movie is not asked about (" + asked + " searches in 44 s)", asked == 0);

        expect("a movie with a range is asked about", CometSky.due(null, 0, HOUR, 0));
        CometSky.State found = new CometSky.State(CometSky.key(0, HOUR), List.of(), 0, false);
        expect("an answered movie is not asked about again", !CometSky.due(found, 0, HOUR, 24 * HOUR));
        expect("another movie is asked about at once after an answer", CometSky.due(found, 0, 2 * HOUR, 1));

        CometSky.State none = failed(0, HOUR, 0);
        expect("after a failure the same movie waits five minutes", !CometSky.due(none, 0, HOUR, 299_999) && CometSky.due(none, 0, HOUR, 300_000));
        expect("after a failure another movie waits half a minute", !CometSky.due(none, 0, 2 * HOUR, 29_999) && CometSky.due(none, 0, 2 * HOUR, 30_000));

        if (failures > 0)
            System.exit(1);
    }

    private static CometSky.State failed(long start, long end, long at) {
        return new CometSky.State(CometSky.key(start, end), List.of(), at, true);
    }

    private CometSkyAskCheck() {}
}
