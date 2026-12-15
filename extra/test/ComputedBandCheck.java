package org.helioviewer.jhv.timelines.band;

import org.helioviewer.jhv.timelines.TimelineLayers;
import org.helioviewer.jhv.timelines.draw.DrawController;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * HS-14: a band Studio computed (a light curve, a time-height row) has no catalogue to download
 * it from again, so its values travel in the session: written by Band.serialize, read back by
 * Band.deserialize. A catalogue band writes no values. Each computed type gets its own name, so
 * two light curves never merge into one band.
 */
public final class ComputedBandCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", java.nio.file.Files.createTempDirectory("hfs-computed-band").toString());
        System.setProperty("java.awt.headless", "true");
        DrawController.setGraphSize(800, 400);
        long t0 = 1_767_323_000_000L, m = 600_000L;
        DrawController.setSelectedInterval(t0 - m, t0 + 3 * m);

        BandType type = BandImporter.computedType("mean, sector 60-120 deg", "MSB", new double[]{10, Double.NaN, 30});
        BandType other = BandImporter.computedType("mean, sector 60-120 deg", "MSB", new double[]{10, 30});
        expect("a computed type says so", type.isComputed());
        expect("two computed types never share a name", !type.getName().equals(other.getName()));
        expect("its range covers the data with a margin, NaN ignored (got " + type.getMin() + " to " + type.getMax() + ")",
                type.getMin() < 10 && type.getMin() > 8 && type.getMax() > 30 && type.getMax() < 32);
        expect("its unit is kept", type.getUnitLabel().equals("MSB"));

        Band band = new Band(type, true);
        new TimelineLayers().add(band);
        float[] values = {10.317647f, 24.894118f, 34.358925f};
        long[] dates = {t0, t0 + m, t0 + 2 * m};
        band.addToCache(values, dates);
        JSONObject saved = new JSONObject();
        band.serialize(saved);
        JSONArray data = saved.optJSONArray("data");
        expect("the session entry carries the values", data != null && data.length() == 3);

        Band restored = (Band) Band.deserialize(new JSONObject(saved.toString()));
        JSONObject again = new JSONObject();
        restored.serialize(again);
        JSONArray back = again.optJSONArray("data");
        boolean same = back != null && back.length() == 3;
        for (int i = 0; same && i < 3; i++)
            same = back.getJSONArray(i).getDouble(0) == dates[i] / 1000. && (float) back.getJSONArray(i).getDouble(1) == values[i];
        expect("a restored band has the same times and values: " + back, same);

        JSONObject catalogue = new JSONObject().put("name", "Test").put("baseUrl", "").put("label", "Test").put("unitLabel", "K");
        Band plain = new Band(new BandType(catalogue), true);
        plain.addToCache(values, dates);
        JSONObject plainSaved = new JSONObject();
        plain.serialize(plainSaved);
        expect("a catalogue band writes no values into the session", !plainSaved.has("data"));

        if (failures > 0) {
            System.out.println("ComputedBandCheck: " + failures + " failed");
            System.exit(1);
        }
    }
}
