package org.helioviewer.jhv.gui.component;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.EnumMap;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;

import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.display.CMETracker;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.MapMode;
import org.helioviewer.jhv.display.SkyProjection;
import org.helioviewer.jhv.display.SurfaceModel;
import org.helioviewer.jhv.layers.ImageLayers;

import com.formdev.flatlaf.FlatClientProperties;

/**
 * The Projection palette's controls: the projection radios, Surface, Warp, Crop, Zoom, Disk,
 * Render in 3D with Reset view, and the Observer sky block.
 *
 * <p>Moved out of ToolBar.java unchanged (HS-8). They were instance members of the bar and are
 * instance members of the one ProjectionPaletteContent the bar owns, so nothing about their life
 * changed. ToolBar still owns the Palette ("Projection", a persisted title) and reaches in through
 * build(), modeStateChanged(), clearProjectionItems() and the three syncs its tick calls; this
 * class reaches back through its toolBar and ToolBar.projectionPaletteOpen().
 */
final class ProjectionPaletteContent {

    private static final int POPUP_SLIDER_WIDTH = 120; // ToolBar's value; private here, so never inlined across classes

    private final ToolBar toolBar; // the bar that owns the palette: selectProjection refreshes its toggles

    ProjectionPaletteContent(ToolBar _toolBar) {
        toolBar = _toolBar;
    }

    private final EnumMap<MapMode, javax.swing.JRadioButton> projectionItems = new EnumMap<>(MapMode.class);
    private JHVSlider warpLambdaSlider;
    private JHVSlider warpCropSlider;
    private JLabel warpLambdaValue;
    private JLabel warpCropValue;
    // CME tracking writes lambda / outer radius straight to Display; while it does, we mirror the
    // values into the sliders. Guarded so that programmatic move does not look like a manual one
    // and disengage the very tracking that caused it.
    private boolean syncingFromTracker;
    private boolean syncingFromKeys; // a key or a script moved warp, crop or the disk: the sliders follow and do not write back

    JPanel build() {
        JPanel content = new JPanel();
        content.setLayout(new javax.swing.BoxLayout(content, javax.swing.BoxLayout.PAGE_AXIS));
        ButtonGroup projectionGroup = new ButtonGroup();
        for (MapMode el : MapMode.values()) {
            // The sky is not one of these. It is the checkbox at the bottom of the palette, applied
            // last, on top of whichever of these is selected: see MapMode.hostsSky.
            if (el == MapMode.ObserverSky)
                continue;
            javax.swing.JRadioButton item = new javax.swing.JRadioButton(el.toString());
            item.setName("projection" + el.name());
            if (el == displayedProjection())
                item.setSelected(true);
            item.addActionListener(e -> selectProjection(el)); // api: viewSet.projection
            projectionGroup.add(item);
            // A BoxLayout positions each child by its own alignmentX, and JComponent's default is
            // centred. The rows below are panels that stretch to the full width, so only these
            // buttons -- narrow, and each a different width -- were left floating on the centre
            // line with a ragged left edge.
            item.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
            content.add(item);
            projectionItems.put(el, item);
        }
        content.add(new javax.swing.JSeparator());
        // The settings the Simplified interface folds into the "more settings" row at the foot
        MoreSettings more = new MoreSettings("projection");
        content.add(advanced(more, "nextSurface", () -> Display.getSurfaceModel() != SurfaceModel.PlaneOfSky, createSurfaceModelPanel()));
        content.add(advanced(more, "toggleSurfaceFrom", Display::isSurfaceFromImage, createSurfaceFromPanel()));
        content.add(createWarpLambdaPanel());
        content.add(createWarpCropPanel());
        content.add(createZoomPanel());
        content.add(advanced(more, "projectionDisk", () -> Display.getDiskScale() != Display.DEFAULT_DISK_SCALE, createDiskPanel()));
        content.add(createHelioradial3DPanel());
        more.add("toggleEachObserver", () -> !Display.isHelioradialPerObserver() && perObserverBox.isEnabled(), perObserverBox); // greyed, it acts on nothing
        MoreSettings.beta(Display::isJhvScale, jhvScaleBox);
        content.add(advanced(more, "toggleObserverSky", () -> ViewState.getProjection() == MapMode.ObserverSky, createSkyPanel())); // last, because it is applied last
        content.add(MoreSettings.wrap(more.row()));
        setSkyPanelEnabled(ViewState.getProjection() == MapMode.ObserverSky);
        surfaceModelToggle.setEnabled(ViewState.getProjection().usesSurfaceModel());
        showSliderRows();
        helioradial3DBox.setEnabled(ViewState.getProjection() == MapMode.Helioradial);
        CMETracker.addSolveListener(this::syncWarpSlidersFromTracker); // follow the tracked knob

        return content;
    }

    /** The row, wrapped: showSliderRows shows and hides some of them by projection, which is a separate question. */
    private static JPanel advanced(MoreSettings more, String id, java.util.function.BooleanSupplier inUse, JPanel row) {
        JPanel wrapper = MoreSettings.wrap(row);
        more.add(id, inUse, wrapper);
        return wrapper;
    }

    /** The projection the radio buttons show: while the sky is on, the one under it. */
    private static MapMode displayedProjection() {
        MapMode projection = ViewState.getProjection();
        return projection == MapMode.ObserverSky ? Display.getSkyBase() : projection;
    }

    // With the sky on, a radio changes what the sky is drawn on top of and the view stays in the
    // sky; one that cannot host it (MapMode.hostsSky) switches the sky off. The base change is
    // deferred through the transition like a projection switch, so the outgoing picture is still
    // there to fade from, and the palette follows once it has been applied.
    private void selectProjection(MapMode el) {
        org.helioviewer.jhv.app.Commands.selectProjection(el, toolBar::modeStateChanged); // the Warp, Crop, Disk and Surface controls follow the base
    }

