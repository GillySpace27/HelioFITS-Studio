package org.helioviewer.jhv.layers;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.MapView;
import org.helioviewer.jhv.display.Viewport;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageDisplaySettings;
import org.helioviewer.jhv.image.ImageDisplaySettings.DifferenceMode;
import org.helioviewer.jhv.image.FilterChain;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.image.fourier.SequenceParams;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.io.DataUri;
import org.helioviewer.jhv.io.DownloadLayer;
import org.helioviewer.jhv.io.FitsRequest;
import org.helioviewer.jhv.math.Mat2;
import org.helioviewer.jhv.math.Quat;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.opengl.GLSLImage;
import org.helioviewer.jhv.opengl.GLSLImageShader;
import org.helioviewer.jhv.opengl.Transform;
import org.helioviewer.jhv.view.BaseView;
import org.helioviewer.jhv.view.ComputedView;
import org.helioviewer.jhv.view.ManyView;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.View;
import org.helioviewer.jhv.wcs.WcsHeader;

import org.json.JSONArray;
import org.json.JSONObject;

public class ImageLayer extends AbstractLayer implements View.DataHandler {

    private final ImageDisplaySettings displaySettings = new ImageDisplaySettings();
    private final ImageProcessingSettings processingSettings = new ImageProcessingSettings(this::refreshImage);
    private final GLSLImage glImage;
    private final Colorbar colorbar = new Colorbar();
    private final ImageLayerLoader loader;

    private boolean removed;
    private boolean viewLoaded; // a real view has replaced the empty placeholder built in the constructor
    private boolean lendPending; // a LASCO header probe is in flight and the load has not started yet
    private boolean pointingKnown; // this layer has a LASCO pointing table worth writing back: probed here, or restored non-empty
    @Nullable private Boolean pointingComplete; // whether that probe read every header; null when restored from a file without the marker
    @Nullable private List<URI> sourceUris; // remote URIs for a direct-URI layer (no APIRequest), for state persistence
    @Nullable private APIRequest pendingRequest; // the request we asked for, before the view carries it
    @Nullable private FitsRequest fitsRequest;   // the re-issuable query behind a native-FITS layer
    @Nullable private SequenceParams sequenceParams; // a velocity filter or noise gate computed over every frame; pending until the movie is in
    private List<URI> failedUris = List.of(); // URIs that failed during the last load — missing, but retryable
    protected View view;

    public static ImageLayer create(JSONObject jo) {
        ImageLayer imageLayer = createDetached(jo);
        Layers.add(imageLayer);
        return imageLayer;
    }

    // Only for state restore, which batches layer registration.
    public static ImageLayer createDetached(JSONObject jo) {
        return new ImageLayer(jo, false);
    }

    /**
     * As above, but with {@code hold} the layer remembers what it would load and loads nothing
     * until {@link #releaseHold}. A save still writes it (the request or URIs are recorded), so a
     * session opened with its downloads postponed does not lose them (LoadGuard).
     */
    public static ImageLayer createDetached(JSONObject jo, boolean hold) {
        return new ImageLayer(jo, hold);
    }

    private boolean held;
    @Nullable private Runnable heldStart;

    public boolean isHeld() {
        return held;
    }

    /** Start the postponed load. The layer is an ordinary one from here. */
    public void releaseHold() {
        Runnable start = heldStart;
        held = false;
        heldStart = null;
        setLoadStatus(null);
        if (start != null)
            start.run();
        Layers.fireLayerUpdated(this);
    }

    // True when the load was parked instead of started.
    private boolean park(Runnable start) {
        if (!held)
            return false;
        heldStart = start;
        setLoadStatus("Postponed. Refresh downloads it");
        return true;
    }

    @Override
    public void serialize(JSONObject jo) {
        // While a layer is still loading its view carries no request yet, so fall back to the one
        // we asked for. Without this a save taken mid-load wrote an empty object, and restoring
        // that husk silently dropped the layer.
        APIRequest apiRequest = view.getAPIRequest();
        if (apiRequest == null)
            apiRequest = pendingRequest;
        if (apiRequest != null) {
            jo.put("APIRequest", apiRequest.toJson());
            jo.put("imageParams", imageParams());
            jo.put("filter", FilterPreview.persistedFilter(this).name()); // never a held peek or unconfirmed preview
            putFilterChain(jo);
        } else if (sourceUris != null && !sourceUris.isEmpty() || fitsRequest != null) {
            // Direct-URI layers (e.g. PUNCH FITS) have no server request; persist the remote
            // URIs so a restored session reloads them — from the persistent cache, no re-download.
            // The query is written ALONGSIDE them rather than instead of them: restoring from the
            // list is exact and needs no network, while keeping the query is what lets the layer
            // follow the date afterwards. A list alone cannot be re-asked for a different span.
            if (sourceUris != null && !sourceUris.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (URI uri : sourceUris)
                    arr.put(uri.toString());
                jo.put("uris", arr);
            }
            if (fitsRequest != null)
                jo.put("fitsRequest", fitsRequest.toJson());
            // What the header probe worked out, so a restore need not re-read every header. The key
            // being present is the record that the probe ran; lascoPointingComplete beside it says whether
            // it read every header, so an empty object from a complete probe means "nothing to lend".
            // Only when this run actually established the pointing. Writing an empty table on a run
            // that failed to lend would be read back as "probed, nothing to lend", which skips both
            // the cache and the probe: one bad run would disable the correction in this session file
            // permanently, and every later run would look identical to the unfixed one.
            if (pointingKnown && fitsRequest != null && fitsRequest.archive() == FitsRequest.Archive.LASCO) {
                jo.put("lascoPointing", org.helioviewer.jhv.metadata.LascoPointing.toJson(fitsRequest.product()));
                // Beside the table, never inside it, so older readers see the table they always did.
                if (pointingComplete != null)
                    jo.put(PROBE_COMPLETE_KEY, pointingComplete.booleanValue());
            }
            jo.put("imageParams", imageParams());
            jo.put("filter", FilterPreview.persistedFilter(this).name()); // never a held peek or unconfirmed preview
            putFilterChain(jo);
            if (fixedRange != null) // keep the shared FITS range so a restored PUNCH movie does not strobe
                jo.put("fixedRange", new JSONArray().put(fixedRange[0]).put(fixedRange[1]));
            if (sequenceParams != null)
                jo.put("sequence", sequenceParams.toJson());
        }
        if (!skippedFrames.isEmpty()) // only when there are any, so a session with none is byte-for-byte what it was
            jo.put(SKIPPED_FRAMES_KEY, new JSONArray(skippedFrames));
    }

    // Beside "filter", and only when there is a chain, so a single-filter session is byte-for-byte what it was.
    private void putFilterChain(JSONObject jo) {
        FilterChain chain = FilterPreview.persistedChain(this);
        if (!chain.isEmpty())
            jo.put("filterChain", chain.toJson());
    }

    // Display state and FITS clipping/scaling share one object in the session file, as upstream
    // writes them; the per-frame filter is named beside it because it is the layer's, not the view's.
    private JSONObject imageParams() {
        JSONObject imageParams = displaySettings.toJson();
        processingSettings.serialize(imageParams, FilterPreview.persistedFits(this));
        return imageParams;
    }

    // Constructor for NullImageLayer
    protected ImageLayer(View _view) {
        view = _view;
        glImage = null;
        loader = new ImageLayerLoader(processingSettings, v -> {}, v -> {}, () -> {}, st -> {}, failed -> {}, () -> {});
    }

