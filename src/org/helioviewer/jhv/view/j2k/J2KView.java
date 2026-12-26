package org.helioviewer.jhv.view.j2k;

import java.awt.EventQueue;
import java.lang.ref.Cleaner;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.image.DecodedImage;
import org.helioviewer.jhv.image.ImageBufferCache;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.image.lut.LUT;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.io.DataUri;
import org.helioviewer.jhv.metadata.BasicMetaData;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.XMLMetaDataContainer;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.thread.AppThread;
import org.helioviewer.jhv.thread.LatestWorker;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeMap;
import org.helioviewer.jhv.view.BaseView;
import org.helioviewer.jhv.view.j2k.jpip.JPIPMovieHead;
import org.helioviewer.jhv.view.j2k.jpip.JPIPStore;
import org.helioviewer.jhv.view.ClipSet;


public class J2KView extends BaseView {

    private static final AtomicInteger globalSerial = new AtomicInteger();

    private static final Cleaner reaper = Cleaner.create();
    private final Cleaner.Cleanable abolishable;
    @SuppressWarnings("FieldCanBeLocal")
    // Cleaner tracks reachability of this token; the cleanup action must not capture this J2KView.
    private final Object cleanerToken = new Object();

    private final APIRequest request;
    protected final int serial;

    private final J2KSource source;
    private final int maxFrame;
    private int targetFrame;

    private final String[] xmlMetaData;
    private final TimeMap<Integer> frameMap = new TimeMap<>();

    protected final J2KReader reader;

    public J2KView(LatestWorker<DecodedImage> _executor, APIRequest _request, DataUri _dataUri, ImageProcessingSettings _processingSettings) throws Exception {
        this(_executor, _request, _dataUri, _processingSettings, null);
    }

