package org.helioviewer.jhv.study;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.app.state.ViewState;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A sweep: one thing a study varies besides its rows. Kept raw-backed so a job file round-trips
 * with every key it came with; {@link TimeSweep} and {@link FieldSweep} add typed readers.
 */
public class Sweep {

    public static final String TIME = "time", FIELD = "field";
    /** The field of a resolution sweep: each value is the long side of a picture, and sets the row's "size". */
    static final String LONG_SIDE = "longSide";

    /** Settings key and default for the most files a run makes without asking. */
    public static final String RUN_LIMIT_KEY = "study.runLimit";
    public static final int DEFAULT_RUN_LIMIT = 500;

    /** ESTIMATE, not measured: bytes per pixel of a typical solar PNG, used only for the panel's size hint. */
    static final double EST_BYTES_PER_PIXEL = 1.5;
    static final int DEFAULT_W = 1600, DEFAULT_H = 1000; // size assumed when nothing gives one

    protected final JSONObject raw;

    Sweep(JSONObject raw) {
        this.raw = new JSONObject(raw.toString());
    }

    public String kind() {
        return raw.optString("kind", "");
    }

    /** The name-pattern field a sweep varies: "time" for a time sweep, the pattern field of a field sweep. */
    public String sweptField() {
        return TIME;
    }

    /** How many values this sweep takes. */
    int size() {
        return 1;
    }

    static Sweep fromJson(JSONObject jo) {
        if (jo == null)
            return null;
        return switch (jo.optString("kind", "")) {
            case TIME -> new TimeSweep(jo);
            case FIELD -> new FieldSweep(jo);
            default -> new Sweep(jo);
        };
    }

    JSONObject toJson() {
        return new JSONObject(raw.toString());
    }

    // ---- the plan ----

    /** The steps of a study, 1-based and numbered across all of them. */
    static List<StudyRunner.Step> steps(Study study) {
        return steps(study, isResolution(study.sweep()) ? ViewState.recordingData().aspect() : null);
    }

    /** @param aspect the Recording setting's, which a resolution sweep falls back to when no size is given */
    static List<StudyRunner.Step> steps(Study study, @Nullable ViewState.RecordingAspect aspect) {
        List<Variant> vs = study.enabledVariants();
        Sweep sw = study.sweep();
        if (sw instanceof TimeSweep && study.output().movies() != null)
            throw new IllegalArgumentException("A time sweep and movie output cannot be combined: pick one.");
        List<StudyRunner.Step> l = new ArrayList<>();
        if (sw instanceof TimeSweep ts) { // time outer, variant inner: one seek per time
            for (long t : ts.times())
                for (Variant v : vs)
                    l.add(new StudyRunner.Step(v, l.size() + 1, t, Map.of()));
        } else if (sw instanceof FieldSweep fs) {
            for (Variant v : vs) {
                if (fs.inherits(v)) {
                    for (double x : fs.values())
                        l.add(new StudyRunner.Step(isResolution(fs) ? sized(v, x, study.output().stills(), aspect) : fs.inject(v, x),
                                l.size() + 1, null, Map.of(fs.sweptField(), FieldSweep.format(x))));
                } else
                    l.add(new StudyRunner.Step(v, l.size() + 1, null, Map.of())); // overrides the field: once, unchanged
            }
        } else
            for (Variant v : vs)
                l.add(new StudyRunner.Step(v, l.size() + 1, null, Map.of()));
        return l;
    }

    // ---- the resolution sweep ----

    private static boolean isResolution(@Nullable Sweep sw) {
        return sw instanceof FieldSweep fs && fs.column().equals(LONG_SIDE);
    }

    /**
     * The row at {@code longSide} pixels on its long side, in the aspect of its own size, else of the stills
     * size, else of a fixed Recording aspect. One aspect per row, so the framing does not change along the sweep.
     */
    private static Variant sized(Variant v, double longSide, @Nullable JSONObject stills, @Nullable ViewState.RecordingAspect aspect) {
        int side = (int) longSide;
        if (side != longSide || side <= 0)
            throw new IllegalArgumentException("A resolution sweep's long side is a whole number of pixels above 0, not " + FieldSweep.format(longSide) + ".");
        JSONObject o = v.override();
        ViewState.Size own = StudyRunner.stillSize(o, stills, null, Integer.MAX_VALUE);
        if (own == null && (aspect == null || !aspect.isFixed()))
            throw new IllegalArgumentException("Resolution sweep, row \"" + v.name() + "\": no aspect. Give the row or the stills a size,"
                    + " or set the Recording aspect to something other than On screen.");
        int w = own != null ? own.width() : aspect.w, h = own != null ? own.height() : aspect.h;
        int shortSide = Math.max(1, (int) Math.round(side * (double) Math.min(w, h) / Math.max(w, h)));
        o.put("size", new JSONArray().put(w >= h ? side : shortSide).put(w >= h ? shortSide : side));
        return new Variant(v.name(), v.enabled(), o);
    }

