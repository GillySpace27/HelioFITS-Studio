package org.helioviewer.jhv;

import java.awt.EventQueue;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.util.Locale;
import java.util.TimeZone;

import javax.swing.JFrame;

import org.helioviewer.jhv.app.AppInfo;
import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.HeadlessEDT;
import org.helioviewer.jhv.app.JHVUncaughtExceptionHandler;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.app.Theme;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.UITimer;
import org.helioviewer.jhv.io.CommandLine;
import org.helioviewer.jhv.io.DataSources;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.ProxySettings;
import org.helioviewer.jhv.opengl.AnglePbuffer;
import org.helioviewer.jhv.plugins.PluginManager;
import org.helioviewer.jhv.plugins.eve.EVEPlugin;
import org.helioviewer.jhv.plugins.pfss.PfssPlugin;
import org.helioviewer.jhv.plugins.pointcloud.PointCloudPlugin;
import org.helioviewer.jhv.plugins.swek.SWEKPlugin;
import org.helioviewer.jhv.thread.Task;

public class HFStudio {

    static void main(String[] args) throws Exception {
        // Before the theme is peeked at, because the peek reads user.properties in the new home
        // and the migration is what puts it there. Without this, the one launch that carries a
        // JHelioviewer install across, and every launch until it is carried across, would read no
        // theme and hand the window frame the default appearance while the rest of the interface
        // used the saved one. Idempotent: createPersistentDirs calls it again below and it returns
        // as soon as the new folder exists.
        Directories.migrateLegacyHome();
        // The traffic lights, the title bar and the native menus are drawn in the appearance the
        // Cocoa application is given here. It was pinned to dark, so a light theme produced a
        // light application under a dark title bar. macOS reads this exactly once, as NSApp
        // starts (libosxapp, [NSApp setAppearance:]), which is why it is set before anything
        // touches AWT and why a theme switch made later in the session cannot move it: the rest
        // of the interface changes immediately, the window frame follows on the next launch.
        System.setProperty("apple.awt.application.appearance", appearance(Theme.startupIsDark()));
        System.setProperty("apple.awt.application.name", "HelioFITS Studio");
        System.setProperty("apple.laf.useScreenMenuBar", "true");
        System.setProperty("sun.awt.noerasebackground", "true");
        org.helioviewer.jhv.gui.DisplayScale.applyUiScaleProperty(); // View > Display Scaling, before the look and feel loads
        //System.setProperty("org.lwjgl.util.NoChecks", "true");
        // Save current default system timezone in user.timezone
        System.setProperty("user.timezone", TimeZone.getDefault().getID());
        // Per default all times should be given in GMT
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        // Per default, the US locale should be used
        Locale.setDefault(Locale.US);

        // A restart (Session.restart): let the old process finish quitting first, which frees the
        // image cache it held. Bounded, so a process that will not die cannot keep this one away.
        String waitFor = System.getProperty("jhv.waitForPid");
        if (waitFor != null) {
            try {
                java.util.Optional<ProcessHandle> old = ProcessHandle.of(Long.parseLong(waitFor));
                if (old.isPresent())
                    old.get().onExit().get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (NumberFormatException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                // start anyway: the worst case is the lock message the second copy would give
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        boolean headless = isHeadless();
        // Uncaught runtime errors are reported to the GUI or stderr, depending on startup mode.
        JHVUncaughtExceptionHandler.setupHandlerForThread(headless);

        // Set the platform
        Platform.init();
        // Create persistent directories, including Logs.
        Directories.createPersistentDirs();
        // Init log
        Log.init();
        // Create transient cache directories after logging is available. On Windows this may need an ASCII-safe path.
        Directories.createCacheDirs();
        org.helioviewer.jhv.io.ExtractedFiles.useForFlatLaf(); // before anything builds the look and feel
        // Information log message
        Log.info("HelioFITS Studio started with command-line options: " + String.join(" ", args));
        if (Directories.migrationNote != null)
            Log.info(Directories.migrationNote);
        if (org.helioviewer.jhv.io.StorageFolders.note() != null)
            Log.warn(org.helioviewer.jhv.io.StorageFolders.note());

        // Read the version and revision from the JAR metafile
        AppInfo.loadVersion();

        DataSources.initSources(); // sources must be initialized before settings
        Settings.load();
        org.helioviewer.jhv.gui.InterfaceMode.start(Settings.isFresh());
        // System.setProperty("jsamp.nosystray", "true");

        // Prints the usage message
        if (CommandLine.wantsHelp(args)) {
            CommandLine.emit(System.out, CommandLine.getUsageMessage());
            return;
        }
        CommandLine.Problem problem = CommandLine.validate(args);
        if (problem != null) {
            CommandLine.emit(System.err, problem.message() + "\n\n" + CommandLine.getUsageMessage());
            Runtime.getRuntime().halt(problem.exit().code);
        }
        // Save command line arguments
        CommandLine.setArguments(args);

        ProxySettings.init();
        try {
            AppInit.loadSpice();
        } catch (Exception e) {
            Log.error("Failed to setup SPICE", e);
            Message.fatalErr("Failed to setup SPICE:\n" + e.getMessage());
            return;
        }

        PluginManager.setGUIEnabled(!headless);
        if (!headless)
            org.helioviewer.jhv.gui.DesktopDocuments.install(); // a .jhv opened from Finder, at launch or later
        if (headless)
            startHeadless();
        else
            startGUI(args.length == 0);
    }

    private static void startGUI(boolean bareLaunch) {
        EventQueue.invokeLater(() -> {
            Log.info("Start main window");
            String missingExports = org.helioviewer.jhv.app.JvmExports.missingMessage();
            if (missingExports != null) {
                Log.warn(missingExports);
                EventQueue.invokeLater(() -> org.helioviewer.jhv.app.Message.warn("Java option missing", missingExports));
            }
            UIGlobals.setLaf();
            JFrame frame = MainFrame.prepare();

            loadPlugins(true);

            frame.pack();
            MainFrame.stabilizeLeftPaneWidth();
            if (!MainFrame.boundsRestored())
                frame.setLocationRelativeTo(null);
            frame.setVisible(true);
            MainFrame.restoreChrome();
            UITimer.start();
            // Starts the desktop watch when the mode is Follow system. The theme itself is already
            // right: Theme.current() resolves through the mode, so setLaf() above put on whichever
            // half of the pair applies.
            org.helioviewer.jhv.gui.UIGlobals.applyThemeMode();
            // A way to get the layout report without a hand on the mouse. Same call the Help menu
            // makes, once the window has actually been laid out.
            org.helioviewer.jhv.gui.Tooltips.install(); // resources/data/tooltips.json, for this window and every one built later
            if (Boolean.getBoolean("jhv.probeLayout") || Boolean.getBoolean("jhv.probeTooltips"))
                new javax.swing.Timer(4000, e -> {
                    ((javax.swing.Timer) e.getSource()).stop();
                    if (Boolean.getBoolean("jhv.probeLayout"))
                        org.helioviewer.jhv.gui.LayoutProbe.logReport();
                    if (Boolean.getBoolean("jhv.probeTooltips"))
                        org.helioviewer.jhv.gui.Tooltips.logReport();
                    if (Boolean.getBoolean("jhv.probeExit"))
                        System.exit(0);
                }).start();
            if (CommandLine.isExportMode()) { // a batch job: no session tracking, autosave, dialogs, outbox or update check
                org.helioviewer.jhv.app.CliExport.run();
            } else {
                org.helioviewer.jhv.app.Session.init(); // session dirty-tracking + autosave timer
                org.helioviewer.jhv.gui.dialog.WelcomeDialog.offerAtStartup(bareLaunch); // else the tour offer; a launch with arguments is a script's
                org.helioviewer.jhv.io.FeedbackReport.retryInBackground(); // the outbox, on its own thread; never headless
                org.helioviewer.jhv.io.OneStore.bringExportsInBackground(); // a debug or development install's older exports, to the shared folder; no-op otherwise
                org.helioviewer.jhv.io.FitsCoreIngest.importCacheInBackground(); // cached files the FITS library lacks; no-op without HelioFITS Core
                org.helioviewer.jhv.io.TemplateRefresh.install(); // the template manager's Refresh Data; no-op without HelioFITS Core
                org.helioviewer.jhv.app.update.UpdateCheck.atStartup(); // at most daily, in the background, after a delay
                org.helioviewer.jhv.activity.Watchdog.start(); // pauses and cancels downloads when the window stops answering
                org.helioviewer.jhv.gui.dialog.ExportReplayWindow.startIfRequested(); // a window opened from an .hfrec draws its picture again; no-op otherwise
            }

            startInitialization(true);
        });
    }

    private static void startHeadless() throws InterruptedException {
        HeadlessEDT.invokeLater(() -> {
            Log.info("Start headless mode");
            AnglePbuffer renderer = new AnglePbuffer();
            DisplayController.setRenderRequestHandler(renderer::requestRender);

            loadPlugins(false);

            startInitialization(false);
        });
    }

    private static void loadPlugins(boolean loadTimelines) {
        try {
            Log.info("Load enabled plugins");
            if (loadTimelines)
                PluginManager.addPlugin(new EVEPlugin());
            PluginManager.addPlugin(new SWEKPlugin());
            PluginManager.addPlugin(new PfssPlugin());
            PluginManager.addPlugin(new PointCloudPlugin());
        } catch (Exception e) {
            Log.warn("Plugin load error", e);
        }
    }

    private static void startInitialization(boolean webProfilePopup) {
        Task.submitBackground("init", () -> {
            AppInit.init(webProfilePopup);
            return null;
        }, HFStudio::onSuccessInit, HFStudio::onFailureInit);
    }

    private static void onSuccessInit(Void ignoredResult) {
        DataSources.loadSources(true);
        CommandLine.load();
        org.helioviewer.jhv.io.api.LocalApi.startIfEnabled();
    }

    private static void onFailureInit(String ignoredLogContext, Throwable t) {
        Log.error(t);
        Message.err("HelioFITS Studio could not finish starting", t.getMessage() == null ? "See the log for details." : t.getMessage());
    }

    /**
     * The Cocoa appearance name for a theme's darkness.
     *
     * <p>Its own method because the two names are strings macOS validates and silently ignores
     * when they are wrong: a typo would leave the window frame at the system default with
     * nothing said, which is indistinguishable from this never having been wired up.
     */
    static String appearance(boolean dark) {
        return dark ? "NSAppearanceNameDarkAqua" : "NSAppearanceNameAqua";
    }

    private static boolean isHeadless() {
        if (GraphicsEnvironment.isHeadless()) {
            return true;
        }
        GraphicsDevice[] screens = GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
        return screens == null || screens.length == 0;
    }

}
