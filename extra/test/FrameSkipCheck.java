package org.helioviewer.jhv.app.state;

import java.util.List;
import java.util.Set;

import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.view.ManyView;
import org.helioviewer.jhv.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * HS-20 frame skipping: a skipped frame leaves the movie's numbered frames (what the transport, the
 * export and the sequence filters read) but stays in the full list (what the coverage track draws),
 * frame numbers and times agree after a skip, the playhead keeps its moment, a skip saved before its
 * frame arrives applies on arrival, the last frame cannot be skipped, and the skip is part of what
 * undo compares and names. Headless; no data.
 */
public final class FrameSkipCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    /** One frame at one moment. Not NullView, whose metadata loads SPICE natives a check does not have (as StreamingMovieCheck). */
    private record Frame(JHVTime time) implements View {
        @Override public void setDataHandler(View.DataHandler dataHandler) {}
        @Override public JHVTime getFrameTime(int frame) { return time; }
        @Override public JHVTime getFirstTime() { return time; }
        @Override public JHVTime getLastTime() { return time; }
        @Override public boolean setNearestFrame(JHVTime t) { return true; }
        @Override public JHVTime getNearestTime(JHVTime t) { return time; }
        @Override public JHVTime getLowerTime(JHVTime t) { return time; }
        @Override public JHVTime getHigherTime(JHVTime t) { return time; }
        @Override public org.helioviewer.jhv.metadata.MetaData getMetaData(JHVTime t) { return null; }
        // A contrast range that differs per frame (its time in seconds), so a sample that drops a frame shows.
        @Override public org.helioviewer.jhv.view.ClipSet getClipSet() {
            org.helioviewer.jhv.view.ClipSet.Range r = new org.helioviewer.jhv.view.ClipSet.Range(0, time.milli / 1000f);
            return new org.helioviewer.jhv.view.ClipSet(r, r);
        }
    }

    private static List<View> frames(long... ms) {
        return java.util.Arrays.stream(ms).mapToObj(t -> (View) new Frame(new JHVTime(t))).toList();
    }

    private static long[] numbered(View v) {
        long[] out = new long[v.getMaximumFrameNumber() + 1];
        for (int i = 0; i < out.length; i++)
            out[i] = v.getFrameTime(i).milli;
        return out;
    }

    private static JSONObject snapshot(JSONArray skipped) {
        JSONObject data = new JSONObject().put("imageParams", new JSONObject());
        if (skipped != null)
            data.put(ImageLayer.SKIPPED_FRAMES_KEY, skipped);
        JSONObject entry = new JSONObject().put("id", "a").put("enabled", true).put("data", data);
        return new JSONObject().put(UndoStack.ROOT, new JSONObject().put("imageLayers", new JSONArray().put(entry)));
    }

    public static void main(String[] args) throws Exception {
        ManyView movie = new ManyView(frames(1000, 2000, 3000, 4000, 5000));

        movie.setNearestFrame(new JHVTime(3000));
        expect("playhead starts on 3000", movie.getFrameTime(movie.getCurrentFrameNumber()).milli == 3000);

        expect("skipping 2000 and 4000 is accepted", movie.setSkipped(Set.of(2000L, 4000L)));
        expect("numbered frames are the survivors, in time order",
                java.util.Arrays.equals(numbered(movie), new long[]{1000, 3000, 5000}));
        expect("the full list still has every frame",
                java.util.Arrays.equals(movie.allFrameTimes(), new long[]{1000, 2000, 3000, 4000, 5000}));
        expect("isSkipped names the skipped frames only", movie.isSkipped(2000) && movie.isSkipped(4000) && !movie.isSkipped(3000));
        expect("the playhead keeps its moment across the renumbering",
                movie.getFrameTime(movie.getCurrentFrameNumber()).milli == 3000);
        expect("nearestFrame finds a survivor's number", movie.nearestFrame(new JHVTime(5000)) == 2);
        expect("first and last time are the survivors'", movie.getFirstTime().milli == 1000 && movie.getLastTime().milli == 5000);

        expect("skipping every frame is refused",
                !movie.setSkipped(Set.of(1000L, 2000L, 3000L, 4000L, 5000L)));
        expect("a refused skip changes nothing", java.util.Arrays.equals(numbered(movie), new long[]{1000, 3000, 5000}));

        // A session names a frame that has not arrived yet: the skip waits for it.
        expect("a skip naming a frame not yet arrived is accepted", movie.setSkipped(Set.of(2000L, 6000L)));
        movie.addFrames(frames(6000, 7000));
        expect("the arriving frame that was named is skipped, the other joins",
                java.util.Arrays.equals(numbered(movie), new long[]{1000, 3000, 4000, 5000, 7000}));
        expect("the full list grew by both", movie.allFrameTimes().length == 7);

        expect("restoring every frame is accepted", movie.setSkipped(Set.of()));
        expect("every frame is numbered again", numbered(movie).length == 7);

        // A movie built on a movie that skips frames leaves those frames out (an export of a stack).
        ManyView inner = new ManyView(frames(1000, 2000, 3000));
        inner.setSkipped(Set.of(2000L));
        ManyView outer = new ManyView(List.of(inner));
        expect("a movie built on one that skips frames takes only its survivors",
                java.util.Arrays.equals(numbered(outer), new long[]{1000, 3000}));
        ManyView innerSkip = new ManyView(frames(1000, 2000, 9000)); // medians: 5 s without 2000, 2 s with it
        innerSkip.setSkipped(Set.of(2000L));
        expect("its contrast is sampled over every frame, the inner skipped one too",
                java.util.Objects.equals(new ManyView(List.of(innerSkip)).getClipSet(),
                        new ManyView(List.of(new ManyView(frames(1000, 2000, 9000)))).getClipSet()));

        // The coverage track: the interval around a skipped frame is not an archive gap, a real one is.
        long[] all = {1000, 2000, 3000, 4000, 8000};
        expect("an interval with a skipped frame inside is not a gap",
                !org.helioviewer.jhv.timelines.CoverageTimelineLayer.isGap(1000, 3000, all, 1000));
        expect("an interval with no frame inside is a gap",
                org.helioviewer.jhv.timelines.CoverageTimelineLayer.isGap(4000, 8000, all, 1000));
        expect("an interval of one cadence is not a gap",
                !org.helioviewer.jhv.timelines.CoverageTimelineLayer.isGap(3000, 4000, all, 1000));

        // The session key reads back what it writes and ignores what is not a time.
        JSONObject saved = new JSONObject().put(ImageLayer.SKIPPED_FRAMES_KEY, new JSONArray().put(5000L).put("junk").put(1000L));
        expect("readSkippedFrames reads the times and drops junk", ImageLayer.readSkippedFrames(saved).equals(Set.of(1000L, 5000L)));
        expect("readSkippedFrames of a layer with none is empty", ImageLayer.readSkippedFrames(new JSONObject()).isEmpty());

        // Undo compares the skip and names it.
        JSONObject before = UndoStack.key(snapshot(null));
        JSONObject after = UndoStack.key(snapshot(new JSONArray().put(2000L)));
        expect("undo's key differs when a frame is skipped", !before.similar(after));
        expect("undo names the step", UndoStack.label(before, after).contains("Skip frame"));
        expect("undo's key is unchanged when nothing is skipped", before.similar(UndoStack.key(snapshot(null))));

        System.out.println(failures == 0 ? "FrameSkipCheck: all passed" : "FrameSkipCheck: " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    private FrameSkipCheck() {}
}
