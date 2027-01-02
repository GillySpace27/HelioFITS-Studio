package org.helioviewer.jhv.gui;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JMenuItem;

import org.helioviewer.jhv.app.DisplaySettings;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.HdrGain;
import org.helioviewer.jhv.display.MapMode;
import org.helioviewer.jhv.display.PixelDensity;
import org.helioviewer.jhv.display.SurfaceModel;
import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.input.InputController;
import org.helioviewer.jhv.display.interaction.Interaction;
import org.helioviewer.jhv.gui.component.ColourPaletteContent;
import org.helioviewer.jhv.gui.component.MenuBar;
import org.helioviewer.jhv.gui.component.MenuModes;
import org.helioviewer.jhv.gui.component.MoviePanel;
import org.helioviewer.jhv.gui.component.Palette;
import org.helioviewer.jhv.gui.component.ToolBar;
import org.helioviewer.jhv.gui.dialog.LogDialog;
import org.helioviewer.jhv.gui.dialog.LogWindow;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.samp.SampClient;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.layers.ObserverModels;
import org.helioviewer.jhv.movie.ExportBundle;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.movie.Player;

/**
 * The settings and sections that used to be reachable only by the control that sets them, as commands:
 * a key can be bound to each, a script can run it, and Simplified can hide it (Gilly, 2026-12-30).
 *
 * <p>What a press does depends on the kind of control. A tick box turns on or off ({@link Toggle}). A
 * short list goes to its next choice ({@link #next}), as the Surface button always has. A section or a
 * palette is opened. A slider, or a row of several controls, has no single thing a press could mean:
 * those get a key per value ({@link org.helioviewer.jhv.gui.registry.SetValues}) or none.
 *
 * <p>Each says on the picture what it did, because its control may be hidden, folded or on another tab.
 */
public final class SettingCommands {

    /** One choice of a short list: what it is called, whether it is the one in force, and how to take it. */
    public record Choice(String label, BooleanSupplier on, Runnable take) {}

    /** A press that changes a setting and says on the picture what it is now, or why it could not. */
    @SuppressWarnings("serial")
    public abstract static class Change extends AbstractAction { // api: none: what the commands registered below are made of
        Change(String name) {
            super(name);
        }

        /** Make the change and return what to say. Throws, with the reason, where it cannot be made: no layer, a recording in progress. */
        abstract String change();

        /** As a press, for a script: the reason it could not be made is the script's to hear. */
        public void run(java.awt.event.ActionEvent e) {
            String said = change();
            follow();
            if (!(e.getSource() instanceof JMenuItem)) // a menu item shows it itself
                CanvasKeys.toast(said);
        }

        @Override
        public void actionPerformed(java.awt.event.ActionEvent e) {
            try {
                run(e);
            } catch (IllegalStateException refused) {
                MenuModes.refreshTicks(); // the item ticked itself
                CanvasKeys.toast(getValue(NAME) + ": " + refused.getMessage());
            }
        }
    }

    /** A switch as a command. Its state is read from the setting each time, so nothing has to keep it in step. */
    @SuppressWarnings("serial")
    static final class Toggle extends Change {
        private final transient BooleanSupplier get;
        private final transient Consumer<Boolean> set;

        Toggle(String name, BooleanSupplier _get, Consumer<Boolean> _set) {
            super(name);
            get = _get;
            set = _set;
        }

        boolean on() {
            return get.getAsBoolean();
        }

        void set(boolean on) {
            if (on != on())
                set.accept(on);
            follow();
        }

        @Override
        String change() {
            set.accept(!on());
            return getValue(NAME) + (on() ? ": on" : ": off");
        }
    }

    /** The menus' ticks and the HDR palette show what is now set, whoever set it. */
    public static void follow() {
        MenuModes.refreshTicks();
        ColourPaletteContent.refresh();
    }

