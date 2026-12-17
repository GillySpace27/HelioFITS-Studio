package org.helioviewer.jhv.layers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.MapView;
import org.helioviewer.jhv.display.Viewport;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageBufferCache;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.opengl.GL;
import org.helioviewer.jhv.opengl.RenderGuard;
import javax.annotation.Nullable;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeListener;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.NullView;

@SuppressWarnings("unchecked")
public final class Layers {

    public interface Listener {
        void layerAdded(int index, Layer layer);

        void layerRemoved(int index, Layer layer);

        void layersCleared();

        void nameUpdated(Layer layer);

        void layerUpdated(Layer layer);

        void timeUpdated(Layer layer);
    }

    private static final ArrayList<Listener> listeners = new ArrayList<>();
    private static final java.util.concurrent.atomic.AtomicReference<Listener[]> listenerSnapshot =
            new java.util.concurrent.atomic.AtomicReference<>(new Listener[0]);

    private static final NullImageLayer nullImageLayer = new NullImageLayer(NullView.create(TimeUtils.START.milli - 2 * TimeUtils.DAY_IN_MILLIS, TimeUtils.START.milli,
            TimeUtils.defaultCadence(TimeUtils.START.milli - 2 * TimeUtils.DAY_IN_MILLIS, TimeUtils.START.milli)));
    private static ImageLayer activeLayer = nullImageLayer;

    public static final TimeListener.Selection timeSelectionListener = Layers::timeSelectionChanged;

    private static void timeSelectionChanged(long start, long end) {
        // Re-assert the exact placeholder timestamps (e.g. a point cloud series) that fall inside
        // the new selection, so a selection change doesn't replace real data times with an even
        // cadence. Falls back to the cadence view when nothing real lands in the window.
        List<JHVTime> inRange = placeholderTimesWithin(start, end);
        // A user-claimed timeline source keeps its own frames even when the selection excludes
        // them all; silently swapping it for an even cadence would look like the layer stopped
        // animating, which is the failure this whole mechanism exists to remove.
        if (masterTimelineSource != null && inRange.isEmpty())
            return;
        nullImageLayer.setView(inRange.isEmpty()
                ? NullView.create(start, end, TimeUtils.defaultCadence(start, end))
                : NullView.create(inRange));
        // Replacing the placeholder NullView also needs a full Movie resync when it is active.
        if (activeLayer == nullImageLayer)
            Player.setMaster(activeLayer);
    }

    public static ImageLayer getActiveImageLayer() {
        return activeLayer;
    }

    // Timestamps supplied by a non-image layer to drive the movie clock; remembered so a later
    // time-selection change can restore them instead of clobbering them with an even cadence.
    private static List<JHVTime> placeholderTimes = List.of();

    private static List<JHVTime> placeholderTimesWithin(long start, long end) {
        if (placeholderTimes.isEmpty())
            return List.of();
        List<JHVTime> out = new ArrayList<>();
        for (JHVTime t : placeholderTimes)
            if (t.milli >= start && t.milli <= end)
                out.add(t);
        return out;
    }

    // Let a non-image layer (e.g. a point cloud time series) drive the movie clock when no real
    // image layer is loaded, by installing its timestamps as the placeholder master's frames.
    // A real image layer always wins — it carries the authoritative cadence — so installing is a
    // no-op once one is active (the times are still remembered). Pass an empty list to forget them.
    public static void setPlaceholderMasterTimes(java.util.Collection<JHVTime> times) {
        placeholderTimes = times.isEmpty() ? List.of() : List.copyOf(times);
        if (activeLayer != nullImageLayer || placeholderTimes.isEmpty())
            return;
        nullImageLayer.setView(NullView.create(placeholderTimes));
        Player.setMaster(nullImageLayer);
    }

    // True once the clock was handed to a layer on purpose (a click in the panel, a restored
    // state), so a layer that merely finished loading a frame does not take it. Upstream gave the
    // clock to every newly activated view, which was harmless when a layer arrived whole; the
    // FITS loaders here activate a view per arrival, so every frame of every layer stole the
    // master, often as a one-frame view, and the transport read 1/1 whatever was selected.
    private static boolean masterChosen;

    public static void setActiveImageLayer(ImageLayer layer) {
        masterChosen = layer != null;
        masterTimelineSource = null; // a real image layer takes the clock back
        activeLayer = layer == null ? nullImageLayer : layer;
        Player.setMaster(activeLayer);
        ViewpointLayerOptions.refreshPanel(); // the turntable's warning depends on whether imagery owns the clock
    }

