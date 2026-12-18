package org.helioviewer.jhv.view;

import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.lut.LUT;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.time.JHVTime;

public interface View {

    record ImageData(
            @Nonnull ImageBuffer imageBuffer,
            @Nonnull MetaData metaData,
            @Nonnull Region region,
            @Nonnull Position viewpoint,
            int level) {} // decode resolution level, 0 = full; 0 for a view with no levels

    /** True when {@code shown}, the data this view's layer last published, is the frame nearest time t. */
    default boolean showsFrame(@Nullable ImageData shown, JHVTime t) {
        return shown != null && shown.metaData().getViewpoint().time.equals(getNearestTime(t));
    }

    /**
     * True when {@code shown} is what a capture at time t should hold: the right frame, and for a
     * view that decodes in steps (J2K, a computed filter) the final step. A frame alone is enough
     * for the rest.
     */
    default boolean isSettled(@Nullable ImageData shown, JHVTime t) {
        return showsFrame(shown, t);
    }

    /**
     * True only when {@code shown} is known to be this view's decode of the current frame under the
     * current settings, so nothing better is on the way. A view that cannot tell answers false.
     */
    default boolean isCurrentDecode(@Nullable ImageData shown) {
        return false;
    }

    interface DataHandler {
        void handleData(ImageData imageData);
    }

    String EMPTY_METAXML = "<xml/>";
    AtomicBoolean complete = new AtomicBoolean(true);

    @Nullable
    default APIRequest getAPIRequest() {
        return null;
    }

    default void abolish() {}

    default void clearCache() {}

    // Set a shared fixed [min, max] display range across this view's frames (FITS only); no-op otherwise
    default void setRange(double min, double max) {}

    // The filter now lives in the layer's ImageProcessingSettings rather than on the view itself.
    // These bridge to it, so a caller holding only a View still reads and sets the real filter;
    // BaseView overrides them, and a view with no settings of its own stays unfiltered.
    default void setFilter(ImageFilter.Type t) {}

    default ImageFilter.Type getFilter() {
        return ImageFilter.Type.None;
    }

    /** The filters applied after getFilter(), each with a strength; empty for a single filter. */
    default org.helioviewer.jhv.image.FilterChain getFilterChain() {
        return org.helioviewer.jhv.image.FilterChain.EMPTY;
    }

    default void decode(Position viewpoint, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {}

    /** The block factor of the frame last decoded (Pixel sampling): 1 when the full grid is drawn. */
    default int blockFactor() {
        return 1;
    }

    /** Decode this frame into the image cache in the background, ahead of being asked for it. Shows nothing. */
    default void prefetch(@Nullable ClipSet.Range clipRange) {}

    /** Prefetch using the active viewport's pixel factor so block-mean and J2K resolution levels match decode(). */
    default void prefetch(double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        prefetch(clipRange);
    }

    /** True when the decoded frame for the given index and viewport settings is currently resident in memory. */
    default boolean isPreviewMode() {
        return false;
    }

    default boolean isFrameBuffered(int frame, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        return false;
    }

    /**
     * Synchronously decode {@code frame} into the in-memory frame cache on the caller's background
     * thread if its source data is already available locally and not yet buffered. Never starts
     * network downloads. Returns true if a new frame was placed into memory.
     */
    default boolean prefetchFrame(int frame, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        return false;
    }

    @Nullable
    default ClipSet getClipSet() {
        return null;
    }

    @Nullable
    default String getBaseName() {
        return null;
    }

    /**
     * What this view decoded, or null when it cannot say. Reported so the layer list can show at a
     * glance whether a row is an 8-bit browse product or the calibrated original: the two look
     * identical in a layer name and are very different data.
     */
    @Nullable
    default org.helioviewer.jhv.io.DataUri.Format getFormat() {
        return null;
    }

    /**
     * The source image's full pixel dimensions as {x, y}, or null when the view cannot say.
     *
     * <p>Only the JPEG 2000 views can, and only they need to: they decode at whichever resolution
     * level the current zoom asked for, so the frame in memory is routinely smaller than the image
     * on the server. For a format that arrives whole (FITS, PNG) the decoded frame IS the native
     * one, and a caller with the frame in hand already has the answer.
     */
    @Nullable
    default int[] getNativeSize() {
        return null;
    }

    @Nullable
    default LUT getDefaultLUT() {
        return null;
    }

    default boolean hasFITS() {
        return false;
    }

    default boolean isMultiFrame() {
        return false;
    }

    default int getCurrentFrameNumber() {
        return 0;
    }

    default int getMaximumFrameNumber() {
        return 0;
    }

    void setDataHandler(DataHandler dataHandler);

    /** Stop fetching ahead of what is on screen. */
    default void stopDownloading() {}

    default boolean isDownloading() {
        return false;
    }

    default boolean isComplete() {
        return true;
    }

    @Nullable
    default AtomicBoolean getFrameCompletion(int frame) {
        return complete;
    }

    // Number of frames fully loaded/cached (what the timeline draws as "complete").
    default int getCompleteFrameCount() {
        int max = getMaximumFrameNumber();
        if (isComplete())
            return max + 1;
        int n = 0;
        for (int i = 0; i <= max; i++) {
            AtomicBoolean status = getFrameCompletion(i);
            if (status != null && status.get())
                n++;
        }
        return n;
    }

    JHVTime getFrameTime(int frame);

    JHVTime getFirstTime();

    JHVTime getLastTime();

    // <!- only for Layers
    boolean setNearestFrame(JHVTime time);

    /** Index of the frame nearest {@code time}, without moving this view's target frame. */
    default int nearestFrame(JHVTime time) {
        return 0;
    }

    JHVTime getNearestTime(JHVTime time);

    JHVTime getLowerTime(JHVTime time);

    JHVTime getHigherTime(JHVTime time);

    MetaData getMetaData(JHVTime time);
    // -->

    @Nonnull
    default String getXMLMetaData() {
        return EMPTY_METAXML;
    }

    /** One frame's metadata as {@link #getXMLMetaData} gives the current one's; EMPTY_METAXML when the view keeps none. */
    @Nonnull
    default String getXMLMetaData(int frame) {
        return EMPTY_METAXML;
    }

    /**
     * A stable identity for what is behind a frame (the file's URI), or null when frames have
     * none (a stream). The computed-frame cache keys on it, so it must change whenever the pixels
     * could.
     */
    @Nullable
    default String frameKey(int frame) {
        return null;
    }

    /**
     * One frame's unfiltered decode, synchronously, for a sequence filter that needs every frame
     * at once. Null when the view cannot provide it: a JPEG 2000 stream decodes on demand at the
     * zoom's resolution level, and there is no whole frame to hand over. Called off the EDT.
     */
    @Nullable
    default org.helioviewer.jhv.image.DecodedImage frameImage(int frame) {
        return null;
    }

}
