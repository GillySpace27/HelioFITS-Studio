package org.helioviewer.jhv.timelines.band;

import java.awt.EventQueue;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.timelines.TimelineLayers;
import org.helioviewer.jhv.timelines.Timelines;
import org.helioviewer.jhv.timelines.draw.DrawController;

import org.json.JSONArray;
import org.json.JSONObject;

public final class BandImporter {

    public static void loadBand(JSONObject jo) {
        boolean fullResolution = jo.optBoolean("fullResolution", false);
        Task.submitBackground("band", new BandLoad(jo), data -> acceptData(data, fullResolution), BandImporter::onFailure);
    }

    public static void loadHapi(URI uri) {
        Task.submitBackground(uri.toString(), () -> BandReaderHapi.readUri(uri), BandImporter::acceptData,
                BandImporter::onFailure);
    }

    public static void loadCdf(URI uri) throws Exception {
        long[] range = loadCdfRange(uri);
        EventQueue.invokeLater(() -> DrawController.setSelectedInterval(range[0], range[1]));
    }

    /** Adds the file's bands and returns its {first, last} time; the caller picks the selected interval. */
    public static long[] loadCdfRange(URI uri) throws Exception {
        List<BandData> bands = BandReaderCdf.read(uri);
        if (bands.isEmpty() || bands.getFirst().dates().length == 0)
            throw new Exception("No timeline data found in " + uri.getPath());
        long[] dates = bands.getFirst().dates();

        EventQueue.invokeLater(() -> acceptData(bands));
        long first = dates[0], last = dates[0];
        for (long d : dates) { // CDF records are normally ascending, but do not rely on it
            first = Math.min(first, d);
            last = Math.max(last, d);
        }
        return new long[]{first, last};
    }

    private static void acceptData(List<BandData> data) {
        acceptData(data, false);
    }

    private static void acceptData(List<BandData> data, boolean fullResolution) {
        if (data.isEmpty())
            return;

        TimelineLayers layers = Timelines.getLayers();
        List<Band> bands = layers.addBands(data.stream().map(BandData::bandType).toList(), fullResolution);
        List<Band> changedBands = new ArrayList<>();
        for (int i = 0; i < data.size(); i++) {
            BandData bandData = data.get(i);
            Band band = bands.get(i);
            if (band.addToCache(bandData.values(), bandData.dates()))
                changedBands.add(band);
        }
        layers.updateRows(changedBands);
    }

    private record BandLoad(JSONObject jo) implements Callable<List<BandData>> {
        @Override
        public List<BandData> call() throws Exception {
            JSONObject bo = jo.optJSONObject("bandType");
            if (bo == null)
                throw new Exception("Missing bandType: " + jo);
            BandType bandType = new BandType(bo);

            double multiplier = jo.optDouble("multiplier", 1);
            JSONArray data = jo.optJSONArray("data");
            long[] dates;
            float[] values;
            if (data != null) {
                int len = data.length();
                values = new float[len];
                dates = new long[len];
                for (int i = 0; i < len; i++) {
                    JSONArray entry = data.getJSONArray(i);
                    dates[i] = Math.round(entry.getDouble(0) * 1000);
                    values[i] = (float) (entry.getDouble(1) * multiplier);
                }
            } else {
                dates = new long[0];
                values = new float[0];
            }
            return List.of(new BandData(bandType, dates, values));
        }
    }

    /**
     * The type of a band Studio computed: a fresh name (so two are never merged), its label and
     * unit, and the data's own range. Values are kept as float, as every timeline band is.
     */
    static BandType computedType(String label, String unit, double[] values) {
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (double v : values)
            if (Double.isFinite(v)) {
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        if (!(hi >= lo)) {
            lo = 0;
            hi = 1;
        } else if (hi == lo) {
            lo -= 0.5 * Math.max(1, Math.abs(lo));
            hi += 0.5 * Math.max(1, Math.abs(hi));
        }
        double pad = 0.05 * (hi - lo);
        return new BandType(new JSONObject().put("name", "computed:" + java.util.UUID.randomUUID()).put("label", label)
                .put("unitLabel", unit).put("baseUrl", "").put("scale", "linear").put("computed", true)
                .put("range", new JSONArray().put(lo - pad).put(hi + pad)).put("groups", new JSONArray().put("Computed")));
    }

    /** Adds a computed band to the timelines (HS-14: a light curve, a time-height row). On the event thread; NaN values are left out. */
    public static void addComputed(String label, String unit, long[] dates, double[] values) {
        int n = 0;
        for (double v : values)
            if (Double.isFinite(v))
                n++;
        long[] d = new long[n];
        float[] f = new float[n];
        for (int i = 0, k = 0; i < values.length; i++)
            if (Double.isFinite(values[i])) {
                d[k] = dates[i];
                f[k++] = (float) values[i];
            }
        acceptData(List.of(new BandData(computedType(label, unit, values), d, f)), true);
    }

    /** A computed band's values from its session entry, as Band.serialize wrote them: [[seconds, value], ...]. */
    static void restoreComputed(Band band, @javax.annotation.Nullable JSONArray data) {
        if (data == null)
            return;
        long[] dates = new long[data.length()];
        float[] values = new float[data.length()];
        for (int i = 0; i < dates.length; i++) {
            JSONArray e = data.getJSONArray(i);
            dates[i] = Math.round(e.getDouble(0) * 1000);
            values[i] = (float) e.getDouble(1);
        }
        band.addToCache(values, dates);
    }

    private static void onFailure(String logContext, Throwable t) {
        Log.error(logContext, t);
    }

    private BandImporter() {}
}
