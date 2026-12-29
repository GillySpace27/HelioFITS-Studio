package org.helioviewer.jhv.display;

import java.awt.EventQueue;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.time.JHVTime;

import org.json.JSONArray;

/**
 * Named fronts: the height each gives for a time, from an onset and speed or from measured heights,
 * and a bad list refused without touching the one in force.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.display.CmeFrontsCheck
 */
public final class CmeFrontsCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static void near(String what, double got, double want) {
        expect(what + " (" + got + ", want " + want + ")", Math.abs(got - want) < 0.01);
    }

    private static long t(String s) {
        return new JHVTime(s).milli;
    }

    private static void refused(String what, String json) {
        String before = CmeFronts.toJson().toString();
        try {
            CmeFronts.set(new JSONArray(json));
            expect("refused: " + what, false);
        } catch (IllegalArgumentException e) {
            expect("refused: " + what + ": " + e.getMessage(), before.equals(CmeFronts.toJson().toString()));
        }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        AppInit.loadSpice();

        EventQueue.invokeAndWait(() -> {
            CmeFronts.set(new JSONArray("""
                    [{"name":"speed","position_angle_deg":100,"onset":"2024-01-10T22:30","speed_km_s":695.7},
                     {"name":"measured","position_angle_deg":200,"heights":[{"time":"2024-01-10T20:00","rsun":2},
                      {"time":"2024-01-10T21:00","rsun":4},{"time":"2024-01-10T23:00","rsun":20}]}]"""));
            CmeFronts.Front speed = CmeFronts.get().get(0), measured = CmeFronts.get().get(1);
            near("onset and speed: 2.4 at the onset", speed.height(t("2024-01-10T22:30")), 2.4);
            near("onset and speed: a solar radius every 1000 s", speed.height(t("2024-01-10T22:30") + 10_000_000), 12.4);
            near("heights: the first point", measured.height(t("2024-01-10T20:00")), 2);
            near("heights: straight between two points", measured.height(t("2024-01-10T20:30")), 3);
            near("heights: the middle point", measured.height(t("2024-01-10T21:00")), 4);
            near("heights: the second pair's own speed", measured.height(t("2024-01-10T22:00")), 12);
            near("heights: on at the last pair's speed", measured.height(t("2024-01-11T00:00")), 28);
            near("heights: back at the first pair's speed", measured.height(t("2024-01-10T19:30")), 1);

            String saved = CmeFronts.toJson().toString();
            CmeFronts.set(new JSONArray(saved));
            expect("the list reads back as it was set", saved.equals(CmeFronts.toJson().toString()));
            near("line width: 1 unless given", speed.lineWidth(), 1);
            CmeFronts.set(new JSONArray("[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2025-09-21T20:00\",\"speed_km_s\":5,\"line_width\":2.5}]"));
            near("line width: a fraction is kept", CmeFronts.get().getFirst().lineWidth(), 2.5);
            near("line width: reads back", CmeFronts.toJson().getJSONObject(0).getDouble("line_width"), 2.5);
            CmeFronts.set(new JSONArray(saved));
            for (String bad : new String[]{"0", "-1", "21", "\"thick\""})
                refused("a line width of " + bad, "[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2025-09-21T20:00\",\"speed_km_s\":5,\"line_width\":" + bad + "}]");

            refused("no way to know the height", "[{\"name\":\"a\",\"position_angle_deg\":1}]");
            refused("both ways at once", "[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5,\"heights\":[]}]");
            refused("a speed of 0", "[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":0}]");
            refused("one height", "[{\"name\":\"a\",\"position_angle_deg\":1,\"heights\":[{\"time\":\"2024-01-10T20:00\",\"rsun\":2}]}]");
            refused("heights out of order", "[{\"name\":\"a\",\"position_angle_deg\":1,\"heights\":[{\"time\":\"2024-01-10T20:00\",\"rsun\":2},{\"time\":\"2024-01-10T19:00\",\"rsun\":3}]}]");
            refused("a time that is not one", "[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"soon\",\"speed_km_s\":5}]");
            refused("no position angle", "[{\"name\":\"a\",\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5}]");
            refused("two of one name", "[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5},{\"name\":\"a\",\"position_angle_deg\":2,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5}]");

            expect("markers follow the frame's time when nothing is tracked", CMETracker.markerTime(1234) == 1234);
            CMETracker.setMode(CMETracker.Mode.CROP); // the one mode that acts in the Orthographic view a bare run starts in
            CMETracker.track(500, t("2024-01-10T22:30"), 100);
            expect("and the tracked front's own time when one is", CMETracker.markerTime(1234) != 1234);
            CMETracker.cancel();

            CmeFronts.set(new JSONArray("[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5,\"selected\":true},{\"name\":\"b\",\"position_angle_deg\":2,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5}]"));
            expect("selected is per front, and off unless asked", CmeFronts.isSelected("a") && !CmeFronts.isSelected("b"));
            CmeFronts.toggleSelected("b");
            CmeFronts.toggleSelected("a");
            expect("selecting one leaves the other alone", !CmeFronts.isSelected("a") && CmeFronts.isSelected("b"));
            expect("the selection reads back", CmeFronts.toJson().getJSONObject(1).getBoolean("selected"));

            CmeFronts.set(new JSONArray("[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5,\"label\":false,\"from\":\"2024-01-10T21:00\",\"until\":\"2024-01-10T22:00\"}]"));
            CmeFronts.Front timed = CmeFronts.get().getFirst();
            expect("from and until limit when it is shown", !timed.shownAt(t("2024-01-10T20:59")) && timed.shownAt(t("2024-01-10T21:30")) && !timed.shownAt(t("2024-01-10T22:01")));
            expect("a front without them is always shown, with its name", speed.shownAt(0) && speed.label());
            java.util.List<CmeFronts.Height> path = java.util.List.of(new CmeFronts.Height(t("2024-01-10T20:00"), 2), new CmeFronts.Height(t("2024-01-10T21:00"), 4));
            CmeFronts.put(new CmeFronts.Front("a", 9, path, path));
            CmeFronts.Front swapped = CmeFronts.get().getFirst();
            expect("measuring a front replaces its path and keeps how it is drawn", CmeFronts.get().size() == 1 && swapped.angleDeg() == 9 && !swapped.label()
                    && swapped.until() == timed.until() && CmeFronts.isSelected("a"));
            saved = CmeFronts.toJson().toString();
            CmeFronts.set(new JSONArray(saved));
            CmeFronts.Height a = new CmeFronts.Height(0, 2), b = new CmeFronts.Height(600_000, 3), c = new CmeFronts.Height(9_000_000, 9);
            CmeFronts.Front gappy = new CmeFronts.Front("gap", 0, java.util.List.of(a, b, c), java.util.List.of(a, b, c));
            expect("measured at and between near points, not across a long gap or past the ends", gappy.measuredAt(0) && gappy.measuredAt(300_000)
                    && gappy.measuredAt(9_000_000) && !gappy.measuredAt(3_000_000) && !gappy.measuredAt(-1) && !gappy.measuredAt(9_000_001));
            expect("heights given by hand hold between them", new CmeFronts.Front("hand", 0, java.util.List.of(a, c), java.util.List.of()).measuredAt(3_000_000));
            CmeFronts.set(new JSONArray("[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5,\"color\":\"#ff5ae0\"}]"));
            expect("a colour reads back", "#ff5ae0".equals(CmeFronts.toJson().getJSONObject(0).getString("color")));
            CmeFronts.put(new CmeFronts.Front("a", 9, path, path));
            expect("measuring a front keeps its colour", new java.awt.Color(0xff5ae0).equals(CmeFronts.get().getFirst().color()));
            refused("a colour that is not one", "[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5,\"color\":\"mauve\"}]");
            CmeFronts.set(new JSONArray(saved));
            expect("all of it reads back, the measured points too", saved.equals(CmeFronts.toJson().toString()) && CmeFronts.get().getFirst().points().size() == 2);
            refused("from after until", "[{\"name\":\"a\",\"position_angle_deg\":1,\"onset\":\"2024-01-10T20:00\",\"speed_km_s\":5,\"from\":\"2024-01-10T22:00\",\"until\":\"2024-01-10T21:00\"}]");

            CmeFronts.set(new JSONArray());
            expect("an empty list clears them", CmeFronts.get().isEmpty());
        });
        System.out.println(failures == 0 ? "CmeFrontsCheck: all passed" : "CmeFrontsCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
