package org.helioviewer.jhv.display;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Named CME fronts to mark in the picture beside the one CMETracker follows. Each has a fixed
 * position angle and a plane-of-sky height for any time: either straight out at one speed from an
 * onset, as the catalogues give it, or through measured heights, straight between them and on at
 * the outermost pair's speed past the last. They never drive the view; only the tracked front does.
 * A selected front also has its height plotted in the timeline panel (CmeHeightTimelineLayer).
 */
public final class CmeFronts {

    public record Height(long milli, double rsun) {}

    /** A first guess at a front: straight out from ONSET_RSUN at one speed, as the catalogues give it. */
    public record Guess(long onsetMilli, double speedKmSec) {
        public double height(long milli) {
            return CMETracker.constantSpeed(speedKmSec, onsetMilli).applyAsDouble(milli);
        }
    }

    private static final long MAX_GAP = 3_600_000; // ms: several frames, at the 8 to 12 minutes of the PUNCH and LASCO files this was made with

    /** @param heights measured, in time order; a front given by onset and speed holds only its onset
     *  @param speedKmSec NaN for a front given by measured heights
     *  @param lineWidth its circle's line width, as a multiple of the normal one
     *  @param color its circle, name and timeline curve, or null for the usual ones: purple, and the timeline's own colours
     *  @param label whether its name is written beside its circle
     *  @param from the first time it is shown at, and until the last
     *  @param points the per-frame measurements the heights were smoothed from (FrontMeasure), empty when there are none
     *  @param guess what the measuring started from, plotted dotted beside the points, or null */
    public record Front(String name, double angleDeg, List<Height> heights, double speedKmSec, double lineWidth,
                        @Nullable Color color, boolean label, long from, long until, List<Height> points, @Nullable Guess guess) {

        public Front(String name, double angleDeg, List<Height> heights, List<Height> points) {
            this(name, angleDeg, List.copyOf(heights), Double.NaN, 1, null, true, Long.MIN_VALUE, Long.MAX_VALUE, List.copyOf(points), null);
        }

        /** A front that is still only its guess. */
        public Front(String name, double angleDeg, Guess guess) {
            this(name, angleDeg, List.of(new Height(guess.onsetMilli, CMETracker.ONSET_RSUN)), guess.speedKmSec, 1, null, true, Long.MIN_VALUE, Long.MAX_VALUE, List.of(), guess);
        }

        public boolean shownAt(long milli) {
            return milli >= from && milli <= until;
        }

        /** Whether the height at this time rests on the data: between the given heights, and not in a gap of over an hour between measurements. */
        public boolean measuredAt(long milli) {
            if (milli < heights.getFirst().milli || milli > heights.getLast().milli)
                return false;
            long before = Long.MIN_VALUE;
            for (Height p : points) {
                if (p.milli >= milli)
                    return p.milli == milli || before != Long.MIN_VALUE && p.milli - before <= MAX_GAP;
                before = p.milli;
            }
            return points.isEmpty();
        }

        /** Plane-of-sky height in solar radii; below 1 before the front leaves the limb. */
        public double height(long milli) {
            Height a = heights.getFirst();
            if (heights.size() == 1)
                return a.rsun + speedKmSec * (milli - a.milli) / Sun.RadiusMeter; // km/s * milli == m
            int i = 1;
            while (i < heights.size() - 1 && milli > heights.get(i).milli)
                i++;
            a = heights.get(i - 1);
            Height b = heights.get(i);
            return a.rsun + (b.rsun - a.rsun) * (milli - a.milli) / (b.milli - a.milli);
        }

        JSONObject toJson() {
            JSONObject jo = new JSONObject().put("name", name).put("position_angle_deg", angleDeg).put("line_width", lineWidth).put("selected", isSelected(name));
            if (color != null)
                jo.put("color", String.format("#%06x", color.getRGB() & 0xFFFFFF));
            if (!label)
                jo.put("label", false);
            if (from != Long.MIN_VALUE)
                jo.put("from", TimeUtils.format(from));
            if (until != Long.MAX_VALUE)
                jo.put("until", TimeUtils.format(until));
            if (guess != null)
                jo.put("first_guess", new JSONObject().put("onset", TimeUtils.format(guess.onsetMilli)).put("speed_km_s", guess.speedKmSec));
            if (heights.size() == 1)
                return jo.put("onset", TimeUtils.format(heights.getFirst().milli)).put("speed_km_s", speedKmSec);
            if (!points.isEmpty())
                jo.put("points", json(points));
            return jo.put("heights", json(heights));
        }

        private static JSONArray json(List<Height> list) {
            JSONArray ja = new JSONArray();
            for (Height h : list)
                ja.put(new JSONObject().put("time", TimeUtils.format(h.milli)).put("rsun", h.rsun));
            return ja;
        }
    }

    private static final double MAX_LINE_WIDTH = 20; // past this the ring reads as a blob: the line is most of its radius

    private static final List<Front> fronts = new ArrayList<>();
    private static final Set<String> selected = new HashSet<>();
    private static final List<Runnable> listeners = new ArrayList<>();

    private CmeFronts() {}

    public static List<Front> get() {
        return List.copyOf(fronts);
    }

    public static boolean isSelected(String name) {
        return selected.contains(name);
    }

