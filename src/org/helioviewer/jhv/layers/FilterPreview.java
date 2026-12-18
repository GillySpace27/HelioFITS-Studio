package org.helioviewer.jhv.layers;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.annotation.Nullable;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.image.FilterChain;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.image.ImageProcessingSettings.FITSParameters;
import org.helioviewer.jhv.image.ImageProcessingSettings.PreviewSnapshot;
import org.helioviewer.jhv.view.View;

/**
 * Live single-frame preview and confirm/revert workflow for per-frame filter and FITS stretch
 * changes on multi-frame layers.
 *
 * <p>While previewing, {@link ImageProcessingSettings#isPreviewMode()} stays true so existing
 * buffered frames in {@link org.helioviewer.jhv.image.ImageBufferCache} are never evicted,
 * {@link FrameBufferer} pauses for the previewed layer, and only the current frame re-renders.
 * On release, a confirmation dialog positioned beside the controls lets the user either apply
 * the change to all frames or revert immediately with every previously buffered frame still warm
 * in RAM.
 */
public final class FilterPreview {

    // Brief settle window before showing the confirm dialog so the GPU preview paints on screen first.
    private static final int DIALOG_DELAY_MS = 120;

    private record Entry(PreviewSnapshot snapshot, int totalFrames, int bufferedFrames) {}

    private static final FilterPreview INSTANCE = new FilterPreview();

    private final Map<ImageLayer, Entry> active = new LinkedHashMap<>();
    @Nullable
    private Timer pendingPrompt;
    private boolean dialogOpen;

    private FilterPreview() {}

    /** True when at least one target layer has multiple frames and a GUI confirm dialog can be shown. */
    public static boolean shouldPreview(List<ImageLayer> layers) {
        if (GraphicsEnvironment.isHeadless())
            return false;
        return hasMultiFrame(layers);
    }

    /** True when any layer in {@code layers} has more than one frame. */
    public static boolean hasMultiFrame(List<ImageLayer> layers) {
        for (ImageLayer layer : layers) {
            if (layer != null && layer.getView() != null && layer.getView().isMultiFrame())
                return true;
        }
        return false;
    }

    /** Collect the target layers affected by a control on {@code layer} (matching Layers.applyToSelectedLayers). */
    public static List<ImageLayer> targetLayers(ImageLayer layer) {
        List<ImageLayer> targets = new ArrayList<>();
        Layers.applyToSelectedLayers(layer, targets::add);
        if (targets.isEmpty() && layer != null)
            targets.add(layer);
        return targets;
    }

    /** True while a live single-frame preview is active for {@code layer}. */
    public static boolean isPreviewing(ImageLayer layer) {
        return INSTANCE.active.containsKey(layer);
    }

    /** True while a confirm/revert dialog is currently open. */
    public static boolean isDialogOpen() {
        return INSTANCE.dialogOpen;
    }

    /**
     * Begin (or continue) a single-frame preview session on {@code layers}, capturing their
     * committed settings and buffered frame counts before any preview mutation occurs.
     */
    public static void begin(List<ImageLayer> layers) {
        INSTANCE.beginSession(layers);
    }

    /** Apply a live slider/preview mutation to {@code layers} without clearing the frame cache. */
    public static void liveUpdate(List<ImageLayer> layers, Consumer<ImageLayer> mutator) {
        if (INSTANCE.dialogOpen)
            return;
        INSTANCE.beginSession(layers);
        for (ImageLayer il : layers)
            mutator.accept(il);
    }

    /**
     * Finish a live slider drag (or single click on a slider): applies the final value, and if
     * settings changed from the snapshot, prompts to apply to the whole video or revert.
     */
    public static void finishSlider(Component anchor, List<ImageLayer> layers, String summary, Consumer<ImageLayer> mutator) {
        if (INSTANCE.dialogOpen)
            return;
        if (!shouldPreview(layers)) {
            for (ImageLayer il : layers) {
                mutator.accept(il);
                Layers.fireLayerUpdated(il);
            }
            DisplayController.render(1);
            return;
        }
        INSTANCE.beginSession(layers);
        for (ImageLayer il : layers)
            mutator.accept(il);
        INSTANCE.schedulePrompt(anchor, summary);
    }