    // Mirror the knob CME tracking is animating back into its slider, so the readout matches what
    // the projection is actually doing. Both directions go through the same value-to-tick pair the
    // slider itself uses, so the handle and the readout cannot disagree about which end is which.
    private void syncWarpSlidersFromTracker() {
        if (warpLambdaSlider == null || warpCropSlider == null)
            return;
        syncingFromTracker = true;
        try {
            if (CMETracker.getMode() != CMETracker.Mode.CROP) {
                warpLambdaSlider.setValue(warpLambdaToSlider(Display.getWarpLambda()));
                warpLambdaValue.setText(String.format("%.3f", Display.getWarpLambda()));
            }
            if (CMETracker.getMode() != CMETracker.Mode.WARP) {
                double radius = Display.getWarpOuterRadius();
                int t = cropRadiusToSlider(radius, Math.max(ImageLayers.getLargestRadialSize(), 2));
                warpCropSlider.setValue(t);
                warpCropValue.setText(t == CROP_SLIDER_AUTO ? "auto" : String.format("%.0f R☉", radius));
            }
        } finally {
            syncingFromTracker = false;
        }
    }

    // Right is a stronger warp, which is right-is-bigger: lambda towards -1 stretches the inner
    // corona outward, so structure near the Sun grows. Lambda runs the other way (1 is the exact
    // identity), hence the sign flip here rather than in Display, which keeps storing the physical
    // lambda so a saved session restores the same picture.
    static double sliderToWarpLambda(int t) {
        return -Math.clamp(t, -1000, 1000) / 1000.;
    }

    static int warpLambdaToSlider(double lambda) {
        return (int) Math.round(-Math.clamp(lambda, -1, 1) * 1000);
    }

    private JPanel createWarpLambdaPanel() {
        warpLambdaSlider = new JHVSlider(-1000, 1000, warpLambdaToSlider(ViewState.getWarpLambda()))
                .nominal(warpLambdaToSlider(1)) // double-click: the identity, as Reset view uses
                .animates("display.warpLambda");
        named(warpLambdaSlider, "projectionWarp", "Warp");
        warpLambdaSlider.setToolTipText("Warp strength (Box-Cox lambda) for warp projections: right stretches the inner corona outward, left is the unwarped view (available in Helioradial projections)");
        warpLambdaSlider.setPreferredSize(new Dimension(POPUP_SLIDER_WIDTH, warpLambdaSlider.getPreferredSize().height));
        JLabel label = new JLabel("Warp");
        warpLambdaValue = new JLabel(String.format("%.3f", ViewState.getWarpLambda()), JLabel.RIGHT);
        warpLambdaValue.setPreferredSize(new JLabel("-0.000").getPreferredSize());
        warpLambdaSlider.readout(warpLambdaValue);
        warpLambdaSlider.addChangeListener(e -> { // api: viewSet.warp_lambda
            if (syncingFromKeys)
                return;
            if (!syncingFromTracker && CMETracker.getMode() == CMETracker.Mode.WARP)
                CMETracker.stop(); // a manual move takes the wheel back, but only from the knob tracking drives
            ViewState.setWarpLambda(sliderToWarpLambda(warpLambdaSlider.getValue()));
            warpLambdaValue.setText(String.format("%.3f", ViewState.getWarpLambda()));
        });
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        panel.add(label, BorderLayout.LINE_START);
        panel.add(warpLambdaSlider, BorderLayout.CENTER);
        panel.add(warpLambdaValue, BorderLayout.LINE_END);
        return panel;
    }

    // ponytail: session-only knob -- not persisted in ViewState; add there if it earns it.
    // Crop: the projection's outer radius as a fraction of the loaded FOV, mapped in log
    // space from the full FOV (far left = auto) to 2 Rsun (far right). A radial crop: a
    // linear zoom-in independent of the lambda warp, tracking layer changes when at auto.
    private javax.swing.JCheckBox helioradial3DBox;

    // Off by default: the flat rendering is what the poster, the paper figures and every
    // screenshot show, so a default install reproduces them. 3D is for exploring.
    // Where a coronagraph line of sight is taken to have originated: a placement assumption, not a
    // measurement (see SurfaceModel), which moves radial positions by 6 to 40 percent across a
    // wide field. It sits here rather than under View because it is a projection choice, and it is
    // the only copy of the control -- two entry points would need syncing, and this one is beside
    // the warp knobs it interacts with.
    private JPanel createSurfaceModelPanel() {
        JToggleButton toggle = new JToggleButton(Display.getSurfaceModel().toString());
        toggle.setSelected(Display.getSurfaceModel() != SurfaceModel.PlaneOfSky);
        surfaceModelToggle = toggle;
        // All labels get the same width, so the button does not resize under the pointer when it
        // flips. That is the whole point of it being one button rather than a list: the surfaces
        // are worth comparing by cycling through them, and that only works if the control stays
        // where your cursor already is. The cycle is plane of sky, celestial sphere, Thomson
        // sphere: the two geometric references first, then the scattering placement.
        toggle.setPreferredSize(surfaceToggleSize(toggle));
        toggle.setName("projectionSurface");
        toggle.addActionListener(e -> { // api: nextSurface
            SurfaceModel[] cycle = SurfaceModel.values();
            SurfaceModel wanted = cycle[(Display.getSurfaceModel().ordinal() + 1) % cycle.length];
            // The other half of the Location/Thomson exclusivity; see
            // ViewpointLayerOptions.enforceSurfaceExclusivity for why they cannot coexist.
            if (wanted == SurfaceModel.ThomsonSphere
                    && !org.helioviewer.jhv.layers.ViewpointLayerOptions.allowsThomsonSphere()) {
                // Skip it rather than stay put, or the cycle could never get back to plane of sky.
                wanted = cycle[(wanted.ordinal() + 1) % cycle.length];
                org.helioviewer.jhv.app.Message.warn("Surface model",
                        "The Thomson sphere cannot be used while the active Viewpoint layer is set to a "
                                + "location: that puts the observer inside the field, and the sphere does not "
                                + "reach past the observer. Switch the Viewpoint layer to \"Observer at 1au\" "
                                + "or \"Heliosphere\", or turn the layer off.");
            }
            Display.setSurfaceModel(wanted);
            toggle.setSelected(wanted != SurfaceModel.PlaneOfSky);
            toggle.setText(wanted.toString());
            DisplayController.display();
        });

        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        panel.add(new JLabel("Surface"), BorderLayout.LINE_START);
        panel.add(toggle, BorderLayout.LINE_END);
        return panel;
    }

