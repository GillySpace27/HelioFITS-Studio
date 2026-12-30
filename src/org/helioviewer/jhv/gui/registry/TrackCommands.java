package org.helioviewer.jhv.gui.registry;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.DoubleUnaryOperator;

import javax.swing.Timer;

import org.helioviewer.jhv.astronomy.Comets;
import org.helioviewer.jhv.display.CMETracker;
import org.helioviewer.jhv.display.CmeFronts;
import org.helioviewer.jhv.event.RelatedEvents;
import org.helioviewer.jhv.event.SWEKDownloader;
import org.helioviewer.jhv.event.SolarEvent;
import org.helioviewer.jhv.event.info.CactusTrackPanel;
import org.helioviewer.jhv.event.info.CometTrackPanel;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.movie.FrontMeasure;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import static org.helioviewer.jhv.gui.registry.CommandRegistry.object;
import static org.helioviewer.jhv.gui.registry.CommandSpec.Effect;

/**
 * The Track CME and Track Comet palettes as commands: list what the loaded movie's range holds, then
 * track one, which jumps to its onset, switches to Helioradial and lets CMETracker animate the Box-Cox
 * warp (or the outer crop) so the front holds a fixed screen radius. The palettes and these commands
 * engage through the same static methods (CactusTrackPanel.engage, CometTrackPanel.engageTrack).
 */
final class TrackCommands {

    private static final String MODE = "\"mode\":{\"type\":\"string\",\"enum\":[\"warp\",\"crop\",\"pin\"],"
            + "\"description\":\"warp (default): animate the Box-Cox lambda so the corona rubber-bands around a stationary front; "
            + "crop: hold lambda and widen the outer radius instead, like a zoom-out that follows the front; "
            + "pin: move the view with the target at the zoom you have, with no warp. The frame and view stay as they are when the target is in the field and the projection is linear (Orthographic, HPC, or Helioradial at lambda 1); otherwise it jumps to the start, switches to Orthographic, or both, and centres the target. Zooming then goes about the target, and cameraPan moves where it is held\"}";
    private static final String WEDGE = "\"half_width_deg\":{\"type\":\"number\",\"minimum\":2,\"maximum\":60,\"description\":\"How far each side of the position angle to look (default 7)\"},"
            + "\"sigma\":{\"type\":\"number\",\"minimum\":2,\"maximum\":20,\"description\":\"How far above its normal brightness, in times its scatter, a height must be to count (default 3). Try another to see how much the answer leans on it\"}";
    private static final int POLL_MS = 250;
    private static final int SETTLE_POLLS = 4; // downloads idle this many polls in a row before the list counts as final
    private static final long QUEUE_GRACE_MS = 3000; // idle before any download was seen counts only after this: the request may not be queued yet

    private TrackCommands() {}

