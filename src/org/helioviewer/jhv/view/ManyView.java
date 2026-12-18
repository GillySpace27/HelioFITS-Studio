package org.helioviewer.jhv.view;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.lut.LUT;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeMap;

public class ManyView implements View {

    private record FrameInfo(View view, JHVTime timeView, int idxView) {}

    /**
     * Published whole and replaced whole, never edited in place.
     *
     * <p>Frames arrive while the movie is being drawn and scrubbed, and a TimeMap is a TreeMap
     * with an index array beside it: a reader crossing a write can see a half-linked tree, or an
     * index that does not match the keys it is indexing. Rebuilding a fresh map and swapping the
     * reference costs a copy of a few hundred entries per batch of arrivals and leaves every
     * reader holding something internally consistent. Each method below snapshots it once.
     */
    private volatile TimeMap<FrameInfo> frameMap;
    /**
     * Every frame, skipped ones included. frameMap is this less the skipped times, so the transport,
     * the export and the sequence filters all see only the survivors through the one map they
     * already read, while the coverage track can still draw the skipped frames greyed (HS-20).
     * Skipping filters nothing at load: a skipped frame stays downloaded, cached and listed.
     */
    private volatile TimeMap<FrameInfo> allFrames;
    private volatile Set<Long> skipped = Set.of(); // frame times in epoch ms
    private volatile boolean hasFITS;
    private volatile @Nullable ClipSet clipSet;
    private final @Nullable View firstView;
    @Nullable
    private View.DataHandler dataHandler; // remembered, so frames arriving later are wired up too
    private volatile int targetFrame;

    /**
     * The median stops moving once this many frames have been seen.
     *
     * <p>The display range is the median over the frames, so while they are still arriving it
     * changes with every batch, and everything already on screen is re-stretched under the
     * viewer. A handful of frames settles the median well enough; letting it follow all forty-five
     * is a movie that visibly shifts brightness for as long as the download lasts.
     */
    private static final int CLIP_SAMPLE = 8;
    private int clipFrames; // how many frames the current clipSet was computed over
    private volatile TimeMap<FrameInfo> sampleFrames; // allFrames plus the frames nested movies skip: the contrast sample

    public ManyView(List<View> views) throws IOException {
        if (views.isEmpty())
            throw new IOException("Empty list of views");
        firstView = views.getFirst();

        TimeMap<FrameInfo> map = new TimeMap<>();
        TimeMap<FrameInfo> sample = new TimeMap<>();
        hasFITS = views.stream().anyMatch(View::hasFITS);
        views.forEach(v -> putDates(map, sample, v));
        map.buildIndex();
        sample.buildIndex();
        allFrames = map;
        frameMap = map;
        sampleFrames = sample;
        recomputeClipSet(sample);
        // unused J2KViews should be abolished by their reaper
    }

    /**
     * Take frames that arrived after this view was published.
     *
     * <p>A movie used to appear all at once: every frame was built before the wrapper existed, so
     * a forty-five frame PUNCH load was minutes of one still image with a counter under it. The
     * wrapper is published on the first frame now and grows, which is what puts each frame into
     * the transport and the coverage timeline as it lands.
     *
     * <p>Call from one thread only (the loader marshals to the EDT). Readers need no lock.
     */
    public void addFrames(List<View> views) {
        if (views.isEmpty())
            return;

        TimeMap<FrameInfo> map = new TimeMap<>();
        map.putAll(allFrames);
        TimeMap<FrameInfo> sample = new TimeMap<>();
        sample.putAll(sampleFrames);
        // The playhead is an index into a map ordered by time, so a frame that lands out of order
        // renumbers every frame after it. Remember where the viewer is by its moment, not its
        // number, or a download reshuffles the picture under them.
        JHVTime at = frameMap.key(targetFrame);
        for (View v : views) {
            hasFITS |= v.hasFITS();
            putDates(map, sample, v);
            if (dataHandler != null)
                v.setDataHandler(dataHandler);
        }
        map.buildIndex();
        sample.buildIndex();
        allFrames = map;
        sampleFrames = sample;
        publish(at);
        if (clipFrames < CLIP_SAMPLE) // the first CLIP_SAMPLE frames to arrive, skipped ones among them: a skip never changes the contrast
            recomputeClipSet(sample);
    }

    // frameMap from allFrames less the skipped times; the playhead stays on its moment. Never empty:
    // if every frame were skipped the movie would keep them all (setSkipped refuses that anyway).
    private void publish(JHVTime at) {
        TimeMap<FrameInfo> all = allFrames;
        Set<Long> skip = skipped;
        TimeMap<FrameInfo> map = all;
        if (!skip.isEmpty()) {
            TimeMap<FrameInfo> survivors = new TimeMap<>();
            for (FrameInfo f : all.values())
                if (!skip.contains(f.timeView.milli))
                    survivors.put(f.timeView, f);
            if (!survivors.isEmpty()) {
                survivors.buildIndex();
                map = survivors;
            }
        }
        frameMap = map;
        targetFrame = map.nearestIndex(at);
    }

