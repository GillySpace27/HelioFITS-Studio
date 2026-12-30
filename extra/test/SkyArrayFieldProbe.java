package org.helioviewer.jhv.gui;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.io.SkyArray;
import org.helioviewer.jhv.time.JHVTime;

/** Lets SkyArrayCheck, which lives beside SkyArray, reach the package-private arithmetic of {@link SkyArrayExport}. Not a check itself. */
public final class SkyArrayFieldProbe {

    public static SkyArray.Grid view(double height, double aspect, double tx, double ty, int longSide) {
        return SkyArrayExport.viewGrid(height, aspect, tx, ty, longSide);
    }

    /** Two observers {@code deg} apart at one time. */
    public static double apart(double deg) {
        Position earth = new Position(new JHVTime(0), 215, 0.3, 0.1);
        return org.helioviewer.jhv.io.SkyArray.apart(earth, earth, new Position(new JHVTime(0), 200, 0.3 + Math.toRadians(deg), 0.1), earth);
    }

    /** Earth now and Earth {@code hours} later. */
    public static double earthLater(double hours) {
        JHVTime t = new JHVTime("2026-03-01T00:00:00"), later = new JHVTime(t.milli + (long) (hours * 3600_000));
        Position a = Sun.getEarth(t), b = Sun.getEarth(later);
        return org.helioviewer.jhv.io.SkyArray.apart(a, a, b, b);
    }

    public static java.nio.file.Path folder(java.nio.file.Path parent, String name) throws java.io.IOException {
        return SkyArrayExport.folder(parent, name);
    }

    private SkyArrayFieldProbe() {}
}
