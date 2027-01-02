package org.helioviewer.jhv.gui.component;

import java.awt.event.KeyEvent;

import javax.annotation.Nullable;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.ButtonGroup;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.app.Theme;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.HdrGain;
import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.gui.Actions;
import org.helioviewer.jhv.gui.DesktopIntegration;
import org.helioviewer.jhv.gui.PresentationMode;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.dialog.AboutDialog;
import org.helioviewer.jhv.gui.dialog.LogDialog;
import org.helioviewer.jhv.gui.dialog.LogWindow;
import org.helioviewer.jhv.gui.dialog.SettingsDialog;
import org.helioviewer.jhv.gui.dialog.TextDialog;
import org.helioviewer.jhv.gui.dialog.ThemeDialog;

// Menu bar of the main window
@SuppressWarnings("serial")
public final class MenuBar extends JMenuBar {

    private static final java.util.concurrent.atomic.AtomicReference<javax.swing.Action> SETTINGS = new java.util.concurrent.atomic.AtomicReference<>();

    /** Open the Settings dialog (Preferences on a Mac), from anywhere; nothing until the menu bar exists. */
    public static void openSettings() {
        javax.swing.Action settings = SETTINGS.get();
        if (settings != null)
            settings.actionPerformed(null);
    }


    private static final java.util.concurrent.atomic.AtomicReference<SettingsDialog> SETTINGS_DIALOG = new java.util.concurrent.atomic.AtomicReference<>();

    /** Open Settings on the named tab (Keybindings Manager); nothing until the menu bar exists. */
    public static void openSettingsTab(String title) {
        SettingsDialog dialog = SETTINGS_DIALOG.get();
        if (dialog == null)
            return;
        dialog.selectTab(title);
        dialog.showDialog();
    }

    /** Open Settings on the Keybindings Manager with only what Simplified hides in it; nothing until the menu bar exists. */
    public static void openHiddenControls() {
        SettingsDialog dialog = SETTINGS_DIALOG.get();
        if (dialog != null)
            dialog.showHiddenControls();
    }

    private JMenu layersMenu;

    public JMenu getLayersMenu() {
        return layersMenu;
    }

