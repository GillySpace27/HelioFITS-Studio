package org.helioviewer.jhv.layers.filters;

import java.awt.Component;
import java.awt.FileDialog;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.DefaultComboBoxModel;

import org.helioviewer.jhv.app.Commands;
import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.BackgroundFiles;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.FrameBackground;
import org.helioviewer.jhv.io.LascoBackground;
import org.helioviewer.jhv.io.MovieBackground;
import org.helioviewer.jhv.image.fourier.TemporalRank;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.view.View;

/**
 * The LASCO background: whether this layer takes it off, where it comes from, and what it is.
 *
 * <p>Studio subtracts NRL's monthly minimum image from every LASCO frame that has one
 * (FITSImage.readData), which changes what the picture is: the readout says "minus the NRL monthly
 * minimum background" instead of "includes the F corona". This makes that step visible and
 * switchable per layer, and shows the background itself for the frame on screen.
 *
 * <p>Where it comes from is one of four modes (LascoBackground.Mode): NRL's monthly images blended
 * in time (the default), the nearest one alone, or the user's own FITS file or dated pair, which
 * LocalBackground reads and refuses with a reason when it cannot be put in DN/s against the frame.
 *
 * <p>Rows: the switch with the preview button, the mode, one or two file rows for a local mode,
 * then what the frame on screen actually got.
 * Polled with the section badges, because whether a frame has a background is known only once it
 * has been decoded, and a provisional frame (fetch failed) is decided per frame.
 */
public final class BackgroundPanel {

    private final ImageLayer layer;
    private final JLabel title = new JLabel("Subtract ", JLabel.RIGHT);
    private final JCheckBox subtract = new JCheckBox("the chosen background");
    private final JButton preview = new JButton("Preview");
    private final JButton asLayer = new JButton("Show as layer");
    private final JComboBox<LascoBackground.Mode> mode = new JComboBox<>(LascoBackground.Mode.values());
    private final FileRow fileA = new FileRow(true);
    private final FileRow fileB = new FileRow(false);
    private final JLabel status = new JLabel();
    private final JButton build = new JButton("Build from this movie...");
    private final JLabel buildLabel = new JLabel();
    private final JLabel buildNote = new JLabel();
    @Nullable
    private Boolean lastLasco; // which list of sources the combo box holds
    private boolean syncing;
    @Nullable
    private BackgroundPreview dialog;
    @Nullable
    private LascoBackground.Request request; // the frame on screen's, null until one has been decoded

    public BackgroundPanel(ImageLayer _layer) {
        layer = _layer;
        subtract.setToolTipText("<html>Take the background chosen under Source off each frame, in DN per second.<br>"
                + "The default, Auto, uses NRL's monthly minimum images as the browse movies do, with nothing to choose.<br>"
                + "Off, frames are the archive's product as served, in DN. Changing it reads the frames again.");
        subtract.addActionListener(e -> {
            if (syncing)
                return;
            setSubtract(layer, subtract.isSelected());
        });
        preview.setToolTipText("Show the background for the frame on screen");
        preview.addActionListener(e -> {
            if (dialog == null)
                dialog = new BackgroundPreview();
            dialog.showFor(request, choice());
        });
        asLayer.setToolTipText("<html>Add the background as a layer of its own: one frame per frame of this layer, at the frame's time and pointing,<br>"
                + "in DN/s, exactly what was taken off. Blink or swipe it against this layer in Compare.");
        asLayer.addActionListener(e -> showAsLayer());
        mode.setToolTipText("<html>Auto, interpolated: NRL's two monthly images around each frame, blended in time; found and fetched for you.<br>"
                + "Auto, nearest: the one NRL monthly image closest in time.<br>"
                + "Local file: one FITS file of your own, for every frame.<br>"
                + "Local pair: two dated FITS files of your own, blended by where the frame falls between their DATE-OBS.<br>"
                + "A local file is put in DN/s as the frame is, (BZERO + raw x BSCALE - OFFSET) / EXPTIME, and must be the frame's size.");
        build.setToolTipText("<html>Make a background from this layer's own frames: per pixel, a low percentile (or the k-th lowest) over a window of frames around each time,<br>"
                + "taken off each frame by blending the two nearest times. Craig DeForest's recipe is 5% over 36 hours.<br>"
                + "How it was made is saved with the background and written into the processing record.");
        build.addActionListener(e -> buildFromMovie());
        mode.addActionListener(e -> {
            if (syncing)
                return;
            LascoBackground.Mode m = (LascoBackground.Mode) mode.getSelectedItem();
            if (m == null)
                return;
            LascoBackground.Choice c = choice();
            setChoice(layer, new LascoBackground.Choice(m, c.fileA(), c.fileB()));
            if (m == LascoBackground.Mode.MOVIE_SERIES && c.fileA().isEmpty())
                buildFromMovie(); // nothing to point at until one is built
            else if (m.local() && c.fileA().isEmpty())
                fileA.choose(); // a local mode means nothing until a file is chosen, so ask now
        });
        update();
    }

