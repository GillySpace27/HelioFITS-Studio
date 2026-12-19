package org.helioviewer.jhv.view.uri;

import java.io.File;
import java.util.List;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.image.DecodedImage;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageBufferCache;
import org.helioviewer.jhv.image.FilterChain;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.image.lut.LUT;
import org.helioviewer.jhv.io.DataUri;
import org.helioviewer.jhv.metadata.BasicMetaData;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.metadata.XMLMetaDataContainer;
import org.helioviewer.jhv.thread.LatestWorker;
import org.helioviewer.jhv.view.BaseView;
import org.helioviewer.jhv.view.ClipSet;

public final class URIView extends BaseView {

    /**
     * @param planes one label per image in a datacube, empty when the file holds a single image
     * @param eightBit FITS data of BITPIX 8, which is never block-averaged (FITSData.decode)
     */
    public record SourceInfo(@Nullable String xml, int width, int height, @Nullable LUT lut, @Nullable ClipSet clipSet,
                             List<String> planes, boolean eightBit) {}

    private final @Nullable ClipSet clipSet;
    private @Nullable ClipSet.Range clipRange;
    // Optional shared [min, max] display range for this layer's FITS frames. When set it overrides
    // the range the layer would otherwise pick, so a multi-frame layer (e.g. a PUNCH movie) does
    // not strobe as each frame normalizes to its own extremes.
    @Nullable
    private volatile ClipSet.Range fixedRange;
    private final String xml;
    private final Region imageRegion;
    private final List<String> planes;
    private final int sourceWidth;
    private final int sourceHeight;
    private final String absolutePath;
    @Nullable
    private volatile DecodeKey cachedKey;
    // The block factor the last decode resolved (Pixel sampling, plan D): 1 is the full grid.
    private volatile int blockFactor = 1;
    private final boolean eightBit; // FITS BITPIX 8: never reduced (plan D), so its frames are the full grid

    public URIView(LatestWorker<DecodedImage> _executor, DataUri _dataUri, ImageProcessingSettings _processingSettings) throws Exception {
        super(_executor, _dataUri, _processingSettings);

        try {
            MetaData m;
            File file = dataUri.file();
            absolutePath = file.getAbsolutePath();
            SourceInfo info = hasFITS() ? FITSImage.readInfo(file, _processingSettings.fitsParameters().plane(),
                    _processingSettings.fitsParameters().subtractBackground(), _processingSettings.fitsParameters().background(),
                    _processingSettings.fitsParameters().derived()) : GenericImage.readInfo(file);
            clipSet = info.clipSet();
            planes = info.planes();
            sourceWidth = info.width();
            sourceHeight = info.height();
            eightBit = info.eightBit();

            String readXml = info.xml();
            try {
                if (readXml == null)
                    throw new Exception("Missing XML metadata");
                m = new FitsMetaData(new XMLMetaDataContainer(readXml), dataUri.sourceUri());
            } catch (Exception e) {
                readXml = EMPTY_METAXML;
                m = new BasicMetaData(info.width(), info.height(), dataUri.baseName(), dataUri.sourceUri());
                Log.warn("Helioviewer metadata missing for " + dataUri.baseName(), e);
            }
            xml = readXml;

            imageRegion = m.roiToRegion(0, 0, info.width(), info.height(), 1, 1);
            metaData[0] = m;

            LUT lut = info.lut();
            if (lut != null)
                builtinLUT = lut;
        } catch (Exception e) {
            throw new Exception(e.getMessage() + ": " + dataUri, e);
        }
    }