    private ImageLayer(JSONObject jo, boolean hold) {
        held = hold;
        // A layer the user just asked for should be framed when it arrives; one restored from a
        // session must not be, because the session restored its own camera and re-fitting would
        // throw that framing away. Every interactive route builds this with a null jo
        // (ImageLayer.create(null)); only State's createDetached passes one.
        restored = jo != null;
        fitOnLoad = jo == null;
        fitViewOnLoad = jo == null;
        if (jo != null)
            fitPending = false; // a restored session has framed the scene itself; leave it alone

        view = new BaseView(null, null, processingSettings);
        glImage = new GLSLImage(displaySettings);
        loader = new ImageLayerLoader(processingSettings, this::setView, this::setPreviewView, this::unload,
                this::setLoadStatus, this::setFailedUris, this::frameArrived);

        if (jo != null) {
            applySavedImageParams(jo.optJSONObject("imageParams"));
            sequenceParams = SequenceParams.fromJson(jo.optJSONObject("sequence")); // applied once the full movie arrives
            skippedFrames.addAll(readSkippedFrames(jo)); // applied as the frames arrive
            try {
                // Stage 1 in "filter", the rest in "filterChain": an older build reads the first and ignores
                // the second. A missing or unreadable chain is a single filter.
                setFilter(ImageFilter.Type.valueOf(jo.optString("filter", "None")), FilterChain.fromJson(jo.optJSONArray("filterChain")));
            } catch (IllegalArgumentException ignore) {
            }

            JSONObject apiRequest = jo.optJSONObject("APIRequest");
            if (apiRequest != null) {
                load(APIRequest.fromJson(apiRequest));
            } else {
                JSONObject fitsJson = jo.optJSONObject("fitsRequest");
                if (fitsJson != null)
                    fitsRequest = FitsRequest.fromJson(fitsJson);

                JSONArray uris = jo.optJSONArray("uris");
                if (uris == null && fitsRequest != null) {
                    load(fitsRequest); // no cached list: fall back to re-running the query
                } else if (uris != null) {
                    List<URI> list = new ArrayList<>(uris.length());
                    for (Object o : uris)
                        list.add(URI.create(o.toString()));
                    // A LASCO list has to have pointing lent to it before the frames are read, or
                    // the headers with no CROTA render unrotated; the query path does this and a
                    // restore from the cached list bypassed it. A session that saved the table needs
                    // no probe at all: same URIs, therefore the same conclusions.
                    JSONObject pointing = jo.optJSONObject("lascoPointing");
                    Boolean complete = savedProbeComplete(jo);
                    boolean haveTable = !needsProbe(pointing, complete);
                    if (fitsRequest != null && fitsRequest.archive() == FitsRequest.Archive.LASCO)
                        Log.info("LASCO restore " + fitsRequest.product() + ": " + list.size() + " uris, saved pointing "
                                + (pointing == null ? "absent" : pointing.length() + " entries")
                                + ", probe " + (complete == null ? "unrecorded" : complete ? "complete" : "incomplete")
                                + (haveTable ? ": using it" : ": probing"));
                    if (haveTable) {
                        org.helioviewer.jhv.metadata.LascoPointing.restore(pointing);
                        pointingKnown = true;
                        pointingComplete = complete;
                    }

                    if (!list.isEmpty()) {
                        Runnable begin = () -> {
                        if (!haveTable && fitsRequest != null && fitsRequest.archive() == FitsRequest.Archive.LASCO) {
                            // Marked before the probe is submitted, because State's post-restore prune
                            // removes any layer that has not loaded yet and the probe takes seconds: a
                            // layer waiting on one had not started loading, so the prune deleted both
                            // LASCO layers and the next save wrote the scene without them.
                            lendPending = true;
                            org.helioviewer.jhv.io.LascoClient.submitLend(fitsRequest, list, uriList -> {
                                lendPending = false;
                                pointingKnown = true; // the probe ran, so an empty result is a result
                                pointingComplete = org.helioviewer.jhv.metadata.LascoPointing.allRead(uriList); // unless it missed a header
                                if (!removed)
                                    load(uriList);
                            });
                        }
                        else
                            load(list);
                        };
                        if (held) { // postponed: the probe goes over the network too, so it waits with the load
                            sourceUris = List.copyOf(list);
                            park(begin);
                        } else
                            begin.run();
                    }

                    JSONArray range = jo.optJSONArray("fixedRange");
                    if (range != null && range.length() == 2)
                        setFixedRange(range.getDouble(0), range.getDouble(1));
                }
            }
        }
    }

    /**
     * Whether a restored LASCO layer still has to read every header to work out its pointing.
     *
     * <p>The key's presence is the record that a probe ran, which is why serialize writes it only on a
     * run that actually established the table. An empty table is the ordinary answer and a complete
     * one: most requests hold no frame missing its pointing at all, and only the 2025-08 C2 gap and
     * its kind produce entries. Requiring a non-empty table to skip the probe therefore re-read every
     * header on every restore of every LASCO session, which is what the cache exists to avoid.
     */
    public static boolean needsProbe(@Nullable JSONObject savedPointing) {
        return needsProbe(savedPointing, null);
    }

    /** Session key beside "lascoPointing": true when the probe behind the table read every header, false when it missed one. */
    public static final String PROBE_COMPLETE_KEY = "lascoPointingComplete";

    /** The saved marker, or null for a session file written before it existed. */
    @Nullable
    public static Boolean savedProbeComplete(@Nonnull JSONObject layer) {
        return layer.has(PROBE_COMPLETE_KEY) ? Boolean.valueOf(layer.optBoolean(PROBE_COMPLETE_KEY)) : null;
    }

    /**
     * The same decision, with the marker that says whether the probe behind the table read every header.
     *
     * <p>Without it an empty table could mean "probed, nothing to lend" or "the probe failed and lent
     * nothing", and the second must not be trusted: one bad run would turn the correction off in that
     * session file for good. So: a complete probe is believed, empty or not; an incomplete one is
     * probed again; a file from before the marker keeps a table with entries (only a real lend makes
     * one) and probes again on an empty one, once, after which the save carries the marker.
     */
    public static boolean needsProbe(@Nullable JSONObject savedPointing, @Nullable Boolean probeComplete) {
        if (savedPointing == null)
            return true;
        if (probeComplete != null)
            return !probeComplete;
        return savedPointing.isEmpty();
    }

    public void applyImageParams(@Nullable JSONObject imageParams) {
        if (imageParams != null) {
            displaySettings.fromJson(imageParams);
            processingSettings.fromJson(imageParams);
        }
    }

    /**
     * As applyImageParams, for a whole saved layer: one saved before Pixel sampling existed draws by
     * nearest sample, as it did. A saved layer with no imageParams at all is such a layer too.
     */
    public void applySavedImageParams(@Nullable JSONObject imageParams) {
        if (imageParams != null)
            displaySettings.fromJson(imageParams);
        processingSettings.fromSaved(imageParams == null ? new JSONObject() : imageParams);
    }

    public ImageFilter.Type getFilter() {
        return processingSettings.getFilter();
    }

    public void setFilter(ImageFilter.Type type) {
        processingSettings.setFilter(type);
    }

    public FilterChain getFilterChain() {
        return processingSettings.getFilterChain();
    }

    /** The first filter and the chain together; None as the first drops the chain. */
    public void setFilter(ImageFilter.Type type, FilterChain chain) {
        processingSettings.setFilter(type, chain);
    }

    public void setFilterChain(FilterChain chain) {
        processingSettings.setFilterChain(chain);
    }

    /** How much of the picture is RHEF rank, 0 to 1 (FilterChain.rankFraction). */
    public double rankFraction() {
        return processingSettings.rankFraction();
    }