    /** @param head the movie as it was when last opened, to open it without the server; null to ask the server */
    public J2KView(LatestWorker<DecodedImage> _executor, APIRequest _request, DataUri _dataUri, ImageProcessingSettings _processingSettings, @Nullable JPIPMovieHead head) throws Exception {
        super(_executor, _dataUri, _processingSettings);
        serial = globalSerial.incrementAndGet();
        request = _request;

        J2KSource acquiredSource = null;
        J2KReader acquiredReader = null;
        try {
            boolean isJP2 = dataUri.format() == DataUri.Format.JP2;
            switch (dataUri.format()) {
                case JPIP -> {
                    J2KSource.Remote remote = new J2KSource.Remote();
                    source = acquiredSource = remote;
                    reader = acquiredReader = new J2KReader(dataUri.uri(), remote, head);
                }
                case JP2, JPX -> {
                    reader = null;
                    source = acquiredSource = new J2KSource.Local(dataUri.file().toString(), isJP2);
                }
                default -> throw new Exception("Unknown image type");
            }
            source.open();

            LUT lut = source.getLUT();
            if (lut != null)
                builtinLUT = lut;

            maxFrame = source.maxFrame();
            metaData = new MetaData[maxFrame + 1];
            xmlMetaData = new String[maxFrame + 1];
            source.extractMetaData(xmlMetaData);
            int missing = 0;
            for (int i = 0; i <= maxFrame; i++) {
                try {
                    if (xmlMetaData[i] == null)
                        throw new Exception("Missing XML metadata");
                    metaData[i] = new FitsMetaData(new XMLMetaDataContainer(xmlMetaData[i]), dataUri.sourceUri());
                } catch (Exception e) {
                    missing++;
                    xmlMetaData[i] = EMPTY_METAXML;
                    // A remote frame after the first has no resolution set until its codestream
                    // arrives; a movie's frames share one size, so the first frame's stands in.
                    ResolutionSet set = source.readResolutionSet(i);
                    if (set == null)
                        set = source.readResolutionSet(0);
                    ResolutionSet.Level level = set.getLevel(0);
                    metaData[i] = new BasicMetaData(level.width(), level.height(), dataUri.baseName(), dataUri.sourceUri());
                    Log.warn("Helioviewer metadata missing for layer " + i, e);
                }
                if (frameMap.put(metaData[i].getViewpoint().time, i) != null) // log duplicated
                    Log.warn("Duplicate time stamp: " + metaData[i].getViewpoint().time);
            }
            frameMap.buildIndex();
            // Frames without a header have no time of their own, so a movie with several of them
            // collapses onto one time stamp: say what actually went wrong.
            if (frameMap.maxIndex() != maxFrame && missing > 0)
                throw new Exception("The server sent no FITS header for " + missing + " of " + (maxFrame + 1)
                        + " frames of this movie, so their times are unknown");
            if (frameMap.maxIndex() != maxFrame)
                throw new Exception("Duplicated time stamps");

            if (reader != null) {
                String[] cacheKey = new String[maxFrame + 1];
                if (request != null) {
                    for (int i = 0; i <= maxFrame; i++) {
                        long milli = frameMap.key(i).milli;
                        if (milli != metaData[i].getViewpoint().time.milli)
                            Log.warn("Badly ordered metadata: " + dataUri + "[" + i + "]: expected " + frameMap.key(i) + ", got " + metaData[i].getViewpoint().time);
                        cacheKey[i] = JPIPStore.key(request.server(), request.sourceId(), milli);
                    }
                    if (head == null)
                        JPIPMovieHead.save(request, dataUri.uri(), ((J2KSource.Remote) source).cache());
                }
                reader.setCacheKey(cacheKey);
            }
            if (isJP2)
                source.close(); // JP2, close asap

            abolishable = reaper.register(cleanerToken, new J2KAbolisher(serial, reader, source));
        } catch (Exception e) {
            try {
                if (acquiredReader != null)
                    acquiredReader.stop();
                if (acquiredSource != null)
                    acquiredSource.destroy();
            } catch (Exception cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw new Exception(e.getMessage() + ": " + dataUri, e);
        }
    }

    private static void clearCache(int aSerial) {
        ImageBufferCache.invalidateIf(key -> key instanceof J2KDecodeKey dk && dk.serial() == aSerial);
    }

    private record J2KAbolisher(int aSerial, J2KReader aReader, J2KSource aSource) implements Runnable {
        @Override
        public void run() {
            // reader abolish may take too long in stressed conditions
            AppThread.create(() -> {
                try {
                    if (aReader != null) {
                        aReader.stop();
                    }
                    aSource.destroy();
                } catch (RuntimeException e) {
                    Log.error(e);
                } finally {
                    clearCache(aSerial);
                }
            }, "HFS-J2KAbolisher").start();
        }
    }

    @Nullable
    @Override
    public APIRequest getAPIRequest() {
        return request;
    }

    @Override
    public void abolish() {
        abolishable.clean();
    }

    @Override
    public void clearCache() {
        clearCache(serial);
    }

    @Override
    public boolean isMultiFrame() {
        return maxFrame > 0;
    }

    @Override
    public int getCurrentFrameNumber() {
        return targetFrame;
    }

    @Override
    public int getMaximumFrameNumber() {
        return maxFrame;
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
        int frame = frameMap.nearestValue(time);
        if (frame != targetFrame) {
            if (frame > source.getPartialUntil())
                return false;
            targetFrame = frame;
        }
        return true;
    }

    @Override
    public int nearestFrame(JHVTime time) {
        return frameMap.nearestValue(time);
    }

    @Override
    public JHVTime getFrameTime(int frame) {
        return frameMap.key(frame);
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
        return metaData[frameMap.nearestValue(time)];
    }

    @Override
    public void stopDownloading() {
        if (reader != null)
            reader.stopReadAhead();
    }

    private volatile boolean isDownloading;

    void setDownloading(boolean val) {
        isDownloading = val;
    }

    @Override
    public boolean isDownloading() {
        return isDownloading;
    }

    protected J2KParams.Decode getDecodeParams(int frame, double pixFactor, float factor) {
        ResolutionSet.Level res;
        if (ExportMovie.isRecording()) { // all bets are off
            res = source.resolutionSet(frame).getLevel(0);
            factor = 1;
        } else {
            MetaData m = metaData[frame];
            int reqHeight = (int) (m.getPhysicalRegion().height * pixFactor + .5);
            res = source.resolutionSet(frame).getNextLevel(reqHeight, reqHeight);
        }

        return new J2KParams.Decode(frame, res.subImage(), res.level(), factor);
    }

    private int currentLevel = 10000;

    private void signalReader(J2KParams.Decode decodeParams, Position viewpoint) {
        int level = decodeParams.level;
        boolean priority = !Player.isPlaying();

        if (priority || level < currentLevel) {
            reader.signal(new J2KParams.Read(this, (J2KSource.Remote) source, decodeParams, viewpoint, priority));
            currentLevel = level;
        }
    }

    private static final int PREFETCH_AHEAD = 6;
    private static final int PREFETCH_QUEUE_MAX = 32;
    private static final java.util.concurrent.ExecutorService j2kPrefetchPool = AppThread.createIdleExecutor(
            "J2K-Prefetch", Math.max(1, org.helioviewer.jhv.thread.DecodePool.width() / 2));
    private static final java.util.Set<J2KDecodeKey> j2kPrefetching = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private int lastDecodedFrame = -1;
    private int playbackStep = 1;

    @Override
    public void decode(Position viewpoint, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        J2KParams.Decode decodeParams = getDecodeParams(targetFrame, pixFactor, factor);
        source.setPlayhead(decodeParams.frame);
        AtomicBoolean status = source.getFrameStatus(decodeParams.frame, decodeParams.level); // before signalling to reader
        boolean cacheResult = status != null && status.get();
        if (reader != null && !cacheResult) {
            signalReader(decodeParams, viewpoint);
        }

        J2KDecodeKey key = new J2KDecodeKey(serial, decodeParams, processingSettings.getFilter(), processingSettings.getFilterChain());
        DecodedImage image = ImageBufferCache.get(key);
        if (image != null) {
            // Mark running decodes stale before publishing this cached result.
            executor.invalidate();
            sendDataToHandler(decodeParams.frame, viewpoint, image, decodeParams.level, () -> sameFilter(key));
        } else {
            // While playing, if a projection switch or zoom changed the requested resolution level,
            // publish any already-cached level of this exact frame immediately so playback does not
            // stall while the target level decodes or arrives over JPIP, and let throttled
            // FrameBufferer upgrade levels in the background rather than flooding OpenJPEG at 120 Hz.
            if (Player.isPlaying() && !ExportMovie.isRecording() && publishCachedFallback(decodeParams, viewpoint, key)) {
                org.helioviewer.jhv.layers.FrameBufferer.request();
            } else {
                submitDecode(decodeParams, viewpoint, cacheResult);
            }
        }
        prefetchAhead(decodeParams.frame, pixFactor, factor);
    }

    private boolean publishCachedFallback(J2KParams.Decode target, Position viewpoint, J2KDecodeKey targetKey) {
        ResolutionSet resSet = source.resolutionSet(target.frame);
        int levels = resSet.numLevels();
        if (levels <= 1)
            return false;
        for (int delta = 1; delta < levels; delta++) {
            for (int sign = -1; sign <= 1; sign += 2) {
                int lvl = target.level + sign * delta;
                if (lvl < 0 || lvl >= levels)
                    continue;
                ResolutionSet.Level res = resSet.getLevel(lvl);
                J2KParams.Decode altParams = new J2KParams.Decode(target.frame, res.subImage(), res.level(), target.factor);
                J2KDecodeKey altKey = new J2KDecodeKey(serial, altParams, targetKey.filter(), targetKey.chain());
                DecodedImage hit = ImageBufferCache.get(altKey);
                if (hit != null) {
                    sendDataToHandler(target.frame, viewpoint, hit, res.level(), () -> sameFilter(targetKey));
                    return true;
                }
            }
        }
        return false;
    }

    // Lookahead decode for already-arrived J2K/JPX frames in the playhead's direction so playback
    // hits ImageBufferCache instead of stalling one frame at a time. Never triggers network fetches.
    private void prefetchAhead(int currentFrame, double pixFactor, float factor) {
        if (maxFrame <= 0)
            return;
        int frames = maxFrame + 1;
        if (lastDecodedFrame >= 0 && currentFrame != lastDecodedFrame)
            playbackStep = Math.floorMod(currentFrame - lastDecodedFrame, frames) <= frames / 2 ? 1 : -1;
        lastDecodedFrame = currentFrame;

        int limit = Math.min(PREFETCH_AHEAD, maxFrame);
        org.helioviewer.jhv.image.ImageFilter.Type filterType = processingSettings.getFilter();
        org.helioviewer.jhv.image.FilterChain chain = processingSettings.getFilterChain();
        OpjSource opjSource = source.source();
        if (opjSource == null)
            return;

        for (int i = 1; i <= limit; i++) {
            if (j2kPrefetching.size() >= PREFETCH_QUEUE_MAX)
                break;
            int nextFrame = Math.floorMod(currentFrame + playbackStep * i, frames);
            if (nextFrame > source.getPartialUntil())
                continue;
            J2KParams.Decode nextParams = getDecodeParams(nextFrame, pixFactor, factor);
            AtomicBoolean st = source.getFrameStatus(nextFrame, nextParams.level);
            if (st == null || !st.get())
                continue;
            J2KDecodeKey prefKey = new J2KDecodeKey(serial, nextParams, filterType, chain);
            if (ImageBufferCache.get(prefKey) != null || !j2kPrefetching.add(prefKey))
                continue;
            ResolutionSet resSet = source.resolutionSet(nextFrame);
            if (resSet == null) {
                j2kPrefetching.remove(prefKey);
                continue;
            }
            int numComps = resSet.numComps;
            ResolutionSet.Level resolution = getResolutionLevel(nextFrame, nextParams.level);
            OpjDecoder decoder = new OpjDecoder(opjSource, nextParams, numComps, filterType, chain, metaData[nextFrame],
                    resolution.factorX(), resolution.factorY());
            try {
                j2kPrefetchPool.execute(() -> {
                    try {
                        if (ImageBufferCache.get(prefKey) == null) {
                            DecodedImage decoded = decoder.call();
                            if (!decoded.imageBuffer().isProvisional())
                                ImageBufferCache.put(prefKey, decoded);
                        }
                    } catch (RuntimeException ignored) {
                        // On-demand decode will retry and report if needed.
                    } finally {
                        j2kPrefetching.remove(prefKey);
                    }
                });
            } catch (RejectedExecutionException ignored) {
                j2kPrefetching.remove(prefKey);
                break;
            }
        }
    }

    @Override
    public boolean isFrameBuffered(int frame, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        if (frame < 0 || frame > maxFrame || frame > source.getPartialUntil())
            return false;
        ResolutionSet resSet = source.resolutionSet(frame);
        if (resSet == null)
            return false;
        J2KParams.Decode params = getDecodeParams(frame, pixFactor, factor);
        J2KDecodeKey key = new J2KDecodeKey(serial, params, processingSettings.getFilter(), processingSettings.getFilterChain());
        return ImageBufferCache.get(key) != null;
    }

    @Override
    public boolean prefetchFrame(int frame, double pixFactor, float factor, @Nullable ClipSet.Range clipRange) {
        if (frame < 0 || frame > maxFrame || frame > source.getPartialUntil())
            return false;
        OpjSource opjSource = source.source();
        if (opjSource == null)
            return false;
        ResolutionSet resSet = source.resolutionSet(frame);
        if (resSet == null)
            return false;
        J2KParams.Decode params = getDecodeParams(frame, pixFactor, factor);
        AtomicBoolean st = source.getFrameStatus(frame, params.level);
        if (st == null || !st.get())
            return false;
        org.helioviewer.jhv.image.ImageFilter.Type filterType = processingSettings.getFilter();
        org.helioviewer.jhv.image.FilterChain chain = processingSettings.getFilterChain();
        J2KDecodeKey key = new J2KDecodeKey(serial, params, filterType, chain);
        if (ImageBufferCache.get(key) != null || !j2kPrefetching.add(key))
            return false;
        try {
            if (ImageBufferCache.get(key) != null)
                return false;
            ResolutionSet.Level resolution = getResolutionLevel(frame, params.level);
            OpjDecoder decoder = new OpjDecoder(opjSource, params, resSet.numComps, filterType, chain, metaData[frame],
                    resolution.factorX(), resolution.factorY());
            DecodedImage decoded = decoder.call();
            if (!decoded.imageBuffer().isProvisional()) {
                ImageBufferCache.put(key, decoded);
                return true;
            }
            return false;
        } catch (RuntimeException ignored) {
            return false;
        } finally {
            j2kPrefetching.remove(key);
        }
    }

    /** Level 0 and the full-resolution data complete: a level-0 decode on incomplete JPIP data still publishes. */
    static boolean levelSettled(int shownLevel, @Nullable AtomicBoolean levelZeroComplete) {
        return shownLevel == 0 && levelZeroComplete != null && levelZeroComplete.get();
    }

    @Override
    public boolean isSettled(@Nullable ImageData shown, JHVTime t) {
        return showsFrame(shown, t) && levelSettled(shown.level(), source.getFrameStatus(targetFrame, 0));
    }

    private boolean sameFilter(J2KDecodeKey key) {
        return key.filter() == processingSettings.getFilter() && key.chain().equals(processingSettings.getFilterChain());
    }

    void refreshDecodeFromReader(J2KParams.Decode decodeParams, Position viewpoint) {
        EventQueue.invokeLater(() -> {
            if (decodeParams.frame == targetFrame) {
                submitDecode(decodeParams, viewpoint, true);
            }
        });
    }

    private void submitDecode(J2KParams.Decode decodeParams, Position viewpoint, boolean cacheResult) {
        J2KDecodeKey key = new J2KDecodeKey(serial, decodeParams, processingSettings.getFilter(), processingSettings.getFilterChain());
        int numComps = source.resolutionSet(decodeParams.frame).numComps;
        int frame = decodeParams.frame;
        ResolutionSet.Level resolution = getResolutionLevel(frame, decodeParams.level);
        try {
            executor.submit(
                    new OpjDecoder(source.source(), decodeParams, numComps, key.filter(), key.chain(), metaData[frame], resolution.factorX(), resolution.factorY()),
                    new J2KCallback(key, viewpoint, cacheResult));
        } catch (RejectedExecutionException ignore) {
            // Teardown may shut the executor down before a late refresh/resubmit reaches this point.
        }
    }

    private class J2KCallback implements LatestWorker.Callback<DecodedImage> {

        private final J2KDecodeKey key;
        private final Position viewpoint;
        private final boolean cacheResult;

        J2KCallback(J2KDecodeKey _key, Position _viewpoint, boolean _cacheResult) {
            key = _key;
            viewpoint = _viewpoint;
            cacheResult = _cacheResult;
        }

        @Override
        public void onSuccess(DecodedImage result, boolean fresh) {
            if (dataHandler == null || !sameFilter(key)) return; // detached or filter changed in-flight
            if (cacheResult && !processingSettings.isPreviewMode()) ImageBufferCache.put(key, result);

            // This decode was superseded after it started; do not publish it to the layer.
            if (!fresh) return;
            sendDataToHandler(key.params().frame, viewpoint, result, key.params().level, () -> sameFilter(key));
        }

        @Override
        public void onFailure(@Nonnull Throwable t, boolean fresh) {
            // A frame that has not arrived, or was dropped by the JPIP budget, is restored by the reader and decoded again.
            if (!(t instanceof java.util.concurrent.CancellationException))
                Log.errorStack(t);
        }

    }

    @Nullable
    @Override
    public AtomicBoolean getFrameCompletion(int frame) {
        return source.getFrameStatus(frame, currentLevel);
    }

    @Override
    public boolean isComplete() {
        return source.isComplete(currentLevel);
    }

    @Nonnull
    @Override
    public String getXMLMetaData() {
        return xmlMetaData[targetFrame];
    }

    @Nonnull
    @Override
    public String getXMLMetaData(int frame) {
        return frame >= 0 && frame < xmlMetaData.length ? xmlMetaData[frame] : EMPTY_METAXML;
    }

    public ResolutionSet.Level getResolutionLevel(int frame, int level) {
        return source.resolutionSet(frame).getLevel(level);
    }

    // Level 0 is the undiscarded codestream, which is the image as it exists on the server
    // regardless of what the current zoom has been decoding.
    @Override
    @javax.annotation.Nullable
    public int[] getNativeSize() {
        try {
            ResolutionSet.Level level = getResolutionLevel(getCurrentFrameNumber(), 0);
            return level == null ? null : new int[]{level.width(), level.height()};
        } catch (Exception e) { // a frame whose resolution set has not arrived yet
            return null;
        }
    }

}