    public static void toggleSelected(String name) {
        if (!selected.remove(name))
            selected.add(name);
        changed();
    }

    /** Told on the EDT when the list or the selection changes. */
    public static void onChange(Runnable r) {
        listeners.add(r);
    }

    private static void changed() {
        listeners.forEach(Runnable::run);
        DisplayController.display();
    }

    /** Adds a front, selected so its height is plotted, or replaces the one of its name, keeping how that one is drawn. */
    public static void put(Front f) {
        int at = fronts.size();
        for (int i = 0; i < fronts.size(); i++)
            if (fronts.get(i).name.equals(f.name))
                at = i;
        if (at == fronts.size())
            fronts.add(f);
        else {
            Front old = fronts.get(at);
            fronts.set(at, new Front(f.name, f.angleDeg, f.heights, f.speedKmSec, old.lineWidth, old.color, old.label, old.from, old.until, f.points,
                    f.guess != null ? f.guess : old.guess));
        }
        selected.add(f.name);
        changed();
    }

    public static void remove(String name) {
        if (fronts.removeIf(f -> f.name.equals(name))) {
            selected.remove(name);
            changed();
        }
    }

    /** Replaces the whole list, or throws IllegalArgumentException saying what is wrong and changes nothing. */
    public static void set(JSONArray ja) {
        List<Front> parsed = new ArrayList<>();
        Set<String> names = new HashSet<>(), picked = new HashSet<>();
        for (int i = 0; i < ja.length(); i++) {
            Front f;
            try {
                f = parse(ja.getJSONObject(i));
            } catch (JSONException | java.time.DateTimeException e) {
                throw new IllegalArgumentException("front " + (i + 1) + ": " + e.getMessage(), e);
            }
            if (!names.add(f.name))
                throw new IllegalArgumentException("two fronts are named '" + f.name + "'");
            parsed.add(f);
            if (ja.getJSONObject(i).optBoolean("selected"))
                picked.add(f.name);
        }
        fronts.clear();
        fronts.addAll(parsed);
        selected.clear();
        selected.addAll(picked);
        changed();
    }

    public static JSONArray toJson() {
        JSONArray ja = new JSONArray();
        for (Front f : fronts)
            ja.put(f.toJson());
        return ja;
    }

    private static Front parse(JSONObject jo) {
        String name = jo.getString("name").strip();
        double angle = jo.getDouble("position_angle_deg");
        if (name.isEmpty() || !(angle >= 0 && angle <= 360))
            throw new IllegalArgumentException("a front needs a name and a position_angle_deg from 0 to 360, got '" + name + "' at " + angle);
        double width = jo.has("line_width") ? jo.getDouble("line_width") : 1;
        if (!(width > 0 && width <= MAX_LINE_WIDTH))
            throw new IllegalArgumentException(name + ": line_width must be above 0 and at most " + MAX_LINE_WIDTH);
        Color color;
        try {
            color = jo.has("color") ? Color.decode(jo.getString("color")) : null;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + ": color must look like #ff5ae0, got " + jo.getString("color"), e);
        }
        boolean label = !jo.has("label") || jo.getBoolean("label");
        long from = jo.has("from") ? new JHVTime(jo.getString("from")).milli : Long.MIN_VALUE;
        long until = jo.has("until") ? new JHVTime(jo.getString("until")).milli : Long.MAX_VALUE;
        if (from > until)
            throw new IllegalArgumentException(name + ": from must not be after until");
        Guess guess = null;
        if (jo.has("first_guess")) {
            JSONObject g = jo.getJSONObject("first_guess");
            guess = new Guess(new JHVTime(g.getString("onset")).milli, speed(name, g));
        }
        boolean measured = jo.has("heights");
        if (measured == (jo.has("onset") || jo.has("speed_km_s")))
            throw new IllegalArgumentException(name + ": give either onset and speed_km_s, or heights");
        if (!measured) {
            double speed = speed(name, jo);
            return new Front(name, angle, List.of(new Height(new JHVTime(jo.getString("onset")).milli, CMETracker.ONSET_RSUN)), speed, width, color, label, from, until, List.of(), guess);
        }
        List<Height> heights = heights(name, jo.getJSONArray("heights"));
        if (heights.size() < 2)
            throw new IllegalArgumentException(name + ": give at least two heights");
        return new Front(name, angle, heights, Double.NaN, width, color, label, from, until, heights(name, jo.optJSONArray("points", new JSONArray())), guess);
    }

    private static double speed(String name, JSONObject jo) {
        double speed = jo.getDouble("speed_km_s");
        if (!(speed > 0))
            throw new IllegalArgumentException(name + ": speed_km_s must be above 0");
        return speed;
    }

    private static List<Height> heights(String name, JSONArray ja) {
        List<Height> heights = new ArrayList<>();
        for (int i = 0; i < ja.length(); i++) {
            JSONObject h = ja.getJSONObject(i);
            Height next = new Height(new JHVTime(h.getString("time")).milli, h.getDouble("rsun"));
            if (!(next.rsun >= 1) || (i > 0 && next.milli <= heights.getLast().milli))
                throw new IllegalArgumentException(name + ": heights must be in time order and at least 1 solar radius");
            heights.add(next);
        }
        return List.copyOf(heights);
    }

}
