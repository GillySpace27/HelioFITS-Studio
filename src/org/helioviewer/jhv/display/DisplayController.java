package org.helioviewer.jhv.display;

import java.util.function.Consumer;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.astronomy.UpdateViewpoint;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.layers.ViewpointLayerOptions;
import org.helioviewer.jhv.math.Quat;
import org.helioviewer.jhv.math.Vec3;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.opengl.GLRenderer;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.view.View;
import org.helioviewer.jhv.wcs.ImageBounds;

import org.json.JSONObject;

public final class DisplayController {

    public enum ViewpointApplyMode {
        RESET,
        KEEP_TRANSFORM
    }

    private static final ViewpointState viewpointModel = new ViewpointState(UpdateViewpoint.observer);
    private static final ViewpointState miniViewpointState = new ViewpointState(UpdateViewpoint.earthAt1au);

    private static boolean missingHandlerLogged;
    private static Consumer<Position> renderRequestHandler = _ -> missingRenderRequestHandler();

    public static void render(float decodeFactor) {
        Position viewpoint = viewpointModel.getViewpoint();
        if (!ImageLayers.decode(decodeFactor, viewpoint)) // just display() if none enabled
            display(viewpoint);
    }

    public static double getImagePixelFactor(Viewport vp) {
        return ViewportMath.getImagePixelFactor(Display.getCamera(), vp);
    }

    public static void display() {
        display(viewpointModel.getViewpoint());
    }

    public static void display(Position viewpoint) {
        renderRequestHandler.accept(viewpoint);
    }

    public static void setRenderRequestHandler(Consumer<Position> _renderRequestHandler) {
        renderRequestHandler = _renderRequestHandler;
    }

    private static void missingRenderRequestHandler() {
        if (missingHandlerLogged)
            return;
        missingHandlerLogged = true;
        // Expected during the startup window before MainFrame installs the real handler
        // (setRenderRequestHandler, called from MainFrame's constructor): not a warning.
        Log.info("No render request handler installed yet");
    }

    public static UpdateViewpoint getViewpointUpdate() {
        return viewpointModel.getUpdateViewpoint();
    }

    public static boolean getTrackingMode() {
        return viewpointModel.getTrackingMode();
    }

    public static void addViewpointListener(ViewpointListener listener) {
        viewpointModel.addListener(listener);
    }

    public static void removeViewpointListener(ViewpointListener listener) {
        viewpointModel.removeListener(listener);
    }

    public static void setViewpointUpdate(UpdateViewpoint updateViewpoint, ViewpointApplyMode mode) {
        viewpointModel.setUpdateViewpoint(updateViewpoint);
        switch (mode) {
            case RESET -> resetCamera();
            case KEEP_TRANSFORM -> updateViewpoint(Player.getTime());
        }
    }

    public static void setTrackingMode(boolean tracking) {
        if (viewpointModel.setTrackingMode(tracking))
            refreshCamera();
    }

    public static void timeChanged(JHVTime time) {
        if (!viewpointModel.getTrackingMode())
            updateViewpoint(time);
    }

    public static void refreshCamera() {
        updateViewpoint(Player.getTime());
        render(1);
    }

    private static void updateViewpoint(JHVTime time) {
        Display.getCamera().updateViewpoint(viewpointModel.update(time));
    }

    public static void resetCamera() {
        resetCamera(Display.getCamera(), viewpointModel);
        render(1);
    }

    static void resetCameras() {
        resetCamerasWithoutRender();
        render(1);
    }

    static void resetCamerasWithoutRender() {
        resetCamera(Display.getMiniCamera(), miniViewpointState);
        resetCamera(Display.getCamera(), viewpointModel);
        // The only callers are the projection switches (Display.setMapMode, setHelioradial3D), and
        // the Turntable behaviour is offered or greyed by projection. A revolution already running
        // is suspended or resumed here, since the greyed radio cannot stop it.
        ViewpointLayerOptions.projectionChanged();
        ViewpointLayerOptions.refreshPanel();
    }

    static void finishProjectionSwitch() {
        if (ProjectionTransition.isApplying()) {
            // Already at the top of GLRenderer.display(): the new projection renders on this very
            // frame with already-resident GPU textures. Avoid a re-entrant display() or mid-frame
            // decode; if paused, schedule a single decode pass after the switch frame presents.
            java.awt.EventQueue.invokeLater(() -> {
                if (!Player.isPlaying())
                    render(1);
            });
        } else {
            render(1);
        }
    }

    private static void resetCamera(Camera camera, ViewpointState model) {
        Position viewpoint = model.update(Player.getTime());
        camera.reset(viewpoint);
        if (camera == Display.getCamera()) // reset() zeroed the drag rotation the turntable writes into
            ViewpointLayerOptions.cameraDragRotationCleared();
        fitCameraToImageLayers(camera, viewpoint);
    }

    public static void zoomFit() {
        fitCameraToImageLayers(Display.getCamera(), GLRenderer.getDisplayedViewpoint());
        fitViewportZooms();
        render(1);
    }