    static void register() {
        CommandRegistry.add(new CommandSpec("cmeList",
                "The CACTus CMEs in the loaded movie's time range, as the Track CME palette lists them; turns the CACTus catalog on if it is off",
                Effect.READ,
                object("{\"wait_s\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":300,"
                        + "\"description\":\"Longest wait for the catalog download, in seconds (default 30)\"}}"),
                out("{\"cmes\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"complete\":{\"type\":\"boolean\"}}"),
                TrackCommands::cmeList, () -> true));
        CommandRegistry.add(new CommandSpec("cmeTrack",
                "Track a CME: jump to its onset, switch to Helioradial and animate the radial scaling so its front holds still on screen. "
                        + "Name a catalogued CME by its onset (cmeList), or give onset, speed_km_s and position_angle_deg for one the catalog missed",
                Effect.WRITE,
                object("{\"onset\":{\"type\":\"string\",\"description\":\"UTC onset; alone, the cmeList CME nearest it (within 30 minutes)\"},"
                        + "\"speed_km_s\":{\"type\":\"number\",\"exclusiveMinimum\":0,\"description\":\"With position_angle_deg: track this front instead of a catalogued one\"},"
                        + "\"position_angle_deg\":{\"type\":\"number\",\"minimum\":0,\"maximum\":360,\"description\":\"Counterclockwise from solar north. Alone (no speed): pick the catalogued CME nearest this angle among those within 30 minutes of onset\"},"
                        + "\"hold_after\":{\"type\":\"string\",\"description\":\"UTC time after onset from which the view stops following: the front then runs on across a still field and off its edge, the marker still on it\"},"
                        + "\"measure\":{\"type\":\"boolean\",\"description\":\"Take the onset, speed and angle as a first guess only: measure the front in the frames (as cmeMeasure) and follow that. Answers when it is done; where nothing is found the guess is still followed\"},"
                        + WEDGE + ","
                        + MODE + "}", "onset"),
                out("{\"onset\":{\"type\":\"string\"},\"speed_km_s\":{\"type\":\"number\"},\"position_angle_deg\":{\"type\":\"number\"},"
                        + "\"mode\":{\"type\":\"string\"},\"catalogued\":{\"type\":\"boolean\"},"
                        + "\"measurement\":{\"type\":\"object\",\"description\":\"With measure: what cmeMeasure answers\"}}"),
                TrackCommands::cmeTrack, () -> true));
        CommandRegistry.add(new CommandSpec("cmeMeasure",
                "Measure a CME's front in each frame of the visible coronagraph layers, from their FITS values, starting from a first guess; "
                        + "add it as a named circle (cmeFronts) with its measured plane-of-sky height plotted in the timelines. A frame where nothing stands out gives no point",
                Effect.WRITE,
                object("{\"onset\":{\"type\":\"string\",\"description\":\"The guess: UTC onset at 2.4 solar radii; alone, or with position_angle_deg, the cmeList CME nearest it, as cmeTrack\"},"
                        + "\"speed_km_s\":{\"type\":\"number\",\"exclusiveMinimum\":0,\"description\":\"The guess for a CME the catalog missed, with position_angle_deg\"},"
                        + "\"position_angle_deg\":{\"type\":\"number\",\"minimum\":0,\"maximum\":360,\"description\":\"Counterclockwise from solar north; the front is measured along it\"},"
                        + "\"front\":{\"type\":\"string\",\"description\":\"Instead of onset: the name of a cmeFronts circle, whose path is the guess and is replaced by the measured one\"},"
                        + WEDGE + "}"),
                out("{\"name\":{\"type\":\"string\"},\"measured\":{\"type\":\"boolean\"},\"speed_km_s\":{\"type\":\"number\",\"description\":\"Of a straight line through the points\"},"
                        + "\"speed_error_km_s\":{\"type\":\"number\",\"description\":\"The line fit's 1-sigma scatter alone\"},"
                        + "\"points\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"notes\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}"),
                TrackCommands::cmeMeasure, () -> true));
        CommandRegistry.add(new CommandSpec("cmeFronts",
                "Draw the tracking circle, with a name beside it, on any number of CMEs in the Helioradial views; the view goes on following only the one cmeTrack follows",
                Effect.WRITE,
                object("{\"fronts\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"Replaces the list; [] clears it, and leaving it out only reads it. "
                        + "Each: name, position_angle_deg (counterclockwise from solar north), and either onset (UTC) with speed_km_s, "
                        + "or heights, two or more of {time, rsun} in time order, straight between them and on at the last pair's speed. "
                        + "line_width (default 1) is the circle's line width as a multiple of the normal one, e.g. 2 or 1.5; selected draws it 4 times heavier still. "
                        + "color (#rrggbb, default purple) colours its circle, name and timeline curve. "
                        + "from and until (UTC) limit when it is shown, and label false leaves its name off the picture. "
                        + "first_guess {onset, speed_km_s}, which measuring a tracked CME sets, is plotted dotted, with the measured points alone beside it. "
                        + "selected (default false) plots its height against time in the timeline panel\"}}"),
                out("{\"fronts\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}}"),
                args -> {
                    if (args.has("fronts"))
                        CmeFronts.set(args.getJSONArray("fronts"));
                    return new JSONObject().put("fronts", CmeFronts.toJson());
                }, () -> true));
        CommandRegistry.add(new CommandSpec("cometList",
                "The catalogued comets that cross the loaded field during the loaded movie's time range (JPL), as the Track Comet palette lists them",
                Effect.READ, CommandRegistry.object("{}"),
                out("{\"comets\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}}"),
                args -> {
                    requireMovie();
                    long start = Player.getStartTime(), end = Player.getEndTime();
                    double field = CometTrackPanel.fieldRsun();
                    CompletableFuture<JSONObject> done = new CompletableFuture<>();
                    Task.submitBackground("comet-search", () -> Comets.search(start, end, field, message -> {}), sightings -> {
                        JSONArray list = new JSONArray();
                        for (Comets.Sighting s : sightings)
                            list.put(new JSONObject().put("designation", s.comet().designation()).put("label", s.comet().label())
                                    .put("closest_rsun", s.minRadius()).put("closest", TimeUtils.format(s.closest()))
                                    .put("perihelion_rsun", s.comet().perihelionRsun()));
                        done.complete(new JSONObject().put("comets", list));
                    }, (logContext, t) -> done.completeExceptionally(new IllegalStateException("comet search failed: " + t.getMessage(), t)));
                    return new Dispatch.Deferred(done);
                }, () -> true));
        CommandRegistry.add(new CommandSpec("cometTrack",
                "Track a comet along its ephemeris: jump to where it enters the field, switch to Helioradial and animate the radial scaling to follow it",
                Effect.WRITE,
                object("{\"designation\":{\"type\":\"string\",\"description\":\"As cometList gives it\"}," + MODE + "}", "designation"),
                out("{\"designation\":{\"type\":\"string\"},\"mode\":{\"type\":\"string\"},\"message\":{\"type\":\"string\"}}"),
                TrackCommands::cometTrack, () -> true));
        CommandRegistry.add(new CommandSpec("trackStop",
                "Stop tracking a CME or comet; with restore, put the warp (lambda), the crop and a pinned view back as they were before it started, as the palette's Cancel does",
                Effect.WRITE,
                object("{\"restore\":{\"type\":\"boolean\",\"description\":\"Default false: leave the view as the last solve left it\"}}"),
                out("{\"tracking\":{\"type\":\"boolean\"}}"), args -> {
                    if (args.optBoolean("restore", false))
                        CMETracker.cancel();
                    else
                        CMETracker.stop();
                    return new JSONObject().put("tracking", CMETracker.isTracking());
                }, () -> true));
        CommandRegistry.add(new CommandSpec("trackGet", "Whether a CME or comet is being tracked, and where its front is now", Effect.READ,
                CommandRegistry.object("{}"),
                out("{\"tracking\":{\"type\":\"boolean\"},\"mode\":{\"type\":\"string\"},\"front_rsun\":{\"type\":\"number\"},\"position_angle_deg\":{\"type\":\"number\"}}"),
                args -> {
                    JSONObject o = new JSONObject().put("tracking", CMETracker.isTracking()).put("mode", mode(CMETracker.getMode()));
                    if (CMETracker.isTracking())
                        o.put("front_rsun", CMETracker.currentFront()).put("position_angle_deg", CMETracker.positionAngleDeg());
                    return o;
                }, () -> true));
    }