    /**
     * Skip these frames (epoch ms) in playback and export. Times that name no frame are kept, so a
     * skip saved in a session still applies to a frame that has not arrived yet. Refused, returning
     * false, when it would leave no frame to show. Call on the EDT.
     */
    public boolean setSkipped(Set<Long> times) {
        int survivors = 0;
        for (FrameInfo f : allFrames.values())
            if (!times.contains(f.timeView.milli))
                survivors++;
        if (survivors == 0)
            return false;
        JHVTime at = frameMap.key(targetFrame);
        skipped = Set.copyOf(times);
        publish(at);
        return true;
    }

    /** The number of the surviving frame nearest this moment. */
    public int nearestFrame(JHVTime time) {
        return frameMap.nearestIndex(time);
    }

    /** Whether the frame at this time is skipped. */
    public boolean isSkipped(long milli) {
        return skipped.contains(milli);
    }

    /** Every frame's time in epoch ms, skipped ones included, in time order. */
    public long[] allFrameTimes() {
        TimeMap<FrameInfo> all = allFrames;
        long[] times = new long[all.maxIndex() + 1];
        int i = 0;
        for (FrameInfo f : all.values())
            times[i++] = f.timeView.milli;
        return times;
    }

    private void recomputeClipSet(TimeMap<FrameInfo> map) {
        List<ClipSet> clipSets = new ArrayList<>();
        for (FrameInfo frameInfo : map.values()) {
            clipSets.add(frameInfo.view.getClipSet());
        }
        clipFrames = clipSets.size();
        clipSet = ClipSet.median(clipSets);
    }

    // map gets the frames this movie plays; sample also gets the frames a nested movie skips, for contrast.
    private static void putDates(TimeMap<FrameInfo> map, TimeMap<FrameInfo> sample, View v) {
        if (v instanceof ManyView manyView) {
            map.putAll(manyView.frameMap); // its survivors: a frame it skips stays out of the movie built on it
            sample.putAll(manyView.sampleFrames); // but still counts toward contrast, as it does in the nested movie
            return;
        }
        int m = v.getMaximumFrameNumber();
        for (int i = 0; i <= m; i++) {
            JHVTime t = v.getFrameTime(i);
            FrameInfo f = new FrameInfo(v, t, i);
            map.put(t, f);
            sample.put(t, f);
        }
    }

    @Override
    public void abolish() {
        allFrames.values().forEach(frameInfo -> frameInfo.view.abolish());
    }

    @Override
    public void clearCache() {
        allFrames.values().forEach(frameInfo -> frameInfo.view.clearCache());
    }

    @Override
    public void setFilter(ImageFilter.Type t) {
        allFrames.values().forEach(frameInfo -> frameInfo.view.setFilter(t)); // skipped frames too: an unskipped one comes back filtered
    }

    @Override
    public void setRange(double min, double max) {
        allFrames.values().forEach(frameInfo -> frameInfo.view.setRange(min, max));
    }

    @Override
    public ImageFilter.Type getFilter() {
        return frameMap.indexedValue(0).view.getFilter();
    }

    @Override
    public org.helioviewer.jhv.image.FilterChain getFilterChain() {
        return frameMap.indexedValue(0).view.getFilterChain();
    }

    @Override
    public boolean isSettled(@Nullable ImageData shown, org.helioviewer.jhv.time.JHVTime t) {
        // the movie's frame for t, then the frame's own view on its size (a block factor asked for and not yet decoded)
        return showsFrame(shown, t) && frameMap.indexedValue(targetFrame).view.isSettled(shown, shown.metaData().getViewpoint().time);
    }

    @Override
    public int blockFactor() {
        return frameMap.indexedValue(targetFrame).view.blockFactor();
    }

    @Override
    public void decode(Position viewpoint, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        // indexedValue clamps through key(), so a targetFrame left over from a shorter map is
        // pulled into range rather than reaching past the end of the index.
        TimeMap<FrameInfo> map = frameMap;
        map.indexedValue(targetFrame).view.decode(viewpoint, pixFactor, factor, clipRange);
        // Track playback direction for FrameBufferer and immediate lookahead.
        int frames = map.maxIndex() + 1;
        if (lastDecoded >= 0 && targetFrame != lastDecoded) // the shorter way round says which way it went
            step = Math.floorMod(targetFrame - lastDecoded, frames) <= frames / 2 ? 1 : -1;
        lastDecoded = targetFrame;
        // Immediate short lookahead using the exact pixFactor; FrameBufferer handles full-range warming.
        // Skip lookahead during single-frame filter preview so dragging sliders never decodes neighbor frames.
        if (firstView == null || !firstView.isPreviewMode()) {
            for (int i = 1; i <= Math.min(PREFETCH_AHEAD, frames - 1); i++)
                map.indexedValue(Math.floorMod(targetFrame + step * i, frames)).view.prefetch(pixFactor, factor, clipRange);
        }
    }

