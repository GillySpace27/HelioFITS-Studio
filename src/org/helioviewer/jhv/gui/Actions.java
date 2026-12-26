package org.helioviewer.jhv.gui;

import java.awt.FileDialog;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import javax.swing.AbstractAction;
import javax.swing.JOptionPane;
import javax.swing.JFrame;
import javax.swing.KeyStroke;

import org.helioviewer.jhv.annotation.Annotations;
import org.helioviewer.jhv.app.AppInfo;
import org.helioviewer.jhv.app.Commands;
import org.helioviewer.jhv.app.DisplaySettings;
import org.helioviewer.jhv.app.ExitHooks;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.app.state.State;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.gui.component.MoviePanel;
import org.helioviewer.jhv.gui.dialog.AspiicsDialog;
import org.helioviewer.jhv.gui.dialog.LoadStateDialog;
import org.helioviewer.jhv.gui.dialog.PunchDialog;
import org.helioviewer.jhv.gui.dialog.SoarDialog;
import org.helioviewer.jhv.gui.dialog.SynopticDialog;
import org.helioviewer.jhv.io.DataSources;
import org.helioviewer.jhv.io.ExtensionFileFilter;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layer;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.layers.ModelLayer;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.timelines.Timelines;

@SuppressWarnings({"serial", "this-escape"})
public final class Actions {

    public static final AbstractAction PLAY_PAUSE = new PlayPauseAction();
    public static final AbstractAction PREVIOUS_FRAME = new PreviousFrameAction();
    public static final AbstractAction NEXT_FRAME = new NextFrameAction();
    public static final AbstractAction RECORD = new RecordAction();
    public static final AbstractAction TRIM_START = new TrimStartAction();
    public static final AbstractAction TRIM_END = new TrimEndAction();
    public static final AbstractAction TRIM_RESET = new TrimResetAction();

    // Set the movie's in/out trim points to the current frame; shared by the top scrubber and the
    // bottom timeline so you can scrub to a moment (e.g. an instrument coming online in the coverage
    // track) and trim there with the same keys. The I/O keys are bound on the timeline components
    // (focused-only) rather than as window-wide menu accelerators, so they never hijack text typing.
    private static class TrimStartAction extends AbstractAction {
        TrimStartAction() {
            super("Trim Start Here (I)");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.trimStartHere();
        }
    }

    private static class TrimEndAction extends AbstractAction {
        TrimEndAction() {
            super("Trim End Here (O)");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.trimEndHere();
        }
    }

    private static class TrimResetAction extends AbstractAction {
        TrimResetAction() {
            super("Reset Trim");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.trimReset();
        }
    }

    // Skip the frame on screen in playback and export; nothing is deleted (HS-20). No default key:
    // Delete and Backspace already belong to the canvas, and Edit > Undo brings a frame back.
    public static class SkipFrame extends AbstractAction {
        public SkipFrame() {
            super("Skip This Frame");
            putValue(SHORT_DESCRIPTION, "Leave the frame on screen out of playback and export. It stays downloaded, and greyed in the coverage track");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.skipFrame();
        }
    }

    public static class RestoreSkippedFrames extends AbstractAction {
        public RestoreSkippedFrames() {
            super("Restore Skipped Frames");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.restoreSkippedFrames();
        }
    }

    public abstract static class AbstractKeyAction extends AbstractAction {
        public AbstractKeyAction(String name, KeyStroke key) {
            super(name);
            putValue(ACCELERATOR_KEY, key);
        }
    }

    public static class ClearAnnotations extends AbstractAction {
        public ClearAnnotations() {
            super("Clear Annotations");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Annotations.clear();
            DisplayController.display();
        }
    }

