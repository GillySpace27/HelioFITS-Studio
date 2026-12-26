package org.helioviewer.jhv.layers;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.awt.EventQueue;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.swing.JOptionPane;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.app.state.MissingFiles;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.image.DecodedImage;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.io.DataUri;
import org.helioviewer.jhv.io.DownloadLayer;
import org.helioviewer.jhv.io.FileUtils;
import org.helioviewer.jhv.io.JSONUtils;
import org.helioviewer.jhv.io.NetFileCache;
import org.helioviewer.jhv.thread.AppThread;
import org.helioviewer.jhv.thread.LatestWorker;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.view.ManyView;
import org.helioviewer.jhv.view.View;
import org.helioviewer.jhv.view.j2k.J2KView;
import org.helioviewer.jhv.view.j2k.jpip.JPIPMovieHead;
import org.helioviewer.jhv.layers.filters.PlanePanel;
import org.helioviewer.jhv.view.uri.URIView;

import org.json.JSONArray;
import org.json.JSONObject;

final class ImageLayerLoader {

    private final LatestWorker<DecodedImage> executor = new LatestWorker<>(org.helioviewer.jhv.thread.DecodePool.executor());
    private final ImageProcessingSettings processingSettings;
    private final Consumer<View> onViewLoaded;
    private final Consumer<View> onPreviewLoaded; // the first frame, while the rest are still arriving
    private final Runnable onUnload;
    private final Consumer<String> statusSink; // load-stage readout; null clears
    private final Consumer<List<URI>> onFailedUris; // URIs that failed during a multi-frame load
    private final Runnable onFrameAdded; // one frame of a streaming load has joined the movie

    private volatile Future<View> loadFuture; // volatile: the watchdog cancels from its own thread while the event thread is stuck
    private volatile Future<?> downloadFuture;
    private volatile int loadGeneration;

    /** Loaders with a load in flight, so a stop does not have to reach through the layer list the stuck event thread owns. */
    private static final java.util.Set<ImageLayerLoader> ACTIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Cancel every load and download under way, from any thread. Returns how many it stopped. */
    static int cancelAllActive() {
        int n = 0;
        for (ImageLayerLoader loader : ACTIVE) {
            loader.cancelLoad();
            loader.cancelDownload();
            n++;
        }
        ACTIVE.clear();
        return n;
    }

    ImageLayerLoader(ImageProcessingSettings _processingSettings,
                     @Nonnull Consumer<View> _onViewLoaded, @Nonnull Consumer<View> _onPreviewLoaded, @Nonnull Runnable _onUnload,
                     @Nonnull Consumer<String> _statusSink, @Nonnull Consumer<List<URI>> _onFailedUris,
                     @Nonnull Runnable _onFrameAdded) {
        processingSettings = _processingSettings;
        onViewLoaded = _onViewLoaded;
        onPreviewLoaded = _onPreviewLoaded;
        onUnload = _onUnload;
        statusSink = _statusSink;
        onFailedUris = _onFailedUris;
        onFrameAdded = _onFrameAdded;
    }

    void load(APIRequest req) {
        cancelLoad();
        int gen = ++loadGeneration;
        ACTIVE.add(this);
        loadFuture = Task.submitBackground("request", () -> {
                    List<APIRequest> parts = req.chunks();
                    if (parts.size() > 1)
                        return loadChunks(req, parts, gen, view -> EventQueue.invokeLater(() -> onPreview(view, gen)));
                    statusSink.accept("Querying server…");
                    Movie found = requestMovie(req, null);
                    if (found == null)
                        return null;
                    statusSink.accept("Opening image stream…");
                    return createMovieView(req, found);
                },
                result -> onSuccess(result, gen),
                (logContext, t) -> onFailure(t, gen, "Could not load the layer"));
    }