    private static final Map<String, Supplier<List<Choice>>> CHOICES = new ConcurrentHashMap<>();

    /** The choices of the list command {@code id}, for the menu or the row that shows them all. */
    public static List<Choice> choices(String id) {
        ActionCatalog.register();
        return CHOICES.get(id).get();
    }

    /** Turn the switch {@code id} on or off, as its own command, its menu item and displaySet all do. */
    public static void set(String id, boolean on) {
        ActionCatalog.Entry e = ActionCatalog.get(id);
        if (e == null || !(e.action() instanceof Toggle t))
            throw new IllegalArgumentException("no switch '" + id + "'");
        t.set(on);
    }

    static void register(ActionCatalog.Registrar put) {
        // ---- the View menu's switches, in its order ----
        toggle(put, "toggleAutoResetView", "Reset View for New Layers", "View", DisplaySettings::getAutoResetView, DisplaySettings::setAutoResetView,
                "Frame the scene the way Reset View does when a layer's first frame arrives");
        toggle(put, "toggleWhiteBackground", "Use White Background", "View", () -> Display.whiteBackground, SettingCommands::whiteBackground,
                "Draw the picture on white instead of black");
        toggle(put, "toggleToolbar", "Show Toolbar", "View", ToolBar::isBarShown, ToolBar::setBarShown, "Show or hide the toolbar");
        toggle(put, "toggleToolbarText", "Show Toolbar Text", "View", ToolBar::isBarTextShown, ToolBar::setBarTextShown, "Names under the toolbar's icons, or the icons alone");
        toggle(put, "toggleStatusBar", "Show Status Bar", "View", MainFrame::isStatusBarShown, MainFrame::setStatusBarShown, "Show or hide the footer");
        toggle(put, "toggleClippedPixels", "Show Clipped Pixels", "View", () -> Display.showClipping, on -> {
            Display.setShowClipping(on);
            DisplayController.display();
        }, "Magenta where the display range is exceeded, green where it bottoms out");
        toggle(put, "togglePixelDensity", "Show Pixel Density", "View", PixelDensity::shown, on -> {
            PixelDensity.setShown(on);
            DisplayController.display();
        }, "Draw each image layer as log2 of its texels per screen pixel");
        toggle(put, "toggleDither", "Dither Colour Banding", "View", Display::isDitherEnabled, on -> {
            Display.setDitherEnabled(on);
            DisplayController.display();
        }, "Add one screen level of noise so a smooth gradient is not rounded into steps");
        toggle(put, "toggleHdrCanvas", "HDR Canvas", "View", HdrGain::canvasEnabled, on -> {
            HdrGain.setCanvasEnabled(on); // also parks the brightness at 1x, or restores it
            DisplayController.display();
        }, "Render into the display's extended range; takes effect the next time HelioFITS Studio starts");

        // ---- the View menu's short lists ----
        next(put, "nextHdrBrightness", "HDR Brightness", "View/HDR Brightness", SettingCommands::hdrBrightness, "How far over the SDR white the brightest data goes: the next of the View menu's stops");
        next(put, "nextHdrMapping", "HDR Mapping", "View/HDR Mapping", SettingCommands::hdrMapping, "How the picture is spread into the headroom: the next of the View menu's mappings");
        next(put, "nextHdrKnee", "HDR Knee", "View/HDR Knee", SettingCommands::hdrKnee, "Where the knee mappings start: the next of the View menu's choices");

        // ---- the toolbar ----
        tool(put, "toolPan", "Pan Tool", Interaction.Mode.PAN);
        tool(put, "toolRotate", "Rotate Tool", Interaction.Mode.ROTATE);
        tool(put, "toolAxis", "Axis Tool", Interaction.Mode.AXIS);
        toggle(put, "toggleAutoRefresh", "Refresh Automatically", "", ViewState::isRefresh, ViewState::setRefresh, "The toolbar's Refresh: keep the layers' newest data coming in");
        run(put, "sampSend", "Send Layers to SAMP", "", SampClient::notifyRequestData, "The toolbar's SAMP button: tell the other programs on the SAMP hub which layers are loaded");

        // ---- palettes and sidebar sections: opened, wherever each is docked ----
        open(put, "showHdr", "HDR", "HDR");
        open(put, "showGridSettings", "Grid Settings", "Grid");
        open(put, "showCamera", "Camera", "Camera");
        open(put, "showCompare", "Compare", "Compare");
        open(put, "showPizza", "Pizza", "Pizza");
        open(put, "showIdentify", "Identify", "Identify");
        open(put, "showAnnotation", "Annotation", "Annotation");
        open(put, "showTrackComet", "Track Comet", "Track comet");
        open(put, "showScene3D", "3D Scene", "3D Scene");
        open(put, "showOverlays", "Overlays", "Overlays");
        open(put, "showTimelineLayers", "Timeline Layers", "Timeline Layers");
        open(put, "showEventKnowledgebase", "Space Weather Event Knowledgebase", "Space Weather Event Knowledgebase");

        // ---- Playback and Recording ----
        next(put, "nextClock", "Playback Clock", "", SettingCommands::clocks, "The Clock row of Playback and Recording: which clock paces playback");
        recording(put, "toggleKeyframes", "Every Frame a Keyframe", MoviePanel::isAllIntra, 0, "No prediction between frames of an exported movie");
        recording(put, "toggleTimelinesStrip", "Include the Timelines Strip", MoviePanel::isTimelinesInRecording, 1, "Burn the timelines into the recording, under the picture");
        recording(put, "toggleBundleData", "Bundle Source Data with Export", ExportBundle::enabled, 2, "Write the local source files beside each export");
        recording(put, "toggleLiveChanges", "Record Live Changes", CanvasKeys::liveWhileRecording, 3, "Keep the canvas keys working while recording");

        // ---- the active layer's options ----
        toggle(put, "toggleSpacecraft", "Layer's Spacecraft", "", () -> Layers.getActiveImageLayer() instanceof ImageLayer l && ObserverModels.isShown(l), on -> spacecraft(),
                "Show the active layer's spacecraft as a 3D model at its position");
        toggle(put, "toggleOutsideView", "View from Outside", "", ObserverModels::isOutside, on -> ObserverModels.toggleOutside(activeLayer()),
                "Look down from solar north on the Sun and the active layer's observer; again to go back");
        next(put, "nextPixelSampling", "Pixel Sampling", "", SettingCommands::samplings, "How the active layer is drawn where it has more pixels than the screen: block mean or nearest sample");

        // ---- Projection ----
        next(put, "nextSurface", "Surface", "", SettingCommands::surfaces, "Where wide-field brightness is placed in depth, in Helioradial with Render in 3D and on the sky");
        toggle(put, "toggleSurfaceFrom", "Surface from the Image's Observer", "", Display::isSurfaceFromImage, on -> {
            Display.setSurfaceFromImage(on);
            DisplayController.display();
        }, "In the composed sky, measure the surface from the observer who took each image, or from the viewpoint");
        toggle(put, "toggleEachObserver", "Each Image at Its Observer", "", Display::isHelioradialPerObserver, on -> {
            Display.setHelioradialPerObserver(on);
            DisplayController.display();
        }, "In Helioradial with Render in 3D, place each image as its own observer saw it");
        toggle(put, "toggleObserverSky", "Project onto the Sky", "", () -> ViewState.getProjection() == MapMode.ObserverSky, SettingCommands::observerSky,
                "Draw the selected projection on the observer's sky, and back");

        // ---- Help ----
        run(put, "interactionGuide", "Interaction Guide...", "Help", MenuBar::openInteractionGuide, "What the mouse and the keys do on the picture");
        run(put, "timelineInteraction", "Timeline Interaction...", "Help", MenuBar::openTimelineGuide, "What the mouse and the keys do on the timelines");
        run(put, "showLog", "Show Log...", "Help", SettingCommands::showLog, "The log as it is now, for attaching to a report");
        run(put, "liveLog", "Live Log...", org.helioviewer.jhv.app.Platform.isMacOS() ? "Window" : "Help", () -> LogWindow.get().showDialog(), "The log as it is written");
        run(put, "reportClippedControls", "Report Clipped Controls", "Help", LayoutProbe::logReport, "List every control on screen that is narrower than it asked to be, into the log");
        run(put, "reportMissingTooltips", "Report Controls Without Tooltips", "Help", Tooltips::logReport, "List every control in the open windows that has no tooltip, into the log");
    }