    /** Wide enough for whichever surface has the longer name, so the button never moves. */
    private static Dimension surfaceToggleSize(JToggleButton toggle) {
        String was = toggle.getText();
        int width = 0, height = 0;
        for (SurfaceModel model : SurfaceModel.values()) {
            toggle.setText(model.toString());
            Dimension d = toggle.getPreferredSize();
            width = Math.max(width, d.width);
            height = Math.max(height, d.height);
        }
        toggle.setText(was);
        return new Dimension(width, height);
    }

    private JToggleButton surfaceModelToggle;
    private JToggleButton surfaceFromToggle;

    private static String surfaceFromLabel(boolean fromImage) {
        return fromImage ? "Image observer" : "Viewpoint";
    }

    // Which observer the surface is measured from in the composed sky (Display.surfaceDistance).
    // One choice for the scene, not one per layer: the grid, the limb and the cursor are drawn
    // once, from one observer, so a per-layer choice could line up with at most one layer.
    private JPanel createSurfaceFromPanel() {
        JToggleButton toggle = new JToggleButton(surfaceFromLabel(Display.isSurfaceFromImage()), Display.isSurfaceFromImage());
        surfaceFromToggle = toggle;
        String was = toggle.getText();
        toggle.setText(surfaceFromLabel(true)); // the longer label, so the button never moves
        toggle.setPreferredSize(toggle.getPreferredSize());
        toggle.setText(was);
        toggle.setName("projectionSurfaceFrom");
        toggle.setToolTipText("Which observer the surface is measured from in the composed sky. Viewpoint: "
                + "every layer on one surface, matching the grid and limb. Image observer: each layer on the "
                + "surface of the observer who took it; the grid and limb follow the active layer.");
        toggle.addActionListener(e -> { // api: viewSet.surface_from_image
            Display.setSurfaceFromImage(toggle.isSelected());
            toggle.setText(surfaceFromLabel(toggle.isSelected()));
            DisplayController.display();
        });
        toggle.setEnabled(Display.skyComposeScale() != null);

        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        panel.add(new JLabel("Surface from"), BorderLayout.LINE_START);
        panel.add(toggle, BorderLayout.LINE_END);
        return panel;
    }

    /**
     * Say whether the Thomson sphere is currently costing you any of the field, and how much.
     *
     * <p>The mode stays selectable either way: greying it out was tried and locked it off in
     * precisely the wide-field, near-Sun views it is for. So this reports rather than refuses, and
     * rides the palette's existing tick because both inputs move with no event of their own -- the
     * observer distance drifts frame by frame during playback, the field changes as layers load.
     *
     * <p>It also keeps the toggle's own state honest, for the same reason: the surface can be
     * changed from outside this palette, and a toggle that says one thing while the picture shows
     * the other is worse than a stale tooltip.
     */
    void syncSurfaceModelToggle() {
        if (surfaceModelToggle == null)
            return;
        if (surfaceFromToggle != null) {
            // Only the composed sky measures a surface from an observer it could choose; a session
            // load can also flip the setting, so the toggle follows it here.
            boolean composes = Display.skyComposeScale() != null;
            if (surfaceFromToggle.isEnabled() != composes)
                surfaceFromToggle.setEnabled(composes);
            boolean fromImage = Display.isSurfaceFromImage();
            if (surfaceFromToggle.isSelected() != fromImage) {
                surfaceFromToggle.setSelected(fromImage);
                surfaceFromToggle.setText(surfaceFromLabel(fromImage));
            }
        }
        // Ridden on the tick rather than wired to a listener because two independent things enable
        // it, the projection and the 3D checkbox, and the checkbox changes it with no projection
        // change to hang a listener on.
        boolean acts = ViewState.getProjection().usesSurfaceModel();
        if (surfaceModelToggle.isEnabled() != acts)
            surfaceModelToggle.setEnabled(acts);
        if (!acts) {
            surfaceModelToggle.setText(Display.getSurfaceModel().toString());
            surfaceModelToggle.setToolTipText("Where wide-field brightness is placed in depth. Only "
                    + "Helioradial with \"Render in 3D\", or the sky projected over Helioradial, places "
                    + "the imagery on a surface; every other projection reconstructs it per pixel and "
                    + "never consults this.");
            return;
        }

        SurfaceModel current = Display.getSurfaceModel();
        // Something else can move this: a restored session, or the exclusivity rule dropping back
        // to plane of sky when the viewpoint moves inside the field.
        if (surfaceModelToggle.isSelected() != (current != SurfaceModel.PlaneOfSky))
            surfaceModelToggle.setSelected(current != SurfaceModel.PlaneOfSky);
        if (!current.toString().equals(surfaceModelToggle.getText()))
            surfaceModelToggle.setText(current.toString());

        double distance = org.helioviewer.jhv.opengl.GLRenderer.getDisplayedViewpoint().distance;
        double outer = Display.effectiveWarpOuterRadius();
        surfaceModelToggle.setToolTipText(current.canDescribe(distance, outer)
                ? "Where wide-field brightness is placed in depth. Click to cycle: plane of sky, celestial sphere, Thomson sphere."
                : String.format("Where wide-field brightness is placed in depth. The %s reaches only "
                        + "to %.0f R\u2609 here, so the field beyond that (out to %.0f R\u2609) "
                        + "is not shown while it is selected: the model cannot place it at any elongation.",
                        current.toString().toLowerCase(), current.reach(distance), outer));
    }