    /**
     * Everything the toolbar is not showing, and the way to change what that is.
     *
     * <p>Rebuilt every time it opens, and holding the toolbar's OWN controls rather than stand-ins
     * for them. Both halves matter. The bar is recreated whenever its contents or its display mode
     * change, so a component captured once would soon belong to a toolbar that no longer exists;
     * and a stand-in menu item could not show a toggle's pressed state, which for Track, Corona,
     * Differential and Multiview is most of what the control is.
     *
     * @param settings the Settings item, where this menu is its home. Null on macOS, where it
     *                 belongs in the application menu and is installed as the preferences handler.
     */
    private static JMenu buildToolsMenu(@Nullable Actions.ShowDialog settings) {
        JMenu toolsMenu = new JMenu("Tools");
        toolsMenu.setMnemonic(KeyEvent.VK_T);
        toolsMenu.addMenuListener(new javax.swing.event.MenuListener() {
            @Override
            public void menuSelected(javax.swing.event.MenuEvent e) {
                toolsMenu.removeAll();
                // Every tool, at the top, whether or not it is on the bar: this menu is the
                // inventory. Rebuilt on each open because both the list and the toggles' states
                // move underneath it.
                java.util.Set<String> onBar = ToolBar.shownIds();
                java.util.Set<String> away = org.helioviewer.jhv.gui.InterfaceMode.silent() ? ToolBar.awayIds() : java.util.Set.of();
                for (ToolBar.Tool tool : ToolBar.allTools())
                    if (!away.contains(tool.id()))
                        toolsMenu.add(toolItem(tool, onBar.contains(tool.id())));
                // Nothing else: the managers (Toolbar included) are in the Managers menu and Find
                // CMEs / Find Comets are in Layers. Settings stays here off macOS, which has no
                // application menu to hold it.
                if (settings != null) {
                    toolsMenu.addSeparator();
                    toolsMenu.add(settings);
                }
            }

            @Override public void menuDeselected(javax.swing.event.MenuEvent e) {}
            @Override public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        return toolsMenu;
    }

    /**
     * Show the tool's keyboard shortcut, taken from the very listener that will run.
     *
     * <p>Not a second table of shortcuts. A toolbar button is wired to the same Action the File and
     * View menus carry, and that Action already states its ACCELERATOR_KEY, so the shortcut is read
     * off the button rather than written down again somewhere that could disagree with it. A tool
     * driven by a lambda instead of an Action has no shortcut to show, and shows none.
     *
     * <p>The keystroke is then bound twice, here and on the menu item that owns the Action. Both
     * bindings invoke the same Action, so whichever Swing picks does the same thing; the cost of
     * the duplicate is that it exists, and the alternative is a menu that hides shortcuts the
     * application does have.
     */
    private static void setShortcut(JMenuItem item, javax.swing.AbstractButton button) {
        for (java.awt.event.ActionListener listener : button.getActionListeners())
            if (listener instanceof javax.swing.Action action
                    && action.getValue(javax.swing.Action.ACCELERATOR_KEY) instanceof javax.swing.KeyStroke key) {
                item.setAccelerator(key);
                return;
            }
    }

    /**
     * One tool as an entry in the Tools menu.
     *
     * <p>Swing gives a component one parent, so a tool that is on the toolbar cannot also be in
     * this menu. It appears as an item that clicks the real control instead, and a toggle appears
     * as a checkbox reading the real button, so the menu can never claim a state the bar disagrees
     * with. A tool that is NOT on the bar is handed over as itself: nothing else holds that
     * control, the menu is where it lives, and its pressed state is then simply its own.
     *
     * <p>The exception is the two split buttons, More and Rotate View 90. A SplitButton is a
     * JPanel rather than an AbstractButton, so there is no click to forward, and its whole content
     * is a dropdown anchored to itself: it has to be present somewhere to open one. On the bar,
     * the item opens that dropdown where the button is. Off it, the button comes here bodily, as
     * every hidden tool used to.
     */
    private static java.awt.Component toolItem(ToolBar.Tool tool, boolean onBar) {
        javax.swing.JComponent comp = tool.comp();
        if (comp instanceof javax.swing.AbstractButton button) {
            JMenuItem item = button instanceof javax.swing.JToggleButton
                    ? new javax.swing.JCheckBoxMenuItem(tool.label(), button.isSelected())
                    : new JMenuItem(tool.label());
            item.addActionListener(e -> button.doClick());
            item.setIcon(tool.icon());
            item.setToolTipText(tool.tip());
            setShortcut(item, button);
            return item;
        }
        if (onBar && comp instanceof SplitButton split) {
            JMenuItem item = new JMenuItem(tool.label());
            item.setIcon(tool.icon());
            item.setToolTipText(tool.tip());
            // After this menu has closed, or the two popups fight over who is showing.
            item.addActionListener(e -> javax.swing.SwingUtilities.invokeLater(
                    () -> split.getPopupMenu().show(split, 0, split.getHeight())));
            return item;
        }
        return comp;
    }

    // The catalogued action for an id (HS-8). An unknown id is a programming error, caught by
    // ActionCatalogCheck, which reads every id this file names.
    private static javax.swing.Action catalogAction(String id) {
        ActionCatalog.Entry entry = ActionCatalog.get(id);
        if (entry == null)
            throw new IllegalStateException("no catalogued action " + id);
        return entry.action();
    }

    // A catalogued action as a menu item named by its id, so ActionCatalog.find, help search and tours reach it.
    private static JMenuItem catalogItem(JMenu menu, String id) {
        JMenuItem item = menu.add(catalogAction(id));
        item.setName(id);
        return item;
    }

    /** An item of a beta feature: marked, and there only with Beta Features on, or while {@code inUse}. */
    private static void betaItem(JMenu menu, String id, java.util.function.BooleanSupplier inUse) {
        MenuModes.beta(catalogItem(menu, id), inUse);
    }

    public MenuBar(ToolBar toolBar, StatusPanel statusPanel) {
        JMenu fileMenu = new JMenu("File");
        fileMenu.setMnemonic(KeyEvent.VK_F);
        // The layer-creation items upstream keeps here live in the Layers menu below.
        catalogItem(fileMenu, "newSession");
        catalogItem(fileMenu, "openSession");
        catalogItem(fileMenu, "newFromTemplate"); // HS-25
        fileMenu.add(buildOpenRecentMenu());
        catalogItem(fileMenu, "closeWindow");
        fileMenu.addSeparator();
        catalogItem(fileMenu, "saveSession");
        catalogItem(fileMenu, "saveSessionAs");
        catalogItem(fileMenu, "saveAsTemplate"); // HS-25
        catalogItem(fileMenu, "exportSessionWithData");
        catalogItem(fileMenu, "shareScene"); // catalogued under File since HS-16, never added here until the tours named it
        catalogItem(fileMenu, "quickShare");
        catalogItem(fileMenu, "datasetFolders"); // HS-16
        catalogItem(fileMenu, "revertToSaved");
        fileMenu.addSeparator();
        catalogItem(fileMenu, "setDefaultSession");
        catalogItem(fileMenu, "clearDefaultSession");
        fileMenu.addSeparator();
        catalogItem(fileMenu, "savePreferences");
        catalogItem(fileMenu, "loadPreferences");
        fileMenu.addSeparator();
        catalogItem(fileMenu, "reloadSources");
        catalogItem(fileMenu, "copyProvenance");
        catalogItem(fileMenu, "openExportsFolder");
        catalogItem(fileMenu, "openExportRecord");
        catalogItem(fileMenu, "migrateSidecars");
        if (!Platform.isMacOS()) {
            catalogItem(fileMenu, "newWindow"); // no Window menu off macOS
        }

        if (Platform.isMacOS()) {
            // Honor the quit response so a cancelled quit reports back to macOS as refused
            // ("<app> blocked shutdown") instead of hanging or forcing.
            DesktopIntegration.setQuitHandler((e, response) -> {
                if (org.helioviewer.jhv.app.ExitHooks.exitProgram())
                    response.performQuit();
                else
                    response.cancelQuit();
            });
        } else {
            fileMenu.addSeparator();
            catalogItem(fileMenu, "quit");
        }
        add(fileMenu);

        JMenu editMenu = new JMenu("Edit");
        editMenu.setMnemonic(KeyEvent.VK_E);
        catalogItem(editMenu, "undo");
        catalogItem(editMenu, "redo");
        editMenu.addSeparator();
        catalogItem(editMenu, "paste");
        catalogItem(editMenu, "copyFrame");
        editMenu.addSeparator();
        // Rubbing out what you drew is an edit of the scene, not a way of looking at it. It sat
        // in View because Annotation used to live on the toolbar's More menu and this was the
        // only other place it could be reached from.
        catalogItem(editMenu, "clearAnnotations");
        add(editMenu);

        JMenu viewMenu = new JMenu("View");
        viewMenu.setMnemonic(KeyEvent.VK_V);
        catalogItem(viewMenu, "zoomOne");
        catalogItem(viewMenu, "zoomFit");
        catalogItem(viewMenu, "zoomTimelineFit");
        catalogItem(viewMenu, "zoomIn");
        catalogItem(viewMenu, "zoomOut");
        catalogItem(viewMenu, "resetAxis");
        catalogItem(viewMenu, "resetCamera");
        catalogItem(viewMenu, "viewFromEarth");
        catalogItem(viewMenu, "toggleGrid");
        for (String id : new String[]{"toggleTracking", "toggleDiffRotation", "toggleCorona", "toggleMultiview"})
            catalogItem(viewMenu, id);

        JCheckBoxMenuItem autoReset = new JCheckBoxMenuItem("Reset View for New Layers",
                org.helioviewer.jhv.app.DisplaySettings.getAutoResetView());
        autoReset.setToolTipText("Frame the scene the way Reset View does when a layer's first frame arrives, "
                + "instead of leaving it framed for whatever was loaded before");
        autoReset.addItemListener(e -> org.helioviewer.jhv.app.DisplaySettings.setAutoResetView(autoReset.getState())); // api: displaySet.auto_reset_view
        viewMenu.add(autoReset);

        viewMenu.addSeparator();

        JCheckBoxMenuItem separateMultiviewZoom = new JCheckBoxMenuItem(catalogAction("separateMultiviewZoom"));
        separateMultiviewZoom.setName("separateMultiviewZoom");
        separateMultiviewZoom.setState(Display.separateViewportZoom);
        viewMenu.add(separateMultiviewZoom);

        JCheckBoxMenuItem fitNewMultiviewLayers = new JCheckBoxMenuItem(catalogAction("fitNewMultiviewLayers"));
        fitNewMultiviewLayers.setName("fitNewMultiviewLayers");
        fitNewMultiviewLayers.setState(org.helioviewer.jhv.app.DisplaySettings.getFitNewMultiviewLayers());
        viewMenu.add(fitNewMultiviewLayers);

        JCheckBoxMenuItem white = new JCheckBoxMenuItem("Use White Background");
        white.addItemListener(e -> { // api: displaySet.white_background
            Display.whiteBackground = white.getState();
            if (UIGlobals.isTimelineExport()) { // the timelines follow the canvas
                UIGlobals.timelineColors(Theme.current());
                UIGlobals.refreshThemed();
                org.helioviewer.jhv.timelines.draw.DrawController.drawRequest();
            }
            DisplayController.display();
        });
        viewMenu.add(white);

        viewMenu.addSeparator();

        JCheckBoxMenuItem showToolbar = new JCheckBoxMenuItem("Show Toolbar", toolBar.isVisible());
        showToolbar.addItemListener(e -> toolBar.setToolbarVisible(showToolbar.getState())); // api: displaySet.toolbar
        viewMenu.add(showToolbar);

        JCheckBoxMenuItem showToolbarText = new JCheckBoxMenuItem("Show Toolbar Text", toolBar.isTextVisible());
        showToolbarText.addItemListener(e -> toolBar.setTextVisible(showToolbarText.getState())); // api: displaySet.toolbar_text
        viewMenu.add(showToolbarText);

        JCheckBoxMenuItem showStatusBar = new JCheckBoxMenuItem("Show Status Bar", statusPanel.isVisible());
        showStatusBar.addItemListener(e -> statusPanel.setStatusBarVisible(showStatusBar.getState())); // api: displaySet.status_bar
        viewMenu.add(showStatusBar);
        // The cursor identifier's switches sit with the footer's own setting (Gilly, 2026-11-07)
        for (String id : new String[]{"identifyUnderCursor", "identifyTooltip", "identifyStars"}) {
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(catalogAction(id));
            item.setName(id);
            viewMenu.add(item);
        }
        catalogItem(viewMenu, "identifyFindBody");

        // Fold or show a section by its number: Ctrl+1..9 on the left, Alt+1..9 on the right (Option and Shift+Option on a Mac), 0 collapses all in three presses
        viewMenu.add(PanelKeys.menu(false));
        viewMenu.add(PanelKeys.menu(true));
        // The sidebars and the timeline themselves: Cmd+[ Cmd+] Cmd+\ (LayoutKeys)
        LayoutKeys.addLayoutItems(viewMenu);
        PanelKeyHint.install(); // hold Ctrl or Option alone: that side's numbers turn bold
        CommandKeys.install(); // the section and layout keys reach their commands ahead of the system menu bar

        viewMenu.addSeparator();

        JCheckBoxMenuItem clipping = new JCheckBoxMenuItem("Show Clipped Pixels", Display.showClipping);
        clipping.setToolTipText("Magenta where the display range is exceeded, green where it bottoms out. Flat regions that stay unflagged were already flat in the data.");
        clipping.addItemListener(e -> { // api: displaySet.show_clipping
            Display.setShowClipping(clipping.getState());
            ColourPaletteContent.refresh(); // the Colour palette carries the same switch
            DisplayController.display();
        });
        clippingItem = clipping;
        viewMenu.add(clipping);

        JCheckBoxMenuItem density = new JCheckBoxMenuItem("Show Pixel Density", org.helioviewer.jhv.display.PixelDensity.shown());
        density.setToolTipText("Draw each image layer as log2 of its texels per screen pixel: red where texels are skipped, "
                + "blue where they repeat, white at one each. Grey marks the rim where the number is unreliable.");
        density.addItemListener(e -> { // api: displaySet.pixel_density
            org.helioviewer.jhv.display.PixelDensity.setShown(density.getState());
            DisplayController.display();
        });
        DENSITY_ITEM.set(density);
        viewMenu.add(density);

        JCheckBoxMenuItem dither = new JCheckBoxMenuItem("Dither Colour Banding", Display.isDitherEnabled());
        dither.setToolTipText("Add one screen level of noise before the colour table, so a smooth gradient is "
                + "not rounded into steps by the 8-bit display. It cannot touch banding that is already in the "
                + "data: a stretched 8-bit browse product has lost that detail before it arrives.");
        dither.addItemListener(e -> { // api: displaySet.dither
            Display.setDitherEnabled(dither.getState());
            DisplayController.display();
        });
        viewMenu.add(dither);

        JCheckBoxMenuItem hdrCanvas = new JCheckBoxMenuItem("HDR Canvas", HdrGain.canvasEnabled());
        hdrCanvas.setToolTipText("Render image layers into the display's extended range, so the corona can be "
                + "brighter than the window. Needs an EDR display; takes effect the next time HelioFITS Studio starts.");
        hdrCanvas.addItemListener(e -> { // api: displaySet.hdr_canvas
            HdrGain.setCanvasEnabled(hdrCanvas.getState()); // also parks the brightness at 1x, or restores it
            DisplayController.display();
        });
        viewMenu.add(hdrCanvas);

        JMenu hdrBrightness = new JMenu("HDR Brightness");
        hdrBrightness.setToolTipText("How far over the SDR white the brightest data goes, in photographic stops. "
                + "Never more than the display offers at its current brightness; Maximum uses all of it.");
        ButtonGroup gainGroup = new ButtonGroup();
        String[][] stops = {{"Off (1x)", "1"}, {"+1/2 stop (1.4x)", "1.41"}, {"+1 stop (2x)", "2"}, {"+1 1/2 stops (2.8x)", "2.83"},
                {"+2 stops (4x)", "4"}, {"Display maximum", "auto"}};
        for (String[] stop : stops) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(stop[0], stop[1].equals(HdrGain.setting()));
            item.addActionListener(e -> { // api: displaySet.hdr_brightness
                HdrGain.setSetting(stop[1]);
                DisplayController.display();
            });
            gainGroup.add(item);
            hdrBrightness.add(item);
        }
        viewMenu.add(hdrBrightness);

        JMenu hdrMapping = new JMenu("HDR Mapping");
        hdrMapping.setToolTipText("Linear scales the whole image into the headroom. The knee modes leave everything "
                + "below the knee as it is and expand only the highlights; soft rolls into it without a visible break.");
        ButtonGroup modeGroup = new ButtonGroup();
        for (HdrGain.Mode mode : HdrGain.Mode.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(mode.label, mode == HdrGain.mode());
            item.addActionListener(e -> { // api: displaySet.hdr_mapping
                HdrGain.setMode(mode);
                DisplayController.display();
            });
            modeGroup.add(item);
            hdrMapping.add(item);
        }
        viewMenu.add(hdrMapping);

        JMenu hdrKnee = new JMenu("HDR Knee");
        hdrKnee.setToolTipText("Where the knee modes start expanding, as a fraction of the data range that feeds the colour table.");
        ButtonGroup kneeGroup = new ButtonGroup();
        for (double k : new double[]{0.5, 0.75, 0.9}) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem("top " + Math.round((1 - k) * 100) + "% of the data", Math.abs(k - HdrGain.knee()) < 1e-3);
            item.addActionListener(e -> { // api: displaySet.hdr_knee
                HdrGain.setKnee(k);
                DisplayController.display();
            });
            kneeGroup.add(item);
            hdrKnee.add(item);
        }
        viewMenu.add(hdrKnee);

        viewMenu.addSeparator();
        JCheckBoxMenuItem simplified = new JCheckBoxMenuItem(catalogAction("simplifiedInterface"));
        simplified.setName("simplifiedInterface");
        viewMenu.add(simplified);
        viewMenu.add(themeMenu());
        viewMenu.add(catalogAction("displaySettings")); // beside Theme: how the app looks, in one place
        viewMenu.add(LayoutKeys.scaleMenu()); // Cmd+Shift+= - 0, live

        viewMenu.addSeparator();
        // Presentation stays: it is a way of looking at the scene rather than a thing to work on
        // it with. The five palette items that used to follow it are gone, not moved -- the Tools
        // menu lists every toolbar tool, and Projection, HDR, Fourier, Grid and Camera are five of
        // them, so those lines were a second copy that could drift out of step with the first.
        catalogItem(viewMenu, "present");
        viewMenu.add(presentationMenu());

        add(viewMenu);

        // Layer/timeline creation, gathered from File into their own menu. EVEPlugin inserts
        // "New Timeline…"/"Open Timeline…" at indices 5/6 (see EVEPlugin.installGUI).
        layersMenu = new JMenu("Layers");
        layersMenu.setMnemonic(KeyEvent.VK_L);
        // Grouped by what the layer actually carries, because that is the choice that decides how
        // much of the measurement survives: a JP2 from Helioviewer is an 8-bit browse product,
        // where a native FITS is the calibrated one. Same missions, different data.
        catalogItem(layersMenu, "newJp2Layer");
        catalogItem(layersMenu, "newSynopticLayer");
        layersMenu.addSeparator();
        catalogItem(layersMenu, "newPunchLayer");
        catalogItem(layersMenu, "punchLatest");
        catalogItem(layersMenu, "newSoarLayer");
        catalogItem(layersMenu, "newAspiicsLayer");
        layersMenu.addSeparator();
        catalogItem(layersMenu, "newPointCloudLayer");
        catalogItem(layersMenu, "openImageLayer");
        catalogItem(layersMenu, "openModel");
        catalogItem(layersMenu, "duplicateLayer"); // HS-11
        catalogItem(layersMenu, "sendToPython");
        catalogItem(layersMenu, "pythonArray");
        betaItem(layersMenu, "timeHeight", () -> false); // HS-14
        betaItem(layersMenu, "measureRegion", () -> false); // HS-14
        layersMenu.addSeparator();
        // Events and targets: each loads a catalog and then drives the view to what you pick.
        // They were in Tools, which lists the toolbar's controls; these are things to add to a scene.
        catalogItem(layersMenu, "findCmes");
        catalogItem(layersMenu, "findComets");
        layersMenu.addSeparator();
        // Loading something already downloaded is a way of adding a layer, not a tool: it was under
        // Tools only because that is where the dialog was written.
        catalogItem(layersMenu, "cacheManager"); // was Load from Cache...
        add(layersMenu);

        // Beside Layers, because it answers the same kind of question: Layers is what is in the
        // scene, Tools is what you have to work on it with.
        SettingsDialog settingsDialog = new SettingsDialog();
        Actions.ShowDialog settingsAction = new Actions.ShowDialog("Settings...", settingsDialog);
        SETTINGS.set(settingsAction); // the one dialog, for the Welcome window's button too
        SETTINGS_DIALOG.set(settingsDialog);
        if (Platform.isMacOS())
            DesktopIntegration.setPreferencesHandler(e -> settingsAction.actionPerformed(null));
        add(buildToolsMenu(Platform.isMacOS() ? null : settingsAction));

        JMenu movieMenu = new JMenu("Movie");
        movieMenu.setMnemonic(KeyEvent.VK_M);
        catalogItem(movieMenu, "playPause");
        catalogItem(movieMenu, "previousFrame");
        catalogItem(movieMenu, "nextFrame");
        catalogItem(movieMenu, "record");
        catalogItem(movieMenu, "studySaveView");
        movieMenu.addSeparator();
        catalogItem(movieMenu, "trimStart");
        catalogItem(movieMenu, "trimEnd");
        catalogItem(movieMenu, "trimReset");
        movieMenu.addSeparator();
        betaItem(movieMenu, "skipFrame", () -> false);
        betaItem(movieMenu, "restoreSkippedFrames", MenuModes::framesSkipped); // a skip must have its way back
        add(movieMenu);

        // Every manager in one menu, on every platform. They were under Window on macOS and at
        // the foot of File elsewhere; a Mac Window menu is meant for window management.
        JMenu managersMenu = new JMenu("Managers");
        managersMenu.setMnemonic(KeyEvent.VK_A);
        catalogItem(managersMenu, "templates"); // HS-25: what a scene loads
        catalogItem(managersMenu, "study"); // what a scene exports
        catalogItem(managersMenu, "cacheManager");
        catalogItem(managersMenu, "timelineManager");
        catalogItem(managersMenu, "modelManager");
        catalogItem(managersMenu, "taskManager");
        catalogItem(managersMenu, "activityWindow");
        managersMenu.addSeparator();
        catalogItem(managersMenu, "toolbarManager"); // what the window shows
        catalogItem(managersMenu, "themeManager");
        catalogItem(managersMenu, "keybindingsManager");
        add(managersMenu);

        if (Platform.isMacOS()) {
            JMenu windowMenu = new JMenu("Window");
            windowMenu.setMnemonic(KeyEvent.VK_W);
            catalogItem(windowMenu, "newWindow");
            windowMenu.addSeparator();
            catalogItem(windowMenu, "windowMinimize");
            catalogItem(windowMenu, "windowZoom");
            windowMenu.addSeparator();
            windowMenu.add(new Actions.ShowDialog("Live Log...", LogWindow.get()));
            windowMenu.addMenuListener(new javax.swing.event.MenuListener() {
                @Override
                public void menuSelected(javax.swing.event.MenuEvent e) {
                    rebuildWindowList(windowMenu);
                }

                @Override public void menuDeselected(javax.swing.event.MenuEvent e) {}
                @Override public void menuCanceled(javax.swing.event.MenuEvent e) {}
            });
            add(windowMenu);
        }

        MenuModes.install(this); // the Beta menu stands here, and each menu's Advanced follows the interface mode

        JMenu helpMenu = new JMenu("Help");
        helpMenu.setMnemonic(KeyEvent.VK_H);
        helpMenu.setName("helpMenu"); // tour target
        catalogItem(helpMenu, "searchControls");
        catalogItem(helpMenu, "keyboardShortcuts");
        catalogItem(helpMenu, "welcome");
        catalogItem(helpMenu, "tipOfTheDay");
        JMenu toursMenu = new JMenu("Tours"); // every tour, Getting started first (HS-15); it took over Take the Tour, which only started Getting started
        for (String tour : org.helioviewer.jhv.gui.search.Tour.IDS)
            catalogItem(toursMenu, org.helioviewer.jhv.gui.search.Tour.catalogId(tour));
        helpMenu.add(toursMenu);
        catalogItem(helpMenu, "openDemo");
        JCheckBoxMenuItem beta = new JCheckBoxMenuItem(catalogAction("betaFeatures"));
        beta.setName("betaFeatures");
        helpMenu.add(beta);
        helpMenu.add(new Actions.ShowDialog("Interaction Guide...", new TextDialog("Interaction Guide", interactionHelp(), true)));
        helpMenu.add(new Actions.ShowDialog("Timeline Interaction...", new TextDialog("Timeline Interaction", timelineHelp(), true)));

        Actions.ShowDialog aboutAction = new Actions.ShowDialog("About HelioFITS Studio...", new AboutDialog());
        if (Platform.isMacOS()) {
            DesktopIntegration.setAboutHandler(e -> aboutAction.actionPerformed(null));
        } else {
            helpMenu.add(aboutAction);
        }

        catalogItem(helpMenu, "openUserManual");
        catalogItem(helpMenu, "openChangeLog");
        catalogItem(helpMenu, "checkForUpdates");
        helpMenu.addSeparator();
        helpMenu.add(new Actions.ShowDialog("Show Log...", new LogDialog())); // a snapshot, for attaching to a report
        if (!Platform.isMacOS()) // where there is no Window menu to put it in
            helpMenu.add(new Actions.ShowDialog("Live Log...", LogWindow.get()));
        JMenuItem probe = new JMenuItem("Report Clipped Controls");
        probe.setToolTipText("List every control on screen that is narrower than it asked to be, into the log");
        probe.addActionListener(e -> org.helioviewer.jhv.gui.LayoutProbe.logReport());
        helpMenu.add(probe);
        JMenuItem tipProbe = new JMenuItem("Report Controls Without Tooltips");
        tipProbe.setToolTipText("List every control in the open windows that has no tooltip, with the key to add to resources/data/tooltips.json, into the log");
        tipProbe.addActionListener(e -> org.helioviewer.jhv.gui.Tooltips.logReport());
        helpMenu.add(tipProbe);
        catalogItem(helpMenu, "sendFeedback");
        catalogItem(helpMenu, "reportBug");

        add(helpMenu);
    }