    // CMEs ----------------------------------------------------------------------------------------

    /**
     * Answers once the event downloads have been idle for SETTLE_POLLS polls in a row, or at wait_s
     * with complete false. ponytail: the downloader has no per-request completion, so idle stands in for done.
     */
    private static JSONObject cmeList(JSONObject args) {
        requireMovie();
        if (!CactusTrackPanel.ensureCactusLoaded())
            throw new IllegalStateException("this build has no CACTus catalog to ask");
        long begun = System.currentTimeMillis(), deadline = begun + 1000L * args.optInt("wait_s", 30);
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        int[] idle = {0};
        boolean[] seenBusy = {false};
        Timer timer = new Timer(POLL_MS, null);
        timer.addActionListener(e -> {
            boolean busy = SWEKDownloader.pending() > 0;
            seenBusy[0] |= busy;
            idle[0] = busy ? 0 : idle[0] + 1;
            boolean settled = idle[0] >= SETTLE_POLLS && (seenBusy[0] || System.currentTimeMillis() - begun >= QUEUE_GRACE_MS);
            if (settled || System.currentTimeMillis() > deadline) {
                timer.stop();
                done.complete(cmes(settled));
            }
        });
        timer.start();
        return new Dispatch.Deferred(done);
    }

    private static JSONObject cmes(boolean complete) {
        JSONArray list = new JSONArray();
        for (RelatedEvents re : CactusTrackPanel.cactusEvents()) {
            SolarEvent evt = CactusTrackPanel.representative(re);
            SolarEvent.CMEParameters cme = evt.getCMEParameters();
            list.put(new JSONObject().put("onset", TimeUtils.format(evt.start)).put("speed_km_s", cme.speedKmPerSecond())
                    .put("width_deg", cme.angularWidthDegree()).put("position_angle_deg", cme.principalAngleDegree())
                    .put("source", evt.getSupplier().displayName()));
        }
        return new JSONObject().put("cmes", list).put("complete", complete);
    }