    void load(List<URI> uriList) {
        cancelLoad();
        onFailedUris.accept(List.of()); // clear any stale failures from a previous load
        int gen = ++loadGeneration;
        ACTIVE.add(this);
        loadFuture = Task.submitBackground(uriList.toString(),
                () -> loadPresent(uriList, view -> EventQueue.invokeLater(() -> onPreview(view, gen))),
                result -> onSuccess(result, gen),
                (logContext, t) -> onFailure(t, gen, failureTitle(uriList)));
    }

    // A file the user picked by hand is best named in the title; a remote load has no name the
    // user would recognize, so it stays generic.
    private static String failureTitle(List<URI> uriList) {
        if (uriList.size() == 1) {
            URI uri = uriList.getFirst();
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null)
                return "Could not open " + new java.io.File(uri.getPath()).getName();
        }
        return "Could not load the layer";
    }

    /**
     * Put the first frame on screen while the rest are still arriving.
     *
     * <p>Deliberately not the status text: the load is still running and still counting frames.
     * The preview is a view of its own rather than a frame borrowed from the movie being built,
     * because installing a view abolishes the one it replaces, and a ManyView abolishes every
     * frame it holds; sharing one would destroy a frame the finished movie still needs. Loading
     * that frame a second time costs a cache hit and one decode.
     */
    private void onPreview(View preview, int gen) {
        if (gen != loadGeneration) { // superseded while it was in flight
            preview.abolish();
            return;
        }
        onPreviewLoaded.accept(preview);
    }

    boolean isLoading() {
        return loadFuture != null;
    }

    void clearLoadFuture() {
        loadFuture = null;
    }

    void startDownload(APIRequest req, ImageLayer layer, String baseName, DownloadLayer.Progress progress) {
        cancelDownload();
        downloadFuture = DownloadLayer.submit(req, layer, baseName, progress);
    }

    void cancelLoad() {
        ACTIVE.remove(this);
        loadGeneration++; // Invalidate any pending callbacks
        if (loadFuture != null) {
            loadFuture.cancel(true);
            loadFuture = null;
        }
    }

    void cancelDownload() {
        if (downloadFuture != null) {
            downloadFuture.cancel(true);
            downloadFuture = null;
        }
    }

    void abolish() {
        cancelLoad();
        cancelDownload();
        executor.dispose();
    }

    private void onSuccess(View result, int gen) {
        if (gen == loadGeneration)
            ACTIVE.remove(this);
        statusSink.accept(null);
        if (gen != loadGeneration) {
            if (result != null) {
                result.abolish();
            }
            return;
        }
        if (result != null) {
            onViewLoaded.accept(result);
        } else {
            onUnload.run();
        }
    }

    private void onFailure(Throwable t, int gen, String title) {
        if (gen == loadGeneration)
            ACTIVE.remove(this);
        statusSink.accept(null);
        if (gen != loadGeneration) {
            return;
        }
        if (AppThread.isInterrupted(t)) {
            Log.warn(t);
            return;
        }
        onUnload.run();

        Log.errorStack(t);
        Message.err(title, t.getMessage() == null ? "See the log for details." : t.getMessage(), t);
    }

    // Local files not on this computer (a session saved on another one) are one message for the
    // layer, not one failure per file; the frames that are here still load.
    private volatile List<URI> absent = List.of();

    private View loadPresent(List<URI> uriList, Consumer<View> preview) throws Exception {
        List<URI> missing = MissingFiles.missing(uriList, java.nio.file.Files::isRegularFile);
        absent = missing;
        if (missing.isEmpty())
            return loadUri(uriList, preview);
        String summary = MissingFiles.summary(missing.size(), uriList.size(), missing.getFirst());
        Log.warn(summary);
        if (missing.size() >= uriList.size()) {
            onFailedUris.accept(missing);
            throw new java.io.FileNotFoundException(summary);
        }
        EventQueue.invokeLater(() -> Message.warn("Some files of this layer are missing", summary));
        List<URI> present = new java.util.ArrayList<>(uriList);
        present.removeAll(missing);
        return loadUri(present, preview);
    }

    private void reportFailed(List<URI> failed) {
        List<URI> all = new java.util.ArrayList<>(absent);
        all.addAll(failed);
        onFailedUris.accept(all);
    }

    private View loadUri(List<URI> uriList, Consumer<View> preview) throws Exception {
        int total = uriList.size();
        if (total == 1) {
            statusSink.accept(CONNECTING);
            View only = createView(null, uriList.getFirst());
            if (!configurePlanes(only))
                return only;
            only.abolish(); // its clip set was sampled on the plane we are leaving
            return createView(null, uriList.getFirst());
        } else {
            // Counted apart: a frame read back off the disk and a frame pulled over the wire are
            // different events, and a resume is mostly the first.
            java.util.concurrent.atomic.AtomicInteger downloaded = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger cached = new java.util.concurrent.atomic.AtomicInteger();
            long startNanos = System.nanoTime();
            java.util.concurrent.atomic.AtomicLong bytes = new java.util.concurrent.atomic.AtomicLong();
            // When the wire last moved, so a stall can be named as one. The archive goes quiet
            // for minutes at a time and a frozen "Downloading" is indistinguishable from a hang.
            java.util.concurrent.atomic.AtomicLong lastByte = new java.util.concurrent.atomic.AtomicLong(startNanos);
            java.util.function.LongConsumer onBytes = n -> {
                bytes.addAndGet(n);
                lastByte.set(System.nanoTime());
            };
            // Frame counts alone stand still for as long as one frame takes, which at the archive's
            // slow end is minutes; beside a spinner that reads as a hang. The ticker republishes
            // megabytes and a rate twice a second, so the readout moves whenever the wire does.
            List<URI> failed = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            javax.swing.Timer ticker = new javax.swing.Timer(500, e -> statusSink.accept(
                    progressText(downloaded.get(), cached.get(), failed.size(), total, bytes.get(), startNanos, lastByte.get())));
            ManyView movie = null;
            List<URI> rest = uriList;
            try {
                ticker.start();
                statusSink.accept(CONNECTING);
                // The first frame is the seed of the movie rather than a throwaway preview: the
                // wrapper goes on the layer now and the rest are added to it as they land, so the
                // transport and the coverage timeline fill in during the download instead of
                // everything appearing at the end. Failure here is not worth reporting; the same
                // URI is tried again below, on the all-at-once path.
                try {
                    long[] seedBytes = {0};
                    java.util.function.LongConsumer seedSink = n -> {
                        seedBytes[0] += n;
                        onBytes.accept(n);
                    };
                    View first = createView(null, uriList.getFirst(), seedSink);
                    if (configurePlanes(first)) {
                        first.abolish(); // its clip set was sampled on the plane we are leaving
                        first = createView(null, uriList.getFirst(), seedSink);
                    }
                    movie = new ManyView(List.of(first));
                    // The seed counts like any other frame: off the disk, or off the wire.
                    (seedBytes[0] > 0 ? downloaded : cached).incrementAndGet();
                    rest = uriList.subList(1, total); // the seed is in; do not fetch it twice
                    preview.accept(movie);
                } catch (Exception e) {
                    Log.warn("First frame did not load, trying all frames: " + uriList.getFirst(), e);
                }

                if (movie == null) { // no seed: build them all and wrap at the end, as before
                    List<View> views = rest.parallelStream().map(uri -> {
                        try {
                            View v = org.helioviewer.jhv.thread.FetchGate.get(() -> createView(null, uri, onBytes));
                            downloaded.incrementAndGet();
                            return v;
                        } catch (Exception e) {
                            Log.warn(uri.toString(), e);
                            failed.add(uri); // counted by the readout as failed, not as downloaded
                            return null;
                        }
                    }).filter(Objects::nonNull).toList();
                    statusSink.accept("Assembling " + views.size() + " frames…");
                    reportFailed(failed);
                    reportShortfall(failed, total);
                    if (views.isEmpty()) // ManyView would only say "Empty list of views"
                        throw new java.io.IOException(noFramesMessage(total));
                    return new ManyView(views);
                }

                FrameBatch batch = new FrameBatch(movie, onFrameAdded);
                fetchFrames(rest, uri -> {
                    // Whether THIS frame crossed the wire. NetFileCache reports bytes only for a
                    // URI it actually fetches, so silence means it came off the disk. A frame
                    // another thread is fetching at the same moment also reports nothing and is
                    // counted as cached; distinct URIs make that vanishingly rare.
                    long[] got = {0};
                    try {
                        View v = createView(null, uri, n -> {
                            got[0] += n;
                            onBytes.accept(n);
                        });
                        batch.add(v);
                        (got[0] > 0 ? downloaded : cached).incrementAndGet();
                    } catch (Exception e) {
                        Log.warn(uri.toString(), e);
                        // Remembered so the layer can report it as retryable, not just absent, and
                        // counted as failed: a frame that died before its first byte used to be
                        // counted as cached, which hid every failure inside the cache count.
                        failed.add(uri);
                    }
                });
                batch.flush(); // ahead of the finished movie on the EDT, so it lands complete
            } finally {
                ticker.stop();
            }
            reportFailed(failed);
            reportShortfall(failed, total);
            return movie;
        }
    }

    /**
     * How many frames are fetched at once.
     *
     * <p>Not the common pool, which on this machine is fifteen. A PUNCH mosaic is tens of
     * megabytes and the archive divides its bandwidth between whatever is in flight, so fifteen
     * concurrent frames spend a minute all half-downloaded and then complete together: the
     * megabytes climb the whole time while the frame count sits still and the movie does not
     * grow. Four streams land a frame every few seconds at much the same aggregate rate, which is
     * the difference between a movie filling in and a progress bar.
     *
     * <p>ponytail: a fixed number, not a measured one. Raise it if a fast archive is visibly
     * under-used.
     */
    private static final int FRAME_FETCHERS = 4;

    /**
     * Run {@code fetch} over every URI, at most {@link #FRAME_FETCHERS} at a time.
     *
     * <p>Its own pool rather than parallelStream's common one, both for the width and because a
     * cancelled load has to stop the downloads it started: interrupting this thread shuts the
     * pool down under it.
     */
    private static void fetchFrames(List<URI> uris, Consumer<URI> fetch) throws Exception {
        java.util.concurrent.ForkJoinPool pool = new java.util.concurrent.ForkJoinPool(FRAME_FETCHERS);
        try {
            pool.submit(() -> uris.parallelStream().forEach(uri -> {
                try {
                    org.helioviewer.jhv.thread.FetchGate.run(() -> fetch.accept(uri));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); // a cancelled load stops waiting for its turn
                }
            })).get();
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            pool.shutdown();
        }
    }

    /**
     * The shortfall itself is durable and belongs with the layer's other durable facts: the
     * readout in the manage panel reads it off getFailedUris. This is only the record in the log,
     * which is where the individual URIs already are.
     */
    private static void reportShortfall(List<URI> failed, int total) {
        if (!failed.isEmpty())
            Log.warn(failed.size() + " of " + total + " frames did not arrive; Refresh retries them");
    }

    /** What the user reads when every frame of a layer failed. */
    static String noFramesMessage(int total) {
        return "None of the " + total + " frames could be fetched or read. Use Refresh on the layer to try again.";
    }

    static final String CONNECTING = "Connecting\u2026";
    /** How long the wire has to stay quiet before the readout stops claiming to be downloading. */
    private static final double STALL_SECONDS = 5;

    /**
     * What the load is actually doing, in the verb it is doing it in.
     *
     * <p>Frames off the disk and frames off the wire are not the same event and a single counter
     * hid the difference: a restored session walks from 0 to 45 either way, so a resume that was
     * almost entirely cache looked exactly like starting over. The cached count is split out, and
     * a load that has touched the network only for some of its frames says both numbers.
     *
     * <p>The line is about thirty-six characters wide before the row clips it, so what moves comes
     * first and what stands still comes last. Once bytes are crossing the wire the megabytes always
     * show: they used to give way to the cached count, and then a restored session whose frames
     * were partly cached read "Downloading 4/23 · 4 cached" for many minutes while four large
     * frames shared a slow archive, every number on the line frozen although the wire was moving
     * (an ASPIICS layer restored from a session, 0.8.5). The cached count follows the megabytes,
     * where a clip costs the least, and failed frames are named next to the count.
     *
     * <p>"Waiting on host" is not decoration. This archive goes quiet for minutes at a time, and
     * a frozen "Downloading" beside a spinner is indistinguishable from a hung application.
     */
    private static String progressText(int downloaded, int cached, int failed, int total,
                                       long bytes, long startNanos, long lastByteNanos) {
        int done = downloaded + cached + failed;
        if (done == 0 && bytes == 0)
            return CONNECTING;
        String counts = done + "/" + total;
        String failures = failed > 0 ? " \u00b7 " + failed + " failed" : "";
        if (bytes == 0) { // nothing has crossed the wire; this is the cache being read back
            if (failed > 0)
                return "Loading " + counts + failures;
            return "Restoring " + counts + " from cache";
        }
        String megabytes = String.format("%.0f MB", bytes / 1e6);
        if ((System.nanoTime() - lastByteNanos) / 1e9 > STALL_SECONDS)
            return "Waiting on host \u00b7 " + counts + failures + " \u00b7 " + megabytes;
        if (cached > 0)
            return "Downloading " + counts + failures + " \u00b7 " + megabytes + " \u00b7 " + cached + " cached";
        double seconds = (System.nanoTime() - startNanos) / 1e9;
        String rate = seconds >= 1 ? String.format(" \u00b7 %.1f MB/s", bytes / 1e6 / seconds) : "";
        return "Downloading " + counts + failures + " \u00b7 " + megabytes + rate;
    }

    /**
     * Record what the file holds, and ask which of its images the layer should show.
     *
     * <p>PUNCH's polarized products are cubes: PTM and CTM carry B, pB and pBp at 4096 x 4096, and
     * a layer is one of those rather than all three. Until this existed the file was refused
     * outright for having three axes.
     *
     * <p>Asked here, once, on the first frame: the rest of a movie's frames are built in parallel
     * and every one of them would otherwise put up its own dialog. It is asked only when the
     * layer is looking at something new -- an unchanged list of layer names means the same
     * product, so switching planes from the options panel re-reads the frames in silence rather
     * than asking again for the answer it was just given. Cancelling keeps the current plane.
     *
     * @return whether the answer moved the plane, so the caller knows to build the frame again
     */
    private boolean configurePlanes(View view) {
        List<String> labels = view instanceof URIView uriView ? uriView.planes() : List.of();
        boolean sameProduct = labels.equals(processingSettings.planes());
        EventQueue.invokeLater(() -> processingSettings.setPlanes(labels)); // Swing state, EDT
        if (sameProduct || labels.size() < 2)
            return false;

        int current = Math.clamp(processingSettings.fitsParameters().plane(), 0, labels.size() - 1);
        PlanePanel.PlaneOption[] options = new PlanePanel.PlaneOption[labels.size()];
        for (int i = 0; i < options.length; i++)
            options[i] = new PlanePanel.PlaneOption(i, labels.get(i));

        int[] chosen = {current};
        try {
            EventQueue.invokeAndWait(() -> {
                Object picked = JOptionPane.showInputDialog(MainFrame.get(),
                        "This file holds " + options.length + " images. Which one should the layer show?",
                        "Choose an image", JOptionPane.QUESTION_MESSAGE, null, options, options[current]);
                if (picked instanceof PlanePanel.PlaneOption option)
                    chosen[0] = option.index();
            });
        } catch (InterruptedException e) {
            // The layer was removed or superseded while the dialog was up (a session restore at
            // startup does this to a -load layer). The load is being abandoned, so there is
            // nothing left to ask about; whatever replaces it will ask for itself.
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            Log.errorStack("Could not ask which plane to show", e); // headless: keep the current plane
            return false;
        }
        if (chosen[0] == current)
            return false;

        processingSettings.setPlane(chosen[0]);
        return true;
    }

    private View createView(APIRequest req, URI uri) throws Exception {
        return createView(req, uri, bytes -> {});
    }

    private View createView(APIRequest req, URI uri, java.util.function.LongConsumer onBytes) throws Exception {
        DataUri dataUri = NetFileCache.get(uri, onBytes);
        return switch (dataUri.format()) {
            case JPIP, JP2, JPX -> new J2KView(executor, req, dataUri, processingSettings);
            case FITS, PNG, JPEG -> new URIView(executor, dataUri, processingSettings);
            case ZIP -> loadZip(dataUri.uri());
            default -> throw new Exception("Unknown image type");
        };
    }

    /**
     * A request longer than the server's 1000-frame cap, asked for in pieces and joined into one
     * movie in time order (APIRequest.chunks). The movie goes on the layer with the first piece
     * and grows as the rest arrive. It answers with the whole request, so the layer saves, syncs
     * and compares as before. A piece the server refuses is reported by requestMovie and skipped.
     *
     * <p>When the next piece is asked for is the Setting load.chunkMode (ChunkLoading): by default as
     * soon as the previous piece has opened, so the server builds the next movie while this one
     * downloads; later modes spare a server that builds each movie on demand. Downloading the layer as a file still asks for one movie and gets the server's
     * thinned 1000 frames.
     */
    @Nullable
    private View loadChunks(APIRequest req, List<APIRequest> parts, int gen, Consumer<View> preview) throws Exception {
        List<String> refusals = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        try {
            return loadChunks(req, parts, refusals, preview);
        } finally {
            // Also on a failure of a later piece: the earlier refusals are part of the story. A load
            // that was cancelled or replaced has nothing to say.
            String refused = gen == loadGeneration && !Thread.currentThread().isInterrupted() ? refusalSummary(refusals, parts.size()) : null;
            if (refused != null)
                Message.err("Error getting the data", refused);
        }
    }

    @Nullable
    private View loadChunks(APIRequest req, List<APIRequest> parts, List<String> refusals, Consumer<View> preview) throws Exception {
        ManyView movie = null;
        FrameBatch batch = null;
        ChunkLoading.Mode mode = ChunkLoading.current();
        java.util.List<java.util.concurrent.Future<Movie>> queries = new java.util.ArrayList<>();
        if (mode == ChunkLoading.Mode.ALL) { // every query in flight at once
            java.util.concurrent.ExecutorService pool = org.helioviewer.jhv.thread.AppThread.createIdleExecutor("Chunk-Query", Math.min(parts.size(), org.helioviewer.jhv.thread.FetchGate.width()));
            for (APIRequest part : parts)
                queries.add(pool.submit(() -> requestMovie(part, refusals::add)));
            pool.shutdown(); // the queries already submitted still run
        }
        View previous = null;
        for (int i = 0; i < parts.size(); i++) {
            if (Thread.currentThread().isInterrupted())
                throw new InterruptedException("load cancelled");
            if (previous != null)
                waitForPiece(mode, previous, i);
            statusSink.accept("Querying server, part " + (i + 1) + " of " + parts.size() + "…");
            APIRequest part = parts.get(i);
            Movie found;
            try {
                found = mode == ChunkLoading.Mode.ALL ? queries.get(i).get() : requestMovie(part, refusals::add);
            } catch (java.util.concurrent.ExecutionException e) {
                throw e.getCause() instanceof Exception cause ? cause : e;
            }
            if (found == null)
                continue;
            View v = createMovieView(part, found);
            previous = v;
            if (movie == null) {
                movie = new ManyView(List.of(v)) {
                    @Override
                    public APIRequest getAPIRequest() {
                        return req;
                    }
                };
                preview.accept(movie);
                batch = new FrameBatch(movie, onFrameAdded);
            } else if (batch != null)
                batch.add(v);
        }
        if (batch != null)
            batch.flush();
        return movie;
    }

    /** One report for the pieces of a chunked request the server refused, or null when none was. */
    @Nullable
    static String refusalSummary(List<String> refusals, int pieces) {
        List<String> all;
        synchronized (refusals) {
            all = List.copyOf(refusals);
        }
        if (all.isEmpty())
            return null;
        List<String> distinct = all.stream().distinct().toList();
        String text = String.join("\n", distinct.stream().limit(3).toList());
        if (distinct.size() > 3)
            text += "\n(and " + (distinct.size() - 3) + " other answers)";
        return all.size() == 1 && pieces == 1 ? text : "The server refused " + all.size() + " of " + pieces + " pieces of this request:\n" + text;
    }

    private static final long CHUNK_WAIT_LIMIT_MS = 5 * 60_000; // a stalled piece must not hold the rest of the layer for ever

    private void waitForPiece(ChunkLoading.Mode mode, View previous, int next) throws InterruptedException {
        int total = previous.getMaximumFrameNumber() + 1;
        long deadline = System.currentTimeMillis() + CHUNK_WAIT_LIMIT_MS;
        int complete = previous.getCompleteFrameCount();
        while (!ChunkLoading.reached(mode, complete, total) && System.currentTimeMillis() < deadline) {
            statusSink.accept("Part " + next + ": " + complete + " of " + total + " frames downloaded, the next part waits…");
            Thread.sleep(500);
            complete = previous.getCompleteFrameCount();
        }
    }

    /**
     * Frames that landed during a streamed load, handed to the EDT in batches.
     *
     * <p>Each frame used to make its own trip: the EDT copied and re-indexed the whole movie
     * (ManyView.addFrames), re-sampled its clip range, told every time-range listener, asked for a
     * full-quality render and refreshed every layer panel. That is O(N) per frame and O(N^2) over a
     * movie, all on the thread that paints, which is what made a long download stutter. Now one trip
     * takes whatever arrived in the last {@link #BATCH_MS}. One thread still writes the map; every
     * reader of it is lock-free, and the layer is told on the same hop, so the transport and the
     * timeline move together.
     */
    static final class FrameBatch {

        private static final int BATCH_MS = 150;

        private final ManyView movie;
        private final Runnable onAdded;
        private final java.util.concurrent.ConcurrentLinkedQueue<View> landed = new java.util.concurrent.ConcurrentLinkedQueue<>();
        private final java.util.concurrent.atomic.AtomicBoolean scheduled = new java.util.concurrent.atomic.AtomicBoolean();

        FrameBatch(ManyView _movie, Runnable _onAdded) {
            movie = _movie;
            onAdded = _onAdded;
        }

        /** From any loader thread. */
        void add(View v) {
            landed.add(v);
            if (scheduled.compareAndSet(false, true))
                EventQueue.invokeLater(() -> {
                    javax.swing.Timer timer = new javax.swing.Timer(batchDelay(), e -> drain());
                    timer.setRepeats(false);
                    timer.start();
                });
        }

        /**
         * Each hand-over copies and re-indexes the whole movie, so its cost grows with the movie.
         * A fixed 150 ms made the event thread spend more and more of its time on it until a very
         * long request never caught up. Waiting a twentieth of a millisecond per frame keeps that
         * share bounded: 1 s at 20,000 frames, 10 s at 200,000. ponytail: the 20 is a guess, not
         * a measurement; the cost per frame still wants measuring.
         */
        private int batchDelay() {
            return Math.max(BATCH_MS, (movie.getMaximumFrameNumber() + 1) / 20);
        }

        /** Hand over what is left, queued on the EDT ahead of anything posted after this call. */
        void flush() {
            EventQueue.invokeLater(this::drain);
        }

        private void drain() {
            scheduled.set(false);
            List<View> views = new java.util.ArrayList<>();
            for (View v = landed.poll(); v != null; v = landed.poll())
                views.add(v);
            if (views.isEmpty())
                return;
            movie.addFrames(views);
            onAdded.run();
        }
    }

    private View loadZip(URI uriZip) throws Exception {
        List<URI> uriList = FileUtils.unZip(uriZip);
        // No preview: a zip is already on disk, so there is no download to wait through, and this
        // runs inside a createView that is itself building someone else's view.
        return loadUri(uriList, view -> view.abolish());
    }

    /** Where a movie is: on the server, or, with a {@code head}, what was saved here when it was last opened. */
    private record Movie(URI uri, @Nullable JPIPMovieHead head) {}

    /**
     * Ask the server for a movie. One it cannot be asked for (no network, or it is down) opens from this
     * computer when any Studio here has opened the same request before.
     *
     * @param refusals when not null, a refusal by the server is recorded here instead of shown, so
     *                 a layer asked for in many pieces reports once (issue 298: one dialog per
     *                 piece, hundreds of them, each a modal that had to be closed by hand)
     */
    @Nullable
    private static Movie requestMovie(APIRequest req, @Nullable Consumer<String> refusals) throws Exception {
        String url = req.toJpipRequest();
        try {
            URI uri = parseAPIResponse(JSONUtils.get(new URI(url)), refusals);
            return uri == null ? null : new Movie(uri, null);
        } catch (IOException e) {
            Movie saved = savedMovie(req, e);
            if (saved != null)
                return saved;
            if (!(e instanceof SocketTimeoutException))
                throw new Exception("Invalid response for " + url, e);
            Log.error("Socket timeout while requesting JPIP URL", e);
            // Never folded into the refusals: a timeout is not the server's answer, and the dialog
            // wants the exception (MessageHandler drops an identical one still on screen).
            Message.err("Connection timed out", "The server did not respond while loading the layer. Try again in a moment.", e);
        } catch (Exception e) {
            throw new Exception("Invalid response for " + url, e);
        }
        return null;
    }

    @Nullable
    private static Movie savedMovie(APIRequest req, Exception why) {
        if (Thread.currentThread().isInterrupted())
            return null; // the load was cancelled, which also ends a connection
        JPIPMovieHead head = JPIPMovieHead.find(req);
        if (head == null)
            return null;
        Log.warn("The image server could not be reached; opening the layer from what is saved on this computer", why);
        return new Movie(head.uri(), head);
    }

    private View createMovieView(APIRequest req, Movie movie) throws Exception {
        if (movie.head() != null)
            return new J2KView(executor, req, NetFileCache.get(movie.uri()), processingSettings, movie.head());
        try {
            return createView(req, movie.uri());
        } catch (Exception e) {
            // The server answered but its image stream cannot be reached; anything else is about the movie itself.
            Movie saved = e.getCause() instanceof IOException ? savedMovie(req, e) : null;
            if (saved == null)
                throw e;
            return createMovieView(req, saved);
        }
    }

    @Nullable
    private static URI parseAPIResponse(JSONObject data, @Nullable Consumer<String> refusals) throws Exception {
        if (!data.isNull("frames")) {
            JSONArray arr = data.getJSONArray("frames");
            data.put("frames", arr.length()); // don't log timestamps, modifies input
        }
        Log.info(data.toString());

        String message = data.optString("message", null);
        if (message != null) {
            Message.warn("Server Message", message);
        }
        String error = data.optString("error", null);
        if (error != null) {
            Log.error(error);
            if (refusals != null)
                refusals.accept(error);
            else
                Message.err("Error getting the data", error);
            return null;
        }
        return new URI(data.getString("uri"));
    }
}