    /**
     * Everything about presentation mode, in one place.
     *
     * <p>The two screen choices were already here as top-level View items; the three below are
     * about the same mode and would have been a second place to look. They apply only on ONE
     * screen, and say so, because with a second display nothing is hidden in the first place: the
     * main window stays on the presenter's screen and the projector shows a mirror of its picture.
     */
    private static JMenu presentationMenu() {
        JMenu menu = new JMenu("Presentation");
        menu.add(screenMenu("Output Display", PresentationMode.OUTPUT_SCREEN));
        menu.add(screenMenu("Controls Display", PresentationMode.CONTROLS_SCREEN));
        menu.addSeparator();

        JMenuItem heading = new JMenuItem("On a single screen, keep:");
        heading.setEnabled(false);
        menu.add(heading);
        menu.add(keepItem("Left sidebar", PresentationMode.KEEP_LEFT, false,
                "Leave the layer list up over the slide, so the talk can be driven without leaving the mode"));
        menu.add(keepItem("Right sidebar", PresentationMode.KEEP_RIGHT, false,
                "Leave the docked palettes up over the slide"));
        menu.add(keepItem("Timelines", PresentationMode.KEEP_TIMELINE, true,
                "Leave the timelines pane up under the picture. Off, it is hidden while presenting and comes back afterwards"));
        menu.add(keepItem("Floating palettes", PresentationMode.KEEP_PALETTES, true,
                "Windowed palettes stay on screen. Off, they are hidden while presenting and come back afterwards"));
        return menu;
    }