    private static JSONObject cmeTrack(JSONObject args) {
        CMETracker.Mode mode = mode(args.optString("mode", "warp"));
        long onset = time(args.getString("onset"));
        boolean speed = args.has("speed_km_s"), angle = args.has("position_angle_deg");
        if (speed && !angle)
            throw new IllegalArgumentException("give position_angle_deg with speed_km_s; position_angle_deg alone picks among catalogued CMEs");
        requireMovie();
        Long hold = args.has("hold_after") ? time(args.getString("hold_after")) : null;
        if (hold != null && hold <= onset)
            throw new IllegalArgumentException("hold_after must be after the onset");
        CactusTrackPanel.dropMeasurement();
        JSONObject out = engageTrack(args, mode, onset, speed, angle);
        if (hold != null) {
            CMETracker.setHold(hold);
            out.put("hold_after", TimeUtils.format(hold));
        }
        if (!args.optBoolean("measure"))
            return out;
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        CactusTrackPanel.measureAndFollow(out.getDouble("speed_km_s"), time(out.getString("onset")), out.getDouble("position_angle_deg"), halfWidth(args), sigma(args),
                r -> done.complete(out.put("measurement", r.toJson())), done::completeExceptionally);
        return new Dispatch.Deferred(done);
    }

    private static double halfWidth(JSONObject args) {
        return args.optDouble("half_width_deg", FrontMeasure.HALF_WIDTH);
    }

    private static double sigma(JSONObject args) {
        return args.optDouble("sigma", FrontMeasure.SIGMA);
    }