    /** Whether any stage is RHEF, at any strength above zero. */
    public boolean usesRhef() {
        return processingSettings.usesRhef();
    }

    private volatile double lastDecodePixFactor;
    private volatile float lastDecodeFactor = 1f;

    void decode(Position viewpoint, double pixFactor, float factor) {
        processingSettings.setCategorical(categoricalLUT()); // a categorical colour table's indices are never block-averaged
        double prevPix = lastDecodePixFactor;
        float prevFactor = lastDecodeFactor;
        lastDecodePixFactor = pixFactor;
        lastDecodeFactor = factor;
        if (viewLoaded && (prevPix <= 0 || Math.abs(pixFactor - prevPix) > 0.05 * prevPix || factor != prevFactor))
            FrameBufferer.request();
        view.decode(viewpoint, pixFactor, factor, currentClipRange());
    }

    /** Pixel factor used by the last decode, or the viewport's current estimate before the first decode. */
    public double effectivePixFactor() {
        double p = lastDecodePixFactor;
        return p > 0 ? p : ImageLayers.effectivePixFactor(this);
    }

    public float effectiveDecodeFactor() {
        return lastDecodeFactor;
    }

    @Nullable
    public org.helioviewer.jhv.view.ClipSet.Range currentClipRange() {
        return processingSettings.fitsParameters().clipRange(view.getClipSet());
    }

    /** True when {@code frame} is decoded and currently resident in RAM under this layer's active settings. */
    public boolean isFrameBuffered(int frame) {
        return viewLoaded && view.isFrameBuffered(frame, effectivePixFactor(), lastDecodeFactor, currentClipRange());
    }

    /** True when the frame nearest {@code time} is decoded and currently resident in RAM. */
    public boolean isTimeBuffered(JHVTime time) {
        if (!viewLoaded || view.getMaximumFrameNumber() < 0)
            return false;
        return view.isFrameBuffered(view.nearestFrame(time), effectivePixFactor(), lastDecodeFactor, currentClipRange());
    }

    public ImageProcessingSettings getProcessingSettings() {
        return processingSettings;
    }

    /**
     * The footprint filter's kernel width the shader is given for this layer (plan E), 0 for the
     * nearest texel: as the settings ask, except that a categorical layer's values are indices and
     * are never averaged.
     */
    public float footprintWidth() {
        View.ImageData data = getImageData();
        boolean indexed = data != null && data.metaData().isIndexedSurfaceMap();
        return indexed || categoricalLUT() ? 0 : processingSettings.footprintWidth();
    }

    private boolean categoricalLUT() {
        return org.helioviewer.jhv.image.lut.LUTLabels.isCategorical(displaySettings.getLUT());
    }

    private void refreshImage() {
        if (removed)
            return;
        if (processingSettings.isPreviewMode()) {
            // Single-frame live preview: keep existing buffered frames intact in RAM, keep the
            // current texture on screen until the preview frame finishes, and do not wake FrameBufferer.
            DisplayController.render(1);
            return;
        }
        view.clearCache();
        imageData = prevImageData = baseImageData = null;
        reference.clear();
        DisplayController.render(1);
        FrameBufferer.request();
    }

    void finishPreview(boolean apply) {
        processingSettings.setPreviewMode(false);
        if (removed)
            return;
        if (apply) {
            refreshImage();
        } else {
            // Committed snapshot was already restored while previewMode was true, so all previously
            // buffered frames are still resident in RAM; render snaps back immediately from cache.
            DisplayController.render(1);
            FrameBufferer.request();
        }
    }

    public void load(APIRequest req) {
        if (removed)
            return;
        if (req.equals(view.getAPIRequest()))
            return;

        pendingRequest = req; // so serialize() can persist the layer before the view arrives
        if (park(() -> load(req)))
            return;
        loader.load(req);
        Layers.fireLayerUpdated(this); // give feedback asap
    }

    /**
     * The remote URIs this layer was loaded from, empty for a layer served over JPIP (which
     * streams from the server and never lands in the persistent file cache).
     */
    public List<URI> getSourceUris() {
        return sourceUris == null ? List.of() : sourceUris;
    }

    public void load(List<URI> uris) {
        if (removed)
            return;

        sourceUris = List.copyOf(uris); // remembered so serialize() can persist a direct-URI layer
        if (park(() -> load(uris)))
            return;
        org.helioviewer.jhv.io.SourceIdentity.prefetch(sourceUris); // sha256 and HelioFITS Core identity for provenance, in the background
        loader.load(uris);
        Layers.fireLayerUpdated(this); // give feedback asap
    }

    /**
     * Read the layer's files again from scratch.
     *
     * <p>For a change that lands before the display range is worked out, which a plane change
     * does: the clip set is sampled off the pixels when a frame's view is built, so B's
     * percentiles would otherwise go on stretching pB. The files themselves are already local,
     * so this costs a decode, not a download, and it deliberately does not re-run an archive
     * query -- the answer to that has not changed.
     */
    public void reloadSources() {
        if (!removed && sourceUris != null && !sourceUris.isEmpty())
            load(sourceUris);
    }

    @Nullable
    public FitsRequest getFitsRequest() {
        return fitsRequest;
    }

    /**
     * True while frames of the current query are still arriving.
     *
     * <p>A pending LASCO header probe counts: it is the first stage of the load, not idleness. Read
     * as idle, a layer waiting on one was re-issued a full archive query by
     * {@link ImageLayers#syncLayersSpan} the moment the restored time range was applied, so every
     * header got probed twice and the directory listing ran twice over.
     */
    public boolean isLoadingView() {
        return lendPending || loader.isLoading();
    }

    /**
     * Run a native-FITS query and load whatever it returns. Recording the request before the
     * results arrive is deliberate: it is what a save taken mid-load persists, and what the
     * time-range sync reads, neither of which can wait for the URIs.
     */
    public void load(FitsRequest request) {
        if (removed)
            return;
        // The same query again is not a reload. The locked timeline re-syncs every layer to its
        // selection whenever it is nudged, and a re-issued identical query used to replace the
        // view: a running sequence filter was cancelled and restarted each time, and never
        // finished. Within a session the archive's answer to the same query does not change;
        // the refresh button is the explicit way to ask again.
        // A same query while the previous answer is still loading is not a reload either: the
        // timeline snaps and re-syncs every layer whenever the master's range moves, which is
        // exactly when a movie has just arrived, so restarting here abolished every full view
        // moments after it landed and the transport never got past 1/1.
        if (request.equals(fitsRequest) && (loader.isLoading() || (viewLoaded && failedUris.isEmpty()))) {
            Log.info("Same query, keeping the " + (loader.isLoading() ? "load in flight" : "loaded view") + ": " + getName());
            return;
        }
        fitsRequest = request;
        if (park(() -> load(request)))
            return;
        java.util.function.Consumer<List<URI>> receiver = uris -> {
            if (removed)
                return;
            if (uris.isEmpty()) {
                // An empty answer used to leave a "Loading..." layer forever, with nothing in
                // the log; the archive genuinely holding no files for a range is a normal
                // outcome (the VSO's LASCO catalog stops in 2025) and must say so.
                String text = emptyAnswerText(request);
                org.helioviewer.jhv.app.Log.warn(text);
                org.helioviewer.jhv.app.Message.warn("No data in range", text);
                Layers.remove(this);
                return;
            }
            // The LASCO query lends pointing before it hands the list back, so what this layer knows
            // is worth saving even though no restore-time probe ran.
            if (request.archive() == FitsRequest.Archive.LASCO) {
                pointingKnown = true;
                pointingComplete = org.helioviewer.jhv.metadata.LascoPointing.allRead(uris);
            }
            load(uris);
        };
        switch (request.archive()) {
            case PUNCH -> org.helioviewer.jhv.io.PunchClient.submitResolve(request, receiver);
            case VSO -> org.helioviewer.jhv.io.VsoClient.submitResolve(request, receiver);
            case LASCO -> org.helioviewer.jhv.io.LascoClient.submitResolve(request, receiver);
        }
        Layers.fireLayerUpdated(this);
    }