    private static JCheckBoxMenuItem keepItem(String label, String key, boolean fallback, String tip) {
        JCheckBoxMenuItem item = new JCheckBoxMenuItem(label, PresentationMode.flag(key, fallback));
        item.setToolTipText(tip);
        item.addActionListener(e -> PresentationMode.setFlag(key, item.isSelected()));
        return item;
    }

    // The built-in themes plus whatever the customizer has saved, rebuilt each time the menu opens.
    // Rebuilt rather than built once because the list itself grows: a theme saved in the customizer
    // has to appear here without a restart, and the radio has to follow a switch made from there.
    private static JMenu themeMenu() {
        JMenu menu = new JMenu("Theme");
        menu.addMenuListener(new javax.swing.event.MenuListener() {
            @Override
            public void menuSelected(javax.swing.event.MenuEvent e) {
                menu.removeAll();
                ButtonGroup group = new ButtonGroup();
                String current = Theme.current().id();
                for (Theme theme : Theme.all()) {
                    JRadioButtonMenuItem item = new JRadioButtonMenuItem(theme.name(), theme.id().equals(current));
                    item.addActionListener(a -> UIGlobals.switchTheme(theme));
                    group.add(item);
                    menu.add(item);
                }
                menu.addSeparator();
                // The same setting the Settings dialog offers. Here because this menu is where a
                // theme is picked, and a pick leaves Follow system: without a way back, following
                // the desktop would be a one-way door for anyone who never opens Settings.
                javax.swing.JCheckBoxMenuItem follow =
                        new javax.swing.JCheckBoxMenuItem("Follow System Appearance", Theme.mode() == Theme.Mode.System);
                follow.setEnabled(org.helioviewer.jhv.app.SystemAppearance.available());
                follow.setToolTipText(follow.isEnabled()
                        ? "Use the dark theme while the desktop is dark and the light one while it is light. Set the pair in Settings."
                        : "This desktop does not report whether it is set to dark or light.");
                follow.addActionListener(a -> {
                    Theme.setMode(follow.isSelected() ? Theme.Mode.System
                            : Theme.current().dark() ? Theme.Mode.Dark : Theme.Mode.Light);
                    UIGlobals.applyThemeMode();
                });
                menu.add(follow);
                menu.addSeparator();
                javax.swing.JMenuItem customize = new javax.swing.JMenuItem("Customize Themes...");
                customize.addActionListener(a -> new ThemeDialog().showDialog());
                menu.add(customize);
            }

            @Override public void menuDeselected(javax.swing.event.MenuEvent e) {}
            @Override public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        return menu;
    }

    // Open Recent: rebuilt each time it opens, from the recent-sessions list.
    private static JMenu buildOpenRecentMenu() {
        JMenu recent = new JMenu("Open Recent");
        recent.addMenuListener(new javax.swing.event.MenuListener() {
            @Override
            public void menuSelected(javax.swing.event.MenuEvent e) {
                recent.removeAll();
                java.util.List<String> recents = org.helioviewer.jhv.app.Session.recentSessions();
                if (recents.isEmpty()) {
                    javax.swing.JMenuItem none = new javax.swing.JMenuItem("No Recent Sessions");
                    none.setEnabled(false);
                    recent.add(none);
                } else {
                    for (String path : recents)
                        recent.add(new javax.swing.JMenuItem(new Actions.OpenRecent(new java.io.File(path))));
                    recent.addSeparator();
                    catalogItem(recent, "clearRecents");
                }
                addOtherInstalls(recent);
            }

            @Override public void menuDeselected(javax.swing.event.MenuEvent e) {}
            @Override public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        return recent;
    }

    // Sessions and states of the other Studio installs on this computer, opened without becoming this
    // window's save target (so a debug build cannot overwrite the release's session), and the import.
    private static void addOtherInstalls(JMenu recent) {
        java.util.List<org.helioviewer.jhv.io.Siblings.Entry> recents = org.helioviewer.jhv.io.Siblings.recents();
        java.util.List<org.helioviewer.jhv.io.Siblings.Entry> states = org.helioviewer.jhv.io.Siblings.states();
        if (recents.isEmpty() && states.isEmpty())
            return;
        recent.addSeparator();
        JMenu other = new JMenu("From Other Installs");
        for (var e : recents)
            other.add(new javax.swing.JMenuItem(new Actions.OpenFromInstall(e)));
        JMenu all = new JMenu("All States");
        for (var e : states)
            all.add(new javax.swing.JMenuItem(new Actions.OpenFromInstall(e)));
        if (all.getItemCount() > 0) {
            if (other.getItemCount() > 0)
                other.addSeparator();
            other.add(all);
        }
        other.addSeparator();
        other.add(new javax.swing.JMenuItem(new Actions.ImportFromInstalls()));
        recent.add(other);
    }

    private static final String WINDOW_LIST = "hfs.windowList"; // on what rebuildWindowList added

    // Replace the dynamic tail of the Window menu, its rule included, with one checkable item per open window.
    private static void rebuildWindowList(JMenu windowMenu) {
        for (java.awt.Component c : windowMenu.getMenuComponents())
            if (((javax.swing.JComponent) c).getClientProperty(WINDOW_LIST) != null)
                windowMenu.remove(c);

        java.util.List<javax.swing.JComponent> list = new java.util.ArrayList<>();
        for (org.helioviewer.jhv.app.Session.WindowInfo w : org.helioviewer.jhv.app.Session.liveWindows()) {
            if (list.isEmpty())
                list.add(new javax.swing.JPopupMenu.Separator());
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(w.name(), w.current());
            item.addActionListener(e -> org.helioviewer.jhv.app.Session.raiseWindow(w.pid()));
            list.add(item);
        }
        for (javax.swing.JComponent c : list) {
            c.putClientProperty(WINDOW_LIST, true);
            windowMenu.add(c);
        }
    }


    // Pick which physical display carries the presentation output and which carries the
    // controls. Rebuilt every time the menu opens: displays get plugged and unplugged mid-talk,
    // and a menu built once at startup would offer a projector that is no longer there (or miss
    // the one that is). "Automatic" keeps the default rule -- output on the non-main display,
    // controls on the main one.
    private static JMenu screenMenu(String title, String key) {
        JMenu menu = new JMenu(title);
        menu.addMenuListener(new javax.swing.event.MenuListener() {
            @Override
            public void menuSelected(javax.swing.event.MenuEvent e) {
                menu.removeAll();
                ButtonGroup group = new ButtonGroup();
                String current = PresentationMode.preference(key);

                JRadioButtonMenuItem auto = new JRadioButtonMenuItem("Automatic");
                auto.setSelected(current.isEmpty());
                auto.addActionListener(a -> PresentationMode.setPreference(key, ""));
                group.add(auto);
                menu.add(auto);
                menu.addSeparator();

                for (PresentationMode.Screen screen : PresentationMode.screens()) {
                    JRadioButtonMenuItem item = new JRadioButtonMenuItem(screen.label());
                    item.setSelected(screen.id().equals(current));
                    item.addActionListener(a -> PresentationMode.setPreference(key, screen.id()));
                    group.add(item);
                    menu.add(item);
                }
            }

            @Override
            public void menuDeselected(javax.swing.event.MenuEvent e) {}

            @Override
            public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        return menu;
    }


    private static JCheckBoxMenuItem clippingItem;
    private static final java.util.concurrent.atomic.AtomicReference<JCheckBoxMenuItem> DENSITY_ITEM = new java.util.concurrent.atomic.AtomicReference<>();

    /** A study row applied to the scene changed the pixel-density setting; make the menu say so too. */
    static void syncDensityItem() {
        boolean shown = org.helioviewer.jhv.display.PixelDensity.shown();
        JCheckBoxMenuItem item = DENSITY_ITEM.get();
        if (item != null && item.getState() != shown)
            item.setState(shown);
    }

    /** The palette changed Display.showClipping; make the menu say so too. */
    static void syncClippingItem() {
        if (clippingItem != null && clippingItem.getState() != Display.showClipping)
            clippingItem.setState(Display.showClipping);
    }

    private static String interactionHelp() {
        String shortcut = "⌘ / Ctrl";
        return "<div style='width:480px'>" + """
                <b>Image canvas</b>
                Click the canvas to give it keyboard focus.
                <b>Double-click</b>: reset the view. <b>Right-click</b>: copy the displayed time and cursor coordinates.
                <b>Shift + drag</b>: draw an annotation with the selected annotation tool.
                <b>Shift + N / P</b>: select the next / previous annotation.
                <b>Shift + Delete / Backspace</b>: delete the selected annotation.
                <b>Hold X, Y, or Z</b>: choose the axis in Rotate Axis mode. Release to restore the default (normally Y).
                
                <b>Movie slider and layers</b>
                With the movie slider focused: <b>Space</b>: play/pause; <b>Left / Right</b>: previous / next frame.
                <b>Scroll over the movie slider</b>: step through frames.
                On the slider: <b>⌥ / Alt + drag</b>: trim the nearest range boundary; <b>%1$s + drag</b>: move the playback range.
                In the layer list: <b>%1$s + C</b>: copy the selected layer's time.
                <b>Double-click an image layer's name or time</b>: change its dataset. Drag layer rows to reorder them.
                
                <b>Adjustment controls</b>
                <b>Scroll over a slider or numeric spinner</b>: adjust its value.
                <b>Double-click an adjustment slider</b>: reset it. Drag between a range slider's handles to move both together.
                
                <b>Timeline graph</b>
                See <b>Help → Timeline Interaction</b> for graph, axis, and overview controls.
                
                <b>Dataset selection</b>
                <b>%1$s + click</b>: add or remove individual selections.
                <b>Shift + click</b>: select a range. Change Dataset accepts only one dataset.
                
                <b>Type to search</b>
                Focus a dataset tree or list, the colormap drop-down, or the FITS metadata table, then type.
                Search ignores case and matches the beginning of a name. Use <b>*text</b> to find text anywhere; <b>?</b> matches one character.
                Image and timeline dataset trees also search collapsed branches.
                
                <b>While the search popup is open</b>
                <b>Up / Down</b>: previous / next match. <b>Home / End</b>: first / last match.
                <b>Backspace</b>: edit the search. <b>Esc</b>: close the search popup.
                Where multiple selection is allowed:
                <b>%1$s + Up / Down</b>: add the previous / next match to the selection.
                <b>%1$s + A</b>: select all matches for the current search.
                """.formatted(shortcut) + "</div>";
    }

    private static String timelineHelp() {
        return "<div style='width:500px'>" + """
                <b>Plot and movie time</b>
                <b>Click an empty part of the plot</b>: seek the movie to that time.
                <b>Drag the vertical movie-time marker</b>: scrub through movie frames.
                <b>Drag elsewhere</b>: pan time horizontally and value scales vertically.
                Click an interactive event or feature to activate it instead of seeking the movie.
                
                <b>Wheel or trackpad scrolling over the plot</b>
                <b>Scroll</b>: zoom time around the pointer.
                <b>Shift + scroll</b>: pan time.
                <b>⌥ / Alt + scroll</b>: zoom values only.
                <b>Ctrl + scroll</b>: zoom time and values together.
                Over the time-axis labels, scrolling zooms time even with modifiers held.
                Over a value-axis label area, scrolling zooms that value axis without a modifier.
                
                <b>Which value scales are affected?</b>
                In overlaid mode, vertical dragging or value zooming over the plot affects all value axes. Start over a value-axis label area to target that axis.
                In stacked mode, value adjustments affect only the plot under the pointer (or where the drag started). Time is shared by all plots.
                <b>Double-click</b> in an overlaid plot to fit value scales to the visible data; double-click a value-axis label area to restore its default scale.
                In stacked mode, double-click a plot or its value axis to restore that plot's default scale.
                
                <b>Overview strip below the plot</b>
                The highlighted interval is the time range shown in the plot.
                <b>Drag the highlighted interval</b>: move the range without changing its duration.
                <b>Left-click</b>: center the range on the clicked time.
                <b>Right-click left / right of the range center</b>: shift the range to later / earlier times.
                
                <b>Timeline controls and layers</b>
                The range selector chooses a preset duration, the movie interval, or the maximum interval.
                <b>Synchronize movie with time series</b>: apply timeline range changes to the image movie's time range.
                <b>Stack layers vertically</b>: give each layer its own plot and value scale; scroll the panel when plots do not fit.
                Select a layer to show its options. Its visibility icon shows or hides it; its remove icon removes it when allowed.
                For datasets with level colors, click the color swatch to switch between multicolor and single-color rendering.
                """ + "</div>";
    }

}