    @Override
    public void decode(Position viewpoint, double pixFactor, float factor, @Nullable ClipSet.Range range) {
        ClipSet.Range fixed = fixedRange;
        clipRange = hasFITS() ? (fixed != null ? fixed : range) : null;
        blockFactor = resolveBlockFactor(pixFactor);
        DecodeKey key = decodeKey();
        DecodedImage image = cached(key);
        if (image != null) {
            // Mark running decodes stale before publishing this cached result.
            executor.invalidate();
            sendDataToHandler(0, viewpoint, image, 0, () -> key.equals(decodeKey()));
            return;
        }
        // While playing at high FPS, if a projection switch or zoom changes blockFactor, publish
        // any already-cached resolution of this exact frame immediately so playback never stalls
        // in waitForSlowLayers(), and let throttled FrameBufferer upgrade resolution cleanly.
        if (hasFITS() && org.helioviewer.jhv.movie.Player.isPlaying() && !org.helioviewer.jhv.movie.ExportMovie.isRecording()) {
            DecodedImage fallback = cachedFallback(key);
            if (fallback != null) {
                sendDataToHandler(0, viewpoint, fallback, 0, () -> key.equals(decodeKey()));
                org.helioviewer.jhv.layers.FrameBufferer.request();
                return;
            }
        }
        ImageFilter filter = createFilter(key.filter(), key.chain());
        executor.submit(() -> decodeImage(key, filter), new Callback(key, viewpoint));
    }

    private static final int[] FALLBACK_BLOCK_FACTORS = {1, 2, 4, 8, 16};