    /** The "No data in range" text: what was asked for and when, so that a report of it can be followed up; a LASCO answer from the VSO also names the route that may have newer data. */
    static String emptyAnswerText(FitsRequest request) {
        FitsRequest.Archive archive = request.archive();
        String product = request.product();
        String text = archive + " answered with no files for " + product;
        if (archive == FitsRequest.Archive.VSO) // the detector and the channel, e.g. "secchi COR2", "aia 171"
            text += (request.level().isBlank() ? "" : " " + request.level()) + (request.version().isBlank() ? "" : " " + request.version());
        text += " in the selected time range, " + TimeUtils.formatShort(request.startTime()) + " to " + TimeUtils.formatShort(request.endTime()) + " UTC.";
        if (archive == FitsRequest.Archive.VSO && product.toUpperCase(java.util.Locale.ROOT).contains("LASCO"))
            text += " The LASCO source (NRL) in the Image dialog may have newer data.";
        return text;
    }

    /** Attach a query to a layer whose URIs were loaded directly, so it can follow the date later. */
    public void setFitsRequest(@Nullable FitsRequest request) {
        fitsRequest = request;
    }

    public void unload() {
        // "Did a view ever arrive?", not "does the view have a base name?". A ManyView -- what a
        // multi-file layer such as a restored PUNCH movie loads into -- never has one, since
        // getBaseName defaults to null for anything not backed by a single DataUri. So the old
        // test read every successfully loaded multi-file layer as a failure, and State's
        // post-restore prune deleted it the moment it finished loading: it appeared, then vanished.
        if (!viewLoaded && !lendPending && !held)
            Layers.remove(this);
        if (!lendPending)
            loader.cancelLoad();
    }

    @Override
    public void init() {
        glImage.init();
        colorbar.init();
    }

    @Override
    public void setEnabled(boolean _enabled) {
        super.setEnabled(_enabled);
        if (Display.multiview) {
            ImageLayers.arrangeMultiView(true);
        }
        if (_enabled && viewLoaded)
            FrameBufferer.request();
    }

    /**
     * The first frame, put on screen while the rest of the movie is still arriving.
     *
     * <p>Deliberately not setView. That one declares the load finished, and for a preview every
     * part of that is false: the layer then reported "1 frame" in the readout and to the sequence
     * filter's gate, isDownloading() went quiet so the transport stopped counting, a re-issued
     * identical query was skipped as already-loaded, and a LOOP recording ended after one file.
     * A 245-frame PUNCH movie restored from a session showed exactly this for the whole minute it
     * took to load: one frame, no cadence, zero duration, beside 245 cached files on disk.
     */
    void setPreviewView(View _view) {
        if (removed) //!
            return;

        view.setDataHandler(null);
        view = _view;
        view.setDataHandler(this);
        if (fixedRange != null)
            _view.setRange(fixedRange[0], fixedRange[1]);
        activateView();
    }

    /**
     * A frame of a streaming load has joined the movie: redraw, and tell everything that counts
     * frames (the transport, the coverage timeline) that there is one more.
     */
    private void frameArrived() {
        if (removed)
            return;
        syncSkippedFrames();
        // The transport reads the movie's length once, when the layer is handed the clock; a
        // movie that grows has to say so or it stays at 1/1 for the whole download. The coverage
        // timeline re-reads on its own second-by-second while anything is downloading.
        org.helioviewer.jhv.movie.Player.movieLengthChanged();
        DisplayController.render(1);
        Layers.fireLayerUpdated(this);
        FrameBufferer.request();
    }

    void setView(View _view) {
        if (removed) //!
            return;

        // The streaming loader publishes the movie on its first frame and has been growing it
        // ever since, so the view it finishes with is the one already installed. Replacing it
        // with itself would abolish every frame in it on the way past.
        if (_view == view) {
            viewLoaded = true;
            loader.clearLoadFuture();
            view.setDataHandler(this);
        } else {
            replaceView(_view);
        }
        // Framing, now that there is something to frame. Until this moment the layer is an empty
        // placeholder with no physical size, which is why a camera reset before it lands does
        // nothing useful and a freshly opened dataset arrives framed for whatever came before it.
        //
        // The layer has to count as enabled first. ImageLayers.getLargestPhysicalHeight skips
        // disabled layers, and a new layer is only enabled in activateView(), below the fit. So the
        // first dataset of a run (nothing else enabled to supply a size) was fitted to a size of
        // zero, which leaves the default field of view: zoomed far out until a double-click on the
        // canvas, which runs the same fit once the layer is enabled. Later layers were framed by
        // the layers already on screen, which hid it.
        if (!enabled)
            setEnabled(true);
        if (org.helioviewer.jhv.app.DisplaySettings.resetsViewOnLoad(restored)) {
            fitOnLoad = false;
            DisplayController.resetView(); // exactly what the Reset View button does
        } else if (fitOnLoad) {
            fitOnLoad = false;
            if (fitPending) {
                fitPending = false;
                DisplayController.zoomFit(); // the Zoom-Fit button, once, now that there is something to fit
            }
        }
        if (fixedRange != null) // re-apply a pending shared display range to the freshly loaded view
            _view.setRange(fixedRange[0], fixedRange[1]);
        if (!syncSkippedFrames()) // before the sequence below, which computes over the survivors
            skippedFrames.clear(); // loading is over and the finished view cannot take the set: never save it for another movie
        activateView();
        if (sequenceParams != null) // the one-frame preview fails the frame gate inside; the full movie passes it
            setSequence(sequenceParams);
    }

    // ---- skipped frames (HS-20) -------------------------------------------------------------
    // A frame can be skipped in playback and export: greyed in the coverage track, never hidden,
    // and never removed. It stays downloaded, cached and listed, and the skip is saved in the
    // session and undone like any other change. Only a movie of separate frames (a ManyView, which
    // is every FITS movie) can skip one; a single JPEG 2000 movie from the Helioviewer server cannot.

    /** Session key: the skipped frames' times in epoch ms. Absent when none is skipped. */
    public static final String SKIPPED_FRAMES_KEY = "skippedFrames";

    private final TreeSet<Long> skippedFrames = new TreeSet<>();

    /** The skipped frames in a saved layer entry, or none. */
    public static Set<Long> readSkippedFrames(@Nullable JSONObject jo) {
        TreeSet<Long> out = new TreeSet<>();
        JSONArray arr = jo == null ? null : jo.optJSONArray(SKIPPED_FRAMES_KEY);
        if (arr != null)
            for (int i = 0; i < arr.length(); i++) {
                long t = arr.optLong(i, Long.MIN_VALUE);
                if (t != Long.MIN_VALUE)
                    out.add(t);
            }
        return out;
    }

    /** The movie of separate frames under this layer's view, through a sequence filter if one wraps it. */
    @Nullable
    public ManyView frameMovie() {
        View v = view instanceof ComputedView computed ? computed.wrapped() : view;
        return v instanceof ManyView many ? many : null;
    }

    /** The skipped frames' times in epoch ms, in time order. */
    public Set<Long> getSkippedFrames() {
        return java.util.Collections.unmodifiableSet(skippedFrames);
    }