    /**
     * A layer just got a view. It takes the clock if it already holds it (its frames grew and the
     * player must learn), if it is the only imagery there is, if no image layer holds it and no
     * timeline source was claimed, or if it is brand new and nobody has chosen a master.
     * Otherwise the clock stays where it was.
     *
     * <p>The only-imagery case is not covered by the others: a restored session can come back
     * with a master already chosen for a layer that is no longer there, and then the one layer in
     * the window shows its radio selected while the clock is somewhere else entirely. Playback
     * does nothing and clicking the already-selected radio is the only way out, which is not a
     * thing anyone should have to discover. Nothing is taken from another image layer here
     * because there is no other one; a timeline that owns the clock keeps it.
     */
    public static void viewActivated(ImageLayer layer, boolean firstView) {
        boolean holds = activeLayer == layer;
        boolean vacant = activeLayer == nullImageLayer && masterTimelineSource == null;
        boolean soleImagery = masterTimelineSource == null && getImageLayers().size() == 1;
        if (holds || vacant || soleImagery || (firstView && !masterChosen)) {
            masterTimelineSource = null;
            activeLayer = layer;
            Player.setMaster(layer);
        }
    }

    // The non-image layer the user has handed the clock to, or null when imagery owns it.
    @Nullable private static TimelineSource masterTimelineSource;

    @Nullable
    public static TimelineSource getMasterTimelineSource() {
        return masterTimelineSource;
    }

    /**
     * Hand the movie clock to a layer that is not imagery.
     *
     * <p>The clock is always driven by an ImageLayer, so this installs the source's timestamps
     * into the placeholder layer and makes that the master. The distinction from
     * {@link #setPlaceholderMasterTimes} is consent: that one is automatic and defers to any
     * real image layer, this one is the user saying they want this series to be authoritative
     * even with imagery loaded.
     */
    public static void setMasterTimelineSource(@Nullable TimelineSource source) {
        masterTimelineSource = source;
        if (source == null) {
            Player.setMaster(activeLayer);
            return;
        }
        List<JHVTime> times = List.copyOf(source.getTimelineTimes());
        if (times.size() < 2) { // nothing to animate; leave the clock where it was
            masterTimelineSource = null;
            return;
        }
        placeholderTimes = times;
        nullImageLayer.setView(NullView.create(times));
        activeLayer = nullImageLayer;
        Player.setMaster(nullImageLayer);
    }

    /** Re-install the claimed source's frames after it has loaded more of them. */
    public static void refreshMasterTimelineSource(TimelineSource source) {
        if (masterTimelineSource == source)
            setMasterTimelineSource(source);
    }

    private static int imageLayersCount;
    private static final ArrayList<Layer> layers = new ArrayList<>();
    private static final ArrayList<Layer> newLayers = new ArrayList<>();
    private static final ArrayList<Layer> removedLayers = new ArrayList<>();

    private static ViewpointLayer viewpointLayer;
    private static MiniviewLayer miniviewLayer;
    private static ConnectionLayer connectionLayer;
    private static GridLayer gridLayer;

    // Layer constructors have side effects, so keep constructors here and build layers only when used.
    private static final LinkedHashMap<Class<? extends Layer>, Supplier<? extends Layer>> DEFAULT_LAYERS = new LinkedHashMap<>();

    static {
        DEFAULT_LAYERS.put(ViewpointLayer.class, () -> new ViewpointLayer(null));
        DEFAULT_LAYERS.put(ConnectionLayer.class, () -> new ConnectionLayer(null));
        DEFAULT_LAYERS.put(GridLayer.class, () -> new GridLayer(null));
        DEFAULT_LAYERS.put(FOVLayer.class, () -> new FOVLayer(null));
        DEFAULT_LAYERS.put(StarLayer.class, () -> new StarLayer(null)); // the starfield, off until ticked
        DEFAULT_LAYERS.put(TimestampLayer.class, () -> new TimestampLayer(null));
        DEFAULT_LAYERS.put(MiniviewLayer.class, () -> new MiniviewLayer(null));
        // No Camera layer beside the Viewpoint one: revolving the camera is now one of the
        // Viewpoint layer's four exclusive behaviours rather than a second row that could be
        // ticked alongside it. See ViewpointLayerOptions.CameraBehaviour.

        DEFAULT_LAYERS.values().forEach(supplier -> add(supplier.get()));
    }