    // Separate multiview zoom: each viewport frames its own layer under the shared camera.
    // Otherwise every viewport takes the camera's fit as it is.
    private static void fitViewportZooms() {
        if (!Display.multiview || !Display.separateViewportZoom) {
            Display.resetViewportZoom();
            return;
        }
        for (Viewport vp : Display.getViewports())
            fitViewportZoom(vp);
    }

    /** Fit only the viewport showing this layer, when the viewports zoom separately. */
    public static void zoomFitViewport(ImageLayer layer) {
        int idx = layer.isVisibleIdx();
        if (!Display.multiview || !Display.separateViewportZoom || idx < 0 || idx >= Display.getViewports().length)
            return;
        fitViewportZoom(Display.getViewport(idx));
        render(1);
    }

    // Uncropped Orthographic fits the layer's frame; Helioradial fits where the layer's field ends
    // under the warp. The other projections frame the projection, the same for every layer.
    private static void fitViewportZoom(Viewport vp) {
        ImageLayer layer = ImageLayers.getImageLayerInViewport(vp.idx);
        if (layer != null && Display.mode == MapMode.Helioradial) {
            vp.zoom = Display.helioradialFit(layer.getMetaData().getPhysicalRegion());
            return;
        }
        boolean own = layer != null && Display.mode == MapMode.Orthographic && Display.getWarpOuterRadius() <= 0;
        vp.zoom = fitZoom(own ? layer.getMetaData().getPhysicalRegion().height : 0, Display.mode.baseCameraWidth(Display.getCamera()));
    }

    /** The viewport zoom at which an image this tall fills a camera this wide; 1 when either is unknown. */
    private static double fitZoom(double height, double cameraWidth) {
        return height > 0 && cameraWidth > 0 ? height / cameraWidth : 1;
    }

    public static void zoomMiniToFit() {
        fitCameraToImageLayers(Display.getMiniCamera(), miniViewpointState.getViewpoint());
    }

    public static void zoomToFovAnnotation(double centerX, double centerY, double halfSize) {
        Display.resetViewportZoom();
        Camera camera = Display.getCamera();
        Position viewpoint = GLRenderer.getDisplayedViewpoint();
        camera.setTranslation(-centerX, -centerY);
        camera.resetDragRotation();
        ViewpointLayerOptions.cameraDragRotationCleared();
        camera.setFOV(2 * Math.atan2(halfSize, viewpoint.distance), viewpoint);
    }

    /**
     * Centre the main camera on the Sun and frame {@code halfSize} solar radii either side, as
     * seen from the viewpoint now in force (the layer options' View from outside).
     */
    public static void frameAround(double halfSize) {
        Camera camera = Display.getCamera();
        Position viewpoint = viewpointModel.update(Player.getTime());
        camera.setTranslation(0, 0);
        camera.resetDragRotation();
        ViewpointLayerOptions.cameraDragRotationCleared();
        camera.setFOV(2 * Math.atan2(halfSize, viewpoint.distance), viewpoint);
        Display.resetViewportZoom();
        render(1);
    }

    /**
     * Turn the main camera about its line of sight until the world point {@code world} sits
     * straight below the centre of the view (View from outside puts the layer's observer there).
     * Which way a turn about the view axis goes is found by trying it, not assumed.
     */
    public static void turnToBelow(Vec3 world) {
        Camera camera = Display.getCamera();
        Position viewpoint = viewpointModel.update(Player.getTime());
        double off = offBelow(camera, viewpoint, world);
        if (Double.isNaN(off) || Math.abs(off) < 1e-9)
            return;
        // The drag rotation is applied before the viewpoint's, so a turn about the line of sight
        // is a turn about the screen's Z axis carried back through the current drag rotation; the
        // fixed Z axis only coincides with it while the drag rotation is zero. Which way back that
        // carry goes, and which sign the angle needs, is found by trying the four, not assumed
        // (measured 2026-11-07: a fixed-Z turn left an Overview view 109 degrees off).
        Quat start = camera.getDragRotation();
        Quat best = null;
        double bestOff = Math.abs(off);
        Vec3[] axes = {start.rotateVector(Vec3.ZAxis), start.rotateInverseVector(Vec3.ZAxis)};
        for (Vec3 axis : axes) {
            for (double sign : new double[]{1, -1}) {
                double half = sign * off / 2, sin = Math.sin(half);
                Quat turn = new Quat(Math.cos(half), sin * axis.x, sin * axis.y, sin * axis.z);
                camera.resetDragRotation();
                camera.rotateDragRotation(Quat.rotate(start, turn));
                double left = Math.abs(offBelow(camera, viewpoint, world));
                if (left < bestOff) {
                    bestOff = left;
                    best = camera.getDragRotation();
                }
            }
        }
        camera.resetDragRotation();
        camera.rotateDragRotation(best != null ? best : start);
        render(1);
    }