    // ---- the kinds -----------------------------------------------------------------------------

    private static void toggle(ActionCatalog.Registrar put, String id, String name, String menu, BooleanSupplier get, Consumer<Boolean> set, String description) {
        put.put(id, new Toggle(name, get, set), menu.isEmpty() ? "" : menu + "/" + name, description);
    }

    private static void run(ActionCatalog.Registrar put, String id, String name, String menu, Runnable run, String description) {
        put.put(id, action(name, e -> run.run()), menu.isEmpty() ? "" : menu + "/" + name, description);
    }

    private static void open(ActionCatalog.Registrar put, String id, String name, String title) {
        put.put(id, action("Show " + name, e -> Palette.open(title)), "", "Open the " + name + " section, wherever it is docked");
    }

    private static void tool(ActionCatalog.Registrar put, String id, String name, Interaction.Mode mode) {
        put.put(id, action(name, e -> InputController.setMode(mode)), "", "Choose the toolbar's " + name.replace(" Tool", "") + " pointer tool");
    }

    private static void next(ActionCatalog.Registrar put, String id, String name, String menuPath, Supplier<List<Choice>> choices, String description) {
        CHOICES.put(id, choices);
        put.put(id, new Change("Next " + name) {
            @Override
            String change() {
                List<Choice> all = choices.get();
                int now = -1; // a value set by hand is none of them: the first is next
                for (int i = 0; i < all.size(); i++)
                    if (all.get(i).on().getAsBoolean())
                        now = i;
                Choice next = all.get((now + 1) % all.size());
                next.take().run();
                return name + ": " + next.label();
            }
        }, menuPath, description);
    }