    public static ViewpointLayer getViewpointLayer() {
        return viewpointLayer;
    }

    public static MiniviewLayer getMiniviewLayer() {
        return miniviewLayer;
    }

    public static ConnectionLayer getConnectionLayer() {
        return connectionLayer;
    }

    public static GridLayer getGridLayer() {
        return gridLayer;
    }

    /**
     * Tell every listener, each on its own.
     *
     * <p>A bare forEach let one listener's exception end the loop, and these loops sit in the middle
     * of add and remove: when the Fourier filter palette threw on 2026-09-14, the listeners after it
     * never heard about the layer, ImageLayer.create never got as far as starting the load, and the
     * layer sat at "Loading..." with nothing in the log. New Session stopped after one removal the
     * same way. A listener that fails is logged and skipped; the layer list is not held hostage to it.
     * Iterates a copy, so a listener that registers another one while being told is also safe.
     */
    private static void tell(java.util.function.Consumer<Listener> event) {
        for (Listener listener : listenerSnapshot.get()) {
            try {
                event.accept(listener);
            } catch (RuntimeException e) {
                org.helioviewer.jhv.app.Log.errorStack("Layer listener " + listener.getClass().getName() + " failed", e);
            }
        }
    }

    public static void add(Layer layer) {
        if (layer instanceof ImageLayer) {
            layers.add(imageLayersCount++, layer);
        } else {
            layers.add(layer);
        }
        newLayers.add(layer);
        cacheLayer(layer);

        int row = layers.indexOf(layer);
        tell(listener -> listener.layerAdded(row, layer));
        DisplayController.display(); // e.g., PFSS layer
    }

    private static void cacheLayer(Layer layer) {
        if (layer instanceof ViewpointLayer vl)
            viewpointLayer = vl;
        else if (layer instanceof MiniviewLayer ml)
            miniviewLayer = ml;
        else if (layer instanceof ConnectionLayer cl)
            connectionLayer = cl;
        else if (layer instanceof GridLayer gl)
            gridLayer = gl;
    }

    public static void remove(Layer layer) {
        int row = layers.indexOf(layer);
        if (row < 0)
            return;

        layers.remove(row);
        selection.remove(layer); // a removed layer must not keep receiving fanned-out edits
        if (layer instanceof ImageLayer il)
            fanned.remove(il);
        if (layer instanceof ImageLayer) {
            imageLayersCount--;
        }
        detach(layer);

        if (layer == activeLayer) {
            setActiveImageLayer(imageLayersCount == 0 ? null : (ImageLayer) layers.get(imageLayersCount - 1));
            masterChosen = false; // a fallback, not a choice: the next arriving layer may take it
        }

        tell(listener -> listener.layerRemoved(row, layer));
        DisplayController.display();
    }

    private static void detach(Layer layer) {
        if (!newLayers.remove(layer))
            removedLayers.add(layer);
    }

    public static void prerender() {
        removeLayers();
        initLayers();
        layers.forEach(layer -> RenderGuard.run(layer.getName() + " (prerender)", layer::prerender));
        reapImageBuffers();
    }

    /**
     * While the export writes a layered frame it renders the scene once per layer, and this names
     * the one layer that pass may draw. Null, the normal state, draws everything. Set and reset by
     * GLGrab on the GL thread only.
     */
    @Nullable
    public static Layer captureOnly;

    private static boolean shown(Layer layer) {
        return captureOnly == null || layer == captureOnly;
    }

