package org.helioviewer.jhv.layers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.concurrent.Callable;

import javax.annotation.Nullable;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.MapMode;
import org.helioviewer.jhv.display.MapScale;
import org.helioviewer.jhv.display.Viewport;
import org.helioviewer.jhv.display.WarpGeometry;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.io.FitsRequest;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.thread.EDTQueue;
import org.helioviewer.jhv.thread.EDTTimer;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.View;
import org.helioviewer.jhv.wcs.ImageBounds;

import org.astrogrid.samp.Message;
import org.astrogrid.samp.SampUtils;

public final class ImageLayers {

    private static Position requestedViewpoint; // the viewpoint the layers were last asked to decode for

    /**
     * The first visible layer (the ones decode() serves) that is not yet showing time t, or null.
     * A visible layer with no data yet counts as unsettled.
     */
    @Nullable
    public static ImageLayer firstUnsettled(JHVTime t, boolean frameOnly) {
        for (ImageLayer layer : Layers.getImageLayers())
            if (layer.isVisibleIdx() != -1 && !layer.isSettled(t, frameOnly))
                return layer;
        return null;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean decodingBatch = new java.util.concurrent.atomic.AtomicBoolean();

    public static boolean decode(float factor, Position viewpoint) {
        requestedViewpoint = viewpoint;
        boolean decoded = false;
        decodingBatch.set(true);
        try {
            for (ImageLayer layer : Layers.getImageLayers()) {
                int idx = layer.isVisibleIdx();
                if (idx != -1) {
                    // Through the layer, so the decode carries the FITS clipping range; the warp
                    // correction stays on pixFactor, which is what picks the resolution level.
                    layer.decode(viewpoint, effectivePixFactor(layer, idx), factor);
                    decoded = true;
                }
            }
        } finally {
            decodingBatch.set(false);
        }
        if (awaitedViewpoint != null && !syncWatchdog.isRunning())
            syncWatchdog.start();
        return decoded;
    }

    /** Pixel factor (output pixels per solar radius, including warp magnification) for {@code layer}. */
    public static double effectivePixFactor(ImageLayer layer) {
        int idx = layer.isVisibleIdx();
        if (idx == -1) {
            var vps = Display.getViewports();
            if (vps.length == 0)
                return 0;
            idx = 0;
        }
        return effectivePixFactor(layer, idx);
    }

    private static double effectivePixFactor(ImageLayer layer, int vpIdx) {
        Viewport vp = Display.getViewport(vpIdx);
        double pixFactor = DisplayController.getImagePixelFactor(vp) / physicalUnitsPerCameraUnit(vp);
        int outputHeight = org.helioviewer.jhv.movie.ExportMovie.outputHeight();
        if (outputHeight > 0 && Display.fullViewport.height > 0) // an export is drawn at its own size, not the window's
            pixFactor *= outputHeight / (double) Display.fullViewport.height;
        return pixFactor * warpMagnification(layer);
    }

    /**
     * Solar radii represented by one camera-width unit in the active projection.
     *
     * <p>Orthographic and 3D Helioradial size their camera directly in solar radii, so
     * {@link DisplayController#getImagePixelFactor} is already output pixels per solar radius.
     * The flat 2D projections normalize their camera to a unit page (1.0 or 1.1), so without
     * converting back to solar radii their pixel factor was hundreds of times too large, forcing
     * every FITS frame to blockFactor=1 (4K, 32 MiB) and every J2K/JPIP layer to level 0 even when
     * drawn small on screen.
     */
    public static double physicalUnitsPerCameraUnit(Viewport vp) {
        return switch (Display.mode) {
            case Orthographic -> 1;
            case Helioradial -> Display.isHelioradial3D() ? 1 : Math.max(2 * Display.warpedCropRadius(), 1);
            case HelioradialUnrolled -> Math.max(Display.warpedCropRadius(), 1);
            case HPC -> {
                Region bounds = computeHpcScaleBounds();
                double halfHeight = Math.max(0.5 * bounds.height, 0.5 * bounds.width / Math.max(vp.aspect, 1e-6));
                double d = observerDistanceRsun();
                yield Math.max(2 * d * Math.tan(Math.toRadians(Math.min(halfHeight, 80))), 1);
            }
            case ObserverSky -> {
                double d = observerDistanceRsun();
                yield Math.max(2 * d * Math.tan(Math.toRadians(Math.min(Display.getSkyFieldDegrees(), 80))), 1);
            }
            case Latitudinal -> Math.PI;
        };
    }

    private static double observerDistanceRsun() {
        Position vp = requestedViewpoint;
        return vp != null && vp.distance > 1 ? vp.distance : org.helioviewer.jhv.astronomy.Sun.MeanEarthDistance;
    }

    /**
     * How much larger the warp draws this layer than its physical size would suggest.
     *
     * <p>The decoder picks a resolution level from {@code physicalRegion.height * pixFactor},
     * and pixFactor comes from the camera width, which in Helioradial spans the whole warped
     * scene. But the warp expands the inner corona: a layer at radius R is drawn at
     * warpRadius(R), so its true share of the screen is larger than its physical size implies.
     */
    private static double warpMagnification(ImageLayer layer) {
        if (Display.mode != MapMode.Helioradial && Display.mode != MapMode.HelioradialUnrolled)
            return 1;
        // Same extent the renderer normalizes the warp over, not the Crop, or the
        // magnification estimate would drift from what is actually drawn.
        double outerRadius = Display.fullWarpFieldRadius();
        if (outerRadius <= 0)
            return 1;
        double radius = .5 * layer.getMetaData().getPhysicalRegion().height;
        if (radius <= 0)
            return 1;
        return WarpGeometry.warpRadius(MapScale.boxCoxRadial(outerRadius), radius, outerRadius) / radius;
    }

    public static double getLargestPhysicalHeight() {
        double size = 0;
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (!layer.isEnabled())
                continue;
            size = Math.max(size, layer.getMetaData().getPhysicalRegion().height);
        }
        return size;
    }

