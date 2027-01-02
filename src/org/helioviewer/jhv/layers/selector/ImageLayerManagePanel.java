package org.helioviewer.jhv.layers.selector;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.util.Arrays;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JToggleButton;

import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.gui.CompletionNotifications;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.component.Buttons;
import org.helioviewer.jhv.gui.component.CircularProgressUI;
import org.helioviewer.jhv.gui.component.MoreSettings;
import org.helioviewer.jhv.gui.dialog.MetaDataDialog;
import org.helioviewer.jhv.io.DownloadLayer;
import org.helioviewer.jhv.io.FitsRequest;
import org.helioviewer.jhv.image.ImageDisplaySettings;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.io.PunchClient;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layer;
import org.helioviewer.jhv.metadata.ObservationType;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.View;

// Download, metadata, and PUNCH-refresh controls for the selected image layer.
// Shown in the "Manage" wrapper of the Layers section.
@SuppressWarnings("serial")
final class ImageLayerManagePanel extends JPanel {

    private final ImageLayer layer;
    /**
     * The readout, which never gets shorter than it has already been for this layer.
     *
     * <p>Its third line names the CURRENT frame's decoded size and bit depth, both of which move
     * as frames stream past, so during playback the text changes ten times a second. In a sidebar
     * narrow enough to wrap it, that line wraps and unwraps from one frame to the next, the label
     * gains and loses a line of height, and every section below it jumps: the whole options stack
     * flashing up and down while the movie plays.
     *
     * <p>Held at its high-water mark rather than fixed at a guess, because how many lines it takes
     * depends on the sidebar's width, the UI font and how much this particular layer has to say.
     * The mark is per layer without any bookkeeping, since LayerOptionSections builds one of these
     * panels per layer and keeps it. Sometimes it leaves an empty line where a longer frame
     * description used to be, which is the cost, and it is far cheaper than the alternative:
     * dropping the frame-dependent facts would take the decoded-resolution readout with them, and
     * that one is how you tell a low-resolution instrument from being zoomed out.
     */
    @SuppressWarnings("serial")
    private final JLabel readout = new JLabel() {
        private int tallest;
        private int markWidth = -1;

        /**
         * The mark only holds at one width. An HTML label's preferred height is its wrapped height
         * at the width it was last laid out at, so one squeezed layout (a sidebar mid-resize, a
         * first pass before the panel had its width) set a mark of a word per line and kept the
         * readout floating in a tall empty box from then on. The flicker this guards against
         * happens at a fixed width, so a new width starts a new mark.
         */
        private void markAtThisWidth() {
            if (getWidth() != markWidth) {
                markWidth = getWidth();
                tallest = 0;
            }
        }

        @Override
        public Dimension getPreferredSize() {
            markAtThisWidth();
            Dimension size = super.getPreferredSize();
            tallest = Math.max(tallest, size.height);
            size.height = tallest;
            return size;
        }

        /**
         * The minimum has to hold the mark too, or the label still jumps.
         *
         * <p>Preferred alone was not enough: BoxLayout and GridBagLayout both fall back to
         * minimum sizes the moment a container is short of its preferred size, which the sidebar
         * always is in width. So the label was pinned tall when asked one way and allowed to
         * collapse when asked the other, and during a download, where this text is rebuilt on
         * every frame that lands and its lines re-wrap as the digits change, that is a readout
         * that flickers up and down and drags every control under it with it.
         */
        @Override
        public Dimension getMinimumSize() {
            markAtThisWidth();
            Dimension size = super.getMinimumSize();
            size.height = Math.max(size.height, tallest);
            return size;
        }
    };
    private final org.helioviewer.jhv.gui.component.CollapsiblePane readoutSection =
            new org.helioviewer.jhv.gui.component.CollapsiblePane(READOUT_TITLE, readout, true, true, null, "layer_observation");
    private static final String READOUT_TITLE = "Observation";
    private long lastReadoutSig = Long.MIN_VALUE; // memoize: skip rebuild when nothing shown changed
    private final JToggleButton downloadButton = Buttons.flatToggle(Buttons.download, false);
    private final JButton cacheButton = Buttons.flat(Buttons.cache);
    private final JButton deleteCacheButton = Buttons.flat(Buttons.deleteCache);
    private final JProgressBar progressBar = new JProgressBar();
    private DownloadProgress downloadProgress;