    /**
     * Preview a discrete filter or FITS change (dropdown, add/swap/remove stage, scaling/clipping
     * mode, clip bounds) on the current frame and prompt to apply to all frames or revert.
     */
    public static void previewDiscrete(Component anchor, List<ImageLayer> layers, String summary, Consumer<ImageLayer> mutator) {
        if (INSTANCE.dialogOpen)
            return;
        if (!shouldPreview(layers)) {
            for (ImageLayer il : layers) {
                mutator.accept(il);
                Layers.fireLayerUpdated(il);
            }
            DisplayController.render(1);
            return;
        }
        INSTANCE.beginSession(layers);
        for (ImageLayer il : layers) {
            mutator.accept(il);
            Layers.fireLayerUpdated(il);
        }
        INSTANCE.schedulePrompt(anchor, summary);
    }

    /** Commit or revert an active preview programmatically (also used by checks). */
    public static void finish(boolean apply) {
        INSTANCE.finishSession(apply);
    }

    /** Committed filter to save if a session save occurs mid-preview (chaining with RhefPeek). */
    public static ImageFilter.Type persistedFilter(ImageLayer layer) {
        Entry e = INSTANCE.active.get(layer);
        return e != null ? e.snapshot.filter() : RhefPeek.persisted(layer);
    }

    /** Committed filter chain to save if a session save occurs mid-preview. */
    public static FilterChain persistedChain(ImageLayer layer) {
        Entry e = INSTANCE.active.get(layer);
        return e != null ? e.snapshot.chain() : RhefPeek.persistedChain(layer);
    }

    /** Committed FITS parameters to save if a session save occurs mid-preview, or null when not previewing. */
    @Nullable
    public static FITSParameters persistedFits(ImageLayer layer) {
        Entry e = INSTANCE.active.get(layer);
        return e != null ? e.snapshot.fits() : null;
    }

    private void beginSession(List<ImageLayer> layers) {
        cancelPendingPrompt();
        for (ImageLayer layer : layers) {
            if (layer == null || active.containsKey(layer))
                continue;
            ImageProcessingSettings ps = layer.getProcessingSettings();
            PreviewSnapshot snap = ps.snapshot();
            int total = 1;
            int buffered = 0;
            View v = layer.getView();
            if (v != null && v.getMaximumFrameNumber() >= 0) {
                total = v.getMaximumFrameNumber() + 1;
                for (int f = 0; f < total; f++) {
                    if (layer.isFrameBuffered(f))
                        buffered++;
                }
            }
            active.put(layer, new Entry(snap, total, buffered));
            ps.setPreviewMode(true);
        }
    }

    private boolean hasChanges() {
        for (Map.Entry<ImageLayer, Entry> kv : active.entrySet()) {
            if (!kv.getKey().getProcessingSettings().snapshot().equals(kv.getValue().snapshot))
                return true;
        }
        return false;
    }

    private void schedulePrompt(Component anchor, String summary) {
        if (active.isEmpty())
            return;
        if (!hasChanges()) {
            finishSession(false);
            return;
        }
        cancelPendingPrompt();
        Timer timer = new Timer(DIALOG_DELAY_MS, e -> showDialog(anchor, summary));
        timer.setRepeats(false);
        pendingPrompt = timer;
        timer.start();
    }

    private void cancelPendingPrompt() {
        if (pendingPrompt != null) {
            pendingPrompt.stop();
            pendingPrompt = null;
        }
    }

