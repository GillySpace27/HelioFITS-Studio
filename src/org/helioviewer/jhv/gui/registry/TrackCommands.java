package org.helioviewer.jhv.gui.registry;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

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

    private static final String MODE = "\"mode\":{\"type\":\"string\",\"enum\":[\"warp\",\"crop\"],"
            + "\"description\":\"warp (default): animate the Box-Cox lambda so the corona rubber-bands around a stationary front; "
            + "crop: hold lambda and widen the outer radius instead, like a zoom-out that follows the front\"}";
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
                        + MODE + "}", "onset"),
                out("{\"onset\":{\"type\":\"string\"},\"speed_km_s\":{\"type\":\"number\"},\"position_angle_deg\":{\"type\":\"number\"},"
                        + "\"mode\":{\"type\":\"string\"},\"catalogued\":{\"type\":\"boolean\"}}"),
                TrackCommands::cmeTrack, () -> true));
        CommandRegistry.add(new CommandSpec("cmeFronts",
                "Draw the tracking circle, with a name beside it, on any number of CMEs in the Helioradial views; the view goes on following only the one cmeTrack follows",
                Effect.WRITE,
                object("{\"fronts\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"Replaces the list; [] clears it, and leaving it out only reads it. "
                        + "Each: name, position_angle_deg (counterclockwise from solar north), and either onset (UTC) with speed_km_s, "
                        + "or heights, two or more of {time, rsun} in time order, straight between them and on at the last pair's speed. "
                        + "line_width (default 1) is the circle's line width as a multiple of the normal one, e.g. 2 or 1.5; selected draws it 4 times heavier still. "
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
                "Stop tracking a CME or comet; with restore, put the warp (lambda) and crop back as they were before it started, as the palette's Cancel does",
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
        JSONObject out = engageTrack(args, mode, onset, speed, angle);
        if (hold != null) {
            CMETracker.setHold(hold);
            out.put("hold_after", TimeUtils.format(hold));
        }
        return out;
    }

    private static JSONObject engageTrack(JSONObject args, CMETracker.Mode mode, long onset, boolean speed, boolean angle) {
        JSONObject out = new JSONObject().put("mode", mode(mode));
        if (speed) {
            double v = args.getDouble("speed_km_s"), pa = args.getDouble("position_angle_deg");
            CactusTrackPanel.engage(v, onset, pa, mode);
            return out.put("onset", TimeUtils.format(onset)).put("speed_km_s", v).put("position_angle_deg", pa).put("catalogued", false);
        }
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
        CactusTrackPanel.engage(best, mode);
        SolarEvent evt = CactusTrackPanel.representative(best);
        SolarEvent.CMEParameters cme = evt.getCMEParameters();
        return out.put("onset", TimeUtils.format(evt.start)).put("speed_km_s", cme.speedKmPerSecond())
                .put("position_angle_deg", cme.principalAngleDegree()).put("catalogued", true);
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
        return name.equals("crop") ? CMETracker.Mode.CROP : CMETracker.Mode.WARP;
    }

    private static String mode(CMETracker.Mode mode) {
        return mode.name().toLowerCase(Locale.ROOT);
    }

    private static JSONObject out(String properties) {
        return new JSONObject().put("type", "object").put("properties", new JSONObject(properties));
    }
}
