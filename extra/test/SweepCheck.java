package org.helioviewer.jhv.study;

import java.util.List;

import org.helioviewer.jhv.app.state.ViewState.RecordingAspect;
import org.json.JSONObject;

/**
 * Sweeps (parameter study, WP7): step order, the inherit-only rule, the count math, the run limit and
 * the movie refusal, and the resolution sweep (field "longSide"). Headless; the "master frames" time source needs a live scene and is not exercised.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.study.SweepCheck
 */
public final class SweepCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        try {
            run();
            resolution();
        } catch (Throwable t) {
            t.printStackTrace(System.out);
            expect("no exception: " + t, false);
        }
        System.out.println(failures == 0 ? "SweepCheck: ok" : "SweepCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static String job(String sweep, String output) {
        return """
                {"hfstudy":1,"scene":"/data/s.jhv","variants":[
                  {"name":"a","projection":"Orthographic"},
                  {"name":"b","projection":"Helioradial","warpLambda":0.5,"camera":{"fov":0.02}},
                  {"name":"c","enabled":false}],
                 "sweep":%s,"output":%s}""".formatted(sweep, output);
    }

    private static Study study(String sweep) {
        return Study.fromJson(new JSONObject(job(sweep, "{\"name\":\"{variant}\"}")));
    }

    /** The rows' sizes of a plan as "name WxH", in order. */
    private static String sizes(Study s, RecordingAspect aspect) {
        StringBuilder sb = new StringBuilder();
        for (StudyRunner.Step st : Sweep.steps(s, aspect)) {
            org.json.JSONArray a = st.variant().override().optJSONArray("size");
            sb.append(st.variant().name()).append(' ').append(a == null ? "-" : a.getInt(0) + "x" + a.getInt(1)).append(';');
        }
        return sb.toString();
    }

    private static String refusal(Study s, RecordingAspect aspect) {
        try {
            Sweep.steps(s, aspect);
            return "";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static Study rows(String rows, String output) {
        return Study.fromJson(new JSONObject("{\"hfstudy\":1,\"variants\":[%s],\"sweep\":{\"kind\":\"field\",\"field\":\"longSide\",\"values\":[256,1024]},\"output\":%s}"
                .formatted(rows, output)));
    }

    private static void resolution() {
        Study s = rows("{\"name\":\"tall\",\"size\":[500,1000]},{\"name\":\"plain\"}", "{\"name\":\"{variant}\"}");
        expect("aspect from the row's size, else the Recording setting; every row at every long side",
                sizes(s, RecordingAspect.WIDE).equals("tall 128x256;tall 512x1024;plain 256x144;plain 1024x576;"));
        expect("count is rows x long sides", Sweep.count(s) == 4);
        expect("the long side is not a camera key", Sweep.steps(s, RecordingAspect.WIDE).stream().noneMatch(st -> st.variant().override().has("camera")));
        expect("the source rows keep their own size", s.variants.get(0).override().getJSONArray("size").getInt(0) == 500
                && !s.variants.get(1).override().has("size"));
        Study st = rows("{\"name\":\"tall\",\"size\":[500,1000]},{\"name\":\"plain\"}", "{\"stills\":{\"size\":[400,300]}}");
        expect("aspect from the stills size before the Recording setting",
                sizes(st, RecordingAspect.WIDE).equals("tall 128x256;tall 512x1024;plain 256x192;plain 1024x768;"));
        List<StudyRunner.Step> p = Sweep.steps(s, RecordingAspect.SQUARE);
        java.util.Set<String> names = new java.util.HashSet<>();
        for (StudyRunner.Step step : p)
            names.add(StudyRunner.baseName(s, step, step.variant().override(), p.size(), 0));
        expect("each size has its own file name", names.size() == 4 && names.contains("plain_longSide-1024"));

        for (RecordingAspect a : new RecordingAspect[]{RecordingAspect.ORIGINAL, null})
            expect("no aspect anywhere is refused by name: " + a, refusal(s, a).contains("\"plain\"") && refusal(s, a).contains("On screen"));
        expect("On screen is fine when the stills size gives the aspect", refusal(st, RecordingAspect.ORIGINAL).isEmpty());
        Study half = study("{\"kind\":\"field\",\"field\":\"longSide\",\"values\":[100.5]}");
        expect("a long side that is not whole pixels is refused", refusal(half, RecordingAspect.SQUARE).contains("100.5"));

        expect("estimate uses the swept sizes", Sweep.estimateBytes(s, RecordingAspect.SQUARE, null)
                == (long) ((128 * 256 + 512 * 1024 + 256 * 256 + 1024 * 1024) * Sweep.EST_BYTES_PER_PIXEL));
        Study plain = Study.fromJson(new JSONObject(job("null", "{\"stills\":{\"size\":[100,200]}}")));
        expect("estimate uses the stills size", Sweep.estimateBytes(plain, RecordingAspect.SQUARE, null) == (long) (2 * 100 * 200 * Sweep.EST_BYTES_PER_PIXEL));

        Study made = study("null");
        Sweep.setLongSides(made, List.of(4096, 256));
        Study back = Study.fromJson(new JSONObject(made.toJson().toString()));
        expect("a set sweep round-trips through the job file", Sweep.longSides(back).equals(List.of(256, 4096)) && back.toJson().similar(made.toJson())
                && "longSide".equals(made.toJson().getJSONObject("sweep").optString("field")));
        Sweep.setLongSides(back, List.of());
        expect("nothing checked removes the sweep", back.sweep() == null && Sweep.longSides(back).isEmpty());
        for (String other : new String[]{"{\"kind\":\"time\",\"frames\":\"master\"}", "{\"kind\":\"field\",\"field\":\"zoom\",\"values\":[1]}"}) {
            Study o = study(other);
            boolean threw = false;
            try {
                Sweep.setLongSides(o, List.of(256));
            } catch (IllegalStateException e) {
                threw = true;
            }
            expect("a study with another sweep keeps it: " + Sweep.resolutionBlocker(o),
                    threw && Sweep.resolutionBlocker(o) != null && o.toJson().getJSONObject("sweep").similar(new JSONObject(other)));
        }
        expect("an empty slot and a resolution sweep do not block", Sweep.resolutionBlocker(made) == null && Sweep.resolutionBlocker(study("null")) == null);
    }

    private static void run() {
        String t4 = "{\"kind\":\"time\",\"start\":\"2026-01-12T00:00:00\",\"step\":\"6h\",\"count\":4}";
        Study ts = study(t4);
        List<StudyRunner.Step> steps = StudyRunner.plan(ts);
        expect("time sweep: 4 times x 2 enabled variants = 8 steps", steps.size() == 8 && Sweep.count(ts) == 8);
        boolean order = true;
        for (int i = 0; i < steps.size(); i++) {
            order &= steps.get(i).variant().name().equals(i % 2 == 0 ? "a" : "b"); // variant inner
            order &= steps.get(i).timeMilli().equals(steps.get(i / 2 * 2).timeMilli()); // same time within a pair
            order &= i < 2 || steps.get(i).timeMilli() >= steps.get(i - 1).timeMilli(); // time outer, rising
            order &= steps.get(i).index() == i + 1;
        }
        expect("time outer, variant inner, 1-based index", order);
        expect("step 6h is 6 hours apart", steps.get(2).timeMilli() - steps.get(0).timeMilli() == 6 * 3600_000L);
        expect("explicit times list", StudyRunner.plan(study("{\"kind\":\"time\",\"times\":[\"2026-01-12T00:00:00\",\"2026-01-12T01:00:00Z\"]}")).size() == 4);
        expect("steps 30s 5m 1d parse", TimeSweep.parseStep("30s") == 30_000L && TimeSweep.parseStep("5m") == 300_000L && TimeSweep.parseStep("1d") == 86_400_000L);
        expect("name appends the swept time", NamePattern.expand("{variant}", StudyRunner.fields(ts, steps.get(0), new JSONObject(), 8, steps.get(0).timeMilli()), ts.sweep().sweptField())
                .equals("a_time-2026-01-12T0000"));

        Study fs = study("{\"kind\":\"field\",\"field\":\"warpLambda\",\"values\":[-1,0,1]}");
        List<StudyRunner.Step> f = StudyRunner.plan(fs);
        expect("field sweep: a inherits (3 copies), b overrides (once) = 4 steps", f.size() == 4 && Sweep.count(fs) == 4);
        expect("inheriting row gets each value injected",
                f.get(0).variant().override().getDouble("warpLambda") == -1 && f.get(2).variant().override().getDouble("warpLambda") == 1
                        && f.get(1).extraFields().get("lambda").equals("0"));
        expect("overriding row emitted once, unchanged", f.get(3).variant().name().equals("b") && f.get(3).variant().override().getDouble("warpLambda") == 0.5
                && f.get(3).extraFields().isEmpty() && f.get(3).timeMilli() == null);
        expect("source rows are not edited", !fs.variants.get(0).override().has("warpLambda"));
        Study fov = study("{\"kind\":\"field\",\"field\":\"fov\",\"start\":0.1,\"step\":0.1,\"count\":2}");
        List<StudyRunner.Step> g = StudyRunner.plan(fov);
        expect("fov: camera override means b is left alone, a gets 2", g.size() == 3 && g.get(0).variant().override().getJSONObject("camera").getDouble("fov") == 0.1
                && g.get(2).variant().override().getJSONObject("camera").getDouble("fov") == 0.02);
        expect("no sweep gives plain variant steps", StudyRunner.plan(study("null")).size() == 2 && Sweep.count(study("null")) == 2);

        expect("size estimate is count x default pixels x bytes per pixel",
                Sweep.estimateBytes(ts, null, null) == (long) (8 * Sweep.DEFAULT_W * Sweep.DEFAULT_H * Sweep.EST_BYTES_PER_PIXEL));

        boolean atLimit = true;
        try {
            Sweep.checkLimit(500, 500);
        } catch (IllegalArgumentException e) {
            atLimit = false;
        }
        expect("at the limit is allowed", atLimit);
        boolean refused = false;
        try {
            Sweep.checkLimit(501, 500);
        } catch (IllegalArgumentException e) {
            refused = e.getMessage().contains("501") && e.getMessage().contains("500");
        }
        expect("above the limit is refused with the numbers", refused);
        expect("run limit default is 500", Sweep.DEFAULT_RUN_LIMIT == 500);

        String msg = null;
        try {
            StudyRunner.plan(Study.fromJson(new JSONObject(job(t4, "{\"movies\":{\"format\":\"mp4\"}}"))));
        } catch (IllegalArgumentException e) {
            msg = e.getMessage();
        }
        expect("time sweep with movies is refused", "A time sweep and movie output cannot be combined: pick one.".equals(msg));
        expect("field sweep with movies is allowed",
                StudyRunner.plan(Study.fromJson(new JSONObject(job("{\"kind\":\"field\",\"field\":\"zoom\",\"values\":[1,2]}", "{\"movies\":{\"format\":\"mp4\"}}")))).size() == 4);

        for (String sw : new String[]{t4, "{\"kind\":\"field\",\"field\":\"fov\",\"values\":[0.1],\"future\":{\"x\":1}}", "{\"kind\":\"time\",\"frames\":\"master\",\"note\":\"n\"}"}) {
            JSONObject in = new JSONObject(job(sw, "{\"name\":\"{variant}\"}"));
            expect("job with sweep round-trips: " + new JSONObject(sw).optString("kind") + (sw.contains("future") ? " with an unknown key" : ""),
                    Study.fromJson(in).toJson().similar(in));
        }
    }
}