    ImageLayerManagePanel(ImageLayer layer) {
        this.layer = layer;
        setLayout(new BoxLayout(this, BoxLayout.PAGE_AXIS));

        JPanel buttonRow = new JPanel(new BorderLayout());

        downloadButton.setToolTipText("Download selected layer");
        downloadButton.addActionListener(e -> {
            if (downloadButton.isSelected()) {
                Insets margin = downloadButton.getMargin();
                if (margin == null) // satisfy coverity
                    margin = new Insets(0, 0, 0, 0);
                Dimension size = downloadButton.getSize(null);
                progressBar.setPreferredSize(new Dimension(size.width - margin.left - margin.right, size.height - margin.top - margin.bottom));

                downloadButton.setIcon(null);
                downloadButton.add(progressBar);
                downloadButton.setToolTipText("Stop download");

                downloadProgress = new DownloadProgress();
                layer.startDownload(downloadProgress);
            } else {
                layer.cancelDownloadTask();
                if (downloadProgress != null)
                    downloadProgress.done();
            }
        });

        progressBar.setUI(new CircularProgressUI());
        progressBar.setForeground(downloadButton.getForeground());

        MetaDataDialog metaDialog = new MetaDataDialog();
        JButton metaButton = Buttons.flat(Buttons.info);
        // Deleting a cached dataset by hand is the only way to force a genuine re-download: the
        // persistent cache is keyed by a SHA-256 of the source URI, so the files are hash-named
        // and impossible to pick out of the folder by eye. Reveal the layer's own file, selected.
        cacheButton.setToolTipText("Show this layer's cached file on disk");
        cacheButton.addActionListener(e -> revealCache());

        deleteCacheButton.setToolTipText("Delete this layer's cached files, forcing a fresh download");
        deleteCacheButton.addActionListener(e -> deleteCache());

        metaButton.setToolTipText("Show metadata of selected layer");
        metaButton.addActionListener(e -> {
            metaDialog.setMetaData(layer);
            metaDialog.showDialog();
        });

        // Icons sit on a line of their own above the readout (see buttonRow below).
        JPanel icons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 2, 0));
        icons.add(downloadButton);
        icons.add(cacheButton);
        icons.add(deleteCacheButton);
        icons.add(makeRefreshButton());
        icons.add(makeLiveBox());
        // The catalogued action, so its enabled state (off while an export runs) reaches every layer's button.
        JButton python = new JButton(org.helioviewer.jhv.gui.ActionCatalog.get("sendToPython").action());
        python.setHideActionText(true);
        python.setText("Python");
        python.setToolTipText("Send to Python: this layer's FITS files as science FITS (physical values, no display steps), and code that opens them on the clipboard");
        icons.add(python);
        fitsButton.setToolTipText(FITS_TIP);
        fitsButton.addActionListener(e -> org.helioviewer.jhv.gui.dialog.UseFitsDialog.start(layer, this, this::fitsStatus));
        icons.add(fitsButton);
        icons.add(makeSyncButton());
        spacecraftButton = makeSpacecraftButton();
        icons.add(spacecraftButton);
        outsideButton = makeOutsideButton();
        icons.add(outsideButton);
        icons.add(metaButton);

        readout.setBorder(BorderFactory.createEmptyBorder(8, 0, 8, 0)); // let the readout breathe
        readout.setVerticalAlignment(javax.swing.SwingConstants.TOP); // any held height goes below the text, not around it
        // The icons take the top line, right-aligned, and the readout the full width under them. Beside them
        // they got the width they asked for and left the readout a narrow column that wrapped every few words.
        // The readout folds on its own (Gilly, 2026-11-23: sub-collapsibles in Image Layers); the
        // icons stay above it, and a folded header keeps the first line, what the layer shows.
        buttonRow.add(icons, BorderLayout.PAGE_START);
        buttonRow.add(readoutSection, BorderLayout.CENTER);

        add(buttonRow);

        // Usually refreshed through ImageLayer activation; initialize here too in case that activation already happened before panel creation.
        refresh(layer);
        updateReadout();
    }

    private final JToggleButton spacecraftButton;
    private final JToggleButton outsideButton;

    /** The two buttons the Simplified interface tucks away. */
    void tuckAdvanced(MoreSettings more) {
        more.add("toggleSpacecraft", () -> org.helioviewer.jhv.layers.ObserverModels.isShown(layer), spacecraftButton);
        more.add("toggleOutsideView", org.helioviewer.jhv.layers.ObserverModels::isOutside, outsideButton);
    }

    private JButton refreshButton;
    private static final String FITS_TIP = "Use FITS: open the FITS files behind these Helioviewer frames, fetched into the FITS library if it lacks them";
    private final JButton fitsButton = new JButton("FITS");

    /** The FITS button while HelioFITS Core works: disabled, with what it is doing; null when it is done. */
    private void fitsStatus(@javax.annotation.Nullable String line) {
        fitsButton.setEnabled(line == null);
        fitsButton.setToolTipText(line == null ? FITS_TIP : "Use FITS: " + line);
    }
    private javax.swing.JCheckBox liveBox;

    /**
     * Fetch what this layer is still missing, and only then look for frames it never asked for.
     *
     * <p>The two are not the same thing and the button used to do only the second. A load that
     * came up short (measured 2026-09-22: 25 of 45 PUNCH frames timed out) has already recorded
     * every one of those URIs as asked-for, so the archive diff found nothing new and the button
     * answered "No new frames in the archive for this layer" while twenty-five frames were
     * missing from the movie in front of you. Re-reading the sources is what fills those in:
     * the frames already on disk come back from the file cache, and only the gaps cross the wire.
     */
    // Lives with the layer's other actions, beside Refresh. It used to sit at the end of the
    // Difference row, where nothing about it is specific to differencing.
    // The spacecraft that took this layer, in place (ObserverModels): its 3D model at its position,
    // and a camera that looks down on it from solar north.
    private JToggleButton makeSpacecraftButton() {
        JToggleButton b = Buttons.flatToggle("Spacecraft", org.helioviewer.jhv.layers.ObserverModels.isShown(layer));
        b.setToolTipText("Show this layer's spacecraft as a 3D model at its position");
        b.addActionListener(e -> {
            if (!org.helioviewer.jhv.layers.ObserverModels.hasModel(layer)) {
                b.setSelected(false);
                String obs = org.helioviewer.jhv.layers.ObserverModels.observatory(layer);
                b.setToolTipText("No 3D model for " + (obs.isEmpty() ? "this layer's observatory" : obs) + " yet: add one in the 3D Model Manager");
                return;
            }
            b.setEnabled(false);
            org.helioviewer.jhv.layers.ObserverModels.toggle(layer, () -> {
                b.setEnabled(true);
                b.setSelected(org.helioviewer.jhv.layers.ObserverModels.isShown(layer));
            });
        });
        return b;
    }

    private JToggleButton makeOutsideButton() {
        JToggleButton b = Buttons.flatToggle("Outside", org.helioviewer.jhv.layers.ObserverModels.isOutside());
        b.setToolTipText("View from outside: look down from solar north on the Sun and this layer's observer; press again to go back");
        b.addActionListener(e -> {
            org.helioviewer.jhv.layers.ObserverModels.toggleOutside(layer);
            b.setSelected(org.helioviewer.jhv.layers.ObserverModels.isOutside());
        });
        return b;
    }

    private JButton makeSyncButton() {
        JButton sync = Buttons.flat(Buttons.sync);
        sync.setToolTipText("Synchronize time intervals of other layers");
        sync.addActionListener(e -> MainFrame.getLayersSectionPanel().syncLayersSpan(layer.getStartTime(), layer.getEndTime()));
        return sync;
    }

    private JButton makeRefreshButton() {
        refreshButton = Buttons.flat(Buttons.refresh);
        refreshButton.setToolTipText("Fetch the frames that did not arrive, then check the archive for new ones");
        updateRefreshVisible();
        JProgressBar refreshSpinner = new JProgressBar();
        refreshSpinner.setUI(new CircularProgressUI());
        refreshSpinner.setIndeterminate(true);
        refreshSpinner.setVisible(false);
        refreshSpinner.setPreferredSize(new Dimension(20, 20));
        refreshButton.addActionListener(e -> {
            if (layer.isHeld()) { // a download the person postponed at load (LoadGuard)
                layer.releaseHold();
                return;
            }
            int missing = layer.getFailedUris().size();
            if (missing > 0) {
                layer.reloadSources();
                Message.info("PUNCH Refresh", String.format(
                        "Fetching %d frame%s that did not arrive. The rest come back from the cache.",
                        missing, missing == 1 ? "" : "s"));
                return;
            }
            refreshButton.setEnabled(false);
            refreshButton.setIcon(null);
            refreshButton.add(refreshSpinner);
            refreshSpinner.setVisible(true);
            PunchClient.submitRefresh(layer, result -> {
                refreshSpinner.setVisible(false);
                refreshButton.remove(refreshSpinner);
                refreshButton.setIcon(Buttons.refresh);
                refreshButton.setEnabled(true);
                Message.info("PUNCH Refresh", result.newCount() == 0
                        ? "No new frames in the archive for this layer."
                        : String.format("Loaded %d new frame%s as a new layer.", result.newCount(), result.newCount() == 1 ? "" : "s"));
            });
        });
        return refreshButton;
    }


    // HS-12 phase 2. Hidden unless the punch.live setting is on, so a default install never sees it.
    private javax.swing.JCheckBox makeLiveBox() {
        liveBox = new javax.swing.JCheckBox("Live", org.helioviewer.jhv.io.LiveRefresh.isLive(layer));
        liveBox.setToolTipText("Every 15 minutes, load new PUNCH frames as a new layer, only while the archive's newest day is under a week old");
        liveBox.addActionListener(e -> {
            if (liveBox.isSelected())
                org.helioviewer.jhv.io.LiveRefresh.start(layer, msg -> org.helioviewer.jhv.app.Log.info(msg));
            else
                org.helioviewer.jhv.io.LiveRefresh.stop(layer);
        });
        updateRefreshVisible();
        return liveBox;
    }

    void refresh(Layer layer) {
        ImageLayer imageLayer = (ImageLayer) layer;
        downloadButton.setVisible(!imageLayer.isLocal());
        // A JPIP layer streams from the server and never lands in the file cache, so there would
        // be nothing to show; a local file is already sitting where the user put it.
        boolean hasCache = !imageLayer.isLocal();
        cacheButton.setVisible(hasCache);
        deleteCacheButton.setVisible(hasCache);
        updateRefreshVisible();
    }

    /**
     * A remembered archive query is one reason to offer Refresh; frames that did not arrive are
     * the other, and a layer can have the second without the first (a VSO or LASCO movie).
     */
    private void updateRefreshVisible() {
        if (refreshButton != null)
            refreshButton.setVisible(layer.isHeld() || PunchClient.hasRememberedQuery(layer) || !layer.getFailedUris().isEmpty());
        if (liveBox != null)
            liveBox.setVisible(org.helioviewer.jhv.io.LiveRefresh.enabled() && layer.getFitsRequest() != null);
        fitsButton.setVisible(org.helioviewer.jhv.io.UseFits.applies(layer.getView()));
    }

    // Everything this layer has put on disk. There are two separate stores and a layer uses one
    // or the other, never both:
    //   - a JPIP layer streams from the server, and the download button saves the whole movie as
    //     ONE .jpx under Downloads/;
    //   - a direct-URI layer (PUNCH FITS and friends) is cached by NetFileCache as one file per
    //     frame URI under FileCache/, hash-named, so a 97-frame movie is 97 files.
    private java.util.List<java.io.File> cachedFiles() {
        return cachedFiles(layer.getSourceUris(), layer.getView().getBaseName());
    }

    // Off the event thread is fine: it reads only its arguments and the disk.
    private static java.util.List<java.io.File> cachedFiles(java.util.List<java.net.URI> uris, @javax.annotation.Nullable String baseName) {
        java.util.List<java.io.File> found = new java.util.ArrayList<>();
        for (java.net.URI uri : uris) {
            java.io.File f = org.helioviewer.jhv.io.NetFileCache.cachedFile(uri);
            if (f.isFile())
                found.add(f);
        }
        if (baseName != null) {
            java.io.File jpx = new java.io.File(org.helioviewer.jhv.io.Directories.DOWNLOADS.getPath(), baseName);
            if (jpx.isFile())
                found.add(jpx);
        }
        return found;
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024)
            return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format("%.1f KB", bytes / 1024.);
        if (bytes < 1024L * 1024 * 1024)
            return String.format("%.1f MB", bytes / (1024. * 1024));
        return String.format("%.2f GB", bytes / (1024. * 1024 * 1024));
    }

    private void deleteCache() {
        java.util.List<java.io.File> found = cachedFiles();
        found.removeIf(f -> !org.helioviewer.jhv.io.Directories.isInsideCache(f)); // in the FITS library, or in an older install's own cache
        if (found.isEmpty()) {
            Message.info("Nothing Cached on Disk", "This layer has no files in the download cache, so there is nothing to delete.");
            return;
        }
        long bytes = 0;
        for (java.io.File f : found)
            bytes += f.length();

        int answer = javax.swing.JOptionPane.showConfirmDialog(org.helioviewer.jhv.gui.MainFrame.get(),
                "Delete " + found.size() + " cached file" + (found.size() == 1 ? "" : "s")
                        + " (" + humanSize(bytes) + ") for \"" + layer.getName() + "\"?\n\n"
                        + "This only removes the local copy: the data downloads again next time it is needed.\n"
                        + "Frames already loaded stay in memory until the layer is reloaded.",
                "Delete Cached Files", javax.swing.JOptionPane.OK_CANCEL_OPTION, javax.swing.JOptionPane.WARNING_MESSAGE);
        if (answer != javax.swing.JOptionPane.OK_OPTION)
            return;

        int deleted = 0, failed = 0;
        for (java.io.File f : found) {
            if (!org.helioviewer.jhv.io.Directories.isInsideCache(f)) {
                org.helioviewer.jhv.app.Log.warn("Refusing to delete outside the cache: " + f);
                failed++;
            } else if (f.delete())
                deleted++;
            else
                failed++;
        }
        if (failed == 0)
            Message.info("Cache Deleted", "Removed " + deleted + " file" + (deleted == 1 ? "" : "s")
                    + " (" + humanSize(bytes) + "). Reload the layer to fetch it again.");
        else
            Message.err("Cache partly deleted", "Removed " + deleted + " file" + (deleted == 1 ? "" : "s")
                    + ", but " + failed + " could not be deleted. See the log for details.");
    }

    private void revealCache() {
        java.util.List<java.io.File> found = cachedFiles();
        if (found.isEmpty()) {
            Message.info("Nothing Cached on Disk",
                    "This layer has no files in the cache, so there is nothing to delete. "
                            + "Opening the cache folder anyway.");
            org.helioviewer.jhv.gui.DesktopIntegration.reveal(org.helioviewer.jhv.io.Directories.FILECACHE.getFile());
            return;
        }
        org.helioviewer.jhv.gui.DesktopIntegration.reveal(found.getFirst());
        // The file cache is content-addressed, so its files are named by a SHA-256 of the source
        // URI with no extension: one selected file gets the user to the right folder, but they
        // cannot pick the rest out by eye. Say how many there are so "did I get them all?" has
        // an answer.
        if (found.size() > 1)
            Message.warn("Cached files",
                    "This layer has " + found.size() + " cached files, all in the folder now open. "
                            + "They are named by a hash of their source URL, so sort by Date Added to see them together.");
    }

    // Force a recompute even if the signature is unchanged: used when the layer's
    // view may have been swapped (layerUpdated) so a same-count/different-range layer refreshes.
    void forceReadoutRefresh() {
        lastReadoutSig = Long.MIN_VALUE;
        lastReadoutText = null;
        lastCacheStat = 0; // a swapped view means different files on disk
        updateReadout();
    }

    void updateReadout() {
        updateReadoutText();
        updateReadoutTitle();
    }

    private void updateReadoutText() {
        updateRefreshVisible(); // failures land after the panel is built, and they decide the button
        String loadStatus = layer.getLoadStatus();
        View view = layer.getView();
        // Only until the movie has something in it. The loader used to build every frame before
        // the layer saw any of them, so there was nothing here but "0/0" and the stage text was
        // the only thing worth showing; now the movie grows as frames land, so the real readout
        // has real content from the second frame on. Past that the stage text is just the row
        // above repeated underneath itself.
        String asked = layer.placeholderLabel();
        long[] span = layer.placeholderSpan();
        if (asked != null && span != null) { // requested, no answer yet: say what, over when, and what it waits on
            lastReadoutSig = Long.MIN_VALUE;
            readout.setText("<html><b>" + asked + "</b><br>" + org.helioviewer.jhv.time.TimeUtils.format(span[0]) + " \u2013 "
                    + org.helioviewer.jhv.time.TimeUtils.format(span[1]) + "<br><i>" + (loadStatus != null ? loadStatus : "Waiting for the server\u2026") + "</i></html>");
            return;
        }
        if (loadStatus != null && view.getMaximumFrameNumber() == 0) {
            lastReadoutSig = Long.MIN_VALUE; // recompute the real readout once frames land
            readout.setText("<html><i>" + loadStatus + "</i></html>");
            return;
        }
        int max = view.getMaximumFrameNumber();
        int total = max + 1;
        boolean downloading = layer.isDownloading();
        int done = downloading ? view.getCompleteFrameCount() : total;

        // timeUpdated fires per displayed frame, and the median spacing is an O(n log n) sort, so
        // that one number is memoized on a signature of what could change it. The rest of the
        // readout is rebuilt every time and compared: the decoded resolution moves with the zoom
        // and the cache grows on its own clock, neither of which the frame counts would report.
        long sig = ((long) total << 21) ^ ((long) done << 1) ^ (downloading ? 1 : 0);
        if (sig != lastReadoutSig) {
            lastReadoutSig = sig;
            cadenceText = total > 1 ? formatSeconds(medianSpacingSec(view, max)) : "n/a";
        }

        long start = view.getFirstTime().milli;
        long end = view.getLastTime().milli;
        String cadence = cadenceText + pipelineVersionSuffix();
        String frames = downloading
                ? (max == 0 ? "0/0 frames" : done + "/" + total + " frames") // scope not yet known
                : total + (total == 1 ? " frame" : " frames");
        String duration = TimeUtils.formatDurationSig(end - start);
        String text = String.format("<html>%s<br>%s – %s<br>cadence %s · %s · %s total<br>%s<br>%s%s</html>",
                describeObservation(), TimeUtils.format(start), TimeUtils.format(end), cadence, frames, duration,
                describeData(view), describeCache(), describeMissing());
        if (!text.equals(lastReadoutText)) {
            lastReadoutText = text;
            readout.setText(text);
        }
    }

    /** Folded, the header carries the readout's first line; open, the readout says it itself. */
    private void updateReadoutTitle() {
        String title = READOUT_TITLE;
        String text = readout.getText();
        if (!readoutSection.isExpanded() && text != null) {
            String first = text.replaceFirst("(?i)^<html>", "").split("(?i)<br>", 2)[0]
                    .replaceAll("<[^>]*>", "").strip();
            if (!first.isEmpty())
                title = READOUT_TITLE + ": " + first;
        }
        if (!title.equals(readoutSection.getTitle()))
            readoutSection.setTitle(title);
    }

    private String cadenceText = "n/a";
    private String lastBadgeTips = "";

    /**
     * What the layer shows (HS-19), then a badge for each state that changes how to read it. The label is
     * an instrument claim from resources/data/observation-types.json and says "unknown" rather than guess.
     * Polled with the rest of the readout, so a badge follows the filter, the difference mode and the
     * frame on screen.
     */
    private String describeObservation() {
        View.ImageData data = layer.getImageData();
        boolean subtracted = data != null && data.imageBuffer().isBackgroundSubtracted();
        StringBuilder line = new StringBuilder(ObservationType.of(layer.getMetaData(), subtracted, subtracted && data.imageBuffer().isBackgroundLocal()));
        StringBuilder tips = new StringBuilder();
        if (layer.usesRhef())
            badge(line, tips, "RHEF: visualization", "RHEF output is a visualization, not a calibrated radiance");
        ImageDisplaySettings.DifferenceMode diff = layer.getDisplaySettings().getDifferenceMode();
        if (diff == ImageDisplaySettings.DifferenceMode.Running)
            badge(line, tips, "running difference", "each frame minus the frame shown before it");
        else if (diff == ImageDisplaySettings.DifferenceMode.Base)
            badge(line, tips, "base difference", "each frame minus the first frame");
        if (org.helioviewer.jhv.display.Compare.differenceFor(layer) != null)
            badge(line, tips, "Compare: A minus B", "this layer minus Compare's layer B in the files' units, each stretch undone; a view, not a calibrated product");
        if (data != null && data.imageBuffer().isProvisional())
            badge(line, tips, "provisional LASCO", "this frame's monthly background could not be fetched, so it is shown without it");
        if ("CQM".equals(ObservationType.punchProduct(layer.getMetaData().getDisplayName())))
            badge(line, tips, "quickPUNCH", "a low-latency product with a time-asymmetric background, not the Level 3 mosaic");
        String tipText = tips.length() == 0 ? "" : "<html>" + tips + "</html>";
        if (!tipText.equals(lastBadgeTips)) {
            lastBadgeTips = tipText;
            readout.setToolTipText(tipText.isEmpty() ? null : tipText);
        }
        return "<b>" + line + "</b>";
    }

    private static void badge(StringBuilder line, StringBuilder tips, String name, String why) {
        line.append(" · [").append(name).append(']');
        if (!tips.isEmpty())
            tips.append("<br>");
        tips.append(name).append(": ").append(why);
    }
    private String lastReadoutText;

    /**
     * What the last load asked for and did not get.
     *
     * <p>A load that comes up short is otherwise silent: the frames that timed out are dropped,
     * the status text clears, and the layer settles into a shorter movie than was asked for with
     * nothing to say why. Measured 2026-09-22 against umbra, 25 of 45 PUNCH PAM frames timed out
     * and the only trace was a warning in the log. These URIs were found in the archive and did
     * not arrive, so every one of them is retryable, which is what Refresh does.
     */
    private String describeMissing() {
        int missing = layer.getFailedUris().size();
        return missing == 0 ? ""
                : "<br>" + missing + (missing == 1 ? " frame" : " frames") + " did not arrive; Refresh retries them";
    }

    /**
     * The pipeline version a native-FITS layer was loaded at (PUNCH's own vocabulary calls this
     * the version, e.g. "v0k" or "v0l"; distinct from the archive's product LEVEL, which is
     * "0".."3" or "Q"), beside cadence rather than buried in describeData: a movie's calibration
     * came from this string, and cadence is the other number that pins what a movie actually is.
     *
     * <p>Absent for a layer with no {@link FitsRequest} (a JP2 or VSO layer, neither of which has
     * this concept). "Latest" is what was ASKED for, not what was resolved: PunchClient picks the
     * newest version present in the query's time range at load time and does not persist which one
     * that was, so a movie loaded with "Latest" reports the policy, not the calibration actually in
     * the pixels. Say so rather than showing a version that might not be the true one.
     */
    private String pipelineVersionSuffix() {
        FitsRequest request = layer.getFitsRequest();
        boolean latest = request != null && PunchClient.LATEST_VERSION.equals(request.version());
        // The version the frames actually carry, from their own FILEVRSN. A load that asked for the latest
        // used to say only "(latest at load)", which is the one thing it cannot tell you: PUNCH releases a
        // new pipeline version every couple of months, and which one a movie was made from decides what it
        // can be compared with.
        String loaded = layer.getMetaData().getPipelineVersion();
        if (!loaded.isEmpty())
            return " (v" + loaded + (latest ? ", latest at load" : "") + ")";
        if (request == null || request.version().isBlank())
            return "";
        return latest ? " (latest at load)" : " (" + request.version() + ")";
    }

    /**
     * What this layer's pixels actually are: format, size, sample depth, plate scale.
     *
     * <p>Worth stating rather than leaving to the layer name, because the two things a name cannot
     * tell you are exactly the two that decide what an analysis is allowed to conclude. A JP2
     * browse product and the calibrated FITS of the same instrument carry the same name and are
     * 8-bit and 16-bit respectively.
     */
    private String describeData(View view) {
        StringBuilder sb = new StringBuilder();
        String format = CellRenderer.formatName(layer);
        sb.append(format == null ? "unknown format" : format);

        View.ImageData data = layer.getImageData();
        int[] nativeSize = view.getNativeSize();
        if (nativeSize != null) {
            sb.append(" · ").append(nativeSize[0]).append(" × ").append(nativeSize[1]);
            // A JPEG 2000 view decodes whichever resolution level the current zoom asked for, so
            // what is on screen is regularly smaller than what is on the server. Saying so is the
            // difference between "this instrument is low resolution" and "you are zoomed out".
            if (data != null && (data.imageBuffer().width != nativeSize[0] || data.imageBuffer().height != nativeSize[1]))
                sb.append(" (showing ").append(data.imageBuffer().width).append(" × ")
                        .append(data.imageBuffer().height).append(')');
        } else if (data != null) {
            // No resolution ladder: the format arrives whole, so the decoded frame IS the native.
            sb.append(" · ").append(data.imageBuffer().width).append(" × ").append(data.imageBuffer().height);
        }

        if (data != null) {
            sb.append(" · ").append(depthName(data.imageBuffer().format));
            sb.append(measuredDepth(data.imageBuffer()));
        }

        // Absent for a surface map and for a pixel-based product, which have no plate scale to
        // report; see MetaData.getArcsecPerPixel for why that is a 0 rather than a division here.
        double arcsecPerPixel = layer.getMetaData().getArcsecPerPixel();
        if (arcsecPerPixel > 0)
            sb.append(String.format(arcsecPerPixel < 10 ? " · %.2f\u2033/px" : " · %.1f\u2033/px", arcsecPerPixel));
        return sb.toString();
    }

    /**
     * The depth measured from the pixels, beside the depth claimed by the container.
     *
     * <p>The container is not evidence: a JP2 byte-scaled at ingest and the calibrated FITS of the
     * same instrument both reach the pipeline as Gray16F, and only one carries more than 256
     * levels. This counts the distinct values actually present, so a browse product that was 8-bit
     * upstream says so however wide the buffer holding it.
     *
     * <p>Half float is itself the ceiling near the top of the range (an 11-bit mantissa), so a
     * genuine 16-bit source reads as roughly 12 to 14 bits rather than 16. The number that matters
     * is the one that separates 256 from thousands.
     */
    private static String measuredDepth(org.helioviewer.jhv.image.ImageBuffer buffer) {
        int levels = buffer.measuredLevels();
        if (levels <= 0) // colour, where a single depth would not mean anything
            return "";
        String verdict = levels <= 256 ? ", 8-bit data" : String.format(", ≈%.1f bit", Math.log(levels) / Math.log(2));
        return " (measured " + levels + " levels" + verdict + ")";
    }

    // What the decoder produced, which is not always what the file holds: a JP2 codestream can be
    // 8 or 16 bit and lands in whichever buffer the decoder chose. This reports the buffer, since
    // that is what every later stage of the pipeline actually sees.
    private static String depthName(org.helioviewer.jhv.image.ImageBuffer.Format format) {
        return switch (format) {
            case Gray8 -> "8-bit";
            case Gray16F -> "16-bit";
            case RGBA32 -> "RGBA";
        };
    }

    /**
     * What this layer has on disk, throttled.
     *
     * <p>The count is one filesystem stat per frame URI, and a 262-frame layer is 262 of them. The
     * readout rebuilds on every frame that lands while a download runs, so this must not be part of
     * that rebuild; it is refreshed on its own slow clock and the last answer is reused between.
     *
     * <p>And it runs on a thread of its own. A frame not in the cache is looked up in the FITS
     * library, which reads its config and opens its index per frame; on the event thread that was
     * most of the "Studio stopped responding" stalls logged on 2026-11-09.
     */
    private String describeCache() {
        long now = System.currentTimeMillis();
        if (now - lastCacheStat > CACHE_STAT_INTERVAL_MS && statting.compareAndSet(false, true)) {
            lastCacheStat = now;
            java.util.List<java.net.URI> uris = java.util.List.copyOf(layer.getSourceUris());
            String baseName = layer.getView().getBaseName();
            Thread.ofVirtual().name("HFS-CacheStat").start(() -> {
                try {
                    java.util.List<java.io.File> found = cachedFiles(uris, baseName);
                    long bytes = 0;
                    for (java.io.File f : found)
                        bytes += f.length();
                    cachedSummary = found.isEmpty() ? "not cached on disk"
                            : "cached " + found.size() + (found.size() == 1 ? " file · " : " files · ") + humanSize(bytes);
                } finally {
                    statting.set(false);
                }
            });
        }
        String s = cachedSummary;
        return s == null ? "checking the cache…" : s;
    }

    private static final long CACHE_STAT_INTERVAL_MS = 5000;
    private final java.util.concurrent.atomic.AtomicBoolean statting = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile String cachedSummary;
    private long lastCacheStat;

    private static long medianSpacingSec(View view, int max) {
        long[] gaps = new long[max];
        long prev = view.getFrameTime(0).milli;
        for (int i = 1; i <= max; i++) {
            long t = view.getFrameTime(i).milli;
            gaps[i - 1] = (t - prev) / 1000;
            prev = t;
        }
        Arrays.sort(gaps);
        return gaps[gaps.length / 2];
    }

    private static String formatSeconds(long sec) {
        if (sec >= 86400) return (sec / 86400) + " d";
        if (sec >= 3600) return (sec / 3600) + " h";
        if (sec >= 60) return (sec / 60) + " min";
        return sec + " s";
    }

    private void downloadProgress(int value) {
        if (value < 0) {
            progressBar.setIndeterminate(true);
        } else {
            progressBar.setIndeterminate(false);
            progressBar.setValue(value);
        }
    }

    private void downloadDone() {
        downloadButton.remove(progressBar);
        progressBar.setIndeterminate(false);
        progressBar.setValue(0);
        downloadButton.setToolTipText("Download selected layer");
        downloadButton.setIcon(Buttons.download);
        downloadButton.setSelected(false);
    }

    private final class DownloadProgress implements DownloadLayer.Progress {
        @Override
        public void progress(int percent) {
            if (downloadProgress == this)
                downloadProgress(percent);
        }

        @Override
        public void success(String result) {
            CompletionNotifications.fileReady(result);
        }

        @Override
        public void done() {
            if (downloadProgress != this)
                return;
            downloadProgress = null;
            downloadDone();
        }
    }

}
