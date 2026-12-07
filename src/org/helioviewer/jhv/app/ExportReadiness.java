package org.helioviewer.jhv.app;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import org.helioviewer.jhv.display.CMETracker;
import org.helioviewer.jhv.display.ProjectionTransition;
import org.helioviewer.jhv.display.SurfaceTransition;
import org.helioviewer.jhv.event.SWEKDownloader;
import org.helioviewer.jhv.gui.component.MoviePanel;
import org.helioviewer.jhv.io.CommandLine;
import org.helioviewer.jhv.layers.FOVLayer;
import org.helioviewer.jhv.layers.GridLayer;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.layers.MiniviewLayer;
import org.helioviewer.jhv.layers.TimestampLayer;
import org.helioviewer.jhv.layers.ViewpointLayer;
import org.helioviewer.jhv.layers.grid.DataBuoys;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.plugins.swek.SWEKLayer;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.timelines.TimelineLayers;

/**
 * When a batch export may take its picture. As soon as the scene is known to be complete on two polls
 * running, and in any case after the fixed settle, which is what every scene that cannot be judged
 * gets (a server stream, an archive query, events, any layer not named below). Setting the system
 * property gives the fixed wait alone, of that many milliseconds. Event thread only.
 */
public final class ExportReadiness {

    public static final long DEFAULT_SETTLE_MS = 3000;

    private final boolean fixedOnly;
    private final long settle;
    private final long start;
    @Nullable
    private List<Object> last;

    public ExportReadiness(String property, long defaultMs, long _start) {
        Long asked = Long.getLong(property);
        // A study queued from the window keeps its fixed wait: only a batch run (-export, -study) is judged.
        fixedOnly = asked != null || !org.helioviewer.jhv.io.CommandLine.isExportMode();
        settle = asked != null ? asked : defaultMs;
        start = _start;
    }

    public boolean due(long now) {
        boolean complete = !fixedOnly && due(shown());
        if (!complete && now - start < settle)
            return false;
        Log.info("Export picture " + (complete ? "complete" : "after the fixed wait") + ", " + (now - start) + " ms");
        return true;
    }

    // Package-private for ExportReadinessCheck: the same finished picture twice running.
    boolean due(@Nullable List<Object> shown) {
        boolean same = shown != null && shown.equals(last);
        last = shown;
        return same;
    }

    // What the visible image layers show, or null while anything is, or could be, still on the way.
    @Nullable
    private static List<Object> shown() {
        if (!CommandLine.loadsIssued() || MoviePanel.isTimelinesInRecording()
                || ProjectionTransition.isActive() || SurfaceTransition.isActive() || !CMETracker.isSettled()
                || !SWEKDownloader.activeSuppliers().isEmpty() || !DataBuoys.groups(TimelineLayers.get()).isEmpty())
            return null;

        JHVTime time = Player.getTime();
        List<Object> shown = new ArrayList<>();
        for (Layer layer : Layers.getLayers()) {
            if (layer instanceof ImageLayer image) { // disabled ones too: one still loading can move the clock or the camera
                if (!image.isExportReady(time))
                    return null;
                if (image.isVisibleIdx() != -1)
                    shown.add(image.getImageData());
            } else if (layer.isEnabled() && !(layer instanceof ViewpointLayer viewpoint ? viewpoint.isStill()
                    : layer instanceof GridLayer || layer instanceof TimestampLayer || layer instanceof MiniviewLayer
                    || layer instanceof FOVLayer || layer instanceof SWEKLayer))
                return null;
        }
        return shown.isEmpty() ? null : shown;
    }

}