    /**
     * Skip exactly these frames (epoch ms). False, changing nothing, when the layer cannot skip frames
     * or the set would leave no frame to show.
     */
    public boolean setSkippedFrames(Set<Long> times) {
        if (skippedFrames.equals(times))
            return true;
        ManyView movie = frameMovie();
        if (movie == null) {
            if (viewLoaded)
                return false; // a movie that cannot skip frames
            skippedFrames.clear(); // still the placeholder: kept, and pushed into the movie when it arrives
            skippedFrames.addAll(times);
            return true;
        }
        JHVTime[] trim = trimMoments(); // read before the frames renumber
        if (!movie.setSkipped(times))
            return false;
        skippedFrames.clear();
        skippedFrames.addAll(times);
        skippedFramesChanged(trim);
        return true;
    }

    // The trim's first and last moments while this layer holds the clock and the movie is trimmed, else null.
    @Nullable
    private JHVTime[] trimMoments() {
        if (Layers.getActiveImageLayer() != this)
            return null;
        ViewState.PlaybackData d = ViewState.playbackData();
        int max = view.getMaximumFrameNumber();
        if (d.firstFrame() <= 0 && d.lastFrame() >= max)
            return null;
        return new JHVTime[]{view.getFrameTime(Math.clamp(d.firstFrame(), 0, max)), view.getFrameTime(Math.clamp(d.lastFrame(), 0, max))};
    }

    /**
     * Skip exactly these frames from a saved state or an undo step. While frames are still arriving a
     * set the movie refuses now (every frame so far is in it) is kept anyway and applied as more
     * arrive, as a set naming frames not yet loaded already is. False when refused for good.
     */
    public boolean applySavedSkippedFrames(Set<Long> times) {
        if (setSkippedFrames(times))
            return true;
        if (viewLoaded || frameMovie() == null)
            return false;
        skippedFrames.clear();
        skippedFrames.addAll(times);
        return true;
    }

    /** Skip or restore one frame. False when refused (see setSkippedFrames). */
    public boolean setFrameSkipped(long time, boolean skip) {
        TreeSet<Long> next = new TreeSet<>(skippedFrames);
        if (skip)
            next.add(time);
        else
            next.remove(time);
        return setSkippedFrames(next);
    }

    // Push the layer's set into the movie: a restored session names frames before they arrive, and a
    // new view (a reload, the streaming movie replacing its preview) starts with none skipped.
    // False when the set is not empty and the current view refuses it.
    private boolean syncSkippedFrames() {
        if (skippedFrames.isEmpty())
            return true;
        ManyView movie = frameMovie();
        return movie != null && movie.setSkipped(skippedFrames); // refused while every frame that has arrived is skipped; the next arrival retries
    }

    // The survivors changed: the transport's length, the trim, a sequence filter and the coverage track follow.
    private void skippedFramesChanged(@Nullable JHVTime[] trim) {
        if (sequenceParams != null && viewLoaded)
            setSequence(sequenceParams); // recomputed over the survivors, from the frames in memory
        if (Layers.getActiveImageLayer() == this) {
            org.helioviewer.jhv.movie.Player.movieLengthChanged(); // resets the trim to the whole movie
            ManyView movie = frameMovie();
            if (trim != null && movie != null) // so put it back by its moments
                ViewState.setPlaybackRange(movie.nearestFrame(trim[0]), movie.nearestFrame(trim[1]));
        }
        DisplayController.render(1);
        Layers.fireLayerUpdated(this);
        org.helioviewer.jhv.timelines.draw.DrawController.drawRequest();
    }

    // ---- sequence filters --------------------------------------------------------------------
    // A velocity filter or the noise gate is a computation over every frame whose output is a new
    // sequence. It is not an ImageFilter (those are per frame) and it must not go through setView
    // (replaceView abolishes the view it replaces, which is the one being wrapped): the computed
    // view wraps the current one and is swapped in with the wiring intact, like fixedRange.

    private static final int SEQUENCE_MIN_FRAMES = 8;

    public void setSequence(@Nullable SequenceParams params) {
        sequenceParams = params;
        if (view instanceof ComputedView computed) {
            computed.dispose();
            swapView(computed.wrapped());
        }
        if (params != null) {
            String blocker = sequenceBlocker();
            if (blocker != null) {
                Log.info("Fourier filter pending on " + getName() + ": " + blocker);
            } else {
                // The per-frame filter stays: ComputedView applies it to the computed frames, so RHEF can
                // follow a noise gate or a notch the way it follows a raw frame.
                ComputedView computed = new ComputedView(view, params, this::setLoadStatus);
                swapView(computed);
                computed.start();
            }
        }
        DisplayController.render(1);
        Layers.fireLayerUpdated(this);
    }

    @Nullable
    public SequenceParams getSequence() {
        return sequenceParams;
    }

    @Nullable
    public ComputedView getComputedView() {
        return view instanceof ComputedView computed ? computed : null;
    }

    /** Whether the view can hand a sequence filter whole frames (FITS, PNG, JPEG); a JPEG 2000 stream cannot. */
    public boolean sourceHasFrames() {
        DataUri.Format format = view.getFormat();
        return format == DataUri.Format.FITS || format == DataUri.Format.PNG || format == DataUri.Format.JPEG;
    }

    /**
     * Why a sequence filter cannot run on this layer, in words, or null when it can.
     *
     * <p>One gate, used both by the UI to grey the row and by setSequence to say what it is
     * waiting for. They used to be two conditions that disagreed: the row also demanded
     * isViewLoadFinished(), which is false while a stale load future hangs around after a partial
     * URI failure, so a fully populated movie could be greyed out although the filter would have
     * run on it. And a single tooltip for four causes told you nothing about which one you hit.
     */
    @Nullable
    public String sequenceBlocker() {
        if (!viewLoaded)
            return "no frames loaded yet";
        int frames = view.getMaximumFrameNumber() + 1;
        if (frames < SEQUENCE_MIN_FRAMES)
            return frames + " frame(s) loaded so far, " + SEQUENCE_MIN_FRAMES + " needed";
        if (!sourceHasFrames()) {
            DataUri.Format format = view.getFormat();
            return (format == null ? "this source" : format + " frames") + " cannot be handed over whole";
        }
        return null;
    }

    public boolean canFilterSequence() {
        return sequenceBlocker() == null;
    }

    // The view keeps its data handler wiring and its filter; nothing is abolished and the three
    // held frames stay (they are valid frames of the same time base; the next render replaces them).
    private void swapView(View newView) {
        view.setDataHandler(null);
        view = newView;
        view.setDataHandler(this);
    }

    private double[] fixedRange; // optional shared FITS display range applied to all the layer's frames

    // Pin all of this layer's frames to a fixed [min, max] display range (FITS only), so a
    // multi-frame layer (e.g. a PUNCH movie) does not strobe as each frame auto-normalizes.
    public void setFixedRange(double min, double max) {
        fixedRange = new double[]{min, max};
        view.setRange(min, max); // applies now if the real view is already in place
        DisplayController.display();
        FrameBufferer.request();
    }

    // Frame this layer once, when its real view lands. Until then there is nothing to fit to:
    // the camera is reset while the layer is still an empty placeholder, so
    // fitCameraToImageLayers sees no physical size and leaves the default field of view, which is
    // how a freshly loaded movie ended up microscopic in a view sized for nothing in particular.
    private boolean restored; // built from a saved session, whose camera is not to be reset
    private boolean fitOnLoad; // this layer is an interactive one, so it is eligible

    // And once per run, not once per layer. The first load has nothing to disturb, so framing it
    // is a courtesy; every later one would be moving a view the user had already set, which is
    // theirs to keep. A restored session spends this too, in the constructor above.
    private static boolean fitPending = true;