    /**
     * How far out the loaded layers actually reach: the outer edge of the widest field.
     *
     * <p>The edge, not the corner. A frame's corner is further from the Sun than its edge by
     * tan(a√2)/tan(a), which for a PUNCH mosaic is 474 R☉ against 227 R☉, and only four
     * shrinking wedges of the frame hold data in between. Sizing the view on the corner put the
     * mosaic in the middle third of the page with nothing around it, which is what "why is this
     * the default r-range" was asking about.
     *
     * <p>A layer whose field does not enclose the Sun has no inscribed radius at all, so it
     * falls back to its corner rather than contributing nothing and being cropped away.
     *
     * <p>On JHelioviewer's scale (Display.isJhvScale) it is the corner for every layer, as there.
     */
    public static double getLargestRadialSize() {
        double size = 0;
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (!layer.isEnabled())
                continue;
            MetaData metaData = layer.getMetaData();
            if (Display.isJhvScale()) {
                size = Math.max(size, ImageBounds.jhvRadial(metaData, observerDistanceRsun()));
                continue;
            }
            double radius = ImageBounds.inscribed(metaData);
            size = Math.max(size, radius > 0 ? radius : ImageBounds.radial(metaData));
        }
        return size;
    }

    public static Region computeHpcScaleBounds() {
        Region bounds = getHpcImageBounds();
        double halfWidth = Math.max(Math.abs(bounds.llx), Math.abs(bounds.urx));
        double halfHeight = Math.max(Math.abs(bounds.lly), Math.abs(bounds.ury));
        if (halfWidth <= 0)
            halfWidth = 5;
        if (halfHeight <= 0)
            halfHeight = 5;
        return new Region(-halfWidth, -halfHeight, 2 * halfWidth, 2 * halfHeight);
    }

    private static Region getHpcImageBounds() {
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (!layer.isEnabled())
                continue;

            Region bounds = ImageBounds.hpc(layer.getMetaData());
            minX = Math.min(minX, bounds.llx);
            maxX = Math.max(maxX, bounds.urx);
            minY = Math.min(minY, bounds.lly);
            maxY = Math.max(maxY, bounds.ury);
        }
        if (!Double.isFinite(minX) || !Double.isFinite(maxX) || !Double.isFinite(minY) || !Double.isFinite(maxY))
            return new Region(-5, -5, 10, 10);
        return new Region(minX, minY, Math.max(Math.nextUp(0.0), maxX - minX), Math.max(Math.nextUp(0.0), maxY - minY));
    }

    /**
     * How long the coalesced draw may wait for the slowest layer before going ahead without it.
     *
     * <p>Longer than a decode that is merely working and shorter than a movie frame at the default
     * twenty per second, so a layer that is about to answer still gets to, and one that never will
     * costs a single late frame rather than every frame after it.
     */
    private static final int SYNC_GRACE_MILLI = 120;

    private static Position awaitedViewpoint;
    private static final EDTTimer syncWatchdog = new EDTTimer(SYNC_GRACE_MILLI, ImageLayers::drawWithoutTheStragglers);

    static {
        syncWatchdog.setRepeats(false);
    }

    /**
     * Draw once every enabled layer holds data for this same viewpoint, so layers do not tear
     * against each other.
     *
     * <p>Waiting for all of them cannot be allowed to become waiting forever. A layer that never
     * delivers for a viewpoint -- its frame timed out on the wire, its decode failed, it simply has
     * nothing at that time -- held back not only that frame but every frame after it, because the
     * next viewpoint's check still found that same layer holding something older. The picture then
     * only advanced when some unrelated path asked for a draw, and the one the user reliably
     * reaches for is moving the mouse over the canvas: hence a movie that steps forward when you
     * jiggle the mouse and sits still when you do not. The wait is now bounded.
     */
    static void displaySynced(Position viewpoint) { // coalesce layers
        for (ImageLayer layer : Layers.getImageLayers()) {
            View.ImageData id;
            if (layer.isEnabled() && (id = layer.getImageData()) != null && viewpoint != id.viewpoint() /* deliberate on reference */) {
                awaitedViewpoint = viewpoint;
                // Started once, never pushed back. Restarting it on every arrival meant a movie at
                // 20 fps (an arrival every 50 ms) never let the 120 ms run out, so one layer slower
                // than a frame froze the picture again until the mouse moved.
                // During a synchronous multi-layer decode batch, defer arming until the loop ends
                // so a cache hit across all layers never starts and immediately cancels the timer.
                if (!decodingBatch.get() && !syncWatchdog.isRunning())
                    syncWatchdog.start();
                return;
            }
        }
        awaitedViewpoint = null;
        syncWatchdog.stop();
        DisplayController.display(viewpoint);
    }

    /**
     * Whether some enabled layer has not yet delivered the viewpoint it was last asked for.
     *
     * <p>The player waits on this. A layer decodes one frame at a time and throws away a result
     * that a newer request overtook, so a player that moves on every tick starves any layer whose
     * decode is slower than a tick: a PUNCH mosaic with RHEF never showed a single frame while the
     * movie ran.
     */
    public static boolean waitingForLayers() {
        Position wanted = requestedViewpoint;
        if (wanted == null)
            return false;
        for (ImageLayer layer : Layers.getImageLayers()) {
            View.ImageData id;
            if (layer.isEnabled() && (id = layer.getImageData()) != null && id.viewpoint() != wanted /* deliberate on reference */)
                return true;
        }
        return false;
    }

    /** The grace ran out: show the newest viewpoint anyway rather than showing nothing at all. */
    private static void drawWithoutTheStragglers() {
        Position viewpoint = awaitedViewpoint;
        awaitedViewpoint = null;
        if (viewpoint != null)
            DisplayController.display(viewpoint);
    }

    public record WaitUntilLoaded(Collection<ImageLayer> newLayers) implements Callable<Void> {
        @Override
        public Void call() throws Exception {
            for (ImageLayer layer : newLayers) {
                while (isLoadingForState(layer)) {
                    Thread.sleep(1000);
                }
            }
            return null;
        }

        private static boolean isLoadingForState(ImageLayer layer) throws Exception {
            return EDTQueue.invokeAndWait(() -> Layers.getImageLayers().contains(layer) && !layer.isViewLoadFinished());
        }
    }

    public static void arrangeMultiView(boolean multiview) {
        if (multiview) {
            int ct = 0;
            for (ImageLayer layer : Layers.getImageLayers()) {
                if (layer.isEnabled()) {
                    layer.setVisible(ct);
                    ct++;
                }
            }
        } else {
            for (ImageLayer layer : Layers.getImageLayers()) {
                if (layer.isEnabled())
                    layer.setVisible(0);
            }
        }
        Display.reshapeAll();
        DisplayController.render(1);
    }

    @Nullable
    public static ImageLayer getImageLayerInViewport(int idx) {
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (layer.isVisible(idx))
                return layer;
        }
        return null;
    }

    public static void syncLayersSpan(long startTime, long endTime, int cadence) {
        for (ImageLayer layer : Layers.getImageLayers()) {
            APIRequest req = layer.getView().getAPIRequest();
            if (req != null) {
                layer.load(new APIRequest(req.server(), req.sourceId(), startTime, endTime, cadence));
                continue;
            }
            // A native-FITS layer has no APIRequest and used to fall out here, which is why FITS
            // layers never followed the date while JP2 layers did. Its own query re-issues over
            // the new span instead.
            FitsRequest fits = layer.getFitsRequest();
            // A layer still receiving frames keeps receiving them; a narrower or shifted span
            // is picked up by the next sync once it has landed. Interrupting it here restarted
            // the load on every snap of the timeline.
            if (fits != null && !layer.isLoadingView())
                layer.load(fits.withSpan(startTime, endTime, FitsRequest.cadenceMillis(cadence)));
        }
    }

    public static String getSDOCutoutString() {
        StringBuilder str = new StringBuilder("&wavelengths=");
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (!layer.isEnabled())
                continue;

            MetaData m = layer.getMetaData();
            if (!(m instanceof FitsMetaData fm))
                continue;
            if (fm.getObservatory().contains("SDO") && fm.getInstrument().contains("AIA"))
                str.append(',').append(fm.getMeasurement());
        }

        ImageLayer activeLayer = Layers.getActiveImageLayer();
        if (activeLayer != null) {
            APIRequest req;
            if ((req = activeLayer.getView().getAPIRequest()) != null) {
                str.append("&cadence=").append(req.cadence()).append("&cadenceUnits=s");
            }
            View.ImageData id;
            if ((id = activeLayer.getImageData()) != null) {
                Region region = Region.scale(id.region(), 1 / id.metaData().getUnitPerArcsec());
                str.append(String.format("&xCen=%.1f", region.llx + region.width / 2.));
                str.append(String.format("&yCen=%.1f", -(region.lly + region.height / 2.)));
                str.append(String.format("&width=%.1f", region.width));
                str.append(String.format("&height=%.1f", region.height));
            }
        }

        long start = Player.getStartTime();
        str.append("&startDate=").append(TimeUtils.formatDate(start));
        str.append("&startTime=").append(TimeUtils.formatTime(start));
        long end = Player.getEndTime();
        str.append("&stopDate=").append(TimeUtils.formatDate(end));
        str.append("&stopTime=").append(TimeUtils.formatTime(end));
        return str.toString();
    }

    public static void getSAMPMessage(Message msg) {
        View.ImageData id;
        ImageLayer activeLayer = Layers.getActiveImageLayer();
        if (activeLayer == null || activeLayer.getView().getAPIRequest() == null || (id = activeLayer.getImageData()) == null)
            return;

        APIRequest req = activeLayer.getView().getAPIRequest();
        msg.addParam("timestamp", Player.getTime().toString());
        msg.addParam("start", TimeUtils.format(Player.getStartTime()));
        msg.addParam("end", TimeUtils.format(Player.getEndTime()));
        msg.addParam("cadence", SampUtils.encodeLong(req.cadence() * 1000L));
        msg.addParam("cutout.set", SampUtils.encodeBoolean(true));

        Region region = Region.scale(id.region(), 1 / id.metaData().getUnitPerArcsec());
        msg.addParam("cutout.x0", SampUtils.encodeFloat(region.llx + region.width / 2.));
        msg.addParam("cutout.y0", SampUtils.encodeFloat(-(region.lly + region.height / 2.)));
        msg.addParam("cutout.w", SampUtils.encodeFloat(region.width));
        msg.addParam("cutout.h", SampUtils.encodeFloat(region.height));

        ArrayList<HashMap<String, String>> layersData = new ArrayList<>();
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (!layer.isEnabled() || (id = layer.getImageData()) == null)
                continue;

            if (id.metaData() instanceof FitsMetaData fm) {
                HashMap<String, String> layerMsg = new HashMap<>();
                layerMsg.put("observatory", fm.getObservatory());
                layerMsg.put("instrument", fm.getInstrument());
                layerMsg.put("detector", fm.getDetector());
                layerMsg.put("measurement", fm.getMeasurement());
                layerMsg.put("timestamp", fm.getViewpoint().time.toString());
                layersData.add(layerMsg);
            }
        }
        msg.addParam("layers", layersData);
    }

    private static boolean diffRotationMode;

    public static boolean getDiffRotationMode() {
        return diffRotationMode;
    }

    public static void setDiffRotationMode(boolean b) {
        diffRotationMode = b;
    }

    private static final EDTTimer refreshTimer;
    private static final int timerDelay = 15 * (int) TimeUtils.MINUTE_IN_MILLIS;

    static {
        refreshTimer = new EDTTimer(timerDelay, ImageLayers::refreshLayersSpan);
        refreshTimer.setInitialDelay(0);
    }

    private static boolean refreshMode;

    public static boolean getRefreshMode() {
        return refreshMode;
    }

    public static void setRefreshMode(boolean b) {
        refreshMode = b;
        if (refreshMode)
            refreshTimer.start();
        else
            refreshTimer.stop();
    }

    private static void refreshLayersSpan() {
        long now = System.currentTimeMillis();
        for (ImageLayer layer : Layers.getImageLayers()) {
            APIRequest req = layer.getView().getAPIRequest();
            if (req != null) {
                layer.load(new APIRequest(req.server(), req.sourceId(), now - (req.endTime() - req.startTime()), now, req.cadence()));
                continue;
            }
            FitsRequest fits = layer.getFitsRequest(); // same omission as syncLayersSpan had
            if (fits != null)
                layer.load(fits.withSpan(now - (fits.endTime() - fits.startTime()), now));
        }
    }

    private ImageLayers() {}
}