    private void showDialog(Component anchor, String summary) {
        pendingPrompt = null;
        if (active.isEmpty() || dialogOpen)
            return;
        if (!hasChanges()) {
            finishSession(false);
            return;
        }

        int totalFrames = 0;
        int bufferedFrames = 0;
        for (Entry e : active.values()) {
            totalFrames += e.totalFrames;
            bufferedFrames += e.bufferedFrames;
        }
        int layerCount = active.size();
        String frameText = layerCount > 1
                ? totalFrames + " frames across " + layerCount + " layers"
                : totalFrames + " frames";
        String detail = bufferedFrames > 0
                ? "Previewing current frame only. Reverting keeps all " + bufferedFrames + " buffered frames in RAM."
                : "Previewing current frame only. Apply to re-render the video, or revert to undo.";

        Window owner = anchor != null ? SwingUtilities.getWindowAncestor(anchor) : null;
        JDialog dialog = new JDialog(owner, "Apply Change to Video?", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        dialog.setResizable(false);

        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        JLabel headline = new JLabel("<html><b>Apply " + escapeHtml(summary) + " to all " + frameText + "?</b><br><br>"
                + escapeHtml(detail) + "</html>");
        body.add(headline, BorderLayout.CENTER);

        final boolean[] confirmed = {false};
        JButton revertBtn = new JButton("Revert");
        JButton applyBtn = new JButton("Apply to All Frames");
        revertBtn.addActionListener(e -> { // api: none: interactive preview confirmation dialog; API filterSet commits directly
            confirmed[0] = false;
            dialog.dispose();
        });
        applyBtn.addActionListener(e -> { // api: none: interactive preview confirmation dialog; API filterSet commits directly
            confirmed[0] = true;
            dialog.dispose();
        });

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        buttons.add(revertBtn);
        buttons.add(applyBtn);
        body.add(buttons, BorderLayout.PAGE_END);

        dialog.setContentPane(body);
        dialog.getRootPane().setDefaultButton(applyBtn);
        dialog.getRootPane().registerKeyboardAction(
                new AbstractAction() {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        confirmed[0] = false;
                        dialog.dispose();
                    }
                },
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                confirmed[0] = false;
                dialog.dispose();
            }
        });

        dialog.pack();
        positionBesideAnchor(dialog, anchor, owner);

        dialogOpen = true;
        try {
            dialog.setVisible(true);
        } finally {
            dialogOpen = false;
        }
        finishSession(confirmed[0]);
    }

    private void finishSession(boolean apply) {
        cancelPendingPrompt();
        if (active.isEmpty())
            return;
        Map<ImageLayer, Entry> snapshotCopy = new LinkedHashMap<>(active);
        active.clear();
        for (Map.Entry<ImageLayer, Entry> kv : snapshotCopy.entrySet()) {
            ImageLayer layer = kv.getKey();
            if (!apply) {
                // Restore while previewMode is still true so ImageLayer.refreshImage() never clears the cache.
                layer.getProcessingSettings().restore(kv.getValue().snapshot);
            }
            layer.finishPreview(apply);
            Layers.fireLayerUpdated(layer);
        }
    }

    // Place the dialog right beside the control panel so the central solar canvas stays unobstructed.
    private static void positionBesideAnchor(JDialog dialog, @Nullable Component anchor, @Nullable Window owner) {
        if (anchor != null && anchor.isShowing()) {
            Point p = anchor.getLocationOnScreen();
            int x = p.x + anchor.getWidth() + 12;
            int y = p.y - 12;
            GraphicsConfiguration gc = anchor.getGraphicsConfiguration();
            if (gc != null) {
                Rectangle bounds = gc.getBounds();
                Insets ins = Toolkit.getDefaultToolkit().getScreenInsets(gc);
                int minX = bounds.x + ins.left + 8;
                int maxX = bounds.x + bounds.width - ins.right - dialog.getWidth() - 8;
                int minY = bounds.y + ins.top + 8;
                int maxY = bounds.y + bounds.height - ins.bottom - dialog.getHeight() - 8;
                if (x > maxX)
                    x = p.x - dialog.getWidth() - 12;
                x = Math.clamp(x, minX, Math.max(minX, maxX));
                y = Math.clamp(y, minY, Math.max(minY, maxY));
            }
            dialog.setLocation(x, y);
        } else {
            dialog.setLocationRelativeTo(owner);
        }
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