    @Override
    public boolean isFrameBuffered(int frame, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        TimeMap<FrameInfo> map = frameMap;
        if (frame < 0 || frame > map.maxIndex())
            return false;
        FrameInfo info = map.indexedValue(frame);
        return info.view.isFrameBuffered(info.idxView, pixFactor, factor, clipRange);
    }

    @Override
    public boolean prefetchFrame(int frame, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        TimeMap<FrameInfo> map = frameMap;
        if (frame < 0 || frame > map.maxIndex())
            return false;
        FrameInfo info = map.indexedValue(frame);
        return info.view.prefetchFrame(info.idxView, pixFactor, factor, clipRange);
    }

    /** Last detected playhead step direction (+1 forward, -1 reverse). */
    public int playbackStep() {
        return step;
    }

    @Override
    public boolean isCurrentDecode(@Nullable ImageData shown) {
        return frameMap.indexedValue(targetFrame).view.isCurrentDecode(shown);
    }

    private static final int PREFETCH_AHEAD = 6;
    // Which way the playhead last moved: forward, backward on a swing or a reverse scrub. EDT only.
    private int lastDecoded = -1;
    private int step = 1;

    @Nullable
    @Override
    public LUT getDefaultLUT() {
        return frameMap.indexedValue(0).view.getDefaultLUT();
    }

    @Nullable
    @Override
    public ClipSet getClipSet() {
        return clipSet;
    }

    @Override
    public boolean hasFITS() {
        return hasFITS;
    }

    @Nullable
    @Override
    public org.helioviewer.jhv.io.DataUri.Format getFormat() {
        // The frames of one layer come from one query, so the first speaks for all of them.
        return firstView == null ? null : firstView.getFormat();
    }

    @Override
    public boolean isMultiFrame() {
        return frameMap.maxIndex() > 0;
    }

    @Override
    public int getCurrentFrameNumber() {
        return targetFrame;
    }

    @Override
    public int getMaximumFrameNumber() {
        return frameMap.maxIndex();
    }

    @Override
    public void setDataHandler(View.DataHandler _dataHandler) {
        dataHandler = _dataHandler; // kept, so frames added later are wired up the same way
        allFrames.values().forEach(frameInfo -> frameInfo.view.setDataHandler(_dataHandler));
    }

    @Nullable
    @Override
    public AtomicBoolean getFrameCompletion(int frame) {
        FrameInfo frameInfo = frameMap.indexedValue(frame);
        return frameInfo.view.getFrameCompletion(frameInfo.idxView);
    }

    @Nullable
    @Override
    public org.helioviewer.jhv.image.DecodedImage frameImage(int frame) {
        FrameInfo frameInfo = frameMap.indexedValue(frame);
        return frameInfo.view.frameImage(frameInfo.idxView);
    }

    @Nullable
    @Override
    public String frameKey(int frame) {
        FrameInfo frameInfo = frameMap.indexedValue(frame);
        return frameInfo.view.frameKey(frameInfo.idxView);
    }

    @Override
    public JHVTime getFrameTime(int frame) {
        return frameMap.key(frame);
    }

    @Override
    public JHVTime getFirstTime() {
        return frameMap.firstKey();
    }

    @Override
    public JHVTime getLastTime() {
        return frameMap.lastKey();
    }

    @Override
    public boolean setNearestFrame(JHVTime time) {
        TimeMap<FrameInfo> map = frameMap;
        int frame = map.nearestIndex(time);
        FrameInfo frameInfo = map.indexedValue(frame);
        if (frameInfo.view.setNearestFrame(frameInfo.timeView)) {
            targetFrame = frame;
            return true;
        }
        return false;
    }

    @Override
    public JHVTime getNearestTime(JHVTime time) {
        return frameMap.nearestKey(time);
    }

    @Override
    public JHVTime getLowerTime(JHVTime time) {
        return frameMap.lowerKey(time);
    }

    @Override
    public JHVTime getHigherTime(JHVTime time) {
        return frameMap.higherKey(time);
    }

    @Override
    public MetaData getMetaData(JHVTime time) {
        FrameInfo frameInfo = frameMap.nearestValue(time);
        return frameInfo.view.getMetaData(frameInfo.timeView);
    }

    @Nonnull
    @Override
    public String getXMLMetaData() {
        return frameMap.indexedValue(targetFrame).view.getXMLMetaData();
    }

    @Nonnull
    @Override
    public String getXMLMetaData(int frame) {
        if (frame < 0 || frame > frameMap.maxIndex())
            return EMPTY_METAXML;
        FrameInfo frameInfo = frameMap.indexedValue(frame);
        return frameInfo.view.getXMLMetaData(frameInfo.idxView);
    }

}