    private static Action action(String name, Consumer<java.awt.event.ActionEvent> run) {
        return new AbstractAction(name) {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                run.accept(e);
            }
        };
    }

    /** One of the recording boxes, ticked in its pane so the pane shows it: {@code which} in the order recordingSet has them. */
    private static void recording(ActionCatalog.Registrar put, String id, String name, BooleanSupplier get, int which, String description) {
        toggle(put, id, name, "", get, on -> {
            if (ExportMovie.isRecording())
                throw new IllegalStateException("not while recording");
            Boolean[] box = new Boolean[4];
            box[which] = on;
            MoviePanel.getInstance().apply(null, null, null, null, box[0], box[1], box[2], null, box[3], null);
        }, description);
    }

    // ---- what they set -------------------------------------------------------------------------

    /** The layer the options on screen are for. Throws when none is loaded: then the active one is a placeholder that keeps the clock. */
    public static ImageLayer activeLayer() {
        ImageLayer layer = Layers.getActiveImageLayer();
        if (layer == null || !Layers.getImageLayers().contains(layer))
            throw new IllegalStateException("no image layer is loaded");
        return layer;
    }

    private static void whiteBackground(boolean on) {
        Display.whiteBackground = on;
        if (UIGlobals.isTimelineExport()) { // the timelines follow the canvas
            UIGlobals.timelineColors(org.helioviewer.jhv.app.Theme.current());
            UIGlobals.refreshThemed();
            org.helioviewer.jhv.timelines.draw.DrawController.drawRequest();
        }
        DisplayController.display();
    }

    private static void spacecraft() {
        ImageLayer layer = activeLayer();
        if (!ObserverModels.hasModel(layer)) {
            String observatory = ObserverModels.observatory(layer);
            throw new IllegalStateException("no 3D model for " + (observatory.isEmpty() ? "this layer's observatory" : observatory) + " yet: add one in the 3D Model Manager");
        }
        ObserverModels.toggle(layer, () -> Layers.fireLayerUpdated(layer));
    }

    /** The sky goes on top of the projection in force, and off it again: the palette's Project onto the sky. */
    public static void observerSky(boolean on) {
        if (on)
            Display.setSkyBase(ViewState.getProjection());
        ViewState.setProjection(on ? MapMode.ObserverSky : Display.getSkyBase());
    }

    private static List<Choice> hdrBrightness() {
        String[][] stops = {{"Off (1x)", "1"}, {"+1/2 stop (1.4x)", "1.41"}, {"+1 stop (2x)", "2"}, {"+1 1/2 stops (2.8x)", "2.83"},
                {"+2 stops (4x)", "4"}, {"Display maximum", "auto"}};
        return java.util.Arrays.stream(stops).map(s -> new Choice(s[0], () -> same(s[1], HdrGain.setting()), () -> {
            HdrGain.setSetting(s[1]);
            DisplayController.display();
        })).toList();
    }

    /** "2" and "2.0" are one brightness: a script's number is stored the second way. */
    private static boolean same(String a, String b) {
        return a.equals(b) || !a.equals("auto") && !b.equals("auto") && Double.parseDouble(a) == Double.parseDouble(b);
    }

    private static List<Choice> hdrMapping() {
        return java.util.Arrays.stream(HdrGain.Mode.values()).map(m -> new Choice(m.label, () -> m == HdrGain.mode(), () -> {
            HdrGain.setMode(m);
            DisplayController.display();
        })).toList();
    }

    private static List<Choice> hdrKnee() {
        return java.util.stream.DoubleStream.of(0.5, 0.75, 0.9).mapToObj(k -> new Choice("top " + Math.round((1 - k) * 100) + "% of the data",
                () -> Math.abs(k - HdrGain.knee()) < 1e-3, () -> {
            HdrGain.setKnee(k);
            DisplayController.display();
        })).toList();
    }

    private static List<Choice> clocks() {
        return java.util.Arrays.stream(Player.Clock.values()).map(c -> new Choice(c.toString(), () -> c == Player.getClock(), () -> MoviePanel.getInstance().selectClock(c))).toList();
    }

    private static List<Choice> samplings() {
        ImageLayer layer = activeLayer();
        return java.util.Arrays.stream(ImageProcessingSettings.Sampling.values()).map(s -> new Choice(s.toString(), () -> s == layer.getProcessingSettings().sampling(), () -> {
            layer.getProcessingSettings().setSampling(s);
            Layers.fireLayerUpdated(layer);
        })).toList();
    }

    /** Without the Thomson sphere while the viewpoint is a location: the two cannot coexist (ViewpointLayerOptions.enforceSurfaceExclusivity). */
    private static List<Choice> surfaces() {
        return java.util.Arrays.stream(SurfaceModel.values())
                .filter(m -> m != SurfaceModel.ThomsonSphere || org.helioviewer.jhv.layers.ViewpointLayerOptions.allowsThomsonSphere())
                .map(m -> new Choice(m.toString(), () -> m == Display.getSurfaceModel(), () -> {
                    Display.setSurfaceModel(m);
                    DisplayController.display();
                })).toList();
    }

    private static final AtomicReference<LogDialog> LOG = new AtomicReference<>();

    private static void showLog() {
        if (LOG.get() == null)
            LOG.set(new LogDialog());
        LOG.get().showDialog();
    }

    private SettingCommands() {}
}
