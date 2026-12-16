package org.helioviewer.jhv.movie;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Commands;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.display.CMETracker;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.HdrTransfer;
import org.helioviewer.jhv.display.Pizza;
import org.helioviewer.jhv.display.ProjectionTransition;
import org.helioviewer.jhv.display.SurfaceTransition;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.gui.component.MoviePanel;
import org.helioviewer.jhv.image.nio.MappedImageFactory;
import org.helioviewer.jhv.image.nio.NativeImageFactory;
import org.helioviewer.jhv.opengl.GLGrab;
import org.helioviewer.jhv.thread.AppThread;
import org.helioviewer.jhv.thread.EDTTimer;
import org.helioviewer.jhv.time.JHVTime;

import org.json.JSONObject;

public final class ExportMovie {

    public interface StatusListener {
        void recordingStatusChanged();
    }

    @FunctionalInterface
    public interface TimelineFrameSource {
        @Nullable
        TimelineFrame getFrame();
    }

    public record TimelineFrame(BufferedImage image, int movieLinePosition) {}

    private static final int MACROBLOCK = 8;
    private static final int SETTLE_TIMEOUT_MS = 30_000;
    // At most this many layered EXR frames alive at once (one being written, one waiting). A
    // frame is hundreds of megabytes at 4K and the writer is slower than the renderer, so an
    // unbounded queue filled a 30 GB heap in a dozen frames. The GL thread waits instead.
    private static final int EXR_IN_FLIGHT = 2;
    private static final ExecutorService encodeExecutor = AppThread.createIdleExecutor("HFS-EncodeMovie", 1);
    private static final ArrayList<StatusListener> statusListeners = new ArrayList<>();
    // For the footer: frames handed to the encoder, frames it has finished, and whether the file is
    // still being written. Capture ends before encoding does, so "recording" alone went quiet for the
    // longest part of a long export (Gilly, 2026-10-20).
    private static final AtomicInteger framesQueued = new AtomicInteger();
    private static final AtomicInteger framesEncoded = new AtomicInteger();
    private static final AtomicBoolean writing = new AtomicBoolean();

    private static @Nullable RecordingSession recordingSession;
    private static @Nullable TimelineFrameSource timelineFrameSource;
    private static boolean mainCanvasVisible = true;

    public static void start(@Nullable Commands.OperationContext context, @Nullable Commands.RecordStartInput input) {
        start(context, input, null, null);
    }

    /**
     * Quick Share: one recording in {@code mode} with {@code once}'s encoding, applied to this recording
     * only. Nothing is written to the person's recording mode, size, format or preset, so there is nothing
     * to put back afterwards.
     */
    public static void startOnce(@Nullable Commands.OperationContext context, ExportPreset once, ViewState.RecordingMode mode) {
        start(context, null, once, mode);
    }

    /** A parameter study's movie: {@code once}'s encoding and exactly {@code data}'s size, with nothing written to the person's settings. */
    public static void startStudy(@Nullable Commands.OperationContext context, ExportPreset once, ViewState.RecordingData data) {
        startWith(context, null, once, data);
    }

    /**
     * One screenshot at exactly {@code exact} pixels, any aspect, or at the person's own size when null:
     * a parameter study's still. Nothing is written to their recording settings, the mode included.
     */
    public static void startShot(@Nullable Commands.OperationContext context, @Nullable ViewState.Size exact) {
        startShot(context, exact, false);
    }

    /**
     * As above; with {@code layeredExr} the still is one layered EXR frame (ExrCapture: the composite,
     * then every layer's data, display value and footprint) in place of the PNG, which is what
     * {@code -export exr} writes. The completion's output names the frame series, as a recording's does.
     */
    public static void startShot(@Nullable Commands.OperationContext context, @Nullable ViewState.Size exact, boolean layeredExr) {
        ViewState.RecordingData own = ViewState.recordingData();
        startWith(context, null, layeredExr ? EXR_STILL : null,
                new ViewState.RecordingData(ViewState.RecordingMode.SHOT, own.aspect(), own.longSide()), null, exact);
    }

    /**
     * One recording in {@code mode} at {@code longSide} pixels on its long side (the person's own
     * aspect and encoding), for a script or the local API: nothing is written to the person's
     * recording settings. A long side of 0 or less keeps their size too.
     */
    public static void startSized(@Nullable Commands.OperationContext context, ViewState.RecordingMode mode, int longSide) {
        startSized(context, mode, longSide, null);
    }