    // Output-only fullscreen, the same toggle as the toolbar Presentation button.
    public static class TogglePresentationMode extends AbstractKeyAction {
        public TogglePresentationMode() {
            super("Present", KeyStroke.getKeyStroke(KeyEvent.VK_P, DesktopIntegration.menuShortcutMask | InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.gui.component.ToolBar.togglePresentationMode();
        }
    }

    public static class TrackCME extends AbstractAction {
        public TrackCME() {
            super("Find CMEs to Track...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.event.info.CactusTrackPanel.open();
        }
    }

    public static class TrackComet extends AbstractAction {
        public TrackComet() {
            super("Find Comets to Track...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.event.info.CometTrackPanel.open();
        }
    }

    public static class ExitProgram extends AbstractKeyAction {
        public ExitProgram() {
            super("Quit", KeyStroke.getKeyStroke(KeyEvent.VK_Q, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (ExitHooks.exitProgram()) // the unsaved-changes prompt can still cancel the quit
                System.exit(0);
        }
    }

    public static class LoadState extends AbstractKeyAction {
        public LoadState() {
            super("Open Session...", KeyStroke.getKeyStroke(KeyEvent.VK_O, DesktopIntegration.menuShortcutMask | InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            File state = LoadStateDialog.get();
            if (state != null) {
                Commands.loadState(state.toURI());
                if (!org.helioviewer.jhv.app.state.TemplateLibrary.isTemplate(state)) // a template is a starting point, never the save target
                    org.helioviewer.jhv.app.Session.setSessionFile(state, true); // this window now IS that project
            }
        }
    }

    public static class NewLayer extends AbstractKeyAction {
        public NewLayer() {
            super("New Image Layer\u2026", KeyStroke.getKeyStroke(KeyEvent.VK_N, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            MoviePanel.getInstance().showNewLayerSelector();
        }
    }

    public static class NewSoarLayer extends AbstractAction {
        public NewSoarLayer() {
            super("New SOAR Layer…");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            SoarDialog.getInstance().showDialog();
        }
    }

    public static class NewSynopticLayer extends AbstractAction {
        public NewSynopticLayer() {
            super("New Synoptic Layer...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            SynopticDialog.getInstance().showDialog();
        }
    }

    public static class NewPunchLayer extends AbstractAction {
        public NewPunchLayer() {
            super("New PUNCH Layer…");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            PunchDialog.getInstance().showDialog();
        }
    }

    public static class PunchLatestAction extends AbstractAction {
        public PunchLatestAction() {
            super("PUNCH Latest");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.io.PunchLatest.open("3", "CAM", msg -> org.helioviewer.jhv.app.Log.warn(msg));
        }
    }

    /** Send to Python (HS-13): the active layer's FITS sources as double-precision science FITS under Exports/, snippet on the clipboard, SAMP notified. */
    public static class SendToPython extends AbstractAction {
        // One export at a time, from any path (menu, panel button, palette): a second click while one ran
        // used to start a second export into its own folder, with its own clipboard snippet.
        private static final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
        private static final java.util.concurrent.atomic.AtomicReference<String> progress = new java.util.concurrent.atomic.AtomicReference<>(); // what the footer's activity light names; null when idle

        public SendToPython() {
            super("Send to Python");
        }

        @javax.annotation.Nullable
        public static String progress() {
            return progress.get();
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            ImageLayer layer = Layers.getActiveImageLayer();
            if (layer == null) {
                org.helioviewer.jhv.app.Message.warn("Send to Python", "Select an image layer first.");
                return;
            }
            List<File> sources = org.helioviewer.jhv.io.FitsExport.fitsFiles(layer.getSourceUris(), org.helioviewer.jhv.io.NetFileCache::cachedFile);
            if (sources.isEmpty()) {
                org.helioviewer.jhv.app.Message.warn("Send to Python", org.helioviewer.jhv.io.PythonHandoff.refusal(org.helioviewer.jhv.io.UseFits.applies(layer.getView()), layer.getSourceUris()));
                return;
            }
            if (!running.compareAndSet(false, true))
                return;
            java.nio.file.Path out = java.nio.file.Path.of(org.helioviewer.jhv.io.Directories.EXPORTS.getPath(),
                    "python-" + java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.now()));
            // The clicked panel button counts the files; the menu item and every layer's button grey out.
            javax.swing.AbstractButton button = e.getSource() instanceof javax.swing.AbstractButton b && !(b instanceof javax.swing.JMenuItem) ? b : null;
            String label = button == null ? null : button.getText();
            int total = sources.size();
            progress.set("Sending " + total + " file(s) to Python");
            setEnabled(false);
            if (button != null)
                button.setText("Exporting…");
            java.util.function.IntConsumer step = n -> {
                progress.set("Sending to Python: file " + n + " of " + total);
                if (button != null)
                    java.awt.EventQueue.invokeLater(() -> button.setText("Exporting " + n + "/" + total + "…"));
            };
            Runnable idle = () -> {
                progress.set(null);
                setEnabled(true);
                if (button != null)
                    button.setText(label);
            };
            String creditKey = org.helioviewer.jhv.movie.InstrumentCredit.key(layer); // on the event thread, before the work leaves it
            org.helioviewer.jhv.io.PythonHandoff.Shown shown = org.helioviewer.jhv.io.PythonHandoff.Shown.of(layer); // the same
            Task.submitBackground("send-to-python", () -> {
                try {
                    org.json.JSONObject session = org.helioviewer.jhv.movie.Provenance.session();
                    // Each file carries its processing record (HISTORY block, HFRECORD extension, sidecar); hfrecord.json covers the export.
                    org.json.JSONObject manifest = org.helioviewer.jhv.io.FitsExport.export(sources, out, session, step,
                            new org.helioviewer.jhv.io.FitsExport.Layer(layer.getId(), layer.getName(), creditKey), org.helioviewer.jhv.movie.ProcessingRecord.identities());
                    // What the picture has taken off and the files do not: said in the manifest, and LASCO backgrounds written beside them.
                    org.helioviewer.jhv.io.PythonHandoff.describe(out, manifest, sources, shown);
                    List<File> written = new ArrayList<>();
                    for (File source : sources)
                        written.add(out.resolve(org.helioviewer.jhv.io.FitsExport.outputName(source)).toFile());
                    // Off the event thread: connecting to a hub can wait on the network. No hub sends nothing and fails nothing.
                    int reached = org.helioviewer.jhv.io.samp.SampClient.sendFitsFiles(written);
                    String samp = reached > 0
                            ? "Sent over SAMP (image.load.fits) to " + reached + " client(s)."
                            : "No SAMP client was listening, so nothing was sent over SAMP (extra/samp/receive_fits.py is one).";
                    return new String[]{org.helioviewer.jhv.io.FitsExport.snippet(out, manifest), org.helioviewer.jhv.io.PythonHandoff.done(out, manifest, samp)};
                } finally { // queued ahead of the success or failure report, so the button is back before its dialog
                    running.set(false);
                    java.awt.EventQueue.invokeLater(idle);
                }
            }, r -> {
                TransferAccess.writeClipboard(r[0]);
                org.helioviewer.jhv.app.Message.info("Send to Python", r[1]);
            }, "Error exporting FITS for Python");
        }
    }

    public static class NewAspiicsLayer extends AbstractAction {
        public NewAspiicsLayer() {
            super("New ASPIICS Layer...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            AspiicsDialog.getInstance().showDialog();
        }
    }

    public static class NewPointCloudLayer extends AbstractAction {
        public NewPointCloudLayer() {
            super("New Point Cloud Layer...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            // Pick the file(s) up front, like the other "New … Layer" actions. Multi-select so a whole
            // folder of per-frame clouds loads into ONE layer as a time series (the layer keys them by
            // timestamp and shows the one nearest the movie time) — select all the files in the folder.
            FileDialog fileDialog = new FileDialog(MainFrame.get(), "Choose point cloud files (select several for a time series)", FileDialog.LOAD);
            fileDialog.setMultipleMode(true);
            fileDialog.setFilenameFilter((dir, name) -> {
                String n = name.toLowerCase(java.util.Locale.ROOT);
                return n.endsWith(".json") || n.endsWith(".json.gz");
            });
            fileDialog.setDirectory(Settings.getProperty("path.local"));
            fileDialog.setVisible(true);

            File[] files = fileDialog.getFiles();
            if (files.length > 0) {
                Settings.setProperty("path.local", fileDialog.getDirectory()); // remember the current directory for future
                org.helioviewer.jhv.plugins.pointcloud.PointCloudLayer layer = new org.helioviewer.jhv.plugins.pointcloud.PointCloudLayer(null);
                org.helioviewer.jhv.layers.Layers.add(layer);
                for (File f : files) // all into the one layer -> a time series
                    layer.load(f.toURI());
            }
        }
    }

    public static class OpenLocalFile extends AbstractKeyAction {
        public OpenLocalFile() {
            super("Open Image Layer...", KeyStroke.getKeyStroke(KeyEvent.VK_O, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            FileDialog fileDialog = new FileDialog(MainFrame.get(), "Choose a file", FileDialog.LOAD);
            // does not work on Windows
            fileDialog.setFilenameFilter(ExtensionFileFilter.Image);
            fileDialog.setMultipleMode(true);
            fileDialog.setDirectory(Settings.getProperty("path.local"));
            fileDialog.setVisible(true);

            String directory = fileDialog.getDirectory();
            File[] fileNames = fileDialog.getFiles();
            if (fileNames.length > 0 && directory != null) {
                Settings.setProperty("path.local", directory); // remember the current directory for future
                ArrayList<URI> uris = new ArrayList<>(fileNames.length);
                for (File f : fileNames) {
                    if (f.isFile() && f.canRead()) // cannot select directories anyway
                        uris.add(f.toURI());
                }
                Commands.loadImage(uris);
            }
        }
    }

    public static class OpenModel extends AbstractAction {
        public OpenModel() {
            super("Open Model Layer...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            FileDialog fileDialog = new FileDialog(MainFrame.get(), "Choose a 3D model", FileDialog.LOAD);
            fileDialog.setFilenameFilter(ExtensionFileFilter.Model);
            fileDialog.setDirectory(Settings.getProperty("path.local"));
            fileDialog.setVisible(true);

            String directory = fileDialog.getDirectory();
            String fileName = fileDialog.getFile();
            if (directory == null || fileName == null)
                return;

            Settings.setProperty("path.local", directory);
            File file = new File(directory, fileName);
            if (!file.isFile() || !file.canRead())
                return;

            URI uri = file.toURI();
            Task.submitBackground(uri.toString(), () -> new ModelLayer(uri), Layers::add, "Error loading model");
        }
    }

    public static class OpenURLinBrowser extends AbstractAction {
        private final String urlToOpen;

        public OpenURLinBrowser(String name, String url) {
            super(name);
            urlToOpen = url;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            DesktopIntegration.openURL(urlToOpen);
        }
    }

    /**
     * Help > Open User Manual: the HFStudio-Guide.pdf of this build's release. If that file is not
     * there (a development build, a release not yet published, no network), the releases page opens
     * instead, so the menu item always lands somewhere.
     */
    public static class OpenUserManual extends AbstractAction {
        public OpenUserManual() {
            super("Open User Manual");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            String guide = AppInfo.guideURL(AppInfo.version);
            Thread t = new Thread(() -> DesktopIntegration.openURL(reachable(guide) ? guide : AppInfo.downloadURL), "open-user-manual");
            t.setDaemon(true);
            t.start();
        }

        private static boolean reachable(String url) {
            if (url.equals(AppInfo.downloadURL))
                return true;
            try {
                java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                        .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                        // the proxy the app is configured with, credentials included (io/ProxySettings)
                        .proxy(java.net.ProxySelector.getDefault())
                        .authenticator(new java.net.Authenticator() {
                            @Override
                            protected java.net.PasswordAuthentication getPasswordAuthentication() {
                                return java.net.Authenticator.requestPasswordAuthentication(getRequestingHost(), getRequestingSite(),
                                        getRequestingPort(), getRequestingProtocol(), getRequestingPrompt(), getRequestingScheme(),
                                        getRequestingURL(), getRequestorType());
                            }
                        })
                        .connectTimeout(java.time.Duration.ofSeconds(5)).build();
                java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(URI.create(url))
                        .method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody())
                        .timeout(java.time.Duration.ofSeconds(5)).build();
                return org.helioviewer.jhv.activity.NetActivity.send(client, req, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode() / 100 == 2;
            } catch (java.io.IOException | IllegalArgumentException ex) {
                return false;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    public static class Paste extends AbstractKeyAction {
        public Paste() {
            super("Paste", KeyStroke.getKeyStroke(KeyEvent.VK_V, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            TransferAccess.readClipboard();
        }
    }

    public static class ResetCamera extends AbstractAction {
        public ResetCamera() {
            super("Reset View");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.resetView();
        }
    }

    /** 3D only: puts the camera at Earth (its longitude, 1 au out), whatever the viewpoint behaviour was. */
    public static class ViewFromEarth extends AbstractAction {
        public ViewFromEarth() {
            super("View from Earth");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            var vl = Layers.getViewpointLayer();
            if (vl == null || !Display.mode.rendersIn3D())
                return;
            var o = vl.getOptions();
            o.setFreeSource(org.helioviewer.jhv.layers.ViewpointLayerOptions.FreeSource.EARTH, DisplayController.ViewpointApplyMode.KEEP_TRANSFORM);
            o.setBehaviour(org.helioviewer.jhv.layers.ViewpointLayerOptions.CameraBehaviour.FREE, DisplayController.ViewpointApplyMode.RESET);
            org.helioviewer.jhv.layers.ViewpointLayerOptions.refreshPanel();
        }
    }

    public static class ReloadSources extends AbstractKeyAction {
        public ReloadSources() {
            super("Reload Datasets Listings",
                    KeyStroke.getKeyStroke(KeyEvent.VK_R, DesktopIntegration.menuShortcutMask | InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            DataSources.loadSources(false);
            Timelines.requestCatalog();
        }
    }

    public static class ResetCameraAxis extends AbstractAction {
        public ResetCameraAxis() {
            super("Reset View Axis");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.resetViewAxis();
        }
    }

    public static class SeparateMultiviewZoom extends AbstractAction {
        public SeparateMultiviewZoom() {
            super("Separate Multiview Zoom");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Display.setSeparateViewportZoom(!Display.separateViewportZoom);
            DisplayController.render(1);
        }
    }

    public static class DisplaySettingsDialog extends AbstractAction {
        public DisplaySettingsDialog() {
            super("Display Scaling\u2026");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            DisplayScale.showDialog(MainFrame.get());
        }
    }

    public static class FitNewMultiviewLayers extends AbstractAction {
        public FitNewMultiviewLayers() {
            super("Zoom to Fit New Layers in Multiview");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            DisplaySettings.setFitNewMultiviewLayers(!DisplaySettings.getFitNewMultiviewLayers());
        }
    }

    public static class Rotate90Camera extends AbstractAction {
        private final String axis;

        public Rotate90Camera(String name, String _axis) {
            super(name);
            axis = _axis;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.rotateView90(axis);
        }
    }

    private static class PlayPauseAction extends AbstractKeyAction {
        PlayPauseAction() {
            super("Play/Pause Movie", KeyStroke.getKeyStroke(KeyEvent.VK_P, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.togglePlayback();
        }
    }

    private static class PreviousFrameAction extends AbstractKeyAction {
        PreviousFrameAction() {
            super("Step to Previous Frame", KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, DesktopIntegration.menuShortcutMask | InputEvent.ALT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (Player.isPlaying())
                Commands.pause();
            Commands.previousFrame();
        }
    }

    private static class NextFrameAction extends AbstractKeyAction {
        NextFrameAction() {
            super("Step to Next Frame", KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, DesktopIntegration.menuShortcutMask | InputEvent.ALT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (Player.isPlaying())
                Commands.pause();
            Commands.nextFrame();
        }
    }

    private static class RecordAction extends AbstractKeyAction {
        RecordAction() {
            super("Start/Stop Recording", KeyStroke.getKeyStroke(KeyEvent.VK_R, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (ExportMovie.isRecording())
                Commands.recordStop();
            else
                Commands.recordStart(CompletionNotifications.recordingContext(), null);
        }
    }

    public static class SaveState extends AbstractKeyAction {
        public SaveState() {
            super("Save Session", KeyStroke.getKeyStroke(KeyEvent.VK_S, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            State.save(Settings.getProperty("path.state"), "state__" + TimeUtils.formatFilename(System.currentTimeMillis()) + ".jhv");
            org.helioviewer.jhv.app.Session.markSaved();
            org.helioviewer.jhv.app.Commands.rememberScaling(); // what the / canvas key goes back to
        }
    }

    /**
     * Share Scene (HS-16): the session as a file to hand to someone else. The home folder is written as "~"
     * in every string (PortableScene) and the local files outside the cache, which the receiver will not
     * have, are listed first so the choice to go on is an informed one. The open session is not renamed.
     */
    public static class ShareScene extends AbstractAction {
        public ShareScene() {
            super("Share Scene...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.app.state.PortableScene.Result portable = org.helioviewer.jhv.app.state.PortableScene.of(
                    State.snapshot(), System.getProperty("user.home"), org.helioviewer.jhv.io.Directories.FILECACHE.getPath());
            if (!portable.localFiles().isEmpty()) {
                List<String> shown = portable.localFiles().size() > 12 ? portable.localFiles().subList(0, 12) : portable.localFiles();
                int answer = JOptionPane.showConfirmDialog(MainFrame.get(),
                        portable.localFiles().size() + " local file(s) in this scene are not in the cache; the person you share it with will not have them:\n\n"
                                + String.join("\n", shown) + (shown.size() < portable.localFiles().size() ? "\n..." : "")
                                + "\n\nShare the scene anyway?",
                        "Share Scene", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
                if (answer != JOptionPane.OK_OPTION)
                    return;
            }
            FileDialog fileDialog = new FileDialog(MainFrame.get(), "Share Scene as...", FileDialog.SAVE);
            fileDialog.setFilenameFilter(ExtensionFileFilter.JHV);
            fileDialog.setMultipleMode(false);
            fileDialog.setDirectory(org.helioviewer.jhv.io.Directories.EXPORTS.getPath());
            fileDialog.setFile("scene-" + TimeUtils.formatFilename(System.currentTimeMillis()) + ".jhv");
            fileDialog.setVisible(true);
            String directory = fileDialog.getDirectory(), file = fileDialog.getFile();
            if (directory != null && file != null)
                State.write(portable.scene(), directory, file.endsWith(".jhv") ? file : file + ".jhv");
        }
    }

    public static class QuickShare extends AbstractAction {
        public QuickShare() {
            super("Quick Share");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.gui.QuickShare.run();
        }
    }

    public static class CopyFrame extends AbstractAction {
        public CopyFrame() {
            super("Copy Frame");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            FrameCopy.copy();
        }
    }

    public static class SaveStateAs extends AbstractKeyAction {
        public SaveStateAs() {
            super("Save Session As...", KeyStroke.getKeyStroke(KeyEvent.VK_S, DesktopIntegration.menuShortcutMask | InputEvent.ALT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            FileDialog fileDialog = new FileDialog(MainFrame.get(), "Save as...", FileDialog.SAVE);
            // does not work on Windows
            fileDialog.setFilenameFilter(ExtensionFileFilter.JHV);
            fileDialog.setMultipleMode(false);
            fileDialog.setDirectory(Settings.getProperty("path.state"));
            fileDialog.setFile(org.helioviewer.jhv.app.Session.suggestedSaveName() + ".jhv");
            fileDialog.setVisible(true);

            String directory = fileDialog.getDirectory();
            String file = fileDialog.getFile();
            if (directory != null && file != null) {
                Settings.setProperty("path.state", directory); // remember the current directory for future
                if (!file.toLowerCase().endsWith(".jhv"))
                    file += ".jhv";
                // Through SessionOffline, not State: a session saved by hand is the one meant to
                // survive being opened somewhere else, so it is worth pulling its data down. The
                // autosaves in Session go straight to State and stay cheap.
                org.helioviewer.jhv.app.state.SessionOffline.save(directory, file);
                org.helioviewer.jhv.app.Session.setSessionFile(new java.io.File(directory, file), true);
            }
        }
    }

    // Opens another HelioFITS Studio window as a separate process ("jhv.secondary"), so the user can
    // start a new session without closing the current one — like opening a second Excel window.
    // Extra windows are scratch sessions (no autosave/restore); only the primary keeps continuity.
    // The persistent FileCache is shared across processes, so no dataset is re-downloaded.
    public static class NewWindow extends AbstractKeyAction {
        private static final long GB = 1024L * 1024 * 1024;

        public NewWindow() {
            super("Open New Window", KeyStroke.getKeyStroke(KeyEvent.VK_N, DesktopIntegration.menuShortcutMask | InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (!confirmMemory())
                return;
            org.helioviewer.jhv.app.Session.spawnWindow(org.helioviewer.jhv.app.Session.newWindowFile());
        }

        // Standard-practice guardrail (cf. Excel warning on low resources): if free physical
        // memory is tight, confirm before adding another process instead of risking an OOM.
        private static boolean confirmMemory() {
            try {
                java.lang.management.OperatingSystemMXBean bean = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
                if (bean instanceof com.sun.management.OperatingSystemMXBean os) {
                    long free = os.getFreeMemorySize();
                    if (free < 2 * GB) {
                        int r = JOptionPane.showConfirmDialog(MainFrame.get(),
                                String.format("Only %.1f GB of memory is free. Opening another window may run the machine short. Open it anyway?", free / (double) GB),
                                "Low Memory", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
                        return r == JOptionPane.OK_OPTION;
                    }
                }
            } catch (Throwable ignore) {} // never block the feature on a metrics hiccup
            return true;
        }
    }

    // Clears every user-added layer and the annotations for a fresh start. Deletable is the same
    // test the row's "x" control uses, so this drops whatever the user loaded -- image layers,
    // point clouds, anything added later -- while the always-present defaults (grid, viewpoint,
    // miniview and friends) stay. Clearing only the image layers left point clouds behind in a
    // session that was supposed to be empty. The session autosaves the now-empty state, so the
    // previous auto-restore is replaced; named .jhv saves are untouched.
    public static class NewSession extends AbstractAction {
        public NewSession() {
            super("Start New Session");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            List<Layer> removable = Layers.getLayers().stream().filter(Layer::isDeletable).toList();
            // Timeline tracks the user added (bands, automation tracks) are loaded content as much as
            // image layers are. The built-in lanes are not deletable and stay, as the grid does above.
            List<org.helioviewer.jhv.timelines.TimelineLayer> tracks = org.helioviewer.jhv.timelines.TimelineLayers.get()
                    .stream().filter(org.helioviewer.jhv.timelines.TimelineLayer::isDeletable).toList();
            if (!removable.isEmpty() || !tracks.isEmpty() || org.helioviewer.jhv.display.CMETracker.isTracking()) {
                int r = JOptionPane.showConfirmDialog(MainFrame.get(),
                        "Clear all loaded layers and start a new session?",
                        "New Session", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
                if (r != JOptionPane.OK_OPTION)
                    return;
            }
            clear();
        }

        /** Empties the scene and returns the window to Untitled, without asking. */
        public void clear() {
            List<Layer> removable = Layers.getLayers().stream().filter(Layer::isDeletable).toList();
            List<org.helioviewer.jhv.timelines.TimelineLayer> tracks = org.helioviewer.jhv.timelines.TimelineLayers.get()
                    .stream().filter(org.helioviewer.jhv.timelines.TimelineLayer::isDeletable).toList();
            try {
                // The fresh-install scene: projection, camera mode and the built-in layers' settings
                // reset too, not only the layer list (HS-10).
                org.helioviewer.jhv.app.state.BlankSession.apply();
            } catch (RuntimeException ex) {
                org.helioviewer.jhv.app.Log.warn("Blank session failed; removing layers one by one instead", ex);
                removable.forEach(Layers::remove);
            }
            tracks.forEach(tl -> {
                tl.deleted(); // the user's gesture, as the delete column does, so an automation track goes with its lane
                org.helioviewer.jhv.timelines.Timelines.getLayers().remove(tl);
            });
            org.helioviewer.jhv.display.CMETracker.stop(); // a tracked front belongs to a layer that is gone
            Annotations.clear();
            org.helioviewer.jhv.app.Session.resetToUntitled(); // clear the name back to Untitled
            Commands.resetView();
        }
    }

    public static class CloseWindow extends AbstractKeyAction {
        public CloseWindow() {
            super("Close Window", KeyStroke.getKeyStroke(KeyEvent.VK_W, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (ExitHooks.exitProgram(true)) // close THIS window (drop it from the reopen set)
                System.exit(0);
        }
    }

    // Reload the current session file, discarding unsaved changes (standard "Revert to Saved").
    public static class RevertToSaved extends AbstractAction {
        public RevertToSaved() {
            super("Revert to Saved");
        }

        // The file to revert to once the person has confirmed, else null. The session bar's Revert button asks the same way.
        public static File confirmed(java.awt.Component parent) {
            File f = org.helioviewer.jhv.app.Session.currentSessionFile();
            if (f == null || !f.isFile())
                return null;
            int r = JOptionPane.showConfirmDialog(parent,
                    "Discard changes and revert to the last saved state?",
                    "Revert to Saved", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            return r == JOptionPane.OK_OPTION ? f : null;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            File f = confirmed(MainFrame.get());
            if (f != null)
                Commands.loadState(f.toURI());
        }
    }

    // One Open Recent entry.
    public static class OpenRecent extends AbstractAction {
        private final java.io.File file;

        public OpenRecent(java.io.File _file) {
            super(_file.getName());
            file = _file;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.loadState(file.toURI());
            if (!org.helioviewer.jhv.app.state.TemplateLibrary.isTemplate(file)) // a template is a starting point, never the save target
                org.helioviewer.jhv.app.Session.setSessionFile(file, true);
        }
    }

    // A session from another install: opened as a copy would be, with no save target, so Save asks for a name.
    public static class OpenFromInstall extends AbstractAction {
        private final java.io.File file;

        public OpenFromInstall(org.helioviewer.jhv.io.Siblings.Entry e) {
            super("[" + e.install() + "] " + e.file().getName());
            file = e.file();
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.loadState(file.toURI());
        }
    }

    // Copy the other installs' recent sessions and cache index into this install. Never overwrites.
    public static class ImportFromInstalls extends AbstractAction {
        public ImportFromInstalls() {
            super("Import Into This Install");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            int states = 0;
            for (var s : org.helioviewer.jhv.io.Siblings.recents())
                if (org.helioviewer.jhv.io.Siblings.importState(s.file()) != null)
                    states++;
            int moves = org.helioviewer.jhv.io.LibraryStore.importMoves();
            org.helioviewer.jhv.app.Message.info("Import from other installs", "Copied " + states + " recent session(s) into States, and "
                    + moves + " cached file location(s) into this install's cache index.");
        }
    }

    public static class ClearRecents extends AbstractAction {
        public ClearRecents() {
            super("Clear Menu");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.app.Session.clearRecents();
        }
    }

    // Pins the current session as the default that auto-loads on every launch (the user's
    // "set this as the default dataset"). Writes a stable default.jhv and points startup at it,
    // taking precedence over the auto-restored last session.
    public static class SetDefaultSession extends AbstractAction {
        public SetDefaultSession() {
            super("Set Current Session as Default");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            String dir = Settings.getProperty("path.state");
            if (dir == null)
                dir = org.helioviewer.jhv.io.Directories.STATES.getPath();
            String file = "default.jhv";
            State.saveNow(dir, file);
            Settings.setProperty("startup.loadState", java.nio.file.Path.of(dir, file).toString());
            org.helioviewer.jhv.app.Message.info("Default Session", "This session will load automatically on startup.");
        }
    }

    // Clears the pinned default; startup falls back to auto-restoring the last session.
    public static class ClearDefaultSession extends AbstractAction {
        public ClearDefaultSession() {
            super("Clear Default Session");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Settings.setProperty("startup.loadState", "false");
            org.helioviewer.jhv.app.Message.info("Default Session", "Startup will reopen your last session instead.");
        }
    }

    // A citation-ready block for the scene on screen: the build, the data, what to cite.
    public static class CopyProvenance extends AbstractAction {
        public CopyProvenance() {
            super("Copy Provenance");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            TransferAccess.writeClipboard(org.helioviewer.jhv.movie.Provenance.citation(org.helioviewer.jhv.movie.Provenance.session()));
        }
    }

    public static class SDOCutOut extends AbstractAction {
        public SDOCutOut() {
            super("SDO Cut-out");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            String baseURL = "https://www.lmsal.com/get_aia_data/?";
            DesktopIntegration.openURL(baseURL + ImageLayers.getSDOCutoutString());
        }
    }

    public static class ShowDialog extends AbstractAction {
        private final Interfaces.ShowableDialog dialog;

        public ShowDialog(String name, Interfaces.ShowableDialog _dialog) {
            super(name);
            dialog = _dialog;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            dialog.showDialog();
        }
    }

    public static class CheckForUpdates extends AbstractAction {
        public CheckForUpdates() {
            super("Check for Updates...");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.app.update.UpdateCheck.checkNow(); // the releases list; NewVersionDialog read master's VERSION
        }
    }

    public static class WindowMinimize extends AbstractKeyAction {
        public WindowMinimize() {
            super("Minimize", KeyStroke.getKeyStroke(KeyEvent.VK_M, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            int state = MainFrame.get().getExtendedState();
            state ^= JFrame.ICONIFIED;
            MainFrame.get().setExtendedState(state);
        }
    }

    public static class WindowZoom extends AbstractAction {
        public WindowZoom() {
            super("Zoom");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            int state = MainFrame.get().getExtendedState();
            state ^= JFrame.MAXIMIZED_BOTH;
            MainFrame.get().setExtendedState(state);
        }
    }

    public static class ZoomFit extends AbstractKeyAction {
        public ZoomFit() {
            super("Zoom to Fit", KeyStroke.getKeyStroke(KeyEvent.VK_9, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.zoomFit();
        }
    }

    public static class ZoomTimelineFit extends AbstractKeyAction {
        public ZoomTimelineFit() {
            super("Zoom Timeline to Fit", KeyStroke.getKeyStroke(KeyEvent.VK_9, DesktopIntegration.menuShortcutMask | InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            org.helioviewer.jhv.timelines.draw.DrawController.zoomToFit();
        }
    }

    public static class ZoomFOVAnnotation extends AbstractAction {
        public ZoomFOVAnnotation() {
            super("Fit FOV Annotation");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Annotations.zoom();
            DisplayController.render(1);
        }
    }

    public static class ZoomIn extends AbstractKeyAction {
        public ZoomIn() {
            super("Zoom In", KeyStroke.getKeyStroke(KeyEvent.VK_EQUALS, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.zoomIn();
        }
    }

    public static class ZoomOneToOne extends AbstractKeyAction {
        public ZoomOneToOne() {
            super("Actual Size", KeyStroke.getKeyStroke(KeyEvent.VK_0, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.zoomOneToOne();
        }
    }

    public static class ZoomOut extends AbstractKeyAction {
        public ZoomOut() {
            super("Zoom Out", KeyStroke.getKeyStroke(KeyEvent.VK_MINUS, DesktopIntegration.menuShortcutMask));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            Commands.zoomOut();
        }
    }

    private Actions() {}
}