    public static void render(MapView mv, Viewport vp) {
        if (!mv.mode().usesWarpSurface()) {
            inDrawOrder(layer -> {
                RenderGuard.run(layer.getName(), () -> layer.render(mv, vp));
                identifyRings(layer, mv, vp);
            });
            return;
        }
        // Helioradial in 3D: each image is a surface mesh, and with "Each image at its observer"
        // a SOHO surface and a PUNCH surface stand at different places and cross. Left to the
        // depth test, whichever was nearer won pixel by pixel, and as the surfaces moved with
        // time the winner flipped back and forth (LASCO and PUNCH flickering, 2026-11-22). So
        // the images stack in list order, as they do in every flat projection: their colour
        // goes down without writing depth, and then one depth-only pass over all of them lets
        // the Sun and the corona still hide what is behind them from the layers drawn after
        // (the grid, models, the comet). Images come first in the list (Layers.add), so that
        // pass goes in before the first layer that is not an image or the background stars.
        boolean[] depthWritten = {false};
        inDrawOrder(layer -> {
            if (layer instanceof ImageLayer) {
                GL.glDepthMask(false);
                RenderGuard.run(layer.getName(), () -> layer.render(mv, vp));
                GL.glDepthMask(true);
                identifyRings(layer, mv, vp);
                return;
            }
            if (!depthWritten[0] && !(layer instanceof StarLayer s && !s.isOnTop())) {
                depthWritten[0] = true;
                imageDepth(mv, vp);
            }
            RenderGuard.run(layer.getName(), () -> layer.render(mv, vp));
        });
        if (!depthWritten[0])
            imageDepth(mv, vp);
    }

    /** The images' depth, and nothing else: their colour is already down. */
    private static void imageDepth(MapView mv, Viewport vp) {
        GL.glColorMask(false, false, false, false);
        for (Layer layer : layers)
            if (layer instanceof ImageLayer && shown(layer))
                RenderGuard.run(layer.getName() + " (depth)", () -> layer.render(mv, vp));
        GL.glColorMask(true, true, true, true);
    }

    public static void renderScale(MapView mv, Viewport vp) {
        inDrawOrder(layer -> {
            RenderGuard.run(layer.getName(), () -> layer.renderScale(mv, vp));
            identifyRings(layer, mv, vp);
        });
    }

    /** An image layer's Identify rings go down right after it, so layers above it cover them. */
    private static void identifyRings(Layer layer, MapView mv, Viewport vp) {
        if (layer instanceof ImageLayer && captureOnly == null)
            RenderGuard.run("identify rings", () -> org.helioviewer.jhv.identify.IdentifyGlow.renderAfter(layer.getName(), mv, vp));
    }

    /**
     * The shown layers in list order, except the starfield: it is a background, drawn first so the
     * imagery covers it wherever the imagery has data, whatever its place in the list. Its "Draw
     * over the imagery" option puts it last instead.
     */
    private static void inDrawOrder(Consumer<Layer> draw) {
        layers.forEach(layer -> {
            if (layer instanceof StarLayer s && !s.isOnTop() && shown(layer))
                draw.accept(layer);
        });
        layers.forEach(layer -> {
            if (!(layer instanceof StarLayer) && shown(layer))
                draw.accept(layer);
        });
        layers.forEach(layer -> {
            if (layer instanceof StarLayer s && s.isOnTop() && shown(layer))
                draw.accept(layer);
        });
    }

    public static void renderFloat(MapView mv, Viewport vp) {
        layers.forEach(layer -> {
            // An image layer's float pass is its colour legend, a HUD element that belongs to the
            // composite: isolated, it would be burned into the layer's data channel.
            if (shown(layer) && !(captureOnly != null && layer instanceof ImageLayer))
                RenderGuard.run(layer.getName() + " (float)", () -> layer.renderFloat(mv, vp));
        });
        if (captureOnly == null && org.helioviewer.jhv.display.PixelDensity.shown() && !getImageLayers().isEmpty())
            RenderGuard.run("pixel density legend", () -> densityLegend.render(vp));
    }

    // The pixel-density overlay's one legend, in the place of the image layers' own (PixelDensityLegend).
    private static final PixelDensityLegend densityLegend = new PixelDensityLegend();

    public static void renderFullFloat(Viewport vp) {
        layers.forEach(layer -> {
            if (shown(layer))
                RenderGuard.run(layer.getName() + " (overlay)", () -> layer.renderFullFloat(vp));
        });
    }

    public static void renderMiniview(MapView mv, Viewport vp) {
        layers.forEach(layer -> layer.renderMiniview(mv, vp));
    }

    private static void initLayers() {
        newLayers.forEach(Layer::init);
        newLayers.clear();
    }

    private static void removeLayers() {
        removedLayers.forEach(Layer::remove);
        removedLayers.clear();
    }

