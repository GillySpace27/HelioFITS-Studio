package org.helioviewer.jhv.layers.filters;

import java.awt.Component;
import java.awt.FileDialog;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import javax.annotation.Nullable;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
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
import org.helioviewer.jhv.io.StereoBackground;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.view.View;

/**
 * The background: whether this layer takes one off, where it comes from, and what it is.
 *
 * <p>Studio subtracts NRL's monthly minimum image from every LASCO frame that has one
 * (FITSImage.readData), which changes what the picture is: the readout says "minus the NRL monthly
 * minimum background" instead of "includes the F corona". This makes that step visible and
 * switchable per layer, and shows the background itself for the frame on screen.
 *
 * <p>Where it comes from is a LascoBackground.Mode: for LASCO, NRL's monthly images blended in time
 * (the default) or the nearest one alone; for STEREO COR1 and COR2, NRL's monthly images; and for any
 * layer the user's own FITS file or dated pair, or a set built from the layer's own frames by a
 * method the user picks (MovieBackground). What cannot be used is refused with a reason.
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
    private List<LascoBackground.Mode> lastModes = List.of(); // the sources the combo box holds
    @Nullable
    private MovieBackground.Recipe lastRecipe;
    private boolean syncing;
    @Nullable
    private BackgroundPreview dialog;
    @Nullable
    private LascoBackground.Request request; // the frame on screen's, null until one has been decoded

    public BackgroundPanel(ImageLayer _layer) {
        layer = _layer;
        subtract.setToolTipText("<html>Take the background chosen under Source off each frame (LASCO in DN per second, others in the frame's own values).<br>"
                + "For LASCO the default, Auto, uses NRL's monthly minimum images as the browse movies do, with nothing to choose.<br>"
                + "Off, frames are the archive's product as served, in DN. Changing it reads the frames again.");
        subtract.addActionListener(e -> { // api: layerBackground.source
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
                + "Local pair: two dated FITS files of your own, blended by where the frame falls between their dates (DATE-AVG, else DATE-OBS).<br>"
                + "Downloaded: NRL's monthly images for STEREO COR1 and COR2, scaled to each raw frame's exposure and bias.<br>"
                + "Built from this movie: made from this layer's own frames by a method you pick.<br>"
                + "For LASCO, a local file is put in DN/s as the frame is, (BZERO + raw x BSCALE - OFFSET) / EXPTIME, and must be the frame's size.");
        build.setToolTipText("<html>Make a background from this layer's own frames. Pick the method (percentile, minimum, median, least change,<br>"
                + "principal components and others) and which frames each background draws on. Craig DeForest's recipe is 5% over 36 hours.<br>"
                + "How it was made is saved with the background and written into the processing record.");
        build.addActionListener(e -> buildFromMovie()); // api: layerBackground.method
        mode.addActionListener(e -> { // api: layerBackground.source
            if (syncing)
                return;
            LascoBackground.Mode m = (LascoBackground.Mode) mode.getSelectedItem();
            if (m == null)
                return;
            LascoBackground.Choice c = choice();
            if (m == LascoBackground.Mode.MOVIE_SERIES && !new File(c.fileA()).getName().equals("background.json")) {
                buildFromMovie(); // nothing to point at until one is built, which sets the choice
                update(); // the source in use, until then
                return;
            }
            setChoice(layer, new LascoBackground.Choice(m, c.fileA(), c.fileB()));
            if (m.local() && c.fileA().isEmpty())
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
            if (il == origin || hasBackground(il))
                apply(il, on, choice);
        });
    }

    private static void apply(ImageLayer il, boolean on, LascoBackground.Choice choice) {
        ImageProcessingSettings s = il.getProcessingSettings();
        if (s.fitsParameters().subtractBackground() == on && s.fitsParameters().background().equals(choice))
            return;
        s.setSubtractBackground(on);
        s.setBackground(choice);
        il.reloadSources();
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

    /** Whether an archive publishes a background for this layer: LASCO, and STEREO COR1 and COR2. */
    public static boolean hasArchive(ImageLayer il) {
        return hasBackground(il) || StereoBackground.publishedFor(il.getMetaData().getDisplayName());
    }

    /** Whether the frame on screen is one LASCO's published backgrounds fit. */
    public static boolean hasBackground(ImageLayer il) {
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

    /** True for every layer with FITS behind it. */
    public boolean applies() {
        return request != null || layer.getView().hasFITS();
    }

    /** The row with the button that builds a background from this layer's frames. */
    public FilterDetails buildRow() {
        return new Row(buildLabel, buildNote, build);
    }

    /** Ask for a recipe, then build the set and point the layer at it, with the progress on the button. */
    private void buildFromMovie() {
        if (movieFrames(layer).size() < 2) {
            Message.warn("Build from this movie", "A background from the movie needs this layer's frames as FITS files on disk, at least two; try again once it has loaded.");
            return;
        }
        BackgroundRecipeForm form = new BackgroundRecipeForm(lastRecipe);
        if (JOptionPane.showConfirmDialog(MainFrame.get(), form, "Build a background from this movie", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION)
            return;
        lastRecipe = form.recipe(channel(layer));
        build.setEnabled(false);
        build(layer, lastRecipe, done -> javax.swing.SwingUtilities.invokeLater(() -> {
            if (!build.isEnabled()) // not after the build has ended
                build.setText("Building " + done + "...");
        }), manifest -> {
            build.setEnabled(true);
            build.setText("Build from this movie...");
        }, t -> {
            build.setEnabled(true);
            build.setText("Build from this movie...");
            Message.err("Build from this movie", t.getMessage(), t);
        });
    }

    /** The plane or opB the layer shows, which is the one to build from. */
    public static FrameBackground.Channel channel(ImageLayer layer) {
        var shown = layer.getProcessingSettings().fitsParameters();
        return new FrameBackground.Channel(shown.plane(), ImageProcessingSettings.OPB.equals(shown.derived()));
    }

    /** The layer's frames that are FITS files on this computer, less those the user skips. */
    private static List<MovieBackground.Source> movieFrames(ImageLayer layer) {
        if (layer.isLoadingView() || !layer.isViewLoadFinished())
            return List.of(); // a background from the part that has arrived would pass for one from the movie
        View view = layer.getView();
        Set<Long> skipped = layer.getSkippedFrames();
        List<MovieBackground.Source> sources = new ArrayList<>();
        for (int i = 0; i <= view.getMaximumFrameNumber(); i++) {
            String key = view.frameKey(i);
            long milli = view.getFrameTime(i).milli;
            if (key == null || !key.startsWith("file:") || skipped.contains(milli))
                continue;
            File f = new File(URI.create(key));
            if (sources.isEmpty() || !sources.getLast().file().equals(f))
                sources.add(new MovieBackground.Source(f, milli));
        }
        return sources;
    }

    /**
     * Build a background set from every frame the layer holds, off the EDT, point the layer at it and
     * tell {@code built} the manifest. A long window reads each frame several times (MovieBackground).
     */
    public static void build(ImageLayer layer, MovieBackground.Recipe recipe, IntConsumer progress, Consumer<File> built, Consumer<Throwable> failed) {
        List<MovieBackground.Source> sources = movieFrames(layer);
        if (sources.size() < 2) {
            failed.accept(new IllegalStateException("the layer must have finished loading, with at least two frames that are FITS files on this computer"));
            return;
        }
        StringBuilder inputs = new StringBuilder(recipe.toString()); // the set is named by what goes into it, so asking again finds it
        for (MovieBackground.Source s : sources)
            inputs.append('\n').append(s).append(' ').append(s.file().length()).append(' ').append(s.file().lastModified());
        File dir = new File(new File(Directories.FILECACHE.getFile(), "Backgrounds"),
                "movie_" + java.util.UUID.nameUUIDFromBytes(inputs.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var asked = layer.getProcessingSettings().fitsParameters();
        Task.submitBackground(() -> MovieBackground.build(sources, recipe, dir, progress), manifest -> {
            if (!asked.equals(layer.getProcessingSettings().fitsParameters()) || !sources.equals(movieFrames(layer))) {
                failed.accept(new IllegalStateException("The layer changed while its background was being built, so it was left as it is. The background is in " + manifest));
                return;
            }
            apply(layer, true, new LascoBackground.Choice(LascoBackground.Mode.MOVIE_SERIES, manifest.getPath(), "")); // this layer's frames, so this layer alone
            built.accept(manifest);
        }, failed::accept);
    }

    /** The sources that mean something for this layer. */
    private static List<LascoBackground.Mode> modes(ImageLayer layer, boolean lasco) {
        List<LascoBackground.Mode> out = new ArrayList<>();
        if (lasco)
            out.addAll(List.of(LascoBackground.Mode.INTERPOLATED, LascoBackground.Mode.NEAREST));
        else if (StereoBackground.publishedFor(layer.getMetaData().getDisplayName()))
            out.add(LascoBackground.Mode.ARCHIVE);
        out.addAll(List.of(LascoBackground.Mode.MOVIE_SERIES, LascoBackground.Mode.LOCAL_FILE, LascoBackground.Mode.LOCAL_PAIR));
        return out;
    }

    /** Re-read from the layer: the switch, the frame on screen and, if open, the preview. */
    public void update() {
        boolean on = layer.getProcessingSettings().fitsParameters().subtractBackground();
        LascoBackground.Choice choice = choice();
        boolean lasco = layer.getImageData() != null && layer.getImageData().imageBuffer().background() != null;
        syncing = true;
        try {
            List<LascoBackground.Mode> modes = modes(layer, lasco);
            if (!modes.equals(lastModes)) {
                lastModes = modes;
                mode.setModel(new DefaultComboBoxModel<>(modes.toArray(LascoBackground.Mode[]::new)));
            }
            if (subtract.isSelected() != on)
                subtract.setSelected(on);
            LascoBackground.Mode shown = lastModes.contains(choice.mode()) ? choice.mode() : null; // none chosen yet: blank, not the first of the list
            if (mode.getSelectedItem() != shown)
                mode.setSelectedItem(shown);
        } finally {
            syncing = false;
        }
        fileA.show(choice.mode().local(), choice.mode() == LascoBackground.Mode.LOCAL_PAIR ? "File 1 "
                : choice.mode() == LascoBackground.Mode.MOVIE_SERIES ? "Set " : "File ", choice.fileA());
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
            } else if (on && buffer.isProvisional()) {
                text = "Fetch failed; frame shown without it";
                tip = "The background could not be fetched, so this frame is shown as served; it is read again on the next request";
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
            pick.addActionListener(e -> choose()); // api: layerBackground.files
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