    private void replaceView(View newView) {
        unsetView();
        view = newView;
        viewLoaded = true;
        loader.clearLoadFuture();
        view.setDataHandler(this);
    }

    private boolean viewActivatedBefore; // the first view of a layer may claim the clock; later ones only keep it
    private boolean fitViewOnLoad; // interactive, and its first view not yet fitted into its multiview viewport

    private void activateView() {
        // setDefaultLUT, not setLUT: a table a session restored for this layer outranks the one a
        // newly arriving view brings with it.
        displaySettings.setDefaultLUT(view.getDefaultLUT(), displaySettings.getInvertLUT());
        setEnabled(true);
        // Imagery just landed; if the timeline is looking somewhere else entirely, aim it here.
        // A no-op whenever any of the loaded data is already on screen, so a window the user
        // chose is never moved out from under them.
        org.helioviewer.jhv.timelines.draw.DrawController.showLoadedDataIfNothingInView();

        DisplayController.zoomMiniToFit();
        Layers.viewActivated(this, !viewActivatedBefore);
        viewActivatedBefore = true;

        if (Display.multiview) {
            ImageLayers.arrangeMultiView(true);
            if (fitViewOnLoad && org.helioviewer.jhv.app.DisplaySettings.getFitNewMultiviewLayers())
                DisplayController.zoomFitViewport(this);
        }
        fitViewOnLoad = false;
        Layers.fireLayerUpdated(this);
        // A view arriving is new pixels, so ask for a frame. This used to happen only by accident,
        // through Player.setMaster -> syncTime, which runs only when the layer claims the clock: the
        // first layer in an empty scene did, and every layer added after it did not. Its imagery
        // then waited for whatever redrew the viewport next, which with no other trigger meant the
        // user moving the mouse over the canvas. A JP2 layer hid this, because UITimer pokes the
        // viewport ten times a second while a J2K reader is caching frames; nothing sets that flag
        // for FITS, so LASCO, PUNCH and VSO layers showed it plainly. Coalesced in AngleCanvas, so
        // the duplicate on the path that did render costs nothing.
        DisplayController.render(1);
        FrameBufferer.request();
    }

    private void unsetView() {
        loader.cancelDownload();

        DisplayController.zoomMiniToFit();
        view.setDataHandler(null);
        view.abolish();

        imageData = prevImageData = baseImageData = null;
        reference.clear();
    }

    @Override
    public void remove() {
        removed = true;
        loader.abolish();
        unsetView();
        if (Display.multiview) {
            ImageLayers.arrangeMultiView(true);
        }
        dispose();
        FrameBufferer.request();
        //System.gc(); // reclaim memory asap
    }

    @Override
    public void renderFloat(MapView mv, Viewport vp) {
        if (!isVisible[vp.idx] || !displaySettings.getShowColorbar() || imageData == null
                || org.helioviewer.jhv.display.PixelDensity.shown() // its colours are not what is drawn; Layers draws the overlay's legend
                || org.helioviewer.jhv.display.Compare.differenceFor(this) != null // its colour table is not what is drawn
                || org.helioviewer.jhv.display.Compare.insideDifference(this)) // B: its picture is inside A's
            return;
        colorbar.render(vp, displaySettings, glImage, imageData, rankFraction(), colorbarSlot());
    }

    // Legends stack upward from the bottom, so each enabled layer needs a distinct slot. Counting
    // the enabled layers below this one keeps the order stable as layers are toggled or removed.
    private int colorbarSlot() {
        int slot = 0;
        for (ImageLayer il : Layers.getImageLayers()) {
            if (il == this)
                break;
            if (il.displaySettings.getShowColorbar())
                slot++;
        }
        return slot;
    }

    @Override
    public void prerender() {
        if (imageData == null) {
            return;
        }
        View.ImageData comparisonData = comparisonImageData();
        ImageBuffer differenceBuffer = displaySettings.getDifferenceMode() == DifferenceMode.None || comparisonData == null
                ? null : comparisonData.imageBuffer();
        org.helioviewer.jhv.display.Compare.DifferenceDraw cmp = org.helioviewer.jhv.display.Compare.differenceFor(this);
        glImage.streamImages(imageData.imageBuffer(), cmp == null ? differenceBuffer : cmp.subtrahend().imageBuffer());
    }

    @Override
    public void renderMiniview(MapView mv, Viewport vp) {
        render(mv, vp);
    }

    @Override
    public void renderScale(MapView mv, Viewport vp) {
        render(mv, vp);
    }

    private final float[] crval0 = new float[2];
    private final float[] crval1 = new float[2];

