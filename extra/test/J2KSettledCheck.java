package org.helioviewer.jhv.view.j2k;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The J2K half of "the scene is settled": a frame shown at a coarse level, or at level 0 before its
 * data is complete, is not what a capture should hold.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.view.j2k.J2KSettledCheck
 */
public final class J2KSettledCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        expect("level 0 with its data complete is settled", J2KView.levelSettled(0, new AtomicBoolean(true)));
        expect("a coarse level is not settled", !J2KView.levelSettled(2, new AtomicBoolean(true)));
        expect("level 0 on incomplete data is not settled", !J2KView.levelSettled(0, new AtomicBoolean(false)));
        expect("a frame with no resolution set yet is not settled", !J2KView.levelSettled(0, null));
        System.out.println(failures == 0 ? "J2KSettledCheck: PASS" : "J2KSettledCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private J2KSettledCheck() {}

}