    /** Why this study's one sweep slot cannot take a resolution sweep, or null. */
    @Nullable
    public static String resolutionBlocker(Study study) {
        Sweep sw = study.sweep();
        if (sw == null || isResolution(sw))
            return null;
        String what = sw instanceof FieldSweep fs ? "sweep over " + fs.column() : sw.kind() + " sweep";
        return "this study already has a " + what + ", and a study has one sweep";
    }

    /** The long sides of the study's resolution sweep; empty when it has none. */
    public static List<Integer> longSides(Study study) {
        return study.sweep() instanceof FieldSweep fs && isResolution(fs) ? fs.valueList().stream().map(Double::intValue).toList() : List.of();
    }

    /**
     * Sets the resolution sweep, or removes it when {@code sides} is empty. Other keys of the sweep are kept.
     *
     * @throws IllegalStateException the study has another sweep, which is left as it is
     */
    public static void setLongSides(Study study, Collection<Integer> sides) {
        String why = resolutionBlocker(study);
        if (why != null)
            throw new IllegalStateException("No resolution sweep: " + why + ".");
        if (sides.isEmpty()) {
            study.setSweep(null);
            return;
        }
        JSONObject jo = study.sweep() == null ? new JSONObject() : study.sweep().toJson();
        jo.remove("start");
        jo.remove("step");
        jo.remove("count");
        study.setSweep(new FieldSweep(jo.put("kind", FIELD).put("field", LONG_SIDE).put("values", new JSONArray(new TreeSet<>(sides)))));
    }

    // ---- counts ----

    /** How many PNGs the study makes, for the count line. */
    public static int count(Study study) {
        int rows = study.enabledVariants().size();
        Sweep sw = study.sweep();
        if (sw instanceof TimeSweep ts)
            return rows * ts.size();
        if (sw instanceof FieldSweep fs) {
            int inheriting = 0;
            for (Variant v : study.enabledVariants())
                if (fs.inherits(v))
                    inheriting++;
            return inheriting * fs.size() + (rows - inheriting);
        }
        return rows;
    }

    /**
     * ESTIMATED bytes of the PNGs (pixels x {@link #EST_BYTES_PER_PIXEL}); a rough hint, not a measurement.
     * Sizes as the runner takes them: the step's, else the stills size, else {@code setting}.
     */
    public static long estimateBytes(Study study, @Nullable ViewState.RecordingAspect aspect, @Nullable ViewState.Size setting) {
        JSONObject stills = study.output().stills();
        long total = 0;
        for (StudyRunner.Step st : steps(study, aspect)) {
            ViewState.Size size = StudyRunner.stillSize(st.variant().override(), stills, null, Integer.MAX_VALUE);
            if (size == null)
                size = setting;
            long w = size != null ? size.width() : DEFAULT_W;
            long h = size != null ? size.height() : DEFAULT_H;
            total += (long) (w * h * EST_BYTES_PER_PIXEL);
        }
        return total;
    }

    /** The run limit from Settings, or the default when unset or not a positive number. */
    public static int runLimit() {
        try {
            int n = Integer.parseInt(String.valueOf(Settings.getProperty(RUN_LIMIT_KEY)).trim());
            return n > 0 ? n : DEFAULT_RUN_LIMIT;
        } catch (NumberFormatException e) {
            return DEFAULT_RUN_LIMIT;
        }
    }

    /** Refuses a run of more than {@code limit} files; the caller asks the user and passes confirmed runs on. */
    public static void checkLimit(int count, int limit) {
        if (count > limit)
            throw new IllegalArgumentException("This run would make " + count + " files, above the limit of " + limit
                    + " (Settings key " + RUN_LIMIT_KEY + "). Confirm to run it anyway.");
    }
}