    @Override
    public void render(MapView mv, Viewport vp) {
        if (processingSettings.setCategorical(categoricalLUT())) // the colour table changed kind: decode again at the factor it allows
            java.awt.EventQueue.invokeLater(() -> DisplayController.render(1));
        if (imageData == null) {
            return;
        }
        if (!isVisible[vp.idx] || org.helioviewer.jhv.display.Compare.hides(this)
                || org.helioviewer.jhv.display.StudyView.hides(this)) // blink (HS-11), study layer override: draw-time skips, never setEnabled
            return;

        MetaData meta0 = imageData.metaData();
        glImage.setSwipe(org.helioviewer.jhv.display.Compare.swipeSide(this), org.helioviewer.jhv.display.Compare.swipeX(vp));
        glImage.setPizza(org.helioviewer.jhv.display.Pizza.uniforms(this, vp, mv.mode()));
        org.helioviewer.jhv.display.Compare.DifferenceDraw cmp = org.helioviewer.jhv.display.Compare.differenceFor(this);
        glImage.setCompareDifference(cmp == null ? null : cmp.coefficients());
        glImage.applyFilters(imageData.imageBuffer(), meta0, rankFraction());

        Position metaViewpoint0 = meta0.getViewpoint();
        View.ImageData imageDataDiff = cmp == null ? comparisonImageData() : cmp.subtrahend();
        MetaData meta1 = imageDataDiff.metaData();
        Position metaViewpoint1 = meta1.getViewpoint();
        WcsHeader wcs0 = meta0.getWcsHeader();
        WcsHeader wcs1 = meta1.getWcsHeader();

        Quat q = mv.viewRotation();
        Quat cameraDiff0 = Quat.rotateWithConjugate(q, metaViewpoint0.toQuat());
        Quat cameraDiff1 = Quat.rotateWithConjugate(q, metaViewpoint1.toQuat());

        Mat2 planeToImage0 = wcs0.planeToImage;
        Mat2 planeToImage1 = wcs1.planeToImage;
        double deltaCROTA = displaySettings.getDeltaCROTA();
        if (deltaCROTA != 0) {
            // The user rotation follows the metadata image-to-plane transform,
            // so it precedes that transform's inverse in plane-to-image order.
            Mat2 inverseAdjustment = Mat2.rotation(Math.toRadians(-deltaCROTA));
            planeToImage0 = Mat2.multiply(planeToImage0, inverseAdjustment);
            planeToImage1 = Mat2.multiply(planeToImage1, inverseAdjustment);
        }

        int deltaCRVAL1 = displaySettings.getDeltaCRVAL1();
        if (deltaCRVAL1 == 0) {
            crval0[0] = (float) wcs0.crval.x;
            crval1[0] = (float) wcs1.crval.x;
        } else {
            crval0[0] = (float) (wcs0.crval.x + deltaCRVAL1 * meta0.getUnitPerArcsec());
            crval1[0] = (float) (wcs1.crval.x + deltaCRVAL1 * meta1.getUnitPerArcsec());
        }

        int deltaCRVAL2 = displaySettings.getDeltaCRVAL2();
        if (deltaCRVAL2 == 0) {
            crval0[1] = (float) wcs0.crval.y;
            crval1[1] = (float) wcs1.crval.y;
        } else {
            crval0[1] = (float) (wcs0.crval.y + deltaCRVAL2 * meta0.getUnitPerArcsec());
            crval1[1] = (float) (wcs1.crval.y + deltaCRVAL2 * meta1.getUnitPerArcsec());
        }

        float deltaT0 = 0, deltaT1 = 0;
        Position renderViewpoint = mv.viewpoint();
        if (ImageLayers.getDiffRotationMode()) {
            deltaT0 = (float) ((renderViewpoint.time.milli - metaViewpoint0.time.milli) * 1e-9);
            deltaT1 = (float) ((renderViewpoint.time.milli - metaViewpoint1.time.milli) * 1e-9);
        }

        Quat sourceView0 = wcs0.projection.isSurfaceMap() ? q : metaViewpoint0.toQuat();
        Quat sourceView1 = wcs1.projection.isSurfaceMap() ? q : metaViewpoint1.toQuat();

        // Selects and binds the program for this projection. Everything bound or drawn below acts
        // on whatever this chose, so it comes first. The latitudinal grid the fork used to bind
        // here is gone: upstream carries the same information in each image's sourceView.
        GLSLImageShader.useImage(mv.mode(), wcs0.pv2, wcs1.pv2);
        GLSLImageShader.bindImages(
                imageData.region(), planeToImage0, crval0, wcs0,
                (float) metaViewpoint0.distance, deltaT0, cameraDiff0, sourceView0,
                imageDataDiff.region(), planeToImage1, crval1, wcs1,
                (float) metaViewpoint1.distance, deltaT1, cameraDiff1, sourceView1,
                footprintWidth(), cmp == null ? footprintWidth() : cmp.footprint()); // Compare: B's own setting for B's picture

        GLSLImageShader.bindSkyLook(
                (float) org.helioviewer.jhv.display.Display.getSkyLookLon(),
                (float) org.helioviewer.jhv.display.Display.getSkyLookLat(),
                org.helioviewer.jhv.display.Display.getSkyProjection().shaderCode());
        org.helioviewer.jhv.display.MapScale composed = org.helioviewer.jhv.display.Display.skyComposeScale();
        GLSLImageShader.bindSkyWarp(composed == null ? 0 : (float) composed.warpOuterRadius(),
                composed == null ? 0 : (float) composed.warpLimb(),
                composed == null ? 0 : (float) composed.warpLambda(),
                (float) org.helioviewer.jhv.display.Display.surfaceDistance(renderViewpoint.distance, metaViewpoint0.distance));

        // The warped modes draw a surface mesh; everything else reconstructs geometry per
        // fragment from a full-screen quad.
        if (mv.mode().usesWarpSurface()) {
            // The mesh is built in (position angle, elongation), which is the OBSERVER's frame,
            // so the viewpoint rotation carried by the shared view matrix has to come back off.
            // Without this the surface is swung by the observer's Carrington orientation while
            // the radial grid that annotates it is not, and the two end up in different planes:
            // face-on grid, edge-on imagery. What is left is the drag rotation alone, which is
            // the camera orbiting a surface that stays put, which is what dragging should mean.
            // GridLayer does the same thing around the radial grid, for the same reason.
            Transform.pushView();
            // Each layer on its own observer's surface (Display.surfaceObserver): the mesh is in
            // that observer's frame, which is also the frame the fragment stage samples it in, so
            // only where it stands changes, not what it shows.
            Position surfaceObserver = org.helioviewer.jhv.display.Display.surfaceObserver(renderViewpoint, metaViewpoint0);
            Transform.rotateViewInverse(surfaceObserver.toQuat());
            // The model is never downgraded here. Past r = D it has no surface, and the fragment
            // stage discards those pixels rather than drawing the flat sheet the clamp produces,
            // so choosing the Thomson sphere costs the outer field rather than the whole mode.
            GLSLImageShader.renderWarpSurface(surfaceObserver.distance, org.helioviewer.jhv.display.Display.getSurfaceModel());
            Transform.popView();
        } else
            GLSLImageShader.drawImage();
    }

    private final DifferenceReference reference = new DifferenceReference();

    private View.ImageData comparisonImageData() {
        DifferenceMode mode = displaySettings.getDifferenceMode();
        if (mode == DifferenceMode.Base)
            return baseImageData;
        int delay = displaySettings.getDifferenceDelay();
        if (mode == DifferenceMode.Running && delay > 1 && imageData != null) {
            int back = Math.max(view.getCurrentFrameNumber() - delay, 0);
            View.ImageData earlier = reference.at(view.getFrameTime(back).milli);
            return earlier == null ? imageData : earlier; // grey until delay frames have played
        }
        return prevImageData;
    }

    @Override
    public Kind kind() {
        return Kind.IMAGE;
    }

    @Override
    public String getName() {
        if (imageData != null)
            return imageData.metaData().getDisplayName();
        String label = placeholderLabel();
        return label == null ? "Loading..." : label + ", loading";
    }

    /**
     * What this layer was asked for, while no view has arrived to say what it is: "SOHO LASCO C3" for a
     * Helioviewer request, "LASCO C3" for a native FITS query. Null once a view is in, or when the layer
     * was given no request (a local file). The layer row and the timeline show it at once, so a request
     * the server takes a minute to answer is on screen from the click instead of an anonymous "Loading...".
     */
    @Nullable
    public String placeholderLabel() {
        if (viewLoaded)
            return null;
        if (pendingRequest != null) {
            String name = org.helioviewer.jhv.io.DataSources.name(pendingRequest.server(), pendingRequest.sourceId());
            return name != null ? name : "Helioviewer source " + pendingRequest.sourceId();
        }
        if (fitsRequest != null)
            return fitsRequest.archive() == FitsRequest.Archive.LASCO ? "LASCO " + fitsRequest.product()
                    : fitsRequest.archive() + " " + fitsRequest.product();
        return null;
    }

    /** The requested time range {start, end} in milliseconds for a layer still waiting on its server, else null. */
    @Nullable
    public long[] placeholderSpan() {
        if (placeholderLabel() == null)
            return null;
        return pendingRequest != null ? new long[]{pendingRequest.startTime(), pendingRequest.endTime()}
                : new long[]{fitsRequest.startTime(), fitsRequest.endTime()};
    }

    @Nullable
    @Override
    public String getTimeString() {
        return imageData == null ? null : imageData.metaData().getViewpoint().time.toString();
    }

    @Override
    public boolean isDeletable() {
        return true;
    }

    @Override
    public void dispose() {
        glImage.dispose();
        colorbar.dispose();
    }

    private View.ImageData imageData;
    private View.ImageData prevImageData;
    private View.ImageData baseImageData;

    private void setImageData(@Nonnull View.ImageData newImageData) {
        long newMilli = newImageData.metaData().getViewpoint().time.milli;
        if (baseImageData == null || newMilli == view.getFirstTime().milli) {
            baseImageData = newImageData;
        }

        if (imageData == null || baseImageData == newImageData) { // first or loop playback
            prevImageData = newImageData;
        } else if (newMilli != imageData.metaData().getViewpoint().time.milli) { // new frame
            prevImageData = imageData;
        }

        imageData = newImageData;
        if (displaySettings.getDifferenceMode() == DifferenceMode.Running && displaySettings.getDifferenceDelay() > 1)
            reference.shown(newMilli, newImageData, displaySettings.getDifferenceDelay() + 1);
        else
            reference.clear();
        // A categorical map is unreadable without its legend, so show it unless told otherwise.
        displaySettings.setShowColorbarDefault(newImageData.metaData().isIndexedSurfaceMap());
    }