    private JPanel createHelioradial3DPanel() {
        helioradial3DBox = new javax.swing.JCheckBox("Render in 3D", Display.isHelioradial3D());
        helioradial3DBox.setName("projectionRender3d");
        helioradial3DBox.setToolTipText("Draw Helioradial as a rotatable surface instead of a flat face-on disk");
        // setHelioradial3D does the camera reset itself, the same way a projection change does.
        helioradial3DBox.addItemListener(e -> { // api: viewSet.render_3d
            Display.setHelioradial3D(helioradial3DBox.isSelected());
            refreshPerObserverBox();
        });
        perObserverBox = new javax.swing.JCheckBox("Each image at its observer", Display.isHelioradialPerObserver());
        perObserverBox.setName("projectionPerObserver");
        perObserverBox.setToolTipText("In 3D, place each image as its own observer saw it, so a Solar Orbiter or STEREO frame "
                + "stands at its real angle to an Earth-view one, as in Orthographic. Off: every image faces the viewpoint.");
        perObserverBox.addItemListener(e -> { // api: viewSet.each_observer
            Display.setHelioradialPerObserver(perObserverBox.isSelected());
            org.helioviewer.jhv.display.DisplayController.display();
        });
        refreshPerObserverBox();
        jhvScaleBox = new javax.swing.JCheckBox("JHelioviewer scale", Display.isJhvScale());
        jhvScaleBox.setName("projectionJhvScale");
        jhvScaleBox.setToolTipText("Place every radius where JHelioviewer's warp projections do: the disk at its true size, 1 over the field radius, "
                + "and the field out to the corner of the widest layer. With a wide field such as PUNCH the solar disk becomes very small. The Disk slider has nothing to act on while this is on. Leave Crop on auto to compare. (available in Helioradial projections)");
        jhvScaleBox.addItemListener(e -> { // api: viewSet.jhv_scale
            if (jhvScaleBox.isSelected() != Display.isJhvScale())
                Display.setJhvScale(jhvScaleBox.isSelected());
            showSliderRows(); // the Disk row goes and comes with it
            Palette.repackAll();
        });

        // Puts every control in this palette back to neutral in one press: warp off, crop wide
        // open, magnification 1x. "Warp off" is lambda = 1, NOT the app's start-up lambda of 0
        // -- 0 is the logarithmic member of the family and warps hard; 1 is the exact identity,
        // where the projection reduces to the unwarped view. Resetting to the start-up value
        // would leave the picture visibly warped, which is not what a reset can mean here.
        javax.swing.JButton resetView = new javax.swing.JButton("Reset view");
        resetView.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_ROUND_RECT);
        resetView.setToolTipText("Return warp, crop and zoom to their defaults");
        resetView.setName("projectionReset");
        resetView.addActionListener(e -> resetProjectionControls());

        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        JPanel boxes = new JPanel();
        boxes.setLayout(new javax.swing.BoxLayout(boxes, javax.swing.BoxLayout.PAGE_AXIS)); // a hidden box leaves no gap
        boxes.setOpaque(false);
        boxes.add(helioradial3DBox);
        boxes.add(perObserverBox);
        boxes.add(jhvScaleBox);
        panel.add(boxes, BorderLayout.LINE_START);
        panel.add(resetView, BorderLayout.LINE_END);
        jhvScaleNote.setVisible(false); // syncJhvScale shows it
        panel.add(jhvScaleNote, BorderLayout.PAGE_END);
        return panel;
    }

    private javax.swing.JCheckBox perObserverBox;
    private javax.swing.JCheckBox jhvScaleBox;
    private final JLabel jhvScaleNote = new JLabel("<html><body style='width:200px'>With a wide field such as PUNCH, the solar disk "
            + "becomes very small on this scale, as it does in JHelioviewer.");

    /** The setting can change from a script (viewSet.jhv_scale); the box follows it (ToolBar.paletteTick). */
    void syncJhvScale() {
        if (jhvScaleBox == null)
            return;
        jhvScaleBox.setSelected(Display.isJhvScale());
        // The disk's share follows the layers, the field and the crop, none of which this palette hears about.
        boolean tiny = ToolBar.projectionPaletteOpen() && ViewState.getProjection().usesWarpLambda() && Display.isJhvDiskTiny();
        if (tiny != jhvScaleNote.isVisible()) {
            jhvScaleNote.setVisible(tiny);
            Palette.repackAll();
        }
    }

    /** So can the disk, the third dimension and the images' observers: from a key or a script (ToolBar.paletteTick). */
    void syncDiskAnd3D() {
        if (diskSlider == null || helioradial3DBox == null || perObserverBox == null)
            return;
        int disk = diskScaleToSlider(Display.getDiskScale());
        if (diskSlider.getValue() != disk) {
            syncingFromKeys = true;
            try {
                diskSlider.setValue(disk);
            } finally {
                syncingFromKeys = false;
            }
            diskValue.setText(formatDiskScale(Display.getDiskScale()));
        }
        if (helioradial3DBox.isSelected() != Display.isHelioradial3D())
            helioradial3DBox.setSelected(Display.isHelioradial3D()); // sets what it already is, and greys the box below as it should
        if (perObserverBox.isSelected() != Display.isHelioradialPerObserver())
            perObserverBox.setSelected(Display.isHelioradialPerObserver());
    }

    private void refreshPerObserverBox() {
        if (perObserverBox == null)
            return;
        perObserverBox.setEnabled(ViewState.getProjection() == MapMode.Helioradial && Display.isHelioradial3D());
        perObserverBox.setSelected(Display.isHelioradialPerObserver());
    }

    // Tracking animates lambda / the crop frame by frame, so it has to let go before the
    // defaults are written or it would overwrite them on the next tick. The state is set
    // directly rather than by moving the sliders, because a slider already sitting at its
    // default fires no change event and would silently skip its half of the reset.
    private void resetProjectionControls() {
        org.helioviewer.jhv.app.Commands.resetScaling(); // warp off, crop auto, 1x: the defaults the / canvas key falls back to
        Display.setDiskScale(Display.DEFAULT_DISK_SCALE); // the shipped default, not the raw anchor
        if (diskSlider != null)
            diskSlider.setValue(diskScaleToSlider(Display.DEFAULT_DISK_SCALE));
        if (jhvScaleBox != null)
            jhvScaleBox.setSelected(false);

        syncingFromTracker = true; // the widgets are following state here, not driving it
        try {
            if (warpLambdaSlider != null) {
                warpLambdaSlider.setValue(warpLambdaToSlider(1)); // the identity is the left end now
                warpLambdaValue.setText(String.format("%.3f", 1.));
            }
            if (warpCropSlider != null) {
                warpCropSlider.setValue(CROP_SLIDER_AUTO);
                warpCropValue.setText("auto");
            }
        } finally {
            syncingFromTracker = false;
        }
        syncZoomSliderFromDisplay();
        DisplayController.display();
    }

    // Zoom: the viewport zoom the mouse wheel drives (Viewport.zoom), shown as a magnification
    // rather than as the raw factor, because the raw factor runs the other way -- it multiplies
    // the CAMERA WIDTH, so 2 means half size. Exposed mostly as an indicator: at extreme zoom
    // the imagery degrades, grids crowd and picking drifts, and with the wheel as the only
    // control there was nothing on screen that said how far in or out you actually were.
    private JHVSlider zoomSlider;
    private JLabel zoomValue;
    private boolean syncingZoom;

    private static final double ZOOM_LOG2_RANGE = 6; // 2^-6 .. 2^6, i.e. 1/64x .. 64x, 1x centred

    // Right is bigger, like every other slider in this palette: the right end magnifies, the left
    // end pulls back. Zoom and Crop are the pair that decides how much sky is on screen and they sit
    // one above the other, so a mismatch between them shows up at once as two sliders that undo each
    // other when dragged the same way.
    static double zoomSliderToMagnification(int t) {
        return Math.pow(2, (t / 1000. - 0.5) * 2 * ZOOM_LOG2_RANGE);
    }

    static int magnificationToZoomSlider(double magnification) {
        double t = 1000 * (0.5 + Math.log(magnification) / (Math.log(2) * 2 * ZOOM_LOG2_RANGE));
        return (int) Math.round(Math.clamp(t, 0, 1000));
    }

    private static String formatMagnification(double magnification) {
        return magnification >= 100 || magnification < 0.01
                ? String.format("%.0e×", magnification)
                : String.format(magnification < 10 ? "%.2f×" : "%.1f×", magnification);
    }

    private JHVSlider diskSlider;
    private JLabel diskValue;

    /**
     * The Observer Sky controls: which zenithal projection, how wide a field, and where it is aimed.
     *
     * <p>Grouped in one bordered block rather than added as three more loose sliders, because they
     * only mean anything together and only in one mode. The rest of this palette describes the
     * corona; this block describes where you are standing and which way you are looking.
     */
    private JPanel createSkyPanel() {
        skyProjectionBox = new javax.swing.JComboBox<>(SkyProjection.values());
        skyProjectionBox.setSelectedItem(Display.getSkyProjection());
        skyProjectionBox.setToolTipText(Display.getSkyProjection().tooltip());
        named(skyProjectionBox, "projectionSkyStyle", "Sky projection");
        skyProjectionBox.addActionListener(e -> {
            if (skyProjectionBox.getSelectedItem() instanceof SkyProjection projection) {
                skyProjectionBox.setToolTipText(projection.tooltip());
                // Through the transition rather than straight to Display: switching styles
                // replaces every pixel at once with nothing in motion, which is exactly the change
                // the crossfade exists for. Falls through to an immediate switch when the fade is
                // turned off in Settings.
                org.helioviewer.jhv.display.ProjectionTransition.requestChange(
                        () -> Display.setSkyProjection(projection));
            }
        });
        JPanel projectionRow = new JPanel(new BorderLayout());
        projectionRow.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        projectionRow.add(new JLabel("Sky"), BorderLayout.LINE_START);
        projectionRow.add(skyProjectionBox, BorderLayout.LINE_END);

        // The switch. A checkbox rather than a radio because the sky is applied LAST, on top of the
        // projection selected above: over Orthographic or HPC it is the sky as it is, over
        // Helioradial it is composed with that mode's radial scale, so the Warp, Crop and Disk
        // sliders and the Surface choice all reach the dome. Unticking returns to that projection.
        skyBox = new javax.swing.JCheckBox("Project onto the sky", ViewState.getProjection() == MapMode.ObserverSky);
        skyBox.setName("projectionSky");
        skyBox.setToolTipText("Draw the selected projection on the observer's sky, aimed and laid flat by the controls "
                + "below. Over Orthographic or HPC that is the sky as it is. Over Helioradial the dome shows the warped "
                + "corona: a dome angle is read as a Helioradial page radius and undone through its Box-Cox scale, so "
                + "the warp shows up as a change of angular scale with the field edge held still, and the Surface choice "
                + "decides where along each line of sight the radius is measured. Not available over Helioradial "
                + "Unrolled or Latitudinal, whose pages are not views of the sky.");
        skyBox.addActionListener(e -> org.helioviewer.jhv.gui.SettingCommands.observerSky(skyBox.isSelected())); // api: viewSet.observer_sky
        JPanel composeRow = new JPanel(new BorderLayout());
        composeRow.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        composeRow.add(skyBox, BorderLayout.LINE_START);

        skyFieldSlider = new JHVSlider(0, 1000, skyFieldToSlider(Display.getSkyFieldDegrees()))
                .nominal(skyFieldToSlider(Display.DEFAULT_SKY_FIELD));
        named(skyFieldSlider, "projectionSkyField", "Sky field");
        skyFieldSlider.setToolTipText("Angular radius of the view, centre of the picture to top edge. "
                + "180\u00b0 is the whole sky, and only azimuthal equidistant reaches it. Double-click to reset.");
        skyFieldSlider.setPreferredSize(new Dimension(POPUP_SLIDER_WIDTH, skyFieldSlider.getPreferredSize().height));
        skyFieldValue = new JLabel(formatSkyField(Display.getSkyFieldDegrees()), JLabel.RIGHT);
        skyFieldValue.setPreferredSize(new JLabel("-0.000").getPreferredSize());
        skyFieldSlider.addChangeListener(e -> {
            double degrees = sliderToSkyField(skyFieldSlider.getValue());
            Display.setSkyFieldDegrees(degrees);
            skyFieldValue.setText(formatSkyField(degrees));
            DisplayController.display();
        });
        JPanel fieldRow = new JPanel(new BorderLayout());
        fieldRow.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        fieldRow.add(new JLabel("Field"), BorderLayout.LINE_START);
        fieldRow.add(skyFieldSlider, BorderLayout.CENTER);
        fieldRow.add(skyFieldValue, BorderLayout.LINE_END);

        skyAimValue = new JLabel(formatSkyAim(), JLabel.RIGHT);
        skyAimValue.setToolTipText("Where the centre of the picture is pointing, as an offset from the Sun. "
                + "Drag in the view to look around.");
        // Round-rect: these two act on the view rather than settling the palette, so they should
        // not read as the affirmative button of a dialog.
        javax.swing.JButton aimAtSun = new javax.swing.JButton("Aim at Sun");
        aimAtSun.putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_ROUND_RECT);
        aimAtSun.setToolTipText("Put the Sun back at the centre of the picture");
        aimAtSun.setName("projectionAimAtSun");
        aimAtSun.addActionListener(e -> {
            Display.resetSkyLook();
            skyAimValue.setText(formatSkyAim());
            DisplayController.display();
        });
        JPanel aimRow = new JPanel(new BorderLayout());
        aimRow.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        aimRow.add(aimAtSun, BorderLayout.LINE_START);
        aimRow.add(skyAimValue, BorderLayout.LINE_END);

        skyPanel = new JPanel();
        skyPanel.setLayout(new javax.swing.BoxLayout(skyPanel, javax.swing.BoxLayout.PAGE_AXIS));
        skyPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder("Observer sky"),
                BorderFactory.createEmptyBorder(0, 4, 2, 4)));
        skyPanel.add(composeRow);
        skyPanel.add(projectionRow);
        skyPanel.add(fieldRow);
        skyPanel.add(aimRow);
        return skyPanel;
    }

    private JPanel skyPanel;
    private javax.swing.JCheckBox skyBox;
    private javax.swing.JComboBox<SkyProjection> skyProjectionBox;
    private JHVSlider skyFieldSlider;
    private JLabel skyFieldValue;
    private JLabel skyAimValue;

    // Greyed rather than hidden: the block would otherwise appear and disappear as the projection
    // list is stepped through, and a palette that changes height under the pointer is worse than
    // one with a section that is plainly not in use. Its Field slider is the exception, hidden
    // with the other sliders (showSliderRows), because a greyed slider read as a broken one.
    private void setSkyPanelEnabled(boolean enabled) {
        if (skyPanel == null)
            return;
        skyPanel.setEnabled(enabled);
        for (java.awt.Component row : skyPanel.getComponents()) {
            row.setEnabled(enabled);
            if (row instanceof java.awt.Container container)
                for (java.awt.Component c : container.getComponents())
                    c.setEnabled(enabled);
        }
        // The switch itself is live wherever the sky could be put on: on top of the selected
        // projection, or already on. Greyed only over the two pages that are not views of the sky.
        if (skyBox != null) {
            skyBox.setEnabled(enabled || ViewState.getProjection().hostsSky());
            skyBox.setSelected(enabled);
        }
    }

    // Log-spaced: the useful settings are bunched at the narrow end (a few degrees covers LASCO),
    // while the wide end is one gesture from all-sky.
    static double sliderToSkyField(int value) {
        double t = Math.clamp(value, 0, 1000) / 1000.;
        return Display.SKY_FIELD_MIN * Math.pow(Display.SKY_FIELD_MAX / Display.SKY_FIELD_MIN, t);
    }

    static int skyFieldToSlider(double degrees) {
        double t = Math.log(Math.clamp(degrees, Display.SKY_FIELD_MIN, Display.SKY_FIELD_MAX) / Display.SKY_FIELD_MIN)
                / Math.log(Display.SKY_FIELD_MAX / Display.SKY_FIELD_MIN);
        return (int) Math.round(Math.clamp(t, 0, 1) * 1000);
    }

    private static String formatSkyField(double degrees) {
        return degrees < 10 ? String.format("%.1f\u00b0", degrees) : String.format("%.0f\u00b0", degrees);
    }

    private static String formatSkyAim() {
        double lon = Math.toDegrees(Display.getSkyLookLon());
        double lat = Math.toDegrees(Display.getSkyLookLat());
        if (Math.abs(lon) < 0.05 && Math.abs(lat) < 0.05)
            return "on the Sun";
        return String.format("%+.1f\u00b0, %+.1f\u00b0", lon, lat);
    }

    /**
     * How much of the radial axis the solar disk gets, as a multiple of the nominal Box-Cox
     * anchor, separated from the warp exponent that used to decide it as a side effect.
     *
     * <p>Runs the same way as Warp, Crop and Zoom: further right is a bigger disk, because on those
     * three further right is a tighter field and so a larger apparent size.
     *
     * <p><b>No sentinel, deliberately.</b> A discrete "auto" position adjacent to a continuous
     * range is a discontinuity by construction: one pixel of travel would jump the disk from the
     * nominal share to the top of the range. Making 1.0 an ordinary value on the scale removes the
     * jump entirely, and it costs nothing, because 1.0 IS the automatic behaviour -- the anchor is
     * returned untouched there. Nominal therefore sits near the right rather than at it, about four
     * fifths of the way along, which is where log-spacing puts it between 0.05 and 2.
     *
     * <p>Logarithmic for the usual reason: a multiplier's useful travel is in ratios, so a linear
     * scale would give the whole range below 1.0 a tenth of the track.
     */
    private JPanel createDiskPanel() {
        diskSlider = new JHVSlider(0, 1000, diskScaleToSlider(Display.getDiskScale()))
                .nominal(diskScaleToSlider(Display.DEFAULT_DISK_SCALE)).animates("display.diskScale");
        named(diskSlider, "projectionDisk", "Disk");
        diskSlider.setToolTipText("Size of the solar disk as a multiple of the nominal Box-Cox warp: 1.00\u00d7 is the warp untouched, right is bigger, left is smaller. Double-click to return to nominal. (available in Helioradial projections)");
        diskSlider.setPreferredSize(new Dimension(POPUP_SLIDER_WIDTH, diskSlider.getPreferredSize().height));
        JLabel label = new JLabel("Disk");
        diskValue = new JLabel(formatDiskScale(Display.getDiskScale()), JLabel.RIGHT);
        diskSlider.readout(diskValue);
        diskValue.setPreferredSize(new JLabel("-0.000").getPreferredSize());
        diskSlider.addChangeListener(e -> { // api: viewSet.disk_scale
            if (syncingFromKeys)
                return;
            double scale = sliderToDiskScale(diskSlider.getValue());
            Display.setDiskScale(scale);
            diskValue.setText(formatDiskScale(scale));
        });
        // Double-click returns to nominal (the .nominal above): nominal is a specific value on a
        // log scale and landing on it by dragging is luck.

        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        panel.add(label, BorderLayout.LINE_START);
        panel.add(diskSlider, BorderLayout.CENTER);
        panel.add(diskValue, BorderLayout.LINE_END);
        return panel;
    }

    private static String formatDiskScale(double scale) {
        // Nominal is worth naming: it is the one value that leaves the warp exactly as it was.
        return Math.abs(scale - Display.DISK_SCALE_NOMINAL) < 5e-3
                ? "nominal" : String.format("%.2f\u00d7", scale);
    }

    // Log-spaced, MAX at the right so the disk grows rightward like Warp, Crop and Zoom.
    static double sliderToDiskScale(int value) {
        double t = Math.clamp(value, 0, 1000) / 1000.;
        return Display.DISK_SCALE_MIN * Math.pow(Display.DISK_SCALE_MAX / Display.DISK_SCALE_MIN, t);
    }

    static int diskScaleToSlider(double scale) {
        double t = Math.log(Math.clamp(scale, Display.DISK_SCALE_MIN, Display.DISK_SCALE_MAX) / Display.DISK_SCALE_MIN)
                / Math.log(Display.DISK_SCALE_MAX / Display.DISK_SCALE_MIN);
        return (int) Math.round(Math.clamp(t, 0, 1) * 1000);
    }

    private JPanel createZoomPanel() {
        zoomSlider = new JHVSlider(0, 1000, 500);
        named(zoomSlider, "projectionZoom", "Zoom");
        zoomSlider.setToolTipText("View magnification, running the same way as Crop: right magnifies, left pulls back. Far from 1× is where imagery softens and overlays crowd; double-click to recentre");
        zoomSlider.setPreferredSize(new Dimension(POPUP_SLIDER_WIDTH, zoomSlider.getPreferredSize().height));
        JLabel label = new JLabel("Zoom");
        zoomValue = new JLabel("1.00×", JLabel.RIGHT);
        zoomValue.setPreferredSize(new JLabel("-0.000").getPreferredSize());
        zoomSlider.addChangeListener(e -> { // api: viewSet.zoom
            if (syncingZoom)
                return;
            double zoom = 1 / zoomSliderToMagnification(zoomSlider.getValue());
            // Mirrors Zoom.zoom's fan-out: one viewport when they zoom separately, else all.
            if (Display.separateViewportZoom) {
                Display.getActiveViewport().zoom = zoom;
            } else {
                for (org.helioviewer.jhv.display.Viewport viewport : Display.getViewports())
                    viewport.zoom = zoom;
            }
            zoomValue.setText(formatMagnification(1 / zoom));
            DisplayController.display();
        });
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        panel.add(label, BorderLayout.LINE_START);
        panel.add(zoomSlider, BorderLayout.CENTER);
        panel.add(zoomValue, BorderLayout.LINE_END);
        return panel;
    }

    /** Put the Warp and Crop handles where the canvas keys left the values, without the sliders writing back a rounded value. */
    void syncWarpCropFromDisplay() {
        if (warpLambdaSlider == null || warpCropSlider == null)
            return;
        syncingFromKeys = true;
        try {
            int w = warpLambdaToSlider(Display.getWarpLambda());
            if (warpLambdaSlider.getValue() != w) {
                warpLambdaSlider.setValue(w);
                warpLambdaValue.setText(String.format("%.3f", Display.getWarpLambda()));
            }
            double radius = Display.getWarpOuterRadius();
            int t = cropRadiusToSlider(radius, Math.max(ImageLayers.getLargestRadialSize(), 2));
            if (warpCropSlider.getValue() != t) {
                warpCropSlider.setValue(t);
                warpCropValue.setText(radius <= 0 ? "auto" : String.format("%.0f R\u2609", radius));
            }
        } finally {
            syncingFromKeys = false;
        }
    }

    // Off-scale zooms (the wheel is unbounded, this slider is not) park the handle at the end
    // and let the number keep telling the truth.
    void syncZoomSliderFromDisplay() {
        if (zoomSlider == null || !ToolBar.projectionPaletteOpen())
            return;
        double zoom = Display.getActiveViewport().zoom;
        if (zoom <= 0)
            return;
        double magnification = 1 / zoom;
        syncingZoom = true;
        try {
            int t = magnificationToZoomSlider(magnification);
            if (zoomSlider.getValue() != t)
                zoomSlider.setValue(t);
            String text = formatMagnification(magnification);
            if (!text.equals(zoomValue.getText()))
                zoomValue.setText(text);
        } finally {
            syncingZoom = false;
        }
    }

    // Auto (no crop) sits at the LEFT end, because tightening the crop magnifies and this palette
    // runs right-is-bigger throughout. The sentinel is at the wide end of the continuous range, so
    // the tick beside it is the full field and there is no jump across it.
    static final int CROP_SLIDER_AUTO = 0;

    /** Slider tick to crop radius in solar radii, {@code full} being the loaded field; 0 means auto. */
    static double sliderToCropRadius(int t, double full) {
        if (t <= CROP_SLIDER_AUTO)
            return 0;
        return 2 * Math.pow(full / 2, 1 - Math.clamp(t, 0, 1000) / 1000.);
    }

    /** Inverse of {@link #sliderToCropRadius}, so a radius set elsewhere lands the handle on it. */
    static int cropRadiusToSlider(double radius, double full) {
        if (radius <= 0 || full <= 2)
            return CROP_SLIDER_AUTO;
        double t = 1000 * (1 - Math.log(Math.max(radius, 2) / 2) / Math.log(full / 2));
        return (int) Math.round(Math.clamp(t, 0, 1000));
    }

    private JPanel createWarpCropPanel() {
        warpCropSlider = new JHVSlider(0, 1000, CROP_SLIDER_AUTO).animates("display.warpOuterRadius");
        named(warpCropSlider, "projectionCrop", "Crop");
        warpCropSlider.setToolTipText("Circular crop, in solar radii: cuts the picture to a disc and frames that disc, without changing the warp. Zoom magnifies with no edge; leftmost is auto, no crop.");
        warpCropSlider.setPreferredSize(new Dimension(POPUP_SLIDER_WIDTH, warpCropSlider.getPreferredSize().height));
        JLabel label = new JLabel("Crop");
        warpCropValue = new JLabel("auto", JLabel.RIGHT);
        warpCropSlider.readout(warpCropValue);
        JLabel value = warpCropValue;
        value.setPreferredSize(new JLabel("-0.000").getPreferredSize());
        warpCropSlider.addChangeListener(e -> { // api: viewSet.crop_rsun
            if (syncingFromKeys)
                return;
            if (!syncingFromTracker && CMETracker.getMode() == CMETracker.Mode.CROP)
                CMETracker.stop(); // crop-mode tracking owns this slider; a manual move takes it back
            double radius = sliderToCropRadius(warpCropSlider.getValue(), Math.max(ImageLayers.getLargestRadialSize(), 2));
            Display.setWarpOuterRadius(radius); // 0 is auto: the full loaded FOV
            value.setText(radius <= 0 ? "auto" : String.format("%.0f R\u2609", radius));
            DisplayController.display();
        });
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        panel.add(label, BorderLayout.LINE_START);
        panel.add(warpCropSlider, BorderLayout.CENTER);
        panel.add(value, BorderLayout.LINE_END);
        return panel;
    }

    // A control's name for ActionCatalog.find and tours, and the label VoiceOver reads when it has no text of its own.
    private static void named(javax.swing.JComponent c, String id, String spoken) {
        c.setName(id);
        String now = c.getAccessibleContext().getAccessibleName();
        if (now == null || now.isEmpty())
            c.getAccessibleContext().setAccessibleName(spoken);
    }

    /** ToolBar.modeStateChanged's projection half, unchanged, called from there at the same point. */
    void modeStateChanged() {
        javax.swing.JRadioButton activeProjection = projectionItems.get(displayedProjection());
        if (activeProjection != null)
            activeProjection.setSelected(true);
        if (warpLambdaSlider != null) {
            // Following state, not a manual move: unguarded, a projection change that arrived after a
            // Track button engaged (Helioradial is switched to on engage) stopped the tracking at once (2026-12-04).
            syncingFromTracker = true;
            try {
                warpLambdaSlider.setValue(warpLambdaToSlider(ViewState.getWarpLambda()));
            } finally {
                syncingFromTracker = false;
            }
        }
        showSliderRows();
        // Enabled state has to be refreshed on every projection change, not just set once when
        // the palette is built: a palette constructed while another projection was selected
        // would otherwise stay disabled for the life of the window.
        if (helioradial3DBox != null) {
            helioradial3DBox.setEnabled(ViewState.getProjection() == MapMode.Helioradial);
            helioradial3DBox.setSelected(Display.isHelioradial3D());
        }
        refreshPerObserverBox();
        setSkyPanelEnabled(ViewState.getProjection() == MapMode.ObserverSky);
        if (warpLambdaValue != null)
            warpLambdaValue.setText(String.format("%.3f", ViewState.getWarpLambda()));
        Palette.repackAll(); // rows came or went; the window follows rather than keeping a hole
    }

    // Hidden rather than greyed: in use, a greyed slider read as a broken app, not as one this
    // projection ignores. The whole row goes, label and readout with it. The disk scale is a
    // multiplier on the Box-Cox limb anchor, so it has nothing to act on wherever the warp itself
    // does not: same condition, not a similar one.
    private void showSliderRows() {
        MapMode projection = ViewState.getProjection();
        showRow(warpLambdaSlider, projection.usesWarpLambda());
        showRow(diskSlider, projection.usesWarpLambda() && !Display.isJhvScale());
        if (jhvScaleBox != null)
            jhvScaleBox.setEnabled(projection.usesWarpLambda());
        showRow(warpCropSlider, projection.usesWarpCrop());
        showRow(skyFieldSlider, projection == MapMode.ObserverSky);
    }

    private static void showRow(JHVSlider slider, boolean shown) {
        if (slider != null && slider.getParent() != null)
            slider.getParent().setVisible(shown); // JComponent.setVisible revalidates and repaints
    }

    /** ToolBar.createNewToolBar forgot the radios on every rebuild of the bar; it still does, through here. */
    void clearProjectionItems() {
        projectionItems.clear();
    }

    /** The aim moves by dragging in the view, which this palette never hears about (ToolBar.paletteTick). */
    void syncSkyAim() {
        if (skyAimValue != null && ToolBar.projectionPaletteOpen())
            skyAimValue.setText(formatSkyAim());
    }
}
