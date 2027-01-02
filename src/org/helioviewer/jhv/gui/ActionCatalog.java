package org.helioviewer.jhv.gui;

import java.awt.Component;
import java.awt.Container;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JMenu;

import org.helioviewer.jhv.app.AppInfo;
import org.helioviewer.jhv.app.Platform;

/**
 * One Action instance per command, under a stable camelCase id.
 *
 * <p>The menus take their actions from here, and every catalogued menu item and toolbar control
 * carries its id as its component name, so help search, guided tours, undo and VoiceOver can name
 * a command once and find it wherever it is drawn. Ids that are also toolbar ids are the toolbar's
 * persisted ids (ToolbarOrder.DEFAULT_ORDER); ids are API, never renamed.
 *
 * <p>The actions hold no component, so the menu bar can be rebuilt around them. Actions.ShowDialog
 * and Actions.OpenRecent are not catalogued: each instance holds its own dialog or file and is built
 * where it is used ({@link #PER_USE}). Later initiatives append one put line each, at the end of
 * register().
 */
public final class ActionCatalog {

    /**
     * One command. {@code menuPath} is the menu names and the item's label joined by '/' (a label may
     * itself contain '/', as "Play/Pause Movie" does), or "" when the command is in no menu.
     * {@code description} is what search shows; put() fills it with the action's name when given "".
     */
    public record Entry(String id, Action action, String menuPath, String description) {}

    /** Actions classes built where they are used, one instance per dialog or file: never catalogued. */
    public static final Set<String> PER_USE = Set.of("ShowDialog", "OpenRecent", "OpenFromInstall", "ImportFromInstalls");

    /**
     * Toolbar ids that name a control (a toggle, a palette, a split button), not a command. They are
     * found by component name, which ToolBar sets to the id; ActionCatalogCheck holds every
     * DEFAULT_ORDER id to be either one of these or a catalogued command.
     */
    public static final Set<String> TOOLBAR_CONTROLS = Set.of(
            "rotate90", "pan", "rotate", "axis", "track", "diffRotation", "corona", "multiview",
            "sidebarLeft", "timelines", "sidebarRight", "projection", "trackCme", "colour", "sequence",
            "grid", "camera", "compare", "pizza", "identify", "annotate", "refresh", "samp");

    private static final Map<String, Entry> entries = new LinkedHashMap<>(); // the map is the only state: no static flag (guards.py ratchet)