    private static JSONObject cmeMeasure(JSONObject args) {
        if (args.has("front") == args.has("onset"))
            throw new IllegalArgumentException("give either onset or front");
        String name;
        DoubleUnaryOperator guess;
        double pa;
        if (args.has("front")) {
            name = args.getString("front").strip();
            CmeFronts.Front f = CmeFronts.get().stream().filter(x -> x.name().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no front is named '" + name + "'; cmeFronts lists them"));
            guess = t -> f.height((long) t);
            pa = args.optDouble("position_angle_deg", f.angleDeg());
        } else {
            requireMovie();
            long onset = time(args.getString("onset"));
            double speed;
            if (args.has("speed_km_s")) {
                if (!args.has("position_angle_deg"))
                    throw new IllegalArgumentException("give position_angle_deg with speed_km_s");
                speed = args.getDouble("speed_km_s");
                pa = args.getDouble("position_angle_deg");
            } else {
                SolarEvent evt = CactusTrackPanel.representative(catalogued(args, onset, args.has("position_angle_deg")));
                onset = evt.start;
                speed = evt.getCMEParameters().speedKmPerSecond();
                pa = evt.getCMEParameters().principalAngleDegree();
            }
            guess = CMETracker.constantSpeed(speed, onset);
            name = FrontMeasure.name(onset, pa);
        }
        requireMovie();
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        FrontMeasure.start(name, guess, pa, halfWidth(args), sigma(args), () -> false,
                r -> done.complete(r.toJson().put("name", name)), done::completeExceptionally);
        return new Dispatch.Deferred(done);
    }

    private static JSONObject engageTrack(JSONObject args, CMETracker.Mode mode, long onset, boolean speed, boolean angle) {
        JSONObject out = new JSONObject().put("mode", mode(mode));
        if (speed) {
            double v = args.getDouble("speed_km_s"), pa = args.getDouble("position_angle_deg");
            CactusTrackPanel.engage(v, onset, pa, mode);
            return out.put("onset", TimeUtils.format(onset)).put("speed_km_s", v).put("position_angle_deg", pa).put("catalogued", false);
        }
        RelatedEvents best = catalogued(args, onset, angle);
        CactusTrackPanel.engage(best, mode);
        SolarEvent evt = CactusTrackPanel.representative(best);
        SolarEvent.CMEParameters cme = evt.getCMEParameters();
        return out.put("onset", TimeUtils.format(evt.start)).put("speed_km_s", cme.speedKmPerSecond())
                .put("position_angle_deg", cme.principalAngleDegree()).put("catalogued", true);
    }

    private static RelatedEvents catalogued(JSONObject args, long onset, boolean angle) {
        // Nearest onset within 30 minutes; CACTus often lists several CMEs at one onset, so a given
        // position angle breaks the tie by the smallest angular difference.
        RelatedEvents best = null;
        double bestScore = Double.MAX_VALUE;
        for (RelatedEvents re : CactusTrackPanel.cactusEvents()) {
            SolarEvent evt = CactusTrackPanel.representative(re);
            long gap = Math.abs(evt.start - onset);
            if (gap > 30 * 60_000L)
                continue;
            double off = angle ? Math.abs(((evt.getCMEParameters().principalAngleDegree() - args.getDouble("position_angle_deg")) % 360 + 540) % 360 - 180) : 0;
            double score = off * 1e9 + gap; // the angle first when given, then the onset
            if (score < bestScore) {
                best = re;
                bestScore = score;
            }
        }
        if (best == null)
            throw new IllegalArgumentException("no catalogued CME within 30 minutes of " + TimeUtils.format(onset)
                    + "; run cmeList first, or give speed_km_s and position_angle_deg");
        return best;
    }

    // comets --------------------------------------------------------------------------------------

    /** Searches the movie's range again for the comet (JPL), fetches its ephemeris, then engages on the event thread. */
    private static JSONObject cometTrack(JSONObject args) {
        requireMovie();
        String designation = args.getString("designation");
        CMETracker.Mode mode = mode(args.optString("mode", "warp"));
        long start = Player.getStartTime(), end = Player.getEndTime();
        double field = CometTrackPanel.fieldRsun();
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        Task.submitBackground("comet-track", () -> {
            List<Comets.Sighting> sightings = Comets.search(start, end, field, message -> {});
            for (Comets.Sighting s : sightings)
                if (s.comet().designation().equalsIgnoreCase(designation))
                    return new Object[]{s.comet(), Comets.ephemeris(s.comet(), start, end)};
            throw new IllegalArgumentException("no comet '" + designation + "' in this field and range; cometList gives the designations");
        }, found -> {
            Comets.Comet comet = (Comets.Comet) found[0];
            String message = CometTrackPanel.engageTrack(comet, (Comets.Track) found[1], mode);
            done.complete(new JSONObject().put("designation", comet.designation()).put("mode", mode(mode)).put("message", message));
        }, (logContext, t) -> done.completeExceptionally(t instanceof IllegalArgumentException ? t : new IllegalStateException(String.valueOf(t.getMessage()), t)));
        return new Dispatch.Deferred(done);
    }

    // helpers -------------------------------------------------------------------------------------

    private static void requireMovie() {
        if (Layers.getImageLayers().isEmpty() || !Player.isAvailable()) // isAvailable alone is true for the null layer at start
            throw new IllegalArgumentException("load a coronagraph movie first: tracking works over the loaded frames' time range");
    }

    private static long time(String s) {
        try {
            return new JHVTime(s).milli;
        } catch (java.time.DateTimeException e) {
            throw new IllegalArgumentException("'" + s + "' is not a UTC time such as 2025-09-21T20:00:00");
        }
    }

    private static CMETracker.Mode mode(String name) {
        return CMETracker.Mode.valueOf(name.toUpperCase(Locale.ROOT)); // the schema's enum has refused anything else
    }

    private static String mode(CMETracker.Mode mode) {
        return mode.name().toLowerCase(Locale.ROOT);
    }

    private static JSONObject out(String properties) {
        return new JSONObject().put("type", "object").put("properties", new JSONObject(properties));
    }
}
