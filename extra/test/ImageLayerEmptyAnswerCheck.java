package org.helioviewer.jhv.layers;

import org.helioviewer.jhv.io.FitsRequest;
import org.helioviewer.jhv.io.FitsRequest.Archive;
import org.helioviewer.jhv.time.TimeUtils;

/**
 * The "No data in range" text points a VSO LASCO query at the NRL source, and leaves other
 * archives' text alone. It also says what was asked for and when: "no files for secchi" alone left
 * no way to tell which camera or dates had come back empty.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.layers.ImageLayerEmptyAnswerCheck
 */
public final class ImageLayerEmptyAnswerCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static String text(Archive archive, String level, String product, String version) {
        return ImageLayer.emptyAnswerText(new FitsRequest(archive, level, product, version, 0,
                TimeUtils.parse("2026-01-02T00:00:00"), TimeUtils.parse("2026-01-03T12:30:00")));
    }

    public static void main(String[] args) {
        expect("VSO LASCO gets the hint", text(Archive.VSO, "C2", "LASCO", "").contains("LASCO source (NRL)"));
        expect("VSO AIA has no hint", !text(Archive.VSO, "", "AIA", "171").contains("NRL"));
        expect("PUNCH has no hint", !text(Archive.PUNCH, "3", "CAM", "").contains("NRL"));
        expect("still names archive and product", text(Archive.VSO, "", "AIA", "171").startsWith("VSO answered with no files for AIA 171"));
        String cor2 = text(Archive.VSO, "COR2", "secchi", "");
        expect("names the camera: " + cor2, cor2.contains("secchi COR2 in"));
        expect("names the dates", cor2.contains("2026-01-02T00:00:00 to 2026-01-03T12:30:00 UTC"));
        if (failures > 0)
            System.exit(1);
    }
}