    /**
     * Move a layer to a position in this list, which is the order everything draws in.
     *
     * <p>The target is clamped to the layer's own half of the list. Image layers occupy the front
     * and {@code imageLayersCount} is used as an index bound in several places, so an overlay
     * dragged in among them would not merely look wrong, it would be read as an image layer.
     */
    public static void reorder(Layer toMove, int toIndex) {
        int fromIndex = layers.indexOf(toMove);
        if (fromIndex < 0)
            return;

        boolean image = toMove instanceof ImageLayer;
        int target = Math.clamp(toIndex, image ? 0 : imageLayersCount, image ? imageLayersCount : layers.size());
        if (fromIndex < target)
            target--; // adjust insertion index after removal
        if (fromIndex == target)
            return;

        layers.remove(fromIndex);
        layers.add(target, toMove);

        if (Display.multiview) {
            ImageLayers.arrangeMultiView(true);
        }
    }

    public static void fireTimeUpdated(Layer layer) {
        tell(listener -> listener.timeUpdated(layer));
    }

    public static void fireNameUpdated(Layer layer) {
        tell(listener -> listener.nameUpdated(layer));
    }

    public static void fireLayerUpdated(Layer layer) {
        tell(listener -> listener.layerUpdated(layer));
    }

    /** The list was put in a new order in place (State.apply, scene undo): re-read it, as after a restore. */
    public static void fireLayersRearranged() {
        tell(Listener::layersCleared);
    }

