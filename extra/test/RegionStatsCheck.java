package org.helioviewer.jhv.image;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * HS-14: region statistics and light curves. Small arrays by hand (median of an odd and an even
 * count, NaN left out, an empty region), then rectangle, circle and sector regions on the three
 * synthetic time-height frames against masks and statistics computed with astropy and numpy by
 * extra/tools/make_timeheight_fixtures.py (timeheight-expected.json "regions").
 */
public class RegionStatsCheck {

    private static final Path DATA = Path.of("extra/test/data");
    private static int failed;

    public static void main(String[] args) throws Exception {
        double[][] d = {{1, 2, 3}, {4, Double.NaN, 6}, {7, 8, 9}};
        boolean[] all = new boolean[9];
        java.util.Arrays.fill(all, true);
        RegionStats.Statistics s = RegionStats.compute(d, all);
        check(s.valid() == 8 && s.pixels() == 9, "NaN left out: 8 valid of 9 (got " + s.valid() + " of " + s.pixels() + ")");
        check(s.mean() == 5 && s.median() == 5 && s.total() == 40 && s.min() == 1 && s.max() == 9,
                "mean 5, median (4+6)/2 = 5, total 40, min 1, max 9 (got " + s + ")");
        check(Math.abs(s.std() - Math.sqrt(7.5)) < 1e-12, "std ddof 0 = sqrt(7.5) (got " + s.std() + ")");
        boolean[] odd = {true, true, true, false, false, false, false, false, false};
        check(RegionStats.compute(d, odd).median() == 2, "median of 1, 2, 3 is 2");
        RegionStats.Statistics none = RegionStats.compute(d, new boolean[9]);
        check(none.valid() == 0 && none.pixels() == 0 && Double.isNaN(none.mean()), "an empty region gives NaN and 0 pixels");

        JSONObject doc = new JSONObject(Files.readString(DATA.resolve("timeheight-expected.json")));
        List<File> files = new ArrayList<>();
        for (int i : new int[]{1, 2, 0})
            files.add(DATA.resolve("timeheight-frame-" + i + ".fits").toFile());
        JSONArray regions = doc.getJSONArray("regions");
        for (int k = 0; k < regions.length(); k++) {
            JSONObject e = regions.getJSONObject(k);
            RegionStats.Region region = RegionStats.Region.fromJson(e.getJSONObject("region"));
            check(RegionStats.Region.fromJson(region.toJson()).equals(region), region.describe() + ": JSON round trip");
            RegionStats.Series series = RegionStats.lightCurve(files, region, n -> {}, () -> false);
            JSONArray frames = e.getJSONArray("frames");
            for (int i = 0; i < frames.length(); i++) {
                JSONObject want = frames.getJSONObject(i);
                RegionStats.Statistics got = series.rows().get(i).stats();
                String name = e.getJSONObject("region").getString("shape") + " frame " + i;
                check(got.pixels() == want.getInt("pixels") && got.valid() == want.getInt("valid"),
                        name + " pixels, decoded/expected: " + got.pixels() + "/" + want.getInt("pixels") + ", valid " + got.valid() + "/" + want.getInt("valid"));
                for (String stat : new String[]{"mean", "median", "total", "min", "max", "std"}) {
                    double g = RegionStats.pick(got, stat), w = want.getDouble(stat);
                    check(Math.abs(g - w) <= 1e-9 * Math.max(1, Math.abs(w)), name + " " + stat + ", decoded " + g + ", expected " + w);
                }
            }
        }
        RegionStats.Region first = RegionStats.Region.fromJson(regions.getJSONObject(0).getJSONObject("region"));
        RegionStats.Series full = RegionStats.lightCurve(files, first, n -> {}, () -> false);
        long skip = full.rows().get(1).timeMs();
        RegionStats.Series cut = RegionStats.lightCurve(files, first, java.util.Set.of(skip), n -> {}, () -> false);
        check(cut.rows().size() == full.rows().size() - 1 && cut.rows().stream().noneMatch(r -> r.timeMs() == skip),
                "a frame skipped in the movie is left out of the light curve (" + cut.rows().size() + " of " + full.rows().size() + " rows)");
        check(cut.notes().contains("1 skipped frame(s) left out"), "and named in the notes: " + cut.notes());
        check(RegionStats.parseOrNull("{\"shape\":\"hexagon\"}") == null && RegionStats.parseOrNull(null) == null, "an unknown saved region reads as none");
        if (failed > 0) {
            System.out.println("RegionStatsCheck: " + failed + " failed");
            System.exit(1);
        }
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failed++;
    }
}