    /** The angle of {@code world} on screen away from straight below the centre; NaN on the line of sight. */
    static double offBelow(Camera camera, Position viewpoint, Vec3 world) {
        Vec3 s = Quat.rotate(camera.getDragRotation(), viewpoint.toQuat()).rotateVector(world);
        return s.x == 0 && s.y == 0 ? Double.NaN : Math.atan2(s.x, -s.y);
    }

    private static void fitCameraToImageLayers(Camera camera, Position viewpoint) {
        // Helioradial's warped scene reaches exactly the warp's outer radius, because the warp
        // holds that radius as a fixed point; fit to its diameter.
        double size = Display.mode == MapMode.Orthographic ? ImageLayers.getLargestPhysicalHeight()
                : Display.mode == MapMode.Helioradial ? 2 * Display.warpedCropRadius()
                : 1;
        double newFOV = Camera.INITFOV;
        if (size != 0)
            newFOV = 2. * Math.atan2(0.5 * size, viewpoint.distance);
        camera.setFOV(newFOV, viewpoint);
    }

    public static void zoomIn() {
        zoomViewports(-Camera.ZOOM_MULTIPLIER_BUTTON);
        render(1);
    }

    public static void zoomOut() {
        zoomViewports(+Camera.ZOOM_MULTIPLIER_BUTTON);
        display();
    }

    /** Zoom every viewport by {@code factor} (above 1 closer), the registry's viewSet. */
    public static void zoomBy(double factor) {
        for (Viewport viewport : Display.getViewports())
            viewport.zoom *= factor;
        display();
    }

    private static void zoomViewports(double wr) {
        double factor = Camera.zoomFactor(wr);
        for (Viewport viewport : Display.getViewports())
            viewport.zoom *= factor;
    }

    public static void zoomOneToOne() {
        ImageLayer layer = Layers.getActiveImageLayer();
        if (layer == null)
            return;

        Camera camera = Display.getCamera();
        Position viewpoint = GLRenderer.getDisplayedViewpoint();
        double cameraWidth = oneToOneCameraWidth(layer, Display.getActiveViewport(), Display.mode);
        if (cameraWidth > 0) {
            Display.resetViewportZoom();
            double fov = 2. * Math.atan2(0.5 * cameraWidth, viewpoint.distance);
            camera.setFOV(fov, viewpoint);
        }
        render(1);
    }

    private static double oneToOneCameraWidth(ImageLayer layer, Viewport vp, MapMode mode) {
        View.ImageData imageData = layer.getImageData();
        if (imageData == null)
            return 0;

        MetaData metaData = imageData.metaData();
        double imageHeight = oneToOneImageHeight(metaData, mode);
        double cameraWidth = vp.height * metaData.getUnitPerPixelY() * imageHeight / metaData.getPhysicalRegion().height;
        if (mode == MapMode.Orthographic)
            return cameraWidth;

        double viewportHeight = oneToOneViewportHeight(vp, mode);
        return viewportHeight > 0 ? cameraWidth / viewportHeight : 0;
    }

    private static double oneToOneImageHeight(MetaData metaData, MapMode mode) {
        return mode == MapMode.HPC ? ImageBounds.hpc(metaData).height : metaData.getPhysicalRegion().height;
    }

    private static double oneToOneViewportHeight(Viewport vp, MapMode mode) {
        if (mode == MapMode.HPC) {
            Region bounds = ImageLayers.computeHpcScaleBounds();
            double halfWidth = 0.5 * bounds.width;
            double halfHeight = 0.5 * bounds.height;
            halfHeight = Math.max(halfHeight, halfWidth / vp.aspect);
            return 2 * halfHeight;
        }
        return 1;
    }

    public static void resetView() {
        resetCamera(Display.getCamera(), viewpointModel);
        fitViewportZooms();
        render(1);
    }

    public static void resetViewAxis() {
        Vec3 dragAxis = getViewpointUpdate().dragAxis();
        Display.getCamera().resetDragRotationAxis(dragAxis);
        // The other reset path into the drag rotation the turntable writes into (Reset Axis in the
        // toolbar, the View menu, jhv.view.reset-axis over SAMP). It keeps the twist about this
        // axis rather than zeroing, so the turntable is told what happened rather than told to
        // forget: only a revolution about some other axis was thrown away here.
        ViewpointLayerOptions.cameraDragRotationTwisted(dragAxis);
        display();
    }

    public static void rotateView90(String axis) {
        if (axis == null)
            return;

        switch (axis.toUpperCase()) {
            case "X" -> rotateView90(Quat.X90);
            case "Y" -> rotateView90(Quat.Y90);
            case "Z" -> rotateView90(Quat.Z90);
            default -> Log.warn("Ignoring invalid rotate view axis value: " + axis);
        }
    }

    private static void rotateView90(Quat rotation) {
        Display.getCamera().rotateDragRotation(rotation);
        display();
    }

    public static JSONObject cameraToJson() {
        return Display.getCamera().toJson();
    }

    public static void cameraFromJson(JSONObject json) {
        Display.getCamera().fromJson(json, viewpointModel.getViewpoint());
    }

    private DisplayController() {}
}