    public static void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
            listenerSnapshot.set(listeners.toArray(Listener[]::new));
        }
    }

    public static void dispose() {
        densityLegend.dispose();
        removeLayers();
        for (Layer layer : layers) {
            if (!newLayers.contains(layer))
                layer.dispose();
        }
        newLayers.clear();
        newLayers.addAll(layers);
    }

    public static void forEachImageLayer(Consumer<? super ImageLayer> action) {
        for (int i = 0; i < imageLayersCount; i++)
            action.accept((ImageLayer) layers.get(i));
    }

    private static final Set<ImageBuffer> retained = Collections.newSetFromMap(new IdentityHashMap<>()); // EDT only, reused by reapImageBuffers

    private static void reapImageBuffers() {
        retained.clear();
        for (int i = 0; i < imageLayersCount; i++) {
            ((ImageLayer) layers.get(i)).collectImageBuffers(retained);
        }
        ImageBufferCache.reap(retained);
        retained.clear();
    }

    /**
     * Frees the decoded frames the scene is not showing, on the event thread: the cache is emptied,
     * what no layer holds is released, and the collector is asked to run. Nothing is lost: a frame
     * decodes again from its source the next time it is wanted. Returns the bytes the cache held.
     */
    public static long freeDecodedFrames() {
        long held = ImageBufferCache.heldBytes();
        ImageBufferCache.clear();
        reapImageBuffers();
        System.gc(); // a request, not a command; the heap figure the memory light reads moves after it runs
        return held;
    }

    public static void setImageLayersNearestFrame(JHVTime dateTime) {
        if (imageLayersCount == 0)
            nullImageLayer.getView().setNearestFrame(dateTime);
        else
            forEachImageLayer(layer -> layer.getView().setNearestFrame(dateTime));
    }

    public static List<ImageLayer> getImageLayers() {
        return Collections.unmodifiableList((List<ImageLayer>) (Object) layers.subList(0, imageLayersCount));
    }

    public static List<Layer> getLayers() {
        return Collections.unmodifiableList(layers);
    }

    // ---- selection -------------------------------------------------------------------------
    // Which layers the user currently has picked in the layer table. Distinct from activeLayer,
    // which is the movie master and is single by nature (Player.setMaster). Selection lives here
    // rather than only in the JTable so a filter panel can ask "am I editing several at once?"
    // without reaching up into the GUI.
    private static final ArrayList<Layer> selection = new ArrayList<>();

    public static void setSelection(List<Layer> newSelection) {
        selection.clear();
        selection.addAll(newSelection);
    }

    public static List<Layer> getSelection() {
        return Collections.unmodifiableList(selection);
    }

    /**
     * Apply one edit to every image layer the edit should reach: the layer whose control was
     * touched, plus every other image layer selected alongside it.
     *
     * <p>Each filter panel binds its listeners to a single layer at construction and is cached
     * per layer, so fanning out has to happen at the point of edit rather than by rebuilding
     * panels. Routing every setter through here is what makes a control apply to the whole
     * selection. An edit on a layer that is not itself selected stays local, which is what
     * happens when a panel is driven programmatically rather than by a click.
     */
    public static void applyToSelected(ImageLayer origin, Consumer<org.helioviewer.jhv.image.ImageDisplaySettings> edit) {
        applyToSelectedLayers(origin, il -> edit.accept(il.getDisplaySettings()));
    }

    /** As {@link #applyToSelected}, for edits that touch the layer or its View rather than its display settings. */
    public static void applyToSelectedLayers(ImageLayer origin, Consumer<ImageLayer> edit) {
        edit.accept(origin);
        if (!selection.contains(origin))
            return;
        // A copy: an edit fires a layer update, and the layer table answers by re-setting the selection.
        for (Layer layer : List.copyOf(selection))
            if (layer != origin && layer instanceof ImageLayer il) {
                edit.accept(il);
                fanned.add(il);
            }
    }

    // Layers changed by a fan-out rather than through their own panel. Each layer's options
    // panel reads the GLImage once, when it is built, and is then cached -- so a peer edited
    // this way keeps showing the slider positions it had before, and selecting it would report
    // stale values for imagery that has already changed. Recorded here and consumed by the
    // options panel, which rebuilds from current state the next time the layer is shown.
    private static final Set<ImageLayer> fanned = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Whether this layer was edited via a fan-out since its panel was last built; clears the flag. */
    public static boolean consumeFannedEdit(ImageLayer layer) {
        return fanned.remove(layer);
    }

    private static ArrayList<Layer> normalizeRestoreList(List<Layer> restoredLayers) {
        Map<Class<? extends Layer>, Layer> restoredDefaults = new HashMap<>();
        ArrayList<Layer> normalized = new ArrayList<>();
        ArrayList<Layer> restoredOtherLayers = new ArrayList<>();

        for (Layer layer : restoredLayers) {
            if (layer instanceof ImageLayer) {
                normalized.add(layer);
            } else if (DEFAULT_LAYERS.containsKey(layer.getClass())) {
                restoredDefaults.putIfAbsent(layer.getClass(), layer);
            } else {
                restoredOtherLayers.add(layer);
            }
        }

        for (Map.Entry<Class<? extends Layer>, Supplier<? extends Layer>> entry : DEFAULT_LAYERS.entrySet()) {
            Layer layer = restoredDefaults.get(entry.getKey());
            normalized.add(layer == null ? entry.getValue().get() : layer);
        }
        normalized.addAll(restoredOtherLayers);
        return normalized;
    }

    /**
     * Layers an active plugin added at install (SWEK, PFSS, ...) whose class the state has no entry
     * for, for example a state saved while the plugin was off or by an older build. The plugin
     * only adds its layer once, so dropping it here would lose the row until the plugin is toggled.
     */
    private static List<Layer> pluginLayersMissingFrom(List<Layer> restoredLayers) {
        List<Layer> kept = new ArrayList<>();
        for (Layer layer : layers) {
            if (layer.getClass().getName().startsWith("org.helioviewer.jhv.plugins.") // ponytail: by package; a Plugin hook if more owners appear
                    && restoredLayers.stream().noneMatch(r -> r.getClass() == layer.getClass()))
                kept.add(layer);
        }
        return kept;
    }

    public static void restore(List<Layer> restoredLayers) {
        List<Layer> kept = pluginLayersMissingFrom(restoredLayers);
        ArrayList<Layer> normalizedLayers = normalizeRestoreList(restoredLayers);

        layers.stream().filter(layer -> !kept.contains(layer)).forEach(Layers::detach);
        layers.clear();
        selection.clear();
        fanned.clear();
        imageLayersCount = 0;

        newLayers.addAll(normalizedLayers);

        viewpointLayer = null;
        miniviewLayer = null;
        connectionLayer = null;
        gridLayer = null;

        for (Layer layer : normalizedLayers) {
            if (layer instanceof ImageLayer) {
                layers.add(imageLayersCount++, layer);
            } else {
                layers.add(layer);
            }
            cacheLayer(layer);
        }
        for (Layer layer : kept) { // already initialised: not in newLayers
            layers.add(layer);
            cacheLayer(layer);
        }

        // Only now: the old Camera layer's entry sits after the Viewpoint layer's in the state
        // file, so it cannot be read while the Viewpoint layer is being built.
        if (viewpointLayer != null)
            viewpointLayer.getOptions().applyStashedLegacyCameraLayer();

        setActiveImageLayer(null);
        tell(Listener::layersCleared);
        DisplayController.display();
    }

    private Layers() {}
}