    private LascoBackground.Choice choice() {
        return layer.getProcessingSettings().fitsParameters().background();
    }

    /**
     * Set where the background comes from on this layer and every other selected LASCO layer, and
     * turn the subtraction on: choosing a source is asking for it. Each layer that changed reads its
     * frames again, as for the switch.
     */
    public static void setChoice(ImageLayer origin, LascoBackground.Choice choice) {
        set(origin, true, choice);
    }

    /** The switch and the source together, for a revert. */
    public static void set(ImageLayer origin, boolean on, LascoBackground.Choice choice) {
        Layers.applyToSelectedLayers(origin, il -> {
            if (il != origin && !hasBackground(il))
                return;
            ImageProcessingSettings s = il.getProcessingSettings();
            if (s.fitsParameters().subtractBackground() == on && s.fitsParameters().background().equals(choice))
                return;
            s.setSubtractBackground(on);
            s.setBackground(choice);
            il.reloadSources();
        });
    }

    /**
     * Set the switch on this layer and on every other selected LASCO layer, as the other rows fan
     * out to a selection. A peer without a background is left alone: the flag means nothing to it,
     * and flipping it would only re-read its files.
     */
    public static void setSubtract(ImageLayer origin, boolean on) {
        Layers.applyToSelectedLayers(origin, il -> {
            if (il != origin && !hasBackground(il))
                return;
            if (il.getProcessingSettings().fitsParameters().subtractBackground() == on)
                return;
            il.getProcessingSettings().setSubtractBackground(on);
            il.reloadSources(); // the clip set is sampled off the subtracted pixels, as for a plane change
        });
    }

    private static boolean hasBackground(ImageLayer il) {
        View.ImageData data = il.getImageData();
        return data != null && data.imageBuffer().background() != null;
    }

    /** The switch, and the button that shows the background. */
    public FilterDetails switchRow() {
        return new Row(title, subtract, preview);
    }

    /** Where the background comes from, and the button that adds it as a layer. */
    public FilterDetails modeRow() {
        return new Row(new JLabel("Source ", JLabel.RIGHT), mode, asLayer);
    }

    /**
     * Write the background of every frame this layer holds as a FITS file (BackgroundFiles) and open
     * those as a new layer. Off the EDT: the NRL modes may fetch, and a long movie is many files.
     */
    private void showAsLayer() {
        View view = layer.getView();
        List<File> frames = new ArrayList<>();
        for (int i = 0; i <= view.getMaximumFrameNumber(); i++) {
            String key = view.frameKey(i);
            if (key == null || !key.startsWith("file:"))
                continue;
            File f = new File(URI.create(key));
            if (frames.isEmpty() || !frames.getLast().equals(f))
                frames.add(f);
        }
        if (frames.isEmpty()) {
            Message.warn("Show background as layer", "This layer's frames are not FITS files on disk yet; try again once it has loaded.");
            return;
        }
        LascoBackground.Choice choice = choice();
        asLayer.setEnabled(false);
        asLayer.setText("Writing...");
        Task.submitBackground(() -> BackgroundFiles.write(frames, choice, new File(Directories.FILECACHE.getFile(), "Backgrounds")),
                written -> {
                    asLayer.setText("Show as layer");
                    asLayer.setEnabled(true);
                    if (written.files().isEmpty()) {
                        Message.warn("Show background as layer", "No frame had a background to show.\n" + String.join("\n", written.skipped()));
                        return;
                    }
                    List<URI> uris = new ArrayList<>(written.files().size());
                    for (File f : written.files())
                        uris.add(f.toURI());
                    Commands.loadImage(uris);
                    if (!written.skipped().isEmpty())
                        Message.warn("Show background as layer", written.skipped().size() + " of " + frames.size()
                                + " frames have no background in the new layer:\n" + String.join("\n", written.skipped().subList(0, Math.min(10, written.skipped().size()))));
                },
                t -> {
                    asLayer.setText("Show as layer");
                    asLayer.setEnabled(true);
                    Message.err("Show background as layer", t.getMessage(), t);
                });
    }