    /** Builds every catalogued action once. Idempotent; get() and all() call it. */
    public static synchronized void register() {
        if (!entries.isEmpty())
            return;
        boolean mac = Platform.isMacOS();
        // File
        put("newSession", new Actions.NewSession(), "File/Start New Session", "");
        put("openSession", new Actions.LoadState(), "File/Open Session...", "");
        put("clearRecents", new Actions.ClearRecents(), "File/Open Recent/Clear Menu", "Forget the recent sessions list");
        put("closeWindow", new Actions.CloseWindow(), "File/Close Window", "");
        put("saveSession", new Actions.SaveState(), "File/Save Session", "");
        put("saveSessionAs", new Actions.SaveStateAs(), "File/Save Session As...", "");
        put("exportSessionWithData", new ExportSessionWithData(), "File/Export Session with Data...",
                "Save the session plus a .data.zip of its local files, to open on another computer");
        put("savePreferences", new org.helioviewer.jhv.gui.dialog.PreferencesTransfer.Save(), "File/Save Global Preferences...",
                "Save settings, keybindings, Canvas keys and layout to one JSON file, for a reinstall or another computer");
        put("loadPreferences", new org.helioviewer.jhv.gui.dialog.PreferencesTransfer.Load(), "File/Load Global Preferences...",
                "Load a saved preferences file after a list of what would change and a confirm");
        put("revertToSaved", new Actions.RevertToSaved(), "File/Revert to Saved", "");
        put("setDefaultSession", new Actions.SetDefaultSession(), "File/Set Current Session as Default", "");
        put("clearDefaultSession", new Actions.ClearDefaultSession(), "File/Clear Default Session", "");
        put("reloadSources", new Actions.ReloadSources(), "File/Reload Datasets Listings", "");
        put("newWindow", new Actions.NewWindow(), mac ? "Window/Open New Window" : "File/Open New Window", "");
        put("quit", new Actions.ExitProgram(), mac ? "" : "File/Quit", ""); // macOS: the application menu's own Quit
        // Edit
        put("paste", new Actions.Paste(), "Edit/Paste", "");
        put("clearAnnotations", new Actions.ClearAnnotations(), "Edit/Clear Annotations", "");
        // View
        put("zoomOne", new Actions.ZoomOneToOne(), "View/Actual Size", "Zoom to native resolution");
        put("zoomFit", new Actions.ZoomFit(), "View/Zoom to Fit", "");
        put("zoomTimelineFit", new Actions.ZoomTimelineFit(), "View/Zoom Timeline to Fit", "Set the timeline window to the time bounds of the loaded layers");
        put("zoomIn", new Actions.ZoomIn(), "View/Zoom In", "");
        put("zoomOut", new Actions.ZoomOut(), "View/Zoom Out", "");
        put("resetAxis", new Actions.ResetCameraAxis(), "View/Reset View Axis", "");
        put("resetCamera", new Actions.ResetCamera(), "View/Reset View", "");
        put("viewFromEarth", new Actions.ViewFromEarth(), "View/View from Earth", "3D views: put the camera at Earth, 1 au out");
        put("separateMultiviewZoom", new Actions.SeparateMultiviewZoom(), "View/Separate Multiview Zoom", "");
        put("displaySettings", new Actions.DisplaySettingsDialog(), "View/Display Scaling\u2026",
                "Text size and interface scale: make the app easier to read");
        put("fitNewMultiviewLayers", new Actions.FitNewMultiviewLayers(), "View/Zoom to Fit New Layers in Multiview",
                "Fit a layer added in multiview to its own view (with Separate Multiview Zoom)");
        put("present", new Actions.TogglePresentationMode(), "View/Present", "Presentation mode: output only, fullscreen (Esc to leave)");
        // Cursor identifier: the footer names what is under the pointer (docs/identify.md)
        put(org.helioviewer.jhv.identify.IdentifyActions.UNDER_CURSOR, org.helioviewer.jhv.identify.IdentifyActions.underCursor(), "View/Identify Under Cursor", "");
        put(org.helioviewer.jhv.identify.IdentifyActions.TOOLTIP, org.helioviewer.jhv.identify.IdentifyActions.tooltip(), "View/Identify Tooltip", "");
        put(org.helioviewer.jhv.identify.IdentifyActions.STARS, org.helioviewer.jhv.identify.IdentifyActions.stars(), "View/Identify Stars", "");
        put(org.helioviewer.jhv.identify.IdentifyActions.FIND_BODY, org.helioviewer.jhv.identify.IdentifyActions.findBody(), "View/Find Body...", "");
        // The grid's master switch, also G on the canvas (CanvasKeys); no default here, so a person can give it a modified key
        put("toggleGrid", new AbstractAction("Show or Hide Grid") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.app.Commands.toggleGrid();
            }
        }, "View/Show or Hide Grid", "Turn the grid on or off: the master switch of the Grid row (G on the canvas)");
        // The toolbar's mode toggles as commands (Gilly, 2026-11-11), so they can take a key and Cmd+K runs them; the buttons follow through ViewState
        put("toggleTracking", toggle("Turn Tracking On or Off", () -> org.helioviewer.jhv.app.state.ViewState.setTracking(!org.helioviewer.jhv.app.state.ViewState.isTracking())),
                "View/Turn Tracking On or Off", "Track solar rotation as the movie plays: the toolbar's Track button");
        put("toggleDiffRotation", toggle("Turn Differential Rotation On or Off",
                () -> org.helioviewer.jhv.app.state.ViewState.setDifferentialRotation(!org.helioviewer.jhv.app.state.ViewState.isDifferentialRotation())),
                "View/Turn Differential Rotation On or Off", "The toolbar's Differential button");
        put("toggleCorona", toggle("Show or Hide Corona", () -> org.helioviewer.jhv.app.state.ViewState.setShowCorona(!org.helioviewer.jhv.app.state.ViewState.isShowCorona())),
                "View/Show or Hide Corona", "Show the off-disk corona or only the disk: the toolbar's Corona button");
        put("toggleMultiview", toggle("Turn Multiview On or Off", () -> {
            boolean entering = !org.helioviewer.jhv.app.state.ViewState.isMultiview();
            org.helioviewer.jhv.app.state.ViewState.setMultiview(entering);
            if (entering) // each view starts filled, as the toolbar button does
                org.helioviewer.jhv.display.DisplayController.zoomFit();
        }), "View/Turn Multiview On or Off", "Each shown image layer in a view of its own: the toolbar's Multiview button");
        // Layers
        put("newJp2Layer", new Actions.NewLayer(), "Layers/New Image Layer…", "");
        put("newSynopticLayer", new Actions.NewSynopticLayer(), "Layers/New Synoptic Layer...", "");
        put("newPunchLayer", new Actions.NewPunchLayer(), "Layers/New PUNCH Layer…", "");
        put("punchLatest", new Actions.PunchLatestAction(), "Layers/PUNCH Latest", "Open the newest day of PUNCH clear average mosaics (CAM) in Helioradial with RHEF");
        put("newSoarLayer", new Actions.NewSoarLayer(), "Layers/New SOAR Layer…", "");
        put("newAspiicsLayer", new Actions.NewAspiicsLayer(), "Layers/New ASPIICS Layer...", "");
        put("sendToPython", new Actions.SendToPython(), "Layers/Send to Python", "Write the active layer's FITS files as double-precision science FITS plus a manifest, and put code that opens every frame with sunpy on the clipboard");
        put("pythonArray", new javax.swing.AbstractAction("Array for Python...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.dialog.SkyArrayWindow.open();
            }
        }, "Layers/Array for Python...", "Every layer that is on, resampled to one sky grid as one array per frame (layers x rows x columns, or flat), as a count rate where the files hold raw counts, with matplotlib code on the clipboard");
        put("timeHeight", new javax.swing.AbstractAction("Time-Height Map...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.dialog.TimeHeightWindow.open();
            }
        }, "Layers/Time-Height Map...", "Height against time in a position-angle wedge, from the active layer's FITS physical values; click a feature and fit its plane-of-sky speed; export PNG, FITS or CSV"); // HS-14
        put("measureRegion", new javax.swing.AbstractAction("Measure Region...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.dialog.LightCurveWindow.open();
            }
        }, "Layers/Measure Region...", "Statistics of the active layer's FITS physical values in a sky region (rectangle, circle or position-angle sector) per frame: a light curve; export CSV or PNG"); // HS-14
        put("newPointCloudLayer", new Actions.NewPointCloudLayer(), "Layers/New Point Cloud Layer...", "");
        put("openImageLayer", new Actions.OpenLocalFile(), "Layers/Open Image Layer...", "");
        put("openModel", new Actions.OpenModel(), "Layers/Open Model Layer...", "");
        // Events and targets (Layers menu): catalogs that load and then drive the view
        put("findCmes", new Actions.TrackCME(), "Layers/Find CMEs to Track...", "");
        put("findComets", new Actions.TrackComet(), "Layers/Find Comets to Track...", "");
        // Movie: the shared instances the movie panel and the time slider already use
        put("playPause", Actions.PLAY_PAUSE, "Movie/Play/Pause Movie", "");
        put("previousFrame", Actions.PREVIOUS_FRAME, "Movie/Step to Previous Frame", "");
        put("nextFrame", Actions.NEXT_FRAME, "Movie/Step to Next Frame", "");
        put("record", Actions.RECORD, "Movie/Start/Stop Recording", "");
        put("trimStart", Actions.TRIM_START, "Movie/Trim Start Here (I)", "");
        put("trimEnd", Actions.TRIM_END, "Movie/Trim End Here (O)", "");
        put("trimReset", Actions.TRIM_RESET, "Movie/Reset Trim", "");
        put("skipFrame", new Actions.SkipFrame(), "Movie/Skip This Frame",
                "Leave the frame on screen out of playback and export; nothing is deleted");
        put("restoreSkippedFrames", new Actions.RestoreSkippedFrames(), "Movie/Restore Skipped Frames",
                "Bring back every skipped frame of the layer holding the clock");
        // Window (macOS only as a menu)
        put("windowMinimize", new Actions.WindowMinimize(), mac ? "Window/Minimize" : "", "");
        put("windowZoom", new Actions.WindowZoom(), mac ? "Window/Zoom" : "", "");
        // Help
        put("openUserManual", new Actions.OpenUserManual(), "Help/Open User Manual", "");
        put("openChangeLog", new Actions.OpenURLinBrowser("Open Change Log", "https://github.com/GillySpace27/HelioFITS-Studio/blob/master/changelog.md"), "Help/Open Change Log", "");
        put("checkForUpdates", new Actions.CheckForUpdates(), "Help/Check for Updates...", "");
        put("reportBug", new Actions.OpenURLinBrowser("Open the GitHub Page", AppInfo.sourceURL), "Help/Open the GitHub Page", "");
        // Not in a menu: the toolbar's More, its Rotate View 90 dropdown, the Annotation palette
        put("sdoCutout", new Actions.SDOCutOut(), "", "Open LMSAL's AIA cut-out service for the enabled AIA layers and the current view");
        put("rotate90X", new Actions.Rotate90Camera("X Axis", "X"), "", "Rotate the view 90° about X");
        put("rotate90Y", new Actions.Rotate90Camera("Y Axis", "Y"), "", "Rotate the view 90° about Y");
        put("rotate90Z", new Actions.Rotate90Camera("Z Axis", "Z"), "", "Rotate the view 90° about Z");
        put("zoomFovAnnotation", new Actions.ZoomFOVAnnotation(), "", "");
        put("copyProvenance", new Actions.CopyProvenance(), "File/Copy Provenance", "");
        // Guided tour (HS-15): Getting started, in no menu since Help > Tours took it over; the Welcome card and search still reach it
        put("takeTour", org.helioviewer.jhv.gui.search.Tour.action(), "", "Step through the main controls, one at a time");
        put("welcome", new org.helioviewer.jhv.gui.dialog.WelcomeDialog.Open(), "Help/Welcome to HelioFITS Studio...", "What's new in this version, and the ways to start");
        put("tipOfTheDay", new org.helioviewer.jhv.gui.dialog.TipOfTheDay.Open(), "Help/Tip of the Day...", "A short tip you have not seen yet, with Show Me to point at the control it is about");
        put("showImageLayers", new AbstractAction("Show Image Layers") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.Palette.open("Image Layers"); // wherever it is docked or floating
            }
        }, "", "Open the Image Layers section, wherever it is docked");
        put("sendFeedback", new org.helioviewer.jhv.gui.dialog.FeedbackDialog.Open(), "Help/Send Feedback...", "Send a problem, a request or a question to the developer; no account needed");
        put("undo", org.helioviewer.jhv.app.SceneUndo.undoAction(), "Edit/Undo", "Undo the last change to the scene");
        put("redo", org.helioviewer.jhv.app.SceneUndo.redoAction(), "Edit/Redo", "Redo the last undone change to the scene");
        put("copyFrame", new Actions.CopyFrame(), "Edit/Copy Frame", "Put the canvas picture on the clipboard (a screenshot, 8-bit)");
        put("quickShare", new Actions.QuickShare(), "File/Quick Share", "Record one loop as a movie that plays anywhere, then show it in the file manager; your recording settings are not changed");
        put("shareScene", new Actions.ShareScene(), "File/Share Scene...", "Save the scene for someone else: home folder written as ~, local files outside the cache listed first");
        put("datasetFolders", new AbstractAction("Show Dataset Folders") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.dialog.CacheDialog.showDatasetFolders();
            }
        }, "File/Show Dataset Folders", "Browse the cache as one folder per dataset (links, or a files.txt listing on Windows); the cache is not changed");
        put("openExportsFolder", ExportsFolder.action(), "File/Open Exports Folder", "Show the folder movies, screenshots and metadata are exported to");
        put("openExportRecord", org.helioviewer.jhv.gui.dialog.ExportRecordDialog.openAction(), "File/Open Export Record...",
                "Read an export's processing record (.hfrec) as a report; copy it as a methods paragraph or LaTeX, or save a Python script");
        put("migrateSidecars", org.helioviewer.jhv.gui.dialog.ExportRecordDialog.migrateAction(), "File/Upgrade Sidecars in Folder...",
                "Rename the older .hfrec.json export records in a folder and its subfolders to .hfrec and add a preview to those without one, after a count to confirm; never replaces a .hfrec");
        put("study", org.helioviewer.jhv.gui.component.StudyPanel.openAction(), "Managers/Study Manager...", "What a scene exports: a table of views to export as a set (projection, lambda, field of view, layers), and study templates to start one from");
        put("taskManager", new javax.swing.AbstractAction("Task Manager...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.JobQueuePanel.open();
            }
        }, "Managers/Task Manager...", "What is downloading, loading or computing, and the export queue (also: click the footer's spinner)");
        put("activityWindow", new javax.swing.AbstractAction("Activity...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.dialog.ActivityWindow.open(null);
            }
        }, "Managers/Activity...", "A live record of what Studio does: commands from scripts and assistants, downloads, disk, Core's output, memory and the log (also: click the footer's lights)");
        put("studySaveView", org.helioviewer.jhv.gui.component.StudyPanel.saveViewAction(), "Movie/Save View to Study", "Add the view on screen to the Study table as a new row");
        // Help search (HS-15): the menu item, and the Projection palette's reveal for the controls in it
        put(org.helioviewer.jhv.gui.search.CommandPalette.ID, org.helioviewer.jhv.gui.search.CommandPalette.action(), "Help/Search Controls...", "Find any command or control by name and run it or show where it is");
        put(org.helioviewer.jhv.gui.dialog.ShortcutsOverlay.ID, org.helioviewer.jhv.gui.dialog.ShortcutsOverlay.action(), "Help/Keyboard Shortcuts...", "Every keyboard shortcut in force, grouped, with a search box; the same key closes it (rebindable in Settings > Keybindings)");
        put("showProjection", new AbstractAction("Show Projection") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.Palette.open("Projection"); // opens, never toggles closed
            }
        }, "", "Open the Projection palette, wherever it is docked");
        // Welcome window's demo card (HS-10), also in the Help menu
        put("openDemo", org.helioviewer.jhv.gui.search.DemoScene.action(), "Help/Open Demo Scene", "A new session with a bundled SDO/AIA 171 image and RHEF on; nothing to download");
        // Help > Tours (HS-15): every tour, one item each, ids tourGettingStarted, tourRhefAndFilters
        for (String tour : org.helioviewer.jhv.gui.search.Tour.IDS) {
            Action start = org.helioviewer.jhv.gui.search.Tour.action(tour);
            put(org.helioviewer.jhv.gui.search.Tour.catalogId(tour), start, "Help/Tours/" + start.getValue(Action.NAME), "Guided tour: " + start.getValue(Action.NAME));
        }
        // Tour reveal: the Playback and Recording section, for the Making a movie tour
        put("showPlayback", new AbstractAction("Show Playback and Recording") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.Palette.open("Playback and Recording"); // wherever it is docked or floating
            }
        }, "", "Open the Playback and Recording section, wherever it is docked");
        // Compare palette (HS-11): a copy of the selected layer to compare against
        put("duplicateLayer", org.helioviewer.jhv.layers.LayerDuplicate.action(), "Layers/Duplicate Layer",
                "Add a copy of the selected image layer, for a before and after with the Compare palette");
        // Scene templates (HS-25, docs/templates.md)
        put("newFromTemplate", new org.helioviewer.jhv.gui.dialog.TemplateChooser.Open(), "File/New from Template...",
                "Start from a template: a saved scene whose dates can follow the newest data");
        put("saveAsTemplate", new org.helioviewer.jhv.gui.dialog.TemplateSave.Open(), "File/Save as Template...",
                "Save this scene as a template: a starting point with a name, a description, a thumbnail and a time rule");
        put("templates", new org.helioviewer.jhv.gui.dialog.TemplateManager.Open(), "Managers/Template Manager...",
                "Manage scene templates: open, duplicate, rename, edit, share, set as startup or retire");
        // The toolbar editor, under the name of the other managers; asks to unlock the panels first when they are locked
        put("toolbarManager", new AbstractAction("Toolbar Manager...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.ToolbarEditor.openFromMenu();
            }
        }, "Managers/Toolbar Manager...",
                "Choose which tools are on the toolbar and in what order (unlocks the panels first when they are locked)");
        // Studio's Cache Manager (was Load from Cache), also New Image Layer's Open Cache Manager button
        put("cacheManager", new AbstractAction("Cache Manager...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.dialog.CacheDialog.get().showDialog();
            }
        }, "Managers/Cache Manager...",
                "What is on disk, in Studio's cache and the FITS library: load, reveal, import, verify or delete");
        // Spacecraft models to download, preview and add to the scene (ModelManager, resources/data/assets.json)
        put("modelManager", new AbstractAction("3D Model Manager...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.dialog.ModelManager.get().showDialog();
            }
        }, "Managers/3D Model Manager...",
                "Spacecraft models to download, preview and add to the scene at their real positions");
        put("timelineManager", new org.helioviewer.jhv.gui.dialog.TimelineManager.Open(), "Managers/Timeline Manager...",
                "The timeline presets: load the catalogue's, save the current rows as your own, rename or delete them");
        put("themeManager", new AbstractAction("Theme Manager...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                new org.helioviewer.jhv.gui.dialog.ThemeDialog().showDialog();
            }
        }, "Managers/Theme Manager...", "Pick, customize and save interface themes (View > Theme is the quick picker)");
        put("keybindingsManager", new AbstractAction("Keybindings Manager...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.MenuBar.openSettingsTab("Keybindings");
            }
        }, "Managers/Keybindings Manager...", "Every command with its keybinding: search, change or reset (opens Settings on the Keybindings tab)");
        // Fold or show a sidebar section by its number: Ctrl+1..9 left, Alt+1..9 right, 0 collapses all (press again within 5 s to escalate); Option on the left and Shift+Option on the right on a Mac (PanelKeys, CommandKeys)
        for (boolean right : new boolean[]{false, true}) {
            String side = right ? "Right" : "Left";
            put(org.helioviewer.jhv.gui.component.PanelKeys.idAll(right), org.helioviewer.jhv.gui.component.PanelKeys.actionAll(right),
                    "View/" + side + " Sidebar Panels/Collapse All, " + side + " First", "Collapse all, never unfolding: press 1 folds every section of the "
                            + side.toLowerCase(java.util.Locale.ROOT) + " sidebar, press 2 within 5 seconds the other sidebar's too, press 3 collapses both sidebars and the timeline strip");
            for (int n = 1; n <= org.helioviewer.jhv.gui.component.PanelKeys.SLOTS; n++)
                put(org.helioviewer.jhv.gui.component.PanelKeys.id(right, n), org.helioviewer.jhv.gui.component.PanelKeys.action(right, n),
                        "View/" + side + " Sidebar Panels/" + side + " Sidebar Panel " + n,
                        "Fold or show section " + n + " of the " + side.toLowerCase(java.util.Locale.ROOT)
                                + " sidebar, the one numbered " + n + "; moving a section changes its number");
        }
        // The Beta menu's and the search's way to the box in it; opens the panel only, where findCmes also loads the catalog
        put("showTrackCme", new AbstractAction("Show Track CME") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.Palette.open("Track CME"); // wherever it is docked or floating
            }
        }, "", "Open the Track CME section, wherever it is docked");
        put("showFilters", new AbstractAction("Show Filters") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.Palette.open("Filters"); // wherever it is docked or floating
            }
        }, "", "Open the Filters palette, wherever it is docked");
        // How much of the interface shows (InterfaceMode, docs/interface-modes.md): also the footer's chip
        put("simplifiedInterface", new ModeSwitch("Simplified Interface", InterfaceMode::simplified, InterfaceMode::setSimplified), "View/Simplified Interface",
                "Tuck the least-used controls away, one click from where they were; off is Advanced, with every control on screen");
        put("betaFeatures", new ModeSwitch("Show Beta Features", InterfaceMode::beta, InterfaceMode::setBeta), "Help/Show Beta Features",
                "Show unfinished features, marked (beta), and a Beta menu before Help that lists them");
        put("quietInterface", new ModeSwitch("Quiet Simplified Interface", InterfaceMode::quiet, InterfaceMode::setQuiet), "",
                "In Simplified, also leave out the ways to what is tucked away: the + rows, the Advanced menus and the buttons in More. The footer, Search Controls and the Keybindings Manager still reach everything");
        put("hiddenControls", new AbstractAction("Hidden Controls...") {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                org.helioviewer.jhv.gui.component.MenuBar.openHiddenControls();
            }
        }, "", "What the Simplified interface hides, in the Keybindings Manager, to bring back or hide more");
        // Settings and sections that had only a control of their own, and Help's guides and logs
        SettingCommands.register(ActionCatalog::put);
        // The window's layout and the interface scale: Cmd+[ Cmd+] Cmd+\, Cmd+Shift+= - 0 (LayoutKeys)
        org.helioviewer.jhv.gui.component.LayoutKeys.register(ActionCatalog::put);
        // Default keys for commands whose actions are built without one (Gilly, 2026-11-11), before the person's own
        int menu = DesktopIntegration.menuShortcutMask;
        defaultKey("copyFrame", java.awt.event.KeyEvent.VK_C, menu | java.awt.event.InputEvent.SHIFT_DOWN_MASK);
        defaultKey("duplicateLayer", java.awt.event.KeyEvent.VK_D, menu);
        defaultKey(org.helioviewer.jhv.identify.IdentifyActions.FIND_BODY, java.awt.event.KeyEvent.VK_F, menu);
        defaultKey(org.helioviewer.jhv.identify.IdentifyActions.UNDER_CURSOR, java.awt.event.KeyEvent.VK_I, menu);
        defaultKey("quickShare", java.awt.event.KeyEvent.VK_E, menu);
        defaultKey("punchLatest", java.awt.event.KeyEvent.VK_L, menu);
        // The person's own keybindings (Settings > Keybindings), applied over the defaults stated above
        org.helioviewer.jhv.gui.registry.KeyBindings.apply();
    }

    private static Action toggle(String name, Runnable run) {
        return new AbstractAction(name) {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                run.run();
            }
        };
    }

    /** A switch of the interface mode: ticked while it is on, whoever turned it on. */
    @SuppressWarnings("serial")
    private static final class ModeSwitch extends AbstractAction {
        private final java.util.function.BooleanSupplier get;
        private final java.util.function.Consumer<Boolean> set;

        ModeSwitch(String name, java.util.function.BooleanSupplier _get, java.util.function.Consumer<Boolean> _set) {
            super(name);
            get = _get;
            set = _set;
            putValue(SELECTED_KEY, get.getAsBoolean());
            InterfaceMode.addListener(() -> putValue(SELECTED_KEY, get.getAsBoolean()));
        }

        @Override
        public void actionPerformed(java.awt.event.ActionEvent e) {
            // A menu check box has already changed its own state; anything else (search, a command) toggles
            set.accept(e.getSource() instanceof javax.swing.AbstractButton b ? b.isSelected() : !get.getAsBoolean());
        }
    }

    /** Switches whose Action does not carry their state. */
    private static final Map<String, java.util.function.BooleanSupplier> STATES = Map.of(
            "toggleTracking", org.helioviewer.jhv.app.state.ViewState::isTracking,
            "toggleDiffRotation", org.helioviewer.jhv.app.state.ViewState::isDifferentialRotation,
            "toggleCorona", org.helioviewer.jhv.app.state.ViewState::isShowCorona,
            "toggleMultiview", org.helioviewer.jhv.app.state.ViewState::isMultiview,
            "separateMultiviewZoom", () -> org.helioviewer.jhv.display.Display.separateViewportZoom,
            "fitNewMultiviewLayers", org.helioviewer.jhv.app.DisplaySettings::getFitNewMultiviewLayers);

    /** Whether the switch {@code id} is on now, or null for a command that is not a switch. */
    @Nullable
    public static Boolean state(String id) {
        java.util.function.BooleanSupplier s = STATES.get(id);
        if (s != null)
            return s.getAsBoolean();
        Entry e = get(id);
        if (e != null && e.action() instanceof SettingCommands.Toggle t)
            return t.on();
        return e != null && e.action().getValue(Action.SELECTED_KEY) instanceof Boolean b ? b : null;
    }

    private static void defaultKey(String id, int key, int modifiers) {
        entries.get(id).action().putValue(Action.ACCELERATOR_KEY, javax.swing.KeyStroke.getKeyStroke(key, modifiers));
    }

    /** How a catalogue in another package hands its commands to register(). */
    @FunctionalInterface
    public interface Registrar {
        void put(String id, Action action, String menuPath, String description);
    }

    /**
     * Only inside register(). An empty description reads the action's own name; a duplicate id is a
     * programming error and stops the catalog from building.
     */
    static void put(String id, Action action, String menuPath, String description) {
        if (entries.containsKey(id))
            throw new IllegalStateException("duplicate action id " + id);
        String text = description.isEmpty() ? String.valueOf(action.getValue(Action.NAME)) : description;
        entries.put(id, new Entry(id, action, menuPath, text));
    }

    /** Whether the catalog has been built: for a reader that must not be the one that builds it (a tooltip). */
    public static synchronized boolean isBuilt() {
        return !entries.isEmpty();
    }

    @Nullable
    public static synchronized Entry get(String id) {
        register();
        return entries.get(id);
    }

    /** Every entry, in registration order. */
    public static synchronized Collection<Entry> all() {
        register();
        return Collections.unmodifiableCollection(entries.values());
    }

    /** The first component under {@code root}, depth first, whose name is {@code id}; menus are searched through their items. */
    @Nullable
    public static Component find(Container root, String id) {
        if (id.equals(root.getName()))
            return root;
        Component[] children = root instanceof JMenu menu ? menu.getMenuComponents() : root.getComponents();
        for (Component child : children) {
            if (child instanceof Container container) {
                Component hit = find(container, id);
                if (hit != null)
                    return hit;
            } else if (id.equals(child.getName()))
                return child;
        }
        return null;
    }

    /**
     * Writes the catalog as a Markdown table to the file named by the one argument (docs/actions.md).
     * A file rather than standard output: guards.py ratchets System.out prints in src/. Needs a
     * display, because the actions read the platform's menu shortcut mask.
     */
    public static void main(String[] args) throws java.io.IOException {
        if (args.length != 1)
            throw new IllegalArgumentException("usage: ActionCatalog <output.md>");
        Platform.init();
        StringBuilder md = new StringBuilder("# Action ids\n\nGenerated by `ActionCatalog.main` (HS-8). Ids are API: never rename one. "
                + "Toolbar ids that name a control rather than a command: "
                + String.join(", ", new java.util.TreeSet<>(TOOLBAR_CONTROLS)) + ".\n\n| id | menu | description |\n|---|---|---|\n");
        for (Entry e : all())
            md.append("| `").append(e.id()).append("` | ")
                    .append(e.menuPath().isEmpty() ? "(none)" : e.menuPath().replace("|", "\\|"))
                    .append(" | ").append(e.description().replace("|", "\\|")).append(" |\n");
        java.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), md.toString());
    }

    private ActionCatalog() {}
}