    @Nullable
    private DecodedImage cachedFallback(DecodeKey target) {
        int want = target.blockFactor();
        DecodedImage best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int candidate : FALLBACK_BLOCK_FACTORS) {
            if (candidate == want)
                continue;
            int dist = Math.abs(Integer.numberOfTrailingZeros(candidate) - Integer.numberOfTrailingZeros(want));
            if (dist >= bestDist)
                continue;
            DecodedImage hit = cached(new DecodeKey(target.uri(), target.filter(), target.chain(),
                    target.fitsData(), target.clipRange(), candidate));
            if (hit != null) {
                best = hit;
                bestDist = dist;
                if (bestDist == 1)
                    break;
            }
        }
        return best;
    }

    // Frame-level lookahead for playback: a single worker avoids L3 cache and heap contention
    // with ParallelRange.POOL (which already parallelizes each frame across cores - 2).
    private static final java.util.concurrent.ExecutorService prefetchPool = org.helioviewer.jhv.thread.AppThread.createIdleExecutor(
            "View-Prefetch", 1);
    private static final java.util.Set<DecodeKey> prefetching = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int PREFETCH_QUEUE_MAX = 64; // ponytail: past this, a lookahead request is simply dropped

    @Override
    public void prefetch(@Nullable ClipSet.Range range) {
        prefetch(0, 1f, range);
    }

    @Override
    public void prefetch(double pixFactor, float factor, @Nullable ClipSet.Range range) {
        DecodeKey key = keyForRead(range, pixFactor > 0 ? resolveBlockFactor(pixFactor) : blockFactor);
        if (cached(key) != null || prefetching.size() >= PREFETCH_QUEUE_MAX || !prefetching.add(key))
            return;
        prefetchPool.execute(() -> prefetchClaimed(key));
    }

    @Override
    public boolean isFrameBuffered(int frame, double pixFactor, float factor, @Nullable ClipSet.Range range) {
        DecodeKey key = keyForRead(range, pixFactor > 0 ? resolveBlockFactor(pixFactor) : blockFactor);
        return cached(key) != null;
    }

    @Override
    public boolean prefetchFrame(int frame, double pixFactor, float factor, @Nullable ClipSet.Range range) {
        DecodeKey key = keyForRead(range, pixFactor > 0 ? resolveBlockFactor(pixFactor) : blockFactor);
        if (cached(key) != null || !prefetching.add(key))
            return false;
        return prefetchClaimed(key);
    }

    private boolean prefetchClaimed(DecodeKey key) {
        try {
            if (cached(key) == null) {
                DecodedImage image = decodeImage(key, createFilter(key.filter(), key.chain()));
                if (!image.imageBuffer().isProvisional()) {
                    keep(key, image);
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            Log.warn("Could not prefetch " + dataUri.baseName(), e); // the on-demand decode will try again and say so
            return false;
        } finally {
            prefetching.remove(key);
        }
    }

    // Pin every frame of this layer to one display range, overriding the clipping the layer would
    // otherwise supply to decode().
    @Override
    public void setRange(double min, double max) {
        fixedRange = new ClipSet.Range((float) min, (float) max);
        abolish(); // drop cached decodes for this file so they re-decode with the new range
    }

    /**
     * The unfiltered frame for a sequence filter, on the caller's (job) thread. A fresh key rather
     * than decodeKey(): that one caches into a field the EDT also writes. A miss is the normal case
     * after any filter switch, since clearCache() drops every key for this file, None included.
     */
    @Nullable
    @Override
    public DecodedImage frameImage(int frame) {
        ImageProcessingSettings.FITSParameters data = null;
        ClipSet.Range range = null;
        if (hasFITS()) {
            data = processingSettings.fitsParameters();
            ClipSet.Range fixed = fixedRange;
            range = fixed != null ? fixed : data.clipRange(clipSet);
        }

        DecodeKey key = new DecodeKey(dataUri, ImageFilter.Type.None, FilterChain.EMPTY, data, range, 1); // a sequence filter works on the full grid
        DecodedImage image = cached(key);
        if (image != null)
            return image;
        try {
            image = decodeImage(key, createFilter(ImageFilter.Type.None, FilterChain.EMPTY));
        } catch (Exception e) {
            Log.warn("Could not re-read " + dataUri.baseName(), e);
            return null;
        }
        if (!image.imageBuffer().isProvisional())
            keep(key, image);
        return image;
    }

    @Override
    public String frameKey(int frame) {
        return dataUri.uri().toString();
    }

    private ImageFilter createFilter(ImageFilter.Type type, FilterChain chain) {
        return ImageFilter.of(type, chain, imageRegion, metaData[0]);
    }

    @Nullable
    @Override
    public ClipSet getClipSet() {
        return clipSet;
    }

    /**
     * One label per image this file holds, empty unless it is a datacube.
     *
     * <p>Read once here so the loader can ask which plane a layer wants before it builds the rest
     * of the frames; the frames themselves are built in parallel and must not ask anything.
     */
    public List<String> planes() {
        return planes;
    }

    @Override
    public boolean hasFITS() {
        return dataUri.format() == DataUri.Format.FITS;
    }

    private record DecodeKey(DataUri uri, ImageFilter.Type filter, FilterChain chain, @Nullable ImageProcessingSettings.FITSParameters fitsData,
                             @Nullable ClipSet.Range clipRange, int blockFactor) {}

    private DecodeKey decodeKey() {
        return keyFor(clipRange);
    }

    private DecodeKey keyFor(@Nullable ClipSet.Range range) {
        DecodeKey next = keyForRead(range, blockFactor);
        cachedKey = next;
        return next;
    }

    // Thread-safe lookup key without mutating EDT fields; reuses cachedKey on the common match path.
    private DecodeKey keyForRead(@Nullable ClipSet.Range range, int factor) {
        ClipSet.Range fixed = fixedRange;
        ClipSet.Range effectiveRange = hasFITS() ? (fixed != null ? fixed : range) : null;
        ImageFilter.Type filter = processingSettings.getFilter();
        FilterChain chain = processingSettings.getFilterChain();
        ImageProcessingSettings.FITSParameters data = hasFITS() ? processingSettings.fitsParameters() : null;
        DecodeKey cur = cachedKey;
        if (cur != null && cur.filter() == filter && cur.blockFactor() == factor
                && cur.chain().equals(chain)
                && java.util.Objects.equals(cur.fitsData(), data)
                && java.util.Objects.equals(cur.clipRange(), effectiveRange))
            return cur;
        return new DecodeKey(dataUri, filter, chain, data, effectiveRange, factor);
    }

    /**
     * The block factor for a decode at {@code pixFactor} output pixels per solar radius (Pixel
     * sampling, plan D). Nearest sample, a non-FITS file, eight-bit data and a categorical map (an
     * indexed surface map, or any layer drawn through a categorical colour table) are never averaged. Auto takes the largest factor no coarser than an output pixel: the
     * image's full height in source pixels over the pixels it spans in the output.
     */
    private int resolveBlockFactor(double pixFactor) {
        if (!hasFITS() || processingSettings.sampling() != ImageProcessingSettings.Sampling.BlockMean
                || metaData[0].isIndexedSurfaceMap() || processingSettings.categorical() || eightBit)
            return 1;
        int fixed = processingSettings.blockFactor();
        if (fixed != ImageProcessingSettings.AUTO_FACTOR)
            return fixed;
        double outputPixels = imageRegion.height * pixFactor;
        return outputPixels > 0 ? org.helioviewer.jhv.image.BlockMean.autoFactor(sourceHeight / outputPixels) : 1;
    }

    /**
     * The right frame at the block factor the last decode asked for. A frame decoded for the window
     * is the right frame but the wrong size once an export asks for its own size (Auto), and an
     * export must not capture it (plan D). Eight-bit data is never reduced (resolveBlockFactor), so
     * its full grid stands.
     */
    @Override
    public boolean isSettled(@Nullable ImageData shown, org.helioviewer.jhv.time.JHVTime t) {
        if (!showsFrame(shown, t))
            return false;
        int f = blockFactor;
        ImageBuffer buffer = shown.imageBuffer();
        boolean full = f <= 1 || eightBit;
        // Both sizes: a grid narrower than the block reduces to the same width at every factor
        return buffer.width == (full ? sourceWidth : org.helioviewer.jhv.image.BlockMean.reducedSize(sourceWidth, f))
                && buffer.height == (full ? sourceHeight : org.helioviewer.jhv.image.BlockMean.reducedSize(sourceHeight, f));
    }

    /** The block factor the shown frame was decoded at: 1 for the full grid. For the layer's options and the export record. */
    @Override
    public int blockFactor() {
        return blockFactor;
    }

    /** The reduced grid spans whole blocks, so where the size is not a multiple of f it reaches past the image's top and right edges. */
    private Region decodedRegion(int factor) {
        if (factor <= 1)
            return imageRegion;
        return metaData[0].roiToRegion(0, 0, org.helioviewer.jhv.image.BlockMean.reducedSize(sourceWidth, factor) * factor,
                org.helioviewer.jhv.image.BlockMean.reducedSize(sourceHeight, factor) * factor, 1, 1);
    }

    /**
     * Whether this frame is served from the streaming store (StreamStore): its layer was loaded with
     * "Stream (memory-mapped)" and it is a plain frame, no filter on. Any other frame uses ImageBufferCache.
     */
    private boolean streamed(DecodeKey key) {
        return hasFITS() && key.filter() == ImageFilter.Type.None && key.chain() == FilterChain.EMPTY && key.blockFactor() == 1
                && StreamStore.isStreaming(absolutePath);
    }

    @Override
    public boolean isCurrentDecode(@Nullable ImageData shown) {
        DecodedImage image = shown == null ? null : cached(decodeKey());
        return image != null && image.imageBuffer() == shown.imageBuffer();
    }

    @Nullable
    private DecodedImage cached(DecodeKey key) {
        return streamed(key) ? StreamStore.windowGet(key) : ImageBufferCache.get(key);
    }

    private void keep(DecodeKey key, DecodedImage image) {
        if (streamed(key))
            StreamStore.windowPut(key, image);
        else
            ImageBufferCache.put(key, image);
    }

    private record PreviewFitsCache(File file, int plane, boolean subtractBackground,
                                    org.helioviewer.jhv.io.LascoBackground.Choice background,
                                    String derived, FITSData data) {}

    @Nullable
    private volatile PreviewFitsCache previewFits;

    private DecodedImage decodeImage(DecodeKey key, ImageFilter filter) throws Exception {
        File file = key.uri().file();
        if (streamed(key) && !processingSettings.isPreviewMode()) {
            String name = StreamStore.id(file, key.fitsData() + "|" + key.clipRange());
            java.nio.file.Path dir = StreamStore.root();
            DecodedImage stored = StreamStore.read(dir.resolve(name), imageRegion, key.fitsData());
            if (stored != null)
                return stored;
            DecodedImage fresh = decodeFile(key, filter, file);
            if (!StreamStore.storable(fresh.imageBuffer()))
                return fresh;
            DecodedImage mapped = StreamStore.store(dir, name, fresh, imageRegion, key.fitsData());
            if (mapped != fresh)
                fresh.imageBuffer().releaseTransient();
            return mapped;
        }
        return decodeFile(key, filter, file);
    }

    private DecodedImage decodeFile(DecodeKey key, ImageFilter filter, File file) throws Exception {
        boolean filtered = key.filter() != ImageFilter.Type.None || key.chain() != FilterChain.EMPTY;
        ImageBuffer imageBuffer;
        if (hasFITS()) {
            ImageProcessingSettings.FITSParameters s = key.fitsData();
            if (processingSettings.isPreviewMode() && s != null) {
                PreviewFitsCache cached = previewFits;
                FITSData raw;
                if (cached != null && cached.file().equals(file) && cached.plane() == s.plane()
                        && cached.subtractBackground() == s.subtractBackground()
                        && cached.background().equals(s.background())
                        && cached.derived().equals(s.derived())) {
                    raw = cached.data();
                } else {
                    raw = FITSImage.readData(file, s.plane(), s.subtractBackground(), s.background(), s.derived());
                    previewFits = new PreviewFitsCache(file, s.plane(), s.subtractBackground(), s.background(), s.derived(), raw);
                }
                imageBuffer = raw.decode(filter, s, key.clipRange(), key.blockFactor(), filtered);
            } else {
                previewFits = null;
                imageBuffer = FITSImage.decode(file, filter, s, key.clipRange(), key.blockFactor(), filtered);
            }
        } else {
            imageBuffer = GenericImage.decode(file, filter);
        }
        if (imageBuffer == null) // e.g. FITS
            throw new Exception("Could not read: " + file);
        boolean full = imageBuffer.width == sourceWidth && imageBuffer.height == sourceHeight;
        return DecodedImage.measured(imageBuffer, decodedRegion(full ? 1 : key.blockFactor()));
    }

    private class Callback implements LatestWorker.Callback<DecodedImage> {

        private final DecodeKey key;
        private final Position viewpoint;

        Callback(DecodeKey _key, Position _viewpoint) {
            key = _key;
            viewpoint = _viewpoint;
        }

        @Override
        public void onSuccess(DecodedImage result, boolean fresh) {
            if (dataHandler == null || !key.equals(decodeKey())) return; // detached or settings changed in-flight

            // A provisional frame (its LASCO background could not be fetched) is shown but not kept,
            // so the next request decodes it again and gets the correction once the server is back.
            // During live single-frame preview, skip caching transient drag frames so existing
            // buffered movie frames are never evicted from ImageBufferCache.
            if (!result.imageBuffer().isProvisional() && !processingSettings.isPreviewMode())
                keep(key, result);
            // This decode was superseded after it started; do not publish it to the layer.
            if (!fresh) return;
            sendDataToHandler(0, viewpoint, result, 0, () -> key.equals(decodeKey()));
        }

        @Override
        public void onFailure(@Nonnull Throwable t, boolean fresh) {
            Log.errorStack(t);
        }

    }

    @Nonnull
    @Override
    public String getXMLMetaData() {
        return xml;
    }

    @Override
    public void abolish() {
        previewFits = null;
        ImageBufferCache.invalidateIf(key -> key instanceof DecodeKey k && k.uri() == dataUri);
        StreamStore.windowDrop(key -> key instanceof DecodeKey k && k.uri() == dataUri);
    }

    @Override
    public void clearCache() {
        abolish();
    }

}