    /** The local file, or the first of a pair; hidden for NRL modes. */
    public FilterDetails fileARow() {
        return fileA;
    }

    /** The second file of a pair; hidden otherwise. */
    public FilterDetails fileBRow() {
        return fileB;
    }

    /** What the frame on screen got. */
    public FilterDetails statusRow() {
        JPanel filler = new JPanel();
        filler.setOpaque(false);
        return new Row(new JLabel(), status, filler);
    }

    /** True when the frame on screen has a published background, which is when this section applies. */
    public boolean applies() {
        return request != null || layer.getView().hasFITS();
    }

    /** The row with the button that builds a background from this layer's frames; hidden on LASCO layers. */
    public FilterDetails buildRow() {
        return new Row(buildLabel, buildNote, build);
    }

    /**
     * Ask for a recipe, then build the background set from every frame this layer holds, off the EDT,
     * and point the layer at it. A long window reads each frame several times (MovieBackground), so
     * the progress is shown on the button.
     */
    private void buildFromMovie() {
        View view = layer.getView();
        List<MovieBackground.Source> sources = new ArrayList<>();
        for (int i = 0; i <= view.getMaximumFrameNumber(); i++) {
            String key = view.frameKey(i);
            if (key == null || !key.startsWith("file:"))
                continue;
            File f = new File(URI.create(key));
            if (sources.isEmpty() || !sources.getLast().file().equals(f))
                sources.add(new MovieBackground.Source(f, view.getFrameTime(i).milli));
        }
        if (sources.size() < 2) {
            Message.warn("Build from this movie", "A background from the movie needs this layer's frames as FITS files on disk, at least two; try again once it has loaded.");
            return;
        }
        JComboBox<String> scope = new JComboBox<>(new String[]{"Every N hours, blended in time (fast, default)",
                "Every frame, its own window (exact, slower)", "One for the whole video"});
        JSpinner stride = new JSpinner(new SpinnerNumberModel(1.0, 0.01, 240.0, 0.25));
        JSpinner window = new JSpinner(new SpinnerNumberModel(36.0, 0.01, 2000.0, 1.0));
        JComboBox<String> statistic = new JComboBox<>(new String[]{"Percentile", "k-th lowest"});
        JSpinner value = new JSpinner(new SpinnerNumberModel(5.0, 0.5, 100.0, 0.5));
        statistic.addActionListener(e -> value.setModel(statistic.getSelectedIndex() == 0 ? new SpinnerNumberModel(5.0, 0.5, 100.0, 0.5)
                : new SpinnerNumberModel(2, 1, 1000, 1)));
        scope.setToolTipText("<html>Every N hours: a background at each step, each frame takes off the two around it, blended. Fast, and follows slow change.<br>"
                + "Every frame: one background per frame from its own window; exact, and as slow as the frames are many.<br>"
                + "Whole video: a single background from every frame, the same for all (a base, not a running, subtraction).");
        stride.setToolTipText("Hours between backgrounds, for \"Every N hours\"");
        window.setToolTipText("Hours of frames each background draws on, centred on its time");
        value.setToolTipText("Percentile, 0 to 100 (nearest rank), or which frame counting from the lowest (2 = second lowest)");
        JPanel form = new JPanel(new java.awt.GridLayout(0, 2, 6, 4));
        form.add(new JLabel("Scope"));
        form.add(scope);
        form.add(new JLabel("Hours between backgrounds"));
        form.add(stride);
        form.add(new JLabel("Window, hours"));
        form.add(window);
        form.add(new JLabel("Statistic"));
        form.add(statistic);
        form.add(new JLabel("Value"));
        form.add(value);
        if (JOptionPane.showConfirmDialog(MainFrame.get(), form, "Build a background from this movie", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION)
            return;
        TemporalRank.Spec spec = statistic.getSelectedIndex() == 0 ? TemporalRank.Spec.percentile(((Number) value.getValue()).doubleValue())
                : TemporalRank.Spec.rank(((Number) value.getValue()).intValue());
        MovieBackground.Scope kind = MovieBackground.Scope.values()[scope.getSelectedIndex()];
        var shown = layer.getProcessingSettings().fitsParameters(); // the plane or opB the layer shows is the one to build from
        FrameBackground.Channel channel = new FrameBackground.Channel(shown.plane(), ImageProcessingSettings.OPB.equals(shown.derived()));
        long hour = 3_600_000L;
        MovieBackground.Recipe recipe = new MovieBackground.Recipe(spec, Math.round(((Number) window.getValue()).doubleValue() * hour),
                Math.round(((Number) stride.getValue()).doubleValue() * hour), kind, channel);
        String id = String.format("movie_%08x", (sources.getFirst().file().getPath() + sources.size() + recipe).hashCode());
        File dir = new File(new File(Directories.FILECACHE.getFile(), "Backgrounds"), id);
        build.setEnabled(false);
        Task.submitBackground(() -> MovieBackground.build(sources, recipe, dir, done -> javax.swing.SwingUtilities.invokeLater(() -> build.setText("Building " + done + "..."))),
                manifest -> {
                    build.setText("Build from this movie...");
                    build.setEnabled(true);
                    setChoice(layer, new LascoBackground.Choice(LascoBackground.Mode.MOVIE_SERIES, manifest.getPath(), ""));
                },
                t -> {
                    build.setText("Build from this movie...");
                    build.setEnabled(true);
                    Message.err("Build from this movie", t.getMessage(), t);
                });
    }

    /** Re-read from the layer: the switch, the frame on screen and, if open, the preview. */
    public void update() {
        boolean on = layer.getProcessingSettings().fitsParameters().subtractBackground();
        LascoBackground.Choice choice = choice();
        boolean lasco = layer.getImageData() != null && layer.getImageData().imageBuffer().background() != null;
        syncing = true;
        try {
            if (lastLasco == null || lastLasco != lasco) {
                lastLasco = lasco;
                mode.setModel(new DefaultComboBoxModel<>(lasco
                        ? new LascoBackground.Mode[]{LascoBackground.Mode.INTERPOLATED, LascoBackground.Mode.NEAREST, LascoBackground.Mode.LOCAL_FILE, LascoBackground.Mode.LOCAL_PAIR}
                        : new LascoBackground.Mode[]{LascoBackground.Mode.LOCAL_FILE, LascoBackground.Mode.LOCAL_PAIR, LascoBackground.Mode.MOVIE_SERIES}));
            }
            if (subtract.isSelected() != on)
                subtract.setSelected(on);
            if (mode.getSelectedItem() != choice.mode())
                mode.setSelectedItem(choice.mode());
        } finally {
            syncing = false;
        }
        fileA.show(choice.mode().local(), choice.mode() == LascoBackground.Mode.LOCAL_PAIR ? "File 1 "
                : choice.mode() == LascoBackground.Mode.MOVIE_SERIES ? "Set " : "File ", choice.fileA());
        buildLabel.setVisible(!lasco);
        buildNote.setVisible(!lasco);
        build.setVisible(!lasco);
        asLayer.setVisible(lasco);
        preview.setVisible(lasco);
        fileB.show(choice.mode() == LascoBackground.Mode.LOCAL_PAIR, "File 2 ", choice.fileB());

        View.ImageData data = layer.getImageData();
        ImageBuffer buffer = data == null ? null : data.imageBuffer();
        request = buffer == null ? null : buffer.background();
        // Short, because the column is narrow; the tooltip says it in full.
        String text;
        String tip;
        String note = buffer == null ? null : buffer.backgroundNote();
        if (buffer == null) {
            text = "";
            tip = null;
        } else if (request == null) { // not LASCO: only a background of the user's own, or one built from the movie, does anything
            if (buffer.isBackgroundSubtracted()) {
                text = note == null ? "Removed from this frame" : "Removed; " + note;
                tip = "This frame is minus " + org.helioviewer.jhv.io.FrameBackground.describe(choice) + ", in the frame's own values"
                        + (note == null ? "" : ". " + note);
            } else if (on && note != null) {
                text = "Not used: " + note;
                tip = "The background could not be used, so this frame is shown as served: " + note;
            } else if (on) {
                text = choice.fileA().isEmpty() ? "Choose or build a background" : "None applied to this frame";
                tip = "Subtraction is on, but no background is chosen";
            } else {
                text = "Off";
                tip = "Frames as served";
            }
        } else if (buffer.isBackgroundSubtracted() && note != null) {
            // Used, with something worth knowing: outside a pair's dates, or a different filter or roll.
            text = "Removed; " + note;
            tip = "This frame is the archive's minus the background, in DN per second. " + note;
        } else if (buffer.isBackgroundSubtracted()) {
            text = "Removed from this frame (DN/s)";
            tip = buffer.isBackgroundLocal() ? "This frame is the archive's minus your background, in DN per second"
                    : "This frame is the archive's minus the monthly minimum, in DN per second";
        } else if (on && note != null) {
            text = "Not used: " + note;
            tip = "Your background could not be used, so this frame is shown as served: " + note;
        } else if (buffer.isProvisional()) {
            text = "Fetch failed; frame shown without it";
            tip = "The background could not be fetched from NRL, so this frame is shown as served; it is read again on the next request";
        } else if (!on) {
            text = "Off: frames as served, in DN";
            tip = "The archive's product as served: total brightness, F corona and stray light included (instruments/LASCO.md §2)";
        } else {
            text = "None applied to this frame";
            tip = "NRL lists no monthly image near this frame's date, or its header has no exposure time";
        }
        if (!text.equals(status.getText())) {
            status.setText(text);
            status.setToolTipText(tip);
        }
        preview.setEnabled(request != null);
        if (!"Writing...".equals(asLayer.getText()))
            asLayer.setEnabled(request != null);
        if (dialog != null)
            dialog.follow(request, choice);
    }

    /** One file of a local background: its name, and the button that picks it. */
    private final class FileRow implements FilterDetails {
        private final boolean first;
        private final JLabel label = new JLabel("File ", JLabel.RIGHT);
        private final JLabel name = new JLabel();
        private final JButton pick = new JButton("Choose...");

        FileRow(boolean _first) {
            first = _first;
            pick.addActionListener(e -> choose());
        }

        void show(boolean visible, String title, String path) {
            label.setVisible(visible);
            name.setVisible(visible);
            pick.setVisible(visible);
            if (!title.equals(label.getText()))
                label.setText(title);
            String shown = path.isEmpty() ? "none chosen" : new File(path).getName();
            if (!shown.equals(name.getText())) {
                name.setText(shown);
                name.setToolTipText(path.isEmpty() ? null : path);
            }
        }

        void choose() {
            FileDialog dialog = new FileDialog(MainFrame.get(), choice().mode() == LascoBackground.Mode.MOVIE_SERIES ? "Choose a built background (background.json)" : first ? "Choose a background FITS file" : "Choose the second background FITS file", FileDialog.LOAD);
            LascoBackground.Choice c = choice();
            dialog.setMultipleMode(first && c.mode() == LascoBackground.Mode.LOCAL_PAIR); // both files of a pair at once
            String current = first ? c.fileA() : c.fileB();
            dialog.setDirectory(current.isEmpty() ? Settings.getProperty("path.local") : new File(current).getParent());
            dialog.setVisible(true);
            File[] files = dialog.getFiles();
            if (files.length == 0)
                return;
            String a = first ? files[0].getPath() : c.fileA();
            String b = first ? (files.length > 1 ? files[1].getPath() : c.fileB()) : files[0].getPath();
            setChoice(layer, new LascoBackground.Choice(c.mode(), a, b));
        }

        @Override
        public Component getFirst() {
            return label;
        }

        @Override
        public Component getSecond() {
            return name;
        }

        @Override
        public Component getThird() {
            return pick;
        }
    }

    private record Row(Component first, Component second, Component third) implements FilterDetails {
        @Override
        public Component getFirst() {
            return first;
        }

        @Override
        public Component getSecond() {
            return second;
        }

        @Override
        public Component getThird() {
            return third;
        }
    }

}