    @Nullable
    public View.ImageData getImageData() {
        return imageData;
    }

    /** What the layer shows is complete for time t; frameOnly asks only that it is the right frame. */
    public boolean isSettled(JHVTime t, boolean frameOnly) {
        return frameOnly ? view.showsFrame(imageData, t) : view.isSettled(imageData, t);
    }

    /**
     * Whether a layer of local files is finished for time t: nothing loading, the source identities an
     * export records worked out, and, when visible, the pixels decoded under the current settings.
     * False for anything that cannot say (a server stream, an archive query, a sequence filter).
     */
    public boolean isExportReady(JHVTime t) {
        if (held || !viewLoaded || isLoadingView() || isDownloading() || !isLocal() || fitsRequest != null
                || !failedUris.isEmpty() || sourceUris == null || sequenceParams != null) // a movie-wide filter keeps the fixed wait
            return false;
        for (URI uri : sourceUris) // null for a remote address too
            if (org.helioviewer.jhv.io.SourceIdentity.lookup(uri, 0) == null)
                return false;
        return isVisibleIdx() == -1 || isSettled(t, false) && view.isCurrentDecode(imageData);
    }

    /**
     * The data value under a point given in sun-centred solar radii, as text, or null when this
     * layer has nothing to say there.
     *
     * <p>Reads the decoded frame rather than the file: what is on screen is what gets reported, so
     * a sequence filter or a per-frame filter is included, and the number is in whatever units the
     * decoder's PhysicalScale carries. A pixel stored as exactly zero reads as "--" because that
     * is how a bad or missing FITS pixel is stored, and the rest of the application already treats
     * it that way.
     */
    @Nullable
    public String valueAt(double sunX, double sunY) {
        View.ImageData data = imageData;
        if (data == null)
            return null;
        return sampleText(data.imageBuffer(), data.region(), data.metaData().getSunShift(), sunX, sunY);
    }

    /**
     * The mapping itself, static so a check can pin it without a GL context.
     *
     * <p>The region is the image's own frame in solar radii and the buffer's rows run top-down,
     * which is the pair of facts a value readout gets wrong silently: a vertical flip still
     * produces plausible numbers everywhere.
     */
    @Nullable
    public static String sampleText(ImageBuffer buffer, Region region, Vec2 shift, double sunX, double sunY) {
        double u = (sunX - (region.llx - shift.x)) / region.width;
        double v = (sunY - (region.lly - shift.y)) / region.height;
        if (!(u >= 0) || u >= 1 || !(v >= 0) || v >= 1)
            return null;
        double fraction = buffer.sampleAt((int) (u * buffer.width), (int) ((1 - v) * buffer.height));
        if (Double.isNaN(fraction))
            return null;
        if (fraction == 0)
            return "--";
        ImageBuffer.PhysicalScale scale = buffer.physicalScale();
        if (scale == null)
            return String.format("%.3f", fraction); // no calibration: the stored fraction itself
        double physical = scale.toPhysical(fraction);
        double magnitude = Math.abs(physical);
        return magnitude != 0 && (magnitude < 1e-3 || magnitude >= 1e5)
                ? String.format("%.3e", physical) : String.format("%.4g", physical);
    }

    void collectImageBuffers(Set<ImageBuffer> retained) {
        if (imageData != null)
            retained.add(imageData.imageBuffer());
        if (prevImageData != null)
            retained.add(prevImageData.imageBuffer());
        if (baseImageData != null)
            retained.add(baseImageData.imageBuffer());
        reference.collect(retained);
    }

    @Nonnull
    public MetaData getMetaData() { //!
        return imageData == null ? view.getMetaData(view.getFirstTime()) : imageData.metaData();
    }

    @Override
    public void handleData(View.ImageData newImageData) {
        newImageData.imageBuffer().allowExplicitFree();
        if (removed)
            return;
        String oldName = getName();

        // Count the frame's distinct values here, where the buffer is certainly still alive; the
        // readout that displays it runs later and must never touch a buffer the cache may have
        // freed underneath it. Decoders already counted on their own thread (DecodedImage.measured),
        // so this is normally a read of the cached number; it counts only for a buffer that came another way.
        newImageData.imageBuffer().measuredLevels();
        setImageData(newImageData);

        if (!Objects.equals(oldName, getName()))
            Layers.fireNameUpdated(this);
        Layers.fireTimeUpdated(this);
        FrameBufferer.notifyFrameBuffered();

        ImageLayers.displaySynced(imageData.viewpoint());
    }

    // Transient human-readable load stage ("Connecting...", "Downloading 3/40 frames...")
    // shown by the layer readout while the first frames are still on the wire. Null once the
    // view is delivered. Set from worker threads; marshalled to the EDT here.
    private volatile String loadStatus;

    @Nullable
    public String getLoadStatus() {
        return loadStatus;
    }

    private void setLoadStatus(@Nullable String status) {
        loadStatus = status;
        java.awt.EventQueue.invokeLater(() -> Layers.fireLayerUpdated(this));
    }

    // URIs that failed during the last load: known to exist (were requested), but not downloaded.
    // Lets the Dataset Coverage timeline distinguish this from a genuine archive gap. Set from a
    // worker thread; marshalled to the EDT here.
    public List<URI> getFailedUris() {
        return failedUris;
    }

    private void setFailedUris(List<URI> uris) {
        failedUris = uris;
        java.awt.EventQueue.invokeLater(() -> Layers.fireLayerUpdated(this));
    }

    @Override
    public boolean isDownloading() {
        return loader.isLoading() || view.isDownloading();
    }

    @Override
    public boolean isLocal() {
        return view.getAPIRequest() == null;
    }

    /** False while this is still the empty layer the constructor builds, before any frame has arrived. */
    public boolean hasPixels() {
        return viewLoaded;
    }

    /**
     * True once a view has been put on screen, the streamed first frame included. From then on the
     * layer's settings are its own (the plane is chosen, the default colour table taken), so scene
     * undo can watch it although the rest of its movie is still arriving.
     */
    public boolean hasFirstFrame() {
        return viewActivatedBefore;
    }

    @Nonnull
    public ImageDisplaySettings getDisplaySettings() {
        return displaySettings;
    }

    @Nonnull
    public View getView() {
        return view;
    }

    public boolean isLoadingForTimespan() {
        return loader.isLoading();
    }

    public long getStartTime() {
        APIRequest req = view.getAPIRequest(); // for locked timelines
        return req == null ? view.getFirstTime().milli : req.startTime();
    }

    public long getEndTime() {
        APIRequest req = view.getAPIRequest(); // for locked timelines
        return req == null ? view.getLastTime().milli : req.endTime();
    }

    public boolean isViewLoadFinished() {
        return held || !loader.isLoading() && view.getFrameCompletion(view.getMaximumFrameNumber()) != null;
    }

    public void cancelDownloadTask() {
        loader.cancelDownload();
    }

    /** Stop everything this layer has on the wire: its load, a save to file, and a stream's read-ahead. The frames here stay. */
    public void stopDownloading() {
        loader.cancelLoad();
        loader.cancelDownload();
        view.stopDownloading();
        Layers.fireLayerUpdated(this);
    }

    public void startDownload(DownloadLayer.Progress progress) {
        cancelDownloadTask();
        APIRequest req = view.getAPIRequest();
        if (req != null && view.getBaseName() != null) // should not happen
            loader.startDownload(req, this, view.getBaseName(), progress);
    }

}