    /** As above; {@code bundleData} true or false decides "Bundle source data with export" for this one recording, null follows the setting. */
    public static void startSized(@Nullable Commands.OperationContext context, ViewState.RecordingMode mode, int longSide,
                                  @Nullable Boolean bundleData) {
        startSized(context, mode, longSide, bundleData, null);
    }

    /** As above; {@code aspect} shapes this one recording, null keeps the person's own. */
    public static void startSized(@Nullable Commands.OperationContext context, ViewState.RecordingMode mode, int longSide,
                                  @Nullable Boolean bundleData, @Nullable ViewState.RecordingAspect aspect) {
        ViewState.RecordingData own = ViewState.recordingData();
        startWith(context, null, null, new ViewState.RecordingData(mode, aspect != null ? aspect : own.aspect(),
                longSide > 0 ? longSide : own.longSide()), bundleData, null);
    }

    // startShot's layered EXR still, told apart by identity: a person's own settings can be EXR too, and their shot stays a PNG.
    private static final ExportPreset EXR_STILL = new ExportPreset("EXR still", "", ExportFormat.EXR, ExportFormat.Chroma.RGB,
            ExportFormat.Depth.SIXTEEN, true, false);

    /** Frames captured by the recording in progress, or by the last one once it ended. */
    public static int framesCaptured() {
        return framesQueued.get();
    }

    /**
     * A sun pizza spin (HS-25): one seamless turn of the wedges in {@code frames} frames, with the
     * data standing still. A Free recording at the person's own size and encoding, so a spin for a
     * 4K outreach video is as sharp as any other recording; {@link Pizza} turns the cut after each
     * captured frame and stops the recording on the last one.
     */
    public static void startSpin(@Nullable Commands.OperationContext context, int frames) {
        if (!Pizza.isOn() || isRecording())
            return;
        ViewState.RecordingData own = ViewState.recordingData();
        startWith(context, null, null, new ViewState.RecordingData(ViewState.RecordingMode.FREE, own.aspect(), own.longSide()));
        if (!isRecording())
            return;
        Pizza.beginSpinRecording(frames);
        DisplayController.display();
    }

    /** The encoding a recording uses: {@code once} when given, else the settings the person has chosen. Reads, never writes. */
    static Encoding encodingFor(@Nullable ExportPreset once) {
        return once == null
                ? new Encoding(MoviePanel.storedFormat(), MoviePanel.storedChroma(), MoviePanel.storedDepth(), MoviePanel.isAllIntra())
                : new Encoding(once.format(), once.chroma(), once.depth(), once.allIntra());
    }

    /** Quick Share's long side: HD is where every phone, chat preview and slide deck is happy, and the file stays sendable. */
    static final int SHARE_LONG_SIDE = 1920;

    /**
     * The person's recording data for one Quick Share: the mode swapped and the long side capped at
     * {@link #SHARE_LONG_SIDE}. The person's own size is read, never written.
     */
    static ViewState.RecordingData shareData(ViewState.RecordingData current, ViewState.RecordingMode mode) {
        return new ViewState.RecordingData(mode, current.aspect(), Math.min(current.longSide(), SHARE_LONG_SIDE));
    }

    record Encoding(ExportFormat format, ExportFormat.Chroma chroma, ExportFormat.Depth depth, boolean allIntra) {}

    private static void start(@Nullable Commands.OperationContext context, @Nullable Commands.RecordStartInput input,
                              @Nullable ExportPreset once, @Nullable ViewState.RecordingMode onceMode) {
        startWith(context, input, once, onceMode == null ? null : shareData(ViewState.recordingData(), onceMode));
    }

    private static void startWith(@Nullable Commands.OperationContext context, @Nullable Commands.RecordStartInput input,
                                  @Nullable ExportPreset once, @Nullable ViewState.RecordingData override) {
        startWith(context, input, once, override, null, null);
    }

