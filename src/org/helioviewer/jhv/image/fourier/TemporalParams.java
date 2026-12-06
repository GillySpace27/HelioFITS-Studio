package org.helioviewer.jhv.image.fourier;

import javax.annotation.Nullable;

import org.json.JSONObject;

/**
 * Settings of a temporal order-statistic filter over a layer's frames: per pixel, the k-th lowest
 * (RANK) or the p-th percentile (PERCENTILE) of the valid samples in a window of frames
 * ({@link TemporalRank}). REPLACE shows the statistic itself (DeForest's running 2-of-7 filter);
 * SUBTRACT shows the frame minus the statistic (a running-minimum background).
 *
 * <p>Exactly one of windowFrames (odd, 3 to 999) and windowSeconds (above 0) is set. The window is
 * centered on the frame and truncated at the ends of the movie; both facts, and the percentile rule
 * (lowest sample at or above p percent, no interpolation), are written into the JSON so a record
 * names exactly what was computed, and a later variant cannot be misread as this one.
 */
public record TemporalParams(TemporalRank.Spec spec, int windowFrames, double windowSeconds, Output output)
        implements SequenceParams {

    public enum Output {
        REPLACE, SUBTRACT
    }

    static final String TYPE = "temporal";
    static final String ALIGN = "center";
    static final String EDGE = "truncate";
    static final String RULE = "nearest-rank";

    public TemporalParams {
        boolean frames = windowFrames > 0, seconds = windowSeconds > 0;
        if (frames == seconds)
            throw new IllegalArgumentException("set exactly one of windowFrames and windowSeconds");
        if (frames && (windowFrames < 3 || windowFrames > 999 || windowFrames % 2 == 0))
            throw new IllegalArgumentException("windowFrames must be odd, 3 to 999: " + windowFrames);
        if (seconds && !Double.isFinite(windowSeconds))
            throw new IllegalArgumentException("windowSeconds must be finite: " + windowSeconds);
    }

    /** DeForest's running 2-of-7: replace each pixel by its 2nd-lowest over the 7 frames around it. */
    public static TemporalParams twoOfSeven() {
        return new TemporalParams(TemporalRank.Spec.rank(2), 7, 0, Output.REPLACE);
    }

    /** The frame minus the p-th percentile of the frames within hours of it (centered): a running-minimum background. */
    public static TemporalParams runningPercentile(double p, double hours) {
        return new TemporalParams(TemporalRank.Spec.percentile(p), 0, hours * 3600, Output.SUBTRACT);
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public SequenceJob job() {
        return new TemporalJob(this);
    }

    @Override
    public String describe() {
        String stat = spec.statistic() == TemporalRank.Statistic.RANK
                ? "rank " + (int) spec.value()
                : String.format("%.4g%% percentile", spec.value());
        String win = windowFrames > 0 ? windowFrames + " frames" : String.format("%.1f h", windowSeconds / 3600);
        return "temporal " + (output == Output.SUBTRACT ? "minus " : "") + stat + " over " + win;
    }

    @Override
    public JSONObject toJson() {
        JSONObject jo = new JSONObject()
                .put("type", TYPE)
                .put("statistic", spec.statistic() == TemporalRank.Statistic.RANK ? "rank" : "percentile")
                .put("minValid", spec.minValid())
                .put("windowFrames", windowFrames)
                .put("windowSeconds", windowSeconds)
                .put("output", output == Output.REPLACE ? "replace" : "subtract")
                .put("align", ALIGN)
                .put("edge", EDGE)
                .put("percentileRule", RULE);
        if (spec.statistic() == TemporalRank.Statistic.RANK)
            jo.put("k", (int) spec.value());
        else
            jo.put("percentile", spec.value());
        return jo;
    }

    @Nullable
    static TemporalParams fromJson(JSONObject jo) {
        try {
            if (!ALIGN.equals(jo.optString("align", ALIGN)) || !EDGE.equals(jo.optString("edge", EDGE))
                    || !RULE.equals(jo.optString("percentileRule", RULE)))
                return null; // a variant this build does not compute
            boolean rank = "rank".equals(jo.getString("statistic"));
            TemporalRank.Spec spec = rank
                    ? new TemporalRank.Spec(TemporalRank.Statistic.RANK, jo.getInt("k"), jo.optInt("minValid", 1))
                    : new TemporalRank.Spec(TemporalRank.Statistic.PERCENTILE, jo.getDouble("percentile"), jo.optInt("minValid", 1));
            Output out = switch (jo.getString("output")) {
                case "replace" -> Output.REPLACE;
                case "subtract" -> Output.SUBTRACT;
                default -> throw new IllegalArgumentException("output");
            };
            return new TemporalParams(spec, jo.optInt("windowFrames", 0), jo.optDouble("windowSeconds", 0), out);
        } catch (IllegalArgumentException | org.json.JSONException e) {
            return null;
        }
    }

}
