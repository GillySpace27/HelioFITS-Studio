package org.helioviewer.jhv.layers;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.annotation.Nullable;
import javax.swing.Timer;

import org.helioviewer.jhv.app.MemoryBudget;
import org.helioviewer.jhv.gui.component.MoviePanel;
import org.helioviewer.jhv.image.ImageBufferCache;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.timelines.draw.DrawController;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.view.ClipSet;
import org.helioviewer.jhv.view.ManyView;
import org.helioviewer.jhv.view.View;

/**
 * Proactive background frame warmer that decodes already-downloaded frames into
 * {@link ImageBufferCache} so playback and scrubbing run out of RAM instead of stalling on disk
 * decode and per-frame filtering.
 *
 * <p>Frames are ordered in round-robin across enabled image layers starting from the current
 * playhead in the playback direction across the active playback trim range, then outside it. Work
 * stops cleanly once the decoded-frame cache reaches 85% of {@link MemoryBudget#decodedBytes()} so
 * it never evicts frames it just warmed, and never triggers network downloads.
 */
public final class FrameBufferer {

    /** Aggregate buffering tier across all enabled image layers at one timeline moment. */
    public enum BufferState {
        EMPTY,
        PARTIAL_DISK,
        ON_DISK,
        PARTIAL_RAM,
        FULL_SCENE_RAM
    }

    /** Compute aggregate scene readiness from per-layer counts at a timestamp. */
    public static BufferState aggregateState(int totalLayers, int onDiskCount, int inRamCount) {
        if (totalLayers <= 0)
            return BufferState.EMPTY;
        if (inRamCount >= totalLayers)
            return BufferState.FULL_SCENE_RAM;
        if (inRamCount > 0)
            return BufferState.PARTIAL_RAM;
        if (onDiskCount >= totalLayers)
            return BufferState.ON_DISK;
        if (onDiskCount > 0)
            return BufferState.PARTIAL_DISK;
        return BufferState.EMPTY;
    }