    private static void startWith(@Nullable Commands.OperationContext context, @Nullable Commands.RecordStartInput input,
                                  @Nullable ExportPreset once, @Nullable ViewState.RecordingData override, @Nullable Boolean bundleData,
                                  @Nullable ViewState.Size exact) {
        if (isRecording()) {
            if (context != null)
                Commands.notifyRecordingFinished(context, false, "Recording already in progress.", null);
            return;
        }

        try {
            if (input != null)
                ViewState.applyRecordStartUpdate(input.mode(), input.size(), input.advanceMode(), input.speed(), input.speedUnit());

            ViewState.PlaybackData playbackData = ViewState.playbackData();
            int fps = playbackData.speedUnit().isRelative() ? playbackData.speed() : Player.FPS_ABSOLUTE;
            ViewState.RecordingData data = override == null ? ViewState.recordingData() : override;
            framesQueued.set(0);
            framesEncoded.set(0);
            stopAsked.set(false);
            recordingSession = new RecordingSession(context, data, fps, encodingFor(once), bundleData, exact, once == EXR_STILL);
            notifyStatusChanged();
            recordingSession.start();
        } catch (Exception e) {
            Log.error(e);
            HdrTransfer.capture = HdrTransfer.Curve.NONE;
            RecordingSession failedSession = recordingSession;
            recordingSession = null;
            if (failedSession != null)
                failedSession.disposeGrabber();
            notifyStatusChanged();
            lastOutcome.set("failed");
            String message = e.getMessage() == null || e.getMessage().isBlank() ? "Recording failed." : e.getMessage();
            Commands.notifyRecordingFinished(context, false, message, null);
        }
    }

