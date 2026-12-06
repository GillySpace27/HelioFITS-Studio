package org.helioviewer.jhv.layers;

import java.util.HashSet;
import java.util.Set;

import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageDisplaySettings;
import org.helioviewer.jhv.view.View;
import org.json.JSONObject;

/**
 * Running difference with a delay: the setting's JSON (absent at 1, clamped, old sessions read as 1)
 * and the ring that keeps the frames a layer showed so the one N back can be subtracted.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.layers.DifferenceDelayCheck
 */
public final class DifferenceDelayCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static View.ImageData frame() {
        return new View.ImageData(null, null, null, null, 0);
    }

    public static void main(String[] args) {
        ImageDisplaySettings s = new ImageDisplaySettings();
        expect("a default settings JSON has no differenceDelay key", !s.toJson().has("differenceDelay"));

        s.setDifferenceDelay(5);
        ImageDisplaySettings back = new ImageDisplaySettings();
        back.fromJson(s.toJson());
        expect("delay 5 round-trips", s.toJson().optInt("differenceDelay") == 5 && back.getDifferenceDelay() == 5);

        ImageDisplaySettings c = new ImageDisplaySettings();
        c.fromJson(new JSONObject().put("differenceDelay", 0));
        expect("delay 0 reads as 1", c.getDifferenceDelay() == 1);
        c.fromJson(new JSONObject().put("differenceDelay", 1000));
        expect("delay 1000 reads as the maximum", c.getDifferenceDelay() == ImageDisplaySettings.MAX_DIFFERENCE_DELAY);
        ImageDisplaySettings old = new ImageDisplaySettings();
        old.fromJson(new JSONObject().put("differenceMode", "Running"));
        expect("an old session (Running, no delay) reads as delay 1", old.getDifferenceDelay() == 1
                && old.getDifferenceMode() == ImageDisplaySettings.DifferenceMode.Running);

        DifferenceReference ring = new DifferenceReference();
        View.ImageData[] frames = new View.ImageData[10];
        for (int i = 0; i < 10; i++) {
            frames[i] = frame();
            ring.shown(i * 1000L, frames[i], 4);
        }
        expect("the ring returns the very object shown for a retained frame", ring.at(6000L) == frames[6]);
        expect("a frame beyond the capacity is gone", ring.at(5000L) == null);
        ring.shown(9000L, frames[9], 4);
        expect("showing the same frame again does not push out the oldest", ring.at(6000L) == frames[6]);
        Set<ImageBuffer> retained = new HashSet<>();
        ring.clear();
        expect("clear forgets everything", ring.at(6000L) == null && ring.at(9000L) == null);
        ring.collect(retained);
        expect("a cleared ring retains nothing", retained.isEmpty());

        System.out.println(failures == 0 ? "DifferenceDelayCheck: all ok" : "DifferenceDelayCheck: " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    private DifferenceDelayCheck() {}
}