    private static final double BUDGET_FILL_RATIO = 0.85;
    private static final int UI_REFRESH_MS = 250;
    private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("jhv.backgroundBuffer", "true"));
    private static final FrameBufferer INSTANCE = new FrameBufferer();

    private record LayerPlan(
            ImageLayer layer,
            View view,
            double pixFactor,
            float factor,
            @Nullable ClipSet.Range clipRange,
            int[] order) {}

    private record WorkItem(LayerPlan plan, int frame) {}

    private final int workerCount;
    private final ExecutorService pool;
    private final AtomicLong generation = new AtomicLong();
    private final AtomicInteger activeWorkers = new AtomicInteger();
    private final AtomicBoolean scheduleQueued = new AtomicBoolean();
    private final AtomicBoolean uiDirty = new AtomicBoolean();
    private final ConcurrentLinkedQueue<WorkItem> queue = new ConcurrentLinkedQueue<>();
    @Nullable
    private final Timer uiRefreshTimer;

    private FrameBufferer() {
        // When Metal GPU compute handles heavy filters (MGN/RHEF), 2 workers let CPU FITS Rice
        // decompression of frame N+1 overlap with GPU filtering of frame N (4K PUNCH CAM MGN+RHEF
        // jumps from 18.4 fps with 1 worker to 35.3 fps with 2 workers while leaving plenty of CPU
        // headroom). On CPU-only hosts, 1 worker avoids L3 cache and GC thrashing (9.1 vs 4.8 fps).
        workerCount = ImageFilter.usesGpuCompute() ? 2 : 1;
        AtomicInteger seq = new AtomicInteger();
        pool = Executors.newFixedThreadPool(workerCount, r -> {
            Thread t = new Thread(r, "HFS-FrameBuffer-" + seq.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        if (!GraphicsEnvironment.isHeadless()) {
            Timer timer = new Timer(UI_REFRESH_MS, e -> flushUi());
            timer.setRepeats(true);
            uiRefreshTimer = timer;
        } else {
            uiRefreshTimer = null;
        }
    }

    /** Request a coalesced rescan and background warm of all enabled image layers. */
    public static void request() {
        if (!ENABLED)
            return;
        if (!INSTANCE.scheduleQueued.compareAndSet(false, true))
            return;
        if (EventQueue.isDispatchThread()) {
            EventQueue.invokeLater(INSTANCE::rebuildAndStart);
        } else {
            EventQueue.invokeLater(INSTANCE::rebuildAndStart);
        }
    }

    /** Cancel any in-flight warming without scheduling a new pass (e.g. after explicit cache clear). */
    public static void cancel() {
        INSTANCE.generation.incrementAndGet();
        INSTANCE.queue.clear();
        notifyFrameBuffered();
    }

    /** Notify timeline and playhead indicators that frame memory residency changed. */
    public static void notifyFrameBuffered() {
        INSTANCE.uiDirty.set(true);
        INSTANCE.ensureUiTimerRunning();
    }

    /** True while background workers are actively warming frames into memory. */
    public static boolean isBuffering() {
        return INSTANCE.activeWorkers.get() > 0;
    }

    private void ensureUiTimerRunning() {
        Timer t = uiRefreshTimer;
        if (t == null)
            return;
        if (EventQueue.isDispatchThread()) {
            if (!t.isRunning())
                t.start();
        } else {
            EventQueue.invokeLater(() -> {
                if (!t.isRunning() && (activeWorkers.get() > 0 || uiDirty.get()))
                    t.start();
            });
        }
    }

    private void flushUi() {
        boolean dirty = uiDirty.getAndSet(false);
        if (dirty) {
            if (MoviePanel.getTimeSlider() != null)
                MoviePanel.getTimeSlider().repaint();
            DrawController.drawRequest();
        }
        if (activeWorkers.get() == 0 && !uiDirty.get() && uiRefreshTimer != null)
            uiRefreshTimer.stop();
    }

    private void rebuildAndStart() {
        scheduleQueued.set(false);
        long gen = generation.incrementAndGet();
        queue.clear();

        if (!withinBudget())
            return;

        List<ImageLayer> layers = Layers.getImageLayers();
        if (layers.isEmpty())
            return;

        long trimStart = Player.getPlaybackFirstTime();
        long trimEnd = Player.getPlaybackLastTime();
        List<LayerPlan> plans = new ArrayList<>(layers.size());
        int maxLen = 0;

        for (ImageLayer layer : layers) {
            if (!layer.isEnabled() || layer.isHeld() || !layer.hasPixels()
                    || layer.getProcessingSettings().isPreviewMode())
                continue;
            View view = layer.getView();
            int maxFrame = view.getMaximumFrameNumber();
            if (maxFrame < 0)
                continue;
            double pixFactor = layer.effectivePixFactor();
            float factor = layer.effectiveDecodeFactor();
            ClipSet.Range clipRange = layer.currentClipRange();
            int[] order = buildFrameOrder(view, maxFrame, trimStart, trimEnd);
            if (order.length == 0)
                continue;
            plans.add(new LayerPlan(layer, view, pixFactor, factor, clipRange, order));
            if (order.length > maxLen)
                maxLen = order.length;
        }

        if (plans.isEmpty())
            return;

        // Round-robin across layers so multi-layer scenes become fully ready to scrub smoothly
        // from the playhead forward rather than filling one layer completely before starting another.
        for (int i = 0; i < maxLen; i++) {
            for (LayerPlan plan : plans) {
                if (i < plan.order.length)
                    queue.add(new WorkItem(plan, plan.order[i]));
            }
        }

        if (queue.isEmpty())
            return;

        ensureUiTimerRunning();
        long clearGen = ImageBufferCache.clearGeneration();
        for (int w = 0; w < workerCount; w++) {
            activeWorkers.incrementAndGet();
            pool.execute(() -> workerLoop(gen, clearGen));
        }
    }

    private void workerLoop(long gen, long clearGen) {
        try {
            while (gen == generation.get() && clearGen == ImageBufferCache.clearGeneration()
                    && !Thread.currentThread().isInterrupted()) {
                if (!withinBudget())
                    return;
                WorkItem item = queue.poll();
                if (item == null)
                    return;
                LayerPlan plan = item.plan;
                if (!plan.layer.isEnabled() || plan.layer.getView() != plan.view
                        || plan.layer.getProcessingSettings().isPreviewMode())
                    continue;
                int frame = item.frame;
                var done = plan.view.getFrameCompletion(frame);
                if (done == null || !done.get())
                    continue;
                if (plan.view.isFrameBuffered(frame, plan.pixFactor, plan.factor, plan.clipRange))
                    continue;
                if (plan.view.prefetchFrame(frame, plan.pixFactor, plan.factor, plan.clipRange)) {
                    notifyFrameBuffered();
                }
            }
        } finally {
            activeWorkers.decrementAndGet();
        }
    }

    private static boolean withinBudget() {
        long cap = (long) (MemoryBudget.decodedBytes() * BUDGET_FILL_RATIO);
        return cap > 0 && ImageBufferCache.heldBytes() < cap;
    }

    /**
     * Orders frame indices for {@code view}: first the active playback range starting at the
     * current playhead and stepping in the playback direction (wrapping around the trim window),
     * followed by any frames outside the trim window.
     */
    static int[] buildFrameOrder(View view, int maxFrame, long trimStart, long trimEnd) {
        int count = maxFrame + 1;
        if (count <= 0)
            return new int[0];
        int current = Math.clamp(view.getCurrentFrameNumber(), 0, maxFrame);
        int step = view instanceof ManyView mv ? mv.playbackStep() : 1;
        if (step != 1 && step != -1)
            step = 1;

        int first = 0;
        int last = maxFrame;
        if (trimEnd > trimStart) {
            int f = Math.clamp(view.nearestFrame(new JHVTime(trimStart)), 0, maxFrame);
            int l = Math.clamp(view.nearestFrame(new JHVTime(trimEnd)), 0, maxFrame);
            if (f <= l) {
                first = f;
                last = l;
            }
        }

        int[] order = new int[count];
        int pos = 0;
        int rangeLen = last - first + 1;
        int startInRange = Math.clamp(current, first, last) - first;
        for (int i = 0; i < rangeLen; i++) {
            order[pos++] = first + Math.floorMod(startInRange + step * i, rangeLen);
        }
        // Frames outside the playback trim window, closest first.
        for (int i = last + 1; i <= maxFrame; i++)
            order[pos++] = i;
        for (int i = first - 1; i >= 0; i--)
            order[pos++] = i;
        return order;
    }

}