    public static void shallStop() {
        if (recordingSession != null) {
            stopAsked.set(true);
            recordingSession.requestStop();
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean stopAsked = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicReference<String> lastOutcome = new java.util.concurrent.atomic.AtomicReference<>("success");

    /** How the last recording ended, for the Task Manager's Status column: success, stopped (by the user, frames kept) or failed. */
    public static String lastOutcome() {
        return lastOutcome.get();
    }

    public static boolean isRecording() {
        return recordingSession != null;
    }

    /** The height of the frames being recorded, 0 when none is: Auto block reduction judges a layer against the output's pixels, not the window's. */
    public static int outputHeight() {
        RecordingSession session = recordingSession;
        return session == null ? 0 : session.height;
    }

    /** What the footer says about the movie being made, from capture to the file closing; null when none is. */
    @Nullable
    public static String progress() {
        int queued = framesQueued.get(), encoded = framesEncoded.get();
        RecordingSession session = recordingSession;
        if (session != null) {
            int total = session.mode != ViewState.RecordingMode.LOOP ? 0
                    : session.swing ? 2 * Player.getMaximumFrameNumber() + 1 : Player.getMaximumFrameNumber() + 1;
            return "Recording movie: frame " + queued + (total > 0 ? " of " + total : "")
                    + (queued - encoded > 1 ? " (" + encoded + " encoded)" : "");
        }
        if (!writing.get())
            return null;
        return encoded < queued ? "Encoding movie: " + encoded + " of " + queued + " frames" : "Writing the movie file\u2026";
    }

    static boolean beginPlaybackFrame() {
        return recordingSession == null || recordingSession.beginPlaybackFrame();
    }

    /** True while a capture is pending: Player.syncTime drops a seek until it is taken. */
    public static boolean isCapturePending() {
        return recordingSession != null && recordingSession.canvasFramePending;
    }

    /** Why a pending capture cannot be taken at all (a visible layer never showed frame t), or null to take it as it is. */
    @Nullable
    static String giveUpMessage(JHVTime t) {
        ImageLayer wrong = ImageLayers.firstUnsettled(t, true);
        return wrong == null ? null
                : "Gave up waiting " + SETTLE_TIMEOUT_MS + " ms: layer " + wrong.getName() + " never showed the frame for " + t + ".";
    }

    static void playbackFrameReady(boolean last, boolean first) {
        if (recordingSession != null)
            recordingSession.playbackFrameReady(last, first);
    }

    public static void renderedFrame() {
        if (recordingSession != null)
            recordingSession.renderedFrame();
    }

    public static void setMainCanvasVisible(boolean visible) {
        if (mainCanvasVisible == visible)
            return;
        mainCanvasVisible = visible;
        if (recordingSession != null)
            recordingSession.canvasVisibilityChanged();
    }

    public static void setTimelineFrameSource(@Nullable TimelineFrameSource source) {
        timelineFrameSource = source;
    }

    public static void addStatusListener(StatusListener listener) {
        if (!statusListeners.contains(listener)) {
            statusListeners.add(listener);
            listener.recordingStatusChanged();
        }
    }

    public static void removeStatusListener(StatusListener listener) {
        statusListeners.remove(listener);
    }

    private static void notifyStatusChanged() {
        statusListeners.forEach(StatusListener::recordingStatusChanged);
    }

    private static @Nullable TimelineFrame getTimelineFrame() {
        return timelineFrameSource == null ? null : timelineFrameSource.getFrame();
    }

    public static void dispose() {
        if (recordingSession != null)
            recordingSession.disposeGrabber();
    }

    public static void shutdown() {
        recordingSession = null;
        for (Runnable runnable : encodeExecutor.shutdownNow()) {
            if (runnable instanceof FrameConsumer frameConsumer) {
                NativeImageFactory.free(frameConsumer.timelineImage);
                MappedImageFactory.free(frameConsumer.mainImage);
            }
        }
    }

    // The provenance for every file one recording writes, taken once at its start on the caller's
    // thread, which is the one the state serializer runs on. A recording must not fail for want of
    // it, so a scene that cannot be serialized records none and says so in the log.
    @Nullable
    private static JSONObject takeProvenance() {
        try {
            return Provenance.session();
        } catch (RuntimeException e) {
            Log.warn("Export provenance unavailable", e);
            return null;
        }
    }

    private static final class RecordingSession {
        private final @Nullable Commands.OperationContext operationContext;
        private final ViewState.RecordingMode mode;
        private final int width;
        private final int height;
        private final boolean deepOutput;
        private final boolean includeTimelines;
        private final ExportWriter writer;
        private final @Nullable JSONObject provenance;
        private final @Nullable String exrProvenance;
        private final JSONObject live; // ProcessingRecord.live() beside the provenance, same moment
        private boolean blockFactorsTaken; // live's block factors, replaced by the first captured frame's
        private final String recordId = java.util.UUID.randomUUID().toString(); // shared by the sidecar and every embedded copy
        private @Nullable String exrRecord; // the EXR frames' embedded copy, built once at the first frame
        private final @Nullable ExportBundle.Plan bundle; // "Bundle source data with export": the scene and the files to pack, or null
        private final RecordFrameMap frameMap = new RecordFrameMap(); // which source each output frame showed
        private @Nullable JSONObject endScene; // the scene as the recording ended, for "changed during export"
        private final Semaphore exrPermits = new Semaphore(EXR_IN_FLIGHT);

        private @Nullable GLGrab grabber;
        private int bytesPerPixel;
        private int exrFrameIndex;
        private boolean canvasFramePending;
        private boolean stopAfterFrame;
        private final boolean swing = ViewState.playbackData().advanceMode() != Player.AdvanceMode.Loop
                && ViewState.playbackData().advanceMode() != Player.AdvanceMode.Stop; // Swing or SwingDown: a loop goes up and back
        private boolean turned; // a swing has reached the last frame
        private boolean forceCapture; // the deadline passed or a stop was asked: take the next frame as it is
        // A capture waits for the scene to settle (see unsettled()); this bounds the wait.
        private final EDTTimer deadline = new EDTTimer(SETTLE_TIMEOUT_MS, this::deadlineExpired);

        RecordingSession(@Nullable Commands.OperationContext _operationContext,
                         ViewState.RecordingData recordingData, int fps, Encoding encoding, @Nullable Boolean bundleData,
                         @Nullable ViewState.Size exact, boolean exrStill) {
            operationContext = _operationContext;
            provenance = takeProvenance();
            bundle = ExportBundle.plan(recordingData.mode() == ViewState.RecordingMode.SHOT, bundleData);
            exrProvenance = provenance == null ? null : provenance.toString();
            live = ProcessingRecord.live();
            mode = recordingData.mode();
            if (mode == ViewState.RecordingMode.LOOP && !Player.hasActiveImage())
                throw new IllegalStateException("Loop recording requires an active image.");

            ViewState.Size size = exact != null ? exact : recordingData.size();
            width = mode == ViewState.RecordingMode.SHOT ?
                    size.width() : size.width() / MACROBLOCK * MACROBLOCK;

            // A snapshot is always a PNG whatever the movie format is set to, so it qualifies on its
            // own; otherwise the chosen depth says whether the grab has to be deep.
            ExportFormat format = encoding.format();
            ExportFormat.Depth depth = encoding.depth();
            ExportFormat.Chroma chroma = encoding.chroma();
            deepOutput = mode == ViewState.RecordingMode.SHOT || format.wantsHighBitDepth(depth);
            bytesPerPixel = deepOutput ? 6 : 3;

            // A shot is a PNG, except the one startShot asks to be a layered EXR (-export exr).
            boolean exr = format == ExportFormat.EXR && (mode != ViewState.RecordingMode.SHOT || exrStill);
            if (exr && !mainCanvasVisible)
                throw new IllegalStateException("The image canvas is not available.");
            // Read once, so a panel opened or closed mid-recording cannot change what goes into
            // frames already sized. The strip is a movie decoration and has no place in a data export.
            includeTimelines = !exr && MoviePanel.isTimelinesInRecording();

            TimelineFrame timelineFrame = timelineFrame();
            if (!mainCanvasVisible && timelineFrame == null)
                throw new IllegalStateException("The timeline is not available.");

            int timelineHeight = timelineFrame == null ? 0 :
                    scaledHeight(timelineFrame.image, width);
            int outputHeight = size.internal() ? size.height() :
                    mainCanvasVisible ? size.height() + timelineHeight : timelineHeight;
            if (mode != ViewState.RecordingMode.SHOT)
                outputHeight = outputHeight / MACROBLOCK * MACROBLOCK;
            height = outputHeight;

            if (mode == ViewState.RecordingMode.SHOT && exr) {
                writer = new ExportWriter(ExportFormat.EXR, chroma, depth, width, height, fps, true, provenance);
            } else if (mode == ViewState.RecordingMode.SHOT) {
                // A snapshot is a PNG regardless, so it takes PNG's own fixed depth and sampling.
                writer = new ExportWriter(ExportFormat.PNG, ExportFormat.Chroma.RGB, ExportFormat.Depth.SIXTEEN,
                        width, height, fps, false, provenance);
            } else {
                writer = new ExportWriter(format, chroma, depth, width, height, fps,
                        encoding.allIntra(), provenance);
            }
        }

        void start() {
            deadline.setRepeats(false);
            if (mode == ViewState.RecordingMode.SHOT) {
                stopAfterFrame = true;
                CMETracker.settle();
                if (mainCanvasVisible) {
                    canvasFramePending = true;
                    deadline.restart();
                    DisplayController.render(1);
                } else {
                    captureFrame();
                }
            } else {
                // What the frames are encoded into, for exactly as long as this recording lasts.
                HdrTransfer.capture = writer.format().hdrCurve();
                if (mode == ViewState.RecordingMode.LOOP) {
                    Commands.seekFrame(0);
                    Commands.play();
                }
            }
        }

        boolean beginPlaybackFrame() {
            if (canvasFramePending)
                return false;
            canvasFramePending = mainCanvasVisible;
            if (canvasFramePending && mode == ViewState.RecordingMode.LOOP)
                deadline.restart();
            return true;
        }

        void playbackFrameReady(boolean last, boolean first) {
            if (mode == ViewState.RecordingMode.LOOP)
                CMETracker.settle();
            // One loop ends at the last frame; with Play set to Swing it goes on back down and ends at the first.
            if (mode == ViewState.RecordingMode.LOOP && (swing ? (first && turned) || (last && first) : last))
                stopAfterFrame = true;
            if (swing && last)
                turned = true;
            if (!mainCanvasVisible)
                captureFrame();
        }

        void renderedFrame() {
            if (!mainCanvasVisible || (mode != ViewState.RecordingMode.FREE && !canvasFramePending))
                return;
            // Any render captures the pending frame: the tracker easing, the straggler watchdog, a
            // lower-level decode landing. So hold the capture, still pending, until the scene is
            // what the frame asks for; the render that finds it settled takes it.
            if (mode != ViewState.RecordingMode.FREE && !forceCapture && unsettled(true) != null)
                return;
            canvasFramePending = false;
            forceCapture = false;
            deadline.stop();
            captureFrame();
        }

        private void deadlineExpired() {
            if (!canvasFramePending || recordingSession != this)
                return;
            String giveUp = giveUpMessage(Player.getTime());
            if (giveUp == null) {
                forceCapture = true; // every layer shows the frame; only its finish is missing
                DisplayController.render(1);
            } else {
                fail(giveUp);
            }
        }

        /** What the capture is still waiting for, or null when the scene is settled. */
        @Nullable
        private String unsettled(boolean all) {
            ImageLayer layer = ImageLayers.firstUnsettled(Player.getTime(), false);
            if (layer != null)
                return "layer " + layer.getName();
            if (!all)
                return null;
            if (ProjectionTransition.isActive() || SurfaceTransition.isActive())
                return "the view transition";
            return CMETracker.isSettled() ? null : "the CME tracker";
        }

        /** Ends the session without a file: the capture could not be taken, and "in progress" must not stay. */
        private void fail(String message) {
            if (recordingSession != this)
                return;
            deadline.stop();
            recordingSession = null;
            HdrTransfer.capture = HdrTransfer.Curve.NONE;
            disposeGrabber();
            notifyStatusChanged();
            lastOutcome.set("failed");
            Commands.notifyRecordingFinished(operationContext, false, message, null);
        }

        void canvasVisibilityChanged() {
            if (!mainCanvasVisible && (canvasFramePending || stopAfterFrame)) {
                canvasFramePending = false;
                captureFrame();
            }
        }

        void requestStop() {
            stopAfterFrame = true;
            forceCapture = true; // a stop takes what is on screen
            if (mainCanvasVisible) {
                canvasFramePending = true;
                DisplayController.display();
            } else {
                captureFrame();
            }
        }

        // With the canvas hidden the timeline is the whole picture, so the checkbox does not apply.
        private @Nullable TimelineFrame timelineFrame() {
            return includeTimelines || !mainCanvasVisible ? getTimelineFrame() : null;
        }

        private void captureFrame() {
            if (recordingSession != this)
                return;
            if (!blockFactorsTaken) { // Auto picks the factor for the output's size, which the window's decode at export start did not know
                blockFactorsTaken = true;
                ProcessingRecord.takeBlockFactors(live);
            }

            BufferedImage mainImage = null;
            BufferedImage timelineImage = null;
            boolean submitted = false;
            try {
                if (writer.format() == ExportFormat.EXR) {
                    captureExr();
                } else {
                    TimelineFrame timelineFrame = timelineFrame();
                    int timelineHeight = timelineFrame == null ? 0 : timelineHeight(timelineFrame.image);
                    if (mainCanvasVisible) {
                        int mainHeight = height - timelineHeight;
                        ensureGrabber(mainHeight);
                        // Sized to the capture's stride: 6 bytes per pixel once the target is RGBA16F.
                        // createRGBImage allocates 3, so a 16-bit frame needs twice the width's worth of
                        // bytes, which is what asking for 2w gives without a new factory method.
                        bytesPerPixel = grabber.bytesPerPixel();
                        mainImage = MappedImageFactory.createRGBImage(bytesPerPixel == 6 ? 2 * grabber.w : grabber.w, grabber.h);
                        grabber.renderFrame(MappedImageFactory.getByteBuffer(mainImage));
                    } else if (timelineFrame == null) {
                        throw new IllegalStateException("The timeline is not available.");
                    }

                    int movieLinePosition = -1;
                    if (timelineFrame != null) {
                        timelineImage = NativeImageFactory.copyImage(timelineFrame.image);
                        movieLinePosition = timelineFrame.movieLinePosition;
                    }
                    framesQueued.incrementAndGet();
                    encodeExecutor.execute(new FrameConsumer(writer, mainImage, timelineImage, movieLinePosition, bytesPerPixel));
                    submitted = true;
                }
                if (mode != ViewState.RecordingMode.SHOT)
                    frameMap.add(Player.getTime().toString());
            } catch (Exception e) {
                Log.error(e);
                writer.recordFailure(e);
            } finally {
                if (!submitted) {
                    NativeImageFactory.free(timelineImage);
                    MappedImageFactory.free(mainImage);
                }
            }

            if (stopAfterFrame)
                finish();
        }

        // Rendered layer by layer on this (GL) thread; only the file write is deferred.
        private void captureExr() {
            if (!mainCanvasVisible)
                throw new IllegalStateException("The image canvas is not available.");
            ensureGrabber(height);
            exrPermits.acquireUninterruptibly();
            try {
                ExrWriter frame = ExrCapture.frame(grabber, writer.fps(), ++exrFrameIndex, exrProvenance);
                String embedded = exrRecord();
                if (embedded != null)
                    frame.attribute(ProcessingRecord.EMBED_KEY, embedded);
                framesQueued.incrementAndGet();
                encodeExecutor.execute(() -> {
                    try {
                        writer.encodeExr(frame);
                    } catch (Exception e) {
                        Log.error(e);
                        writer.recordFailure(e);
                    } finally {
                        framesEncoded.incrementAndGet();
                        exrPermits.release();
                    }
                });
            } catch (RuntimeException | Error e) {
                exrPermits.release(); // the task that would have released it never got queued
                throw e;
            }
        }

        private void ensureGrabber(int grabberHeight) {
            if (grabber != null && grabber.w == width && grabber.h == grabberHeight)
                return;
            if (grabber != null)
                grabber.dispose();
            grabber = new GLGrab(width, grabberHeight, deepOutput);
        }

        private int timelineHeight(BufferedImage image) {
            if (!mainCanvasVisible)
                return height;
            return Math.min(scaledHeight(image, width), height - 1);
        }

        private static int scaledHeight(BufferedImage image, int width) {
            return (int) (image.getHeight() / (double) image.getWidth() * width + .5);
        }

        private void finish() {
            if (recordingSession != this)
                return;
            deadline.stop();
            recordingSession = null;
            HdrTransfer.capture = HdrTransfer.Curve.NONE;
            disposeGrabber();
            writing.set(true);
            notifyStatusChanged();
            if (mode != ViewState.RecordingMode.SHOT)
                endScene = takeEndScene();
            encodeExecutor.execute(new CloseWriter(writer, operationContext, record()));
        }

        /**
         * The record copy every EXR frame carries. Frames are files written during the recording,
         * so it is built at the first frame, from the start of the export: no frame count, no end
         * scene, and a source frame still being hashed is counted, not waited for (this is the GL
         * thread). The sidecar, written at the end, is the complete record; both share record_id.
         */
        @Nullable
        private String exrRecord() {
            if (exrRecord != null || provenance == null)
                return exrRecord;
            try {
                ProcessingRecord.Output output = new ProcessingRecord.Output("exr_series", "image/x-exr", width, height, null,
                        writer.fps(), ExportFormat.EXR.toString(), 16, true);
                exrRecord = ProcessingRecord.exrText(ProcessingRecord.prepare(provenance, live, null, output, recordId, false));
            } catch (RuntimeException e) {
                Log.warn("Processing record not embedded in the EXR frames", e);
                exrRecord = "";
            }
            return exrRecord.isEmpty() ? null : exrRecord;
        }

        /** What the sidecar needs once the file is closed; null when there is no provenance to build it from. */
        @Nullable
        private RecordInput record() {
            if (provenance == null)
                return null;
            boolean shot = mode == ViewState.RecordingMode.SHOT;
            ExportFormat format = writer.format();
            String kind = shot ? "still" : format == ExportFormat.EXR ? "exr_series" : format.isSeries() ? "frame_series" : "movie";
            String media = format == ExportFormat.EXR ? "image/x-exr" : format == ExportFormat.TIFF && !shot ? "image/tiff"
                    : format.isSeries() || shot ? "image/png"
                    : format.extension.endsWith(".mkv") ? "video/x-matroska" : "video/mp4";
            int frames = format == ExportFormat.EXR ? exrFrameIndex : framesQueued.get();
            ProcessingRecord.Output output = new ProcessingRecord.Output(kind, media, width, height, shot ? 1 : frames,
                    shot ? null : writer.fps(), shot && format != ExportFormat.EXR ? "png" : format.toString(), shot ? 16 : format == ExportFormat.EXR ? 16 : bytesPerPixel == 6 ? 16 : 8,
                    true);
            return new RecordInput(provenance, live, endScene, output, recordId, shot ? null : frameMap.toJson(), bundle);
        }

        void disposeGrabber() {
            if (grabber != null) {
                grabber.dispose();
                grabber = null;
            }
        }
    }

    private record FrameConsumer(ExportWriter writer, @Nullable BufferedImage mainImage,
                                 @Nullable BufferedImage timelineImage,
                                 int movieLinePosition, int bytesPerPixel) implements Runnable {
        @Override
        public void run() {
            try {
                writer.encode(mainImage, timelineImage, movieLinePosition, bytesPerPixel);
            } catch (Exception e) {
                Log.error(e);
                writer.recordFailure(e);
            } finally {
                framesEncoded.incrementAndGet();
                NativeImageFactory.free(timelineImage);
                MappedImageFactory.free(mainImage);
            }
        }
    }

    /** The scene when a movie ends, for the record's "changed during export". Never fails the recording. */
    @Nullable
    private static JSONObject takeEndScene() {
        try {
            return org.helioviewer.jhv.app.state.State.snapshot();
        } catch (RuntimeException e) {
            Log.warn("Export end scene unavailable", e);
            return null;
        }
    }

    /** Everything ProcessingRecord.write needs besides the written file. */
    record RecordInput(JSONObject session, JSONObject live, @Nullable JSONObject endScene, ProcessingRecord.Output output,
                       String recordId, @Nullable JSONObject frameMap, @Nullable ExportBundle.Plan bundle) {

        /** The record before the file is written, so the file can carry a copy; null when it cannot be built (logged). */
        @Nullable
        JSONObject prepare() {
            try {
                return ProcessingRecord.prepare(session, live, endScene, output, recordId, true, frameMap);
            } catch (RuntimeException e) {
                Log.warn("Processing record not built before the export closed", e);
                return null;
            }
        }
    }

    /**
     * The sidecar for what close() returned: a file, frame N of a series (a still), or a series'
     * directory. Off the event thread, on the encoder, after the file is complete.
     */
    static void writeRecord(@Nullable String output, @Nullable RecordInput in) {
        writeRecord(output, in, null, null);
    }

    /**
     * As above; {@code prepared}, when given, is the record the file already carries a copy of,
     * completed and written as the sidecar; {@code preview}, when given, goes into the sidecar only.
     */
    static void writeRecord(@Nullable String output, @Nullable RecordInput in, @Nullable JSONObject prepared, @Nullable JSONObject preview) {
        writeRecord(output, in, prepared, preview, null);
    }

    /** The export file or, for a frame series, its directory: what the record and the data archive are named after. */
    static java.nio.file.Path exportPath(String output, RecordInput in) {
        java.nio.file.Path path = java.nio.file.Path.of(output.contains("%04d") ? String.format(output, 1) : output);
        if (output.contains("%04d") && !"still".equals(in.output().kind()))
            path = path.getParent(); // a series is its directory
        return path;
    }

    /** As above, with the pixel digests the writer took of the frames it handed to the encoder (null: none). */
    static void writeRecord(@Nullable String output, @Nullable RecordInput in, @Nullable JSONObject prepared, @Nullable JSONObject preview,
                            @Nullable ProcessingRecord.Pixels pixels) {
        writeRecord(output, in, prepared, preview, pixels, null);
    }

    /** As above; {@code companions} (the data archive written beside the export) goes into the sidecar. */
    static void writeRecord(@Nullable String output, @Nullable RecordInput in, @Nullable JSONObject prepared, @Nullable JSONObject preview,
                            @Nullable ProcessingRecord.Pixels pixels, @Nullable JSONObject companions) {
        if (output == null || in == null)
            return;
        java.nio.file.Path path = exportPath(output, in);
        JSONObject full = prepared != null || companions == null ? prepared : in.prepare();
        if (full != null) {
            if (companions != null)
                full = ProcessingRecord.withCompanions(full, companions);
            ProcessingRecord.writePrepared(path, full, preview, pixels);
        } else
            ProcessingRecord.write(path, in.session(), in.live(), in.endScene(), in.output(), preview, in.frameMap(), pixels, in.recordId());
    }

    private record CloseWriter(ExportWriter writer,
                               @Nullable Commands.OperationContext operationContext,
                               @Nullable RecordInput record) implements Runnable {
        @Override
        public void run() {
            try {
                // EXR frames took their copy when captured; the sidecar is still built here, at the end.
                JSONObject prepared = record == null ? null : record.prepare();
                String output = writer.close(writer.format() == ExportFormat.EXR ? null : prepared);
                JSONObject companions = null;
                String note = null;
                if (output != null && record != null && record.bundle() != null) { // the archive first: the record names it and its hash
                    ExportBundle.Result bundled = ExportBundle.write(record.bundle(), exportPath(output, record));
                    companions = bundled.companions();
                    note = bundled.note();
                }
                writeRecord(output, record, prepared, writer.preview(), writer.pixels(), companions); // before the report, so a caller that copies the file finds its record
                lastOutcome.set(stopAsked.get() ? "stopped" : "success");
                Commands.notifyRecordingFinished(operationContext, true, note == null ? "Recording finished." : "Recording finished. " + note, output);
            } catch (Exception e) {
                Log.error(e);
                lastOutcome.set("failed");
                String message = e.getMessage() == null || e.getMessage().isBlank() ?
                        "Recording failed." : e.getMessage();
                Commands.notifyRecordingFinished(operationContext, false, message, null);
            } finally {
                writing.set(false);
            }
            System.gc();
        }
    }

    private ExportMovie() {}
}
