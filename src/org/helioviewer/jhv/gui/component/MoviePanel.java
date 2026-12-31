package org.helioviewer.jhv.gui.component;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JSpinner;
import javax.swing.JToggleButton;
import javax.swing.JToolBar;
import javax.swing.SpinnerNumberModel;

import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.gui.Actions;
import org.helioviewer.jhv.gui.ComponentUtils;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.dialog.ImageDialog;
import org.helioviewer.jhv.gui.time.TimeSelectorPanel;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.io.DataSourcesTree;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.layers.selector.LayersSectionPanel;
import org.helioviewer.jhv.movie.ExportBundle;
import org.helioviewer.jhv.movie.ExportFormat;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.movie.ExportPreset;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.timelines.draw.DrawController;

import com.formdev.flatlaf.FlatClientProperties;

@SuppressWarnings("serial")
public class MoviePanel extends JPanel implements ImageDialog.Handler, Player.StatusListener, ExportMovie.StatusListener, ViewState.PlaybackConfigListener, ViewState.RecordingConfigListener {

    private static final int FRAME_HOLD_REPEAT_MS = 125;
    // The transport glyph sizes, which used to be a font size on the button and are now the
    // size the icon is derived at: play larger than the steppers, as before.
    private static final float SMALL = 18;
    private static final float BIG = 26;
    private int fixedPreferredWidth = -1;

    private final TimeSelectorPanel timeSelectorPanel = new TimeSelectorPanel();
    // Upstream's SamplingPanel is not here: the fork's master cadence control is CadencePanel,
    // which sits in the Layers section beside the master time range, and two sampling controls
    // could only disagree with each other. getCadence below reads that one.
    private final ImageDialog imageDialog;
    private ImageLayer layerToReplace;

    private static TimeSlider timeSlider;
    private final JButton playButton;

    private final RecordButton recordButton;

    private final JHVSpinner speedSpinner;
    private final JComboBox<ViewState.PlaybackSpeedUnit> speedUnitComboBox;
    private final Segmented<Player.AdvanceMode> advanceModeButtons;
    private final Segmented<ViewState.RecordingMode> recordModeButtons;
    private final JComboBox<ViewState.RecordingAspect> recordAspectComboBox;
    // Powers of two only: every consumer downstream (GPU textures, fulldome masters, video
    // encoders) is happiest there, and a free spinner mostly collected typos.
    static final Integer[] LONG_SIDE_CHOICES = {256, 512, 1024, 2048, 4096, 8192, 16384};
    private final JComboBox<Integer> recordLongSideComboBox;
    private final JComboBox<ExportFormat> recordFormatComboBox;
    private final JComboBox<ExportFormat.Chroma> recordChromaComboBox;
    private final JComboBox<ExportFormat.Depth> recordDepthComboBox;
    private final JComboBox<String> recordPresetComboBox;
    private final javax.swing.JCheckBox allIntraCheckBox;
    private final javax.swing.JCheckBox timelinesCheckBox;
    private final javax.swing.JCheckBox canvasAtSizeCheckBox;
    private final javax.swing.JCheckBox liveChangesCheckBox;
    private final JToggleButton printableToggle;
    private final Segmented<Player.Clock> clockButtons;
    private boolean syncingRecordFormat; // repopulating the two dependent combos fires their listeners

    /** The persisted format, falling back to H.264 for an absent or stale name. */
    public static ExportFormat storedFormat() {
        try {
            return ExportFormat.valueOf(Settings.getProperty("video.format"));
        } catch (Exception ignore) {
            return ExportFormat.H264;
        }
    }

    // Both are clamped to what the current codec can actually carry. A setting saved under one
    // codec is routinely impossible under the next (12-bit is HEVC-only here, RGB is not an x264
    // option at all), and the alternative to clamping is handing ffmpeg a pixel format its encoder
    // will reject at the very end of a long recording.
    public static ExportFormat.Chroma storedChroma() {
        ExportFormat.Chroma stored;
        try {
            stored = ExportFormat.Chroma.valueOf(Settings.getProperty("video.chroma"));
        } catch (Exception ignore) {
            stored = ExportFormat.Chroma.YUV420;
        }
        return storedFormat().clamp(stored);
    }

    public static ExportFormat.Depth storedDepth() {
        ExportFormat.Depth stored;
        try {
            stored = ExportFormat.Depth.valueOf(Settings.getProperty("video.depth"));
        } catch (Exception ignore) {
            stored = ExportFormat.Depth.EIGHT;
        }
        return storedFormat().clamp(storedChroma(), stored);
    }

    // Off unless chosen: a fresh install records the Share anywhere preset, the one that plays in
    // every player and slide deck (Gilly, 2026-10-20). All-intra stays a choice, kept once made.
    public static boolean isAllIntra() {
        return "true".equals(Settings.getProperty("video.allIntra"));
    }

    /**
     * Whether the Timelines strip is burned into the recording. Off unless asked for.
     *
     * <p>ExportMovie composites the timeline plot's own image into every encoded frame, so for as
     * long as this existed, opening the Timelines panel silently changed what a recording was: the
     * movie came out with a chart stapled under the picture, and the only way to record without
     * one was to close a panel you were using. The picture is the thing being published; the
     * chart is a tool for making it. Anyone who does want the plot in the movie ticks this.
     */
    public static boolean isTimelinesInRecording() {
        return "true".equals(Settings.getProperty("video.recordTimelines"));
    }
    private final JLabel recordDerivedLabel;
    private final JLabel recordLongSideLabel;
    private final JLabel presetLabel;
    private final JPanel presetRow;
    private final JPanel encodingPane;
    private final javax.swing.JCheckBox bundleDataCheckBox;
    private final JLabel bundleSizeLabel;
    private boolean syncingRecordSize;

    // Everything the "Playback and Recording" pane shows, in one grid so the label column lines up
    // and so the recording-time disable has a single container to walk.
    //
    // setVisible is overridden because the enclosing CollapsiblePane shows this subtree with
    // ComponentUtils.setVisible, which recurses and un-hides every descendant. Without the
    // re-assertion, expanding the outer section undid the mode-driven hiding below.
    // The recursion sets the children first and this container last, and it calls setVisible
    // unconditionally rather than only on a change, so re-applying here always lands after it.
    private final JPanel optionsPanel = new JPanel(new GridBagLayout()) {
        @Override
        public void setVisible(boolean visible) {
            super.setVisible(visible);
            if (visible && encodingPane != null) // null while this field initializer runs
                applyRecordingConfig(ViewState.recordingData());
        }
    };

    private JPanel buttonPanel;
    private JComponent frameNumberPanel;
    private JPanel northTransport; // scrubber + play/prev/next/record + frame counter, docked at the top

    private static MoviePanel instance;

    public static MoviePanel getInstance() {
        return instance == null ? instance = new MoviePanel() : instance;
    }

    private MoviePanel() {
        setLayout(new BoxLayout(this, BoxLayout.PAGE_AXIS));

        // Time slider
        timeSlider = new TimeSlider(0, 0, 0);

        // Control buttons: play is the big one, the steppers and the record dot sit either side
        buttonPanel = new JPanel(new FlowLayout(FlowLayout.LEADING, 1, 0));
        JButton prevFrameButton = Buttons.flat(Buttons.backward.derive(SMALL));
        prevFrameButton.setToolTipText("Step to previous frame");
        prevFrameButton.addActionListener(Actions.PREVIOUS_FRAME);
        HoldRepeat.install(prevFrameButton, FRAME_HOLD_REPEAT_MS);
        buttonPanel.add(prevFrameButton);

        playButton = Buttons.flat(Buttons.play.derive(BIG));
        playButton.setToolTipText("Play movie");
        playButton.addActionListener(Actions.PLAY_PAUSE);
        buttonPanel.add(playButton);

        JButton nextFrameButton = Buttons.flat(Buttons.forward.derive(SMALL));
        nextFrameButton.setToolTipText("Step to next frame");
        nextFrameButton.addActionListener(Actions.NEXT_FRAME);
        HoldRepeat.install(nextFrameButton, FRAME_HOLD_REPEAT_MS);
        buttonPanel.add(nextFrameButton);

        recordButton = new RecordButton(SMALL);
        recordButton.setName("transportRecord"); // tour targets, with transport below
        buttonPanel.add(recordButton);

        // Current frame number
        frameNumberPanel = timeSlider.getFrameNumberPanel();
        frameNumberPanel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 5));

        // The scrubber + play/prev/next/record + frame counter live in an always-visible top bar
        // (MainFrame docks northTransport); the sidebar pane keeps only settings + the time range.
        northTransport = new JPanel(new BorderLayout());
        northTransport.setName("transport");
        northTransport.add(buttonPanel, BorderLayout.LINE_START);
        northTransport.add(timeSlider, BorderLayout.CENTER);
        northTransport.add(frameNumberPanel, BorderLayout.LINE_END);

        // The pane is five labelled rows deep -- Play, Clock, Record, Output, Preset -- with the encoding
        // choices behind a nested disclosure under them. The label column is a real GridBag column
        // with insets, in place of the right-aligned glue column and the space-padded label
        // strings it replaces, so the rows align on the left and the spacing is not baked into the
        // text of the labels.

        speedSpinner = new JHVSpinner(ViewState.playbackData().speed(), ViewState.PLAYBACK_SPEED_MIN, ViewState.PLAYBACK_SPEED_MAX, 1);
        speedSpinner.setToolTipText("Maximum " + ViewState.PLAYBACK_SPEED_MAX + " fps");
        // Three columns: the model stops at three digits, and the default editor otherwise sizes
        // itself for a number far wider than anything that can be entered.
        if (speedSpinner.getEditor() instanceof JSpinner.NumberEditor editor)
            editor.getTextField().setColumns(3);
        speedSpinner.addChangeListener(e -> updatePlaybackConfig()); // api: playbackSet.speed

        speedUnitComboBox = new JComboBox<>(ViewState.PlaybackSpeedUnit.values());
        speedUnitComboBox.setToolTipText("What the Play rate counts: frames per second, or solar minutes, hours or days of data per second");
        speedUnitComboBox.addActionListener(e -> updatePlaybackConfig()); // api: playbackSet.speed_unit

        // SwingDown is not offered: the player enters it by itself on the way back down a swing,
        // and it is not a mode anyone picks.
        // api: playbackSet.advance_mode
        advanceModeButtons = new Segmented<>(new Player.AdvanceMode[]{Player.AdvanceMode.Loop, Player.AdvanceMode.Stop, Player.AdvanceMode.Swing},
                ViewState.playbackData().advanceMode(), ViewState::setPlaybackAdvanceMode);
        advanceModeButtons.setToolTipText("What happens when playback reaches the end");
        addRow(optionsPanel, 0, "Play", row(speedSpinner, speedUnitComboBox, advanceModeButtons));

        clockButtons = new Segmented<>(Player.Clock.values(), Player.getClock(), Player::setClock); // api: playbackSet.clock
        clockButtons.setToolTipText("<html>Which clock paces playback, to compare them.<br><br><b>Fixed rate</b> ticks at exactly the Play rate."
                + "<br><b>Swing timer</b> is the clock playback used before. It schedules each tick from when the previous one actually fired, "
                + "so every late tick delays the rest and it runs slow (34 fps played at about 30).<br><br>"
                + "The FPS readout at the bottom left shows the rate you are getting.</html>");
        AchievedRateReadout achieved = new AchievedRateReadout(); // RH-16
        // The settings the Simplified interface folds into the "more settings" row at the foot
        MoreSettings more = new MoreSettings("playback");
        JPanel clockRow = row(clockButtons, achieved.toggle, achieved.label);
        more.add("nextClock", () -> Player.getClock() != Player.Clock.Fixed, addRow(optionsPanel, 1, "Clock", clockRow), clockRow);

        recordModeButtons = new Segmented<>(ViewState.RecordingMode.values(), ViewState.recordingData().mode(), ViewState::setRecordingMode); // api: recordingSet.mode
        recordModeButtons.setToolTipText("One loop records the movie once through; Screenshot writes a single still; Unlimited records until it is stopped");

        printableToggle = Buttons.flatToggle("Frame");
        printableToggle.setToolTipText("Show the recorded video's printable area (the output resolution's aspect) on the canvas");
        printableToggle.setSelected(org.helioviewer.jhv.display.Display.showPrintableArea);
        // an item listener, so a set from the API does what a click does
        printableToggle.addItemListener(e -> { // api: recordingSet.show_frame
            org.helioviewer.jhv.display.Display.showPrintableArea = printableToggle.isSelected();
            org.helioviewer.jhv.display.DisplayController.display();
        });
        addRow(optionsPanel, 2, "Record", row(recordModeButtons, printableToggle));

        // Aspect and resolution are separate choices, and the short side is derived from them
        // rather than typed. That makes an inconsistent width/height pair unrepresentable, and
        // makes "2:1 at 8K" one decision instead of a lookup in a table of fixed pairs.
        recordAspectComboBox = new JComboBox<>(ViewState.RecordingAspect.values());
        recordAspectComboBox.setSelectedItem(ViewState.getRecordingAspect());
        recordAspectComboBox.setToolTipText("Output aspect ratio. 2:1 is the equirectangular master a fulldome projector wants.");
        recordAspectComboBox.addActionListener(e -> { // api: recordingSet.aspect
            if (!syncingRecordSize)
                ViewState.setRecordingAspect((ViewState.RecordingAspect) recordAspectComboBox.getSelectedItem());
        });

        recordLongSideLabel = new JLabel("long side");
        recordLongSideLabel.setFont(UIGlobals.uiFontSmall);

        recordLongSideComboBox = new JComboBox<>(LONG_SIDE_CHOICES);
        recordLongSideComboBox.setSelectedItem(nearestLongSide(ViewState.getRecordingLongSide()));
        recordLongSideComboBox.setToolTipText("Pixels on the long axis; the short side follows from the aspect. Clamped to what the GPU can render.");
        recordLongSideComboBox.addActionListener(e -> { // api: recordingSet.long_side
            if (!syncingRecordSize)
                ViewState.setRecordingLongSide((Integer) recordLongSideComboBox.getSelectedItem());
        });

        recordDerivedLabel = new JLabel();
        recordDerivedLabel.setFont(UIGlobals.uiFontSmall);
        recordDerivedLabel.setToolTipText("The size that will actually be written");
        javax.swing.JCheckBox canvasAtSize = canvasAtSizeCheckBox = new javax.swing.JCheckBox("Canvas",
                org.helioviewer.jhv.opengl.PresentationOutput.OUTPUT.canvasAtRecordingSize());
        canvasAtSize.setFont(UIGlobals.uiFontSmall);
        canvasAtSize.setToolTipText("Draw the canvas itself at this size and scale it to the window, as presentation mode does. "
                + "A small size (512) is a decimated, low-latency canvas. Needs an aspect other than On screen.");
        canvasAtSize.addItemListener(e -> // api: recordingSet.canvas_at_size
                org.helioviewer.jhv.opengl.PresentationOutput.OUTPUT.setCanvasAtRecordingSize(canvasAtSize.isSelected()));
        addRow(optionsPanel, 3, "Output", row(recordAspectComboBox, recordLongSideLabel, recordLongSideComboBox, recordDerivedLabel, canvasAtSize));

        // Format sits with the record controls rather than in Settings, where it was: it is a
        // per-recording decision made at the same moment as aspect and resolution, not a
        // preference set once. Both persist through Settings, so the choice still survives a
        // restart and old sessions keep whatever they had.
        // Built before the format combo, whose listener greys it out: a frame-per-file format is
        // all-intra by definition, so the choice would be meaningless there. Default on, because
        // this footage is faint low-contrast structure over noise, which is exactly what
        // inter-frame prediction spends its bits away from.
        allIntraCheckBox = new javax.swing.JCheckBox("Every frame a keyframe", isAllIntra());
        allIntraCheckBox.setFont(UIGlobals.uiFontSmall);
        allIntraCheckBox.setToolTipText("No inter-frame prediction: nothing is smeared or motion-compensated between frames, and scrubbing is frame-exact. Roughly 3-10x the file size, and still lossy within each frame -- use the PNG series for frame fidelity.");
        allIntraCheckBox.addItemListener(e -> { // api: recordingSet.all_intra
            Settings.setProperty("video.allIntra", Boolean.toString(allIntraCheckBox.isSelected()));
            if (!syncingRecordFormat)
                syncPresetSelection();
        });

        // Default off: see isTimelinesInRecording. An unticked box that changes nothing is the
        // right default here precisely because the alternative was invisible -- the panel being
        // open was the setting.
        timelinesCheckBox = new javax.swing.JCheckBox("Include the Timelines strip", isTimelinesInRecording());
        timelinesCheckBox.setFont(UIGlobals.uiFontSmall);
        timelinesCheckBox.setToolTipText("Burn the Timelines plot into the recording, under the picture. Off by default: the picture is what is being published.");
        timelinesCheckBox.addItemListener(e -> // api: recordingSet.include_timelines
                Settings.setProperty("video.recordTimelines", Boolean.toString(timelinesCheckBox.isSelected())));

        // Applies to a still as much as to a movie, so it sits outside the encoding pane, which a screenshot hides.
        // Off unless chosen, and remembered like the keyframe choice: a bundle can be gigabytes, so the size shows.
        bundleDataCheckBox = new javax.swing.JCheckBox("Bundle source data with export", ExportBundle.enabled());
        bundleDataCheckBox.setFont(UIGlobals.uiFontSmall);
        bundleDataCheckBox.setToolTipText("<html>Write the local source files beside each export, as <i>&lt;export&gt;.data.zip</i> (the format of Export Session with Data),"
                + "<br>so the export can be reproduced on another computer. A screenshot packs the frame it shows and what that frame depends on;"
                + "<br>a movie packs the layers' files. Archive layers download again on the other computer; Helioviewer layers have no file to pack."
                + "<br>The size beside the box is read when you change the setting, the recording mode or open this panel.</html>");
        bundleDataCheckBox.addItemListener(e -> { // api: recordingSet.bundle_data
            Settings.setProperty(ExportBundle.KEY, Boolean.toString(bundleDataCheckBox.isSelected()));
            refreshBundleEstimate();
        });
        bundleSizeLabel = new JLabel();
        bundleSizeLabel.setFont(UIGlobals.uiFontSmall);

        recordPresetComboBox = new JComboBox<>();
        recordPresetComboBox.addActionListener(e -> { // api: recordingSet.preset
            if (syncingRecordFormat)
                return;
            Object sel = recordPresetComboBox.getSelectedItem();
            if (sel == null || ExportPreset.CUSTOM.equals(sel))
                return;
            ExportPreset preset = ExportPreset.byName(sel.toString());
            if (preset != null)
                applyPreset(preset);
        });

        // Save and Delete are two buttons' worth of width for something used once a month, and the
        // preset row is one of the two that set the sidebar's width. Folded into a menu they cost
        // one glyph. The menu is not in the component tree, so the recording-time disable does not
        // reach it; the button it hangs off is, and a disabled button neither fires nor shows a
        // popup, so it still cannot be opened mid-recording.
        JPopupMenu presetActions = new JPopupMenu();
        JMenuItem savePreset = new JMenuItem("Save\u2026");
        savePreset.setToolTipText("Name the current settings as a preset, or overwrite an existing one");
        savePreset.addActionListener(e -> saveCurrentAsPreset()); // api: exportPresetSave
        presetActions.add(savePreset);
        JMenuItem deletePreset = new JMenuItem("Delete");
        deletePreset.setToolTipText("Remove the selected saved preset. A built-in rung you have overwritten reverts to its original.");
        deletePreset.addActionListener(e -> deleteSelectedPreset()); // api: exportPresetDelete
        presetActions.add(deletePreset);

        JButton presetMenuButton = new JButton("\u22ef");
        presetMenuButton.setFont(UIGlobals.uiFontSmall);
        presetMenuButton.setToolTipText("Save or delete a preset");
        // Registered as the button's popup as well as shown by hand: SwingUtilities.updateComponentTreeUI
        // descends into a component's componentPopupMenu and nowhere else, so a menu held only in the
        // lambda goes on painting in the previous theme after a live switch.
        presetMenuButton.setComponentPopupMenu(presetActions);
        presetMenuButton.addActionListener(e -> presetActions.show(presetMenuButton, 0, presetMenuButton.getHeight())); // api: none: opens the Save and Delete menu, whose items name their commands

        presetRow = row(recordPresetComboBox, presetMenuButton);
        presetLabel = addRow(optionsPanel, 4, "Preset", presetRow);

        recordFormatComboBox = new JComboBox<>(ExportFormat.values()) {
            @Override
            public void setSelectedItem(Object format) {
                MoreSettings.offer(this, format);
                super.setSelectedItem(format);
            }
        };
        recordFormatComboBox.setSelectedItem(storedFormat());
        recordFormatComboBox.setName("recordTiff"); // the Beta menu points at it
        MoreSettings.betaChoice(() -> storedFormat() == ExportFormat.TIFF, recordFormatComboBox, ExportFormat.TIFF);
        recordFormatComboBox.setToolTipText("<html>Codec and container; the extension after each name is what lands on disk.<br><br>"
                + "A <i>series</i> writes one file per frame into its own directory rather than a single video. Only the two "
                + "HDR entries and EXR carry the picture above SDR white; the rest clamp there.<br><br>"
                + "H.264 is the one every player, browser and slide deck decodes, so a frame larger than 4K (3840x2160, "
                + "or 3072x3072 square) is scaled down to fit it: hardware decoders stop there. H.265 and FFV1 keep the "
                + "full size.<br><br>"
                + "<b>Lossless</b> means the encoder gives back exactly the frames it was handed. It does not mean the file "
                + "matches the screen: the depth and colour settings below are applied first, so lossless at 4:2:0 8-bit "
                + "faithfully stores a picture that already lost three quarters of its colour and all but 256 of its levels. "
                + "Exact end to end is EXR, which is the capture format itself, then RGB 16-bit in PNG or FFV1.</html>");

        recordChromaComboBox = new JComboBox<>();
        recordChromaComboBox.setToolTipText("<html>How much colour detail is kept, relative to brightness detail.<br><br>"
                + "<b>4:2:0</b> stores one colour sample per 2x2 pixels, a quarter of the colour resolution, and is what plays "
                + "everywhere. <b>4:4:4</b> stores one per pixel. <b>RGB</b> skips the colour conversion altogether.<br><br>"
                + "Subsampling rests on the eye resolving colour poorly, which is true of a photograph and false of a colour "
                + "table, where a hue step IS the data. 4:2:0 for something to send people, 4:4:4 or RGB for something to "
                + "measure.</html>");
        recordDepthComboBox = new JComboBox<>();
        recordDepthComboBox.setToolTipText("<html>Bits per channel <b>in the file</b>. The render is always captured at 16-bit float, "
                + "so this is what survives being written, not what was drawn.<br><br>"
                + "The lossy codecs stop where the standard does: H.264 at 10 bits, H.265 at 12. Sixteen is reachable only "
                + "losslessly, in FFV1 or the PNG, TIFF and EXR series, which is why an HDR video is 10 or 12 and not 16.<br><br>"
                + "For HDR, 10 bits is the broadcast standard and is not the same as 10 bits of a plain ramp: the PQ and HLG "
                + "curves spend their code words where the eye can tell them apart, so ten bits through one of those holds "
                + "more visible steps than ten bits of linear would.<br><br>"
                + "The EXR series is the odd one: its sixteen bits are a half float, spent as an exponent and a "
                + "mantissa rather than as even steps, which is how it holds values above white at all.<br><br>"
                + "Depth buys smooth gradients free of banding, which barely shows in PSNR and plainly shows on a corona.</html>");

        recordFormatComboBox.addActionListener(e -> { // api: recordingSet.format
            ExportFormat sel = (ExportFormat) recordFormatComboBox.getSelectedItem();
            if (sel != null) {
                Settings.setProperty("video.format", sel.name());
                syncPixelCombos(); // which also re-derives what this format leaves as a choice
            }
        });
        recordChromaComboBox.addActionListener(e -> { // api: recordingSet.chroma
            if (syncingRecordFormat)
                return;
            if (recordChromaComboBox.getSelectedItem() instanceof ExportFormat.Chroma sel) {
                Settings.setProperty("video.chroma", sel.name());
                syncPixelCombos(); // the depths on offer depend on it (FFV1 has no 8-bit RGB)
            }
        });
        recordDepthComboBox.addActionListener(e -> { // api: recordingSet.depth
            if (syncingRecordFormat)
                return;
            if (recordDepthComboBox.getSelectedItem() instanceof ExportFormat.Depth sel)
                Settings.setProperty("video.depth", sel.name());
        });

        // Rows of their own, not a disclosure: the fold-down with a summary header was noise over
        // four controls (Gilly, 2026-10-20).
        JPanel encodingPanel = new JPanel(new GridBagLayout());
        addRow(encodingPanel, 0, "Format", row(recordFormatComboBox));
        addRow(encodingPanel, 1, "Pixels", row(recordChromaComboBox, recordDepthComboBox)); // colour AND depth
        addSpan(encodingPanel, 2, row(allIntraCheckBox));
        addSpan(encodingPanel, 3, row(timelinesCheckBox));
        encodingPane = encodingPanel;
        JPanel encodingRow = MoreSettings.wrap(encodingPane); // applyRecordingConfig hides the pane itself in some modes
        encodingRow.setName("recordEncoding");
        more.add("recordEncoding", () -> ExportPreset.CUSTOM.equals(recordPresetComboBox.getSelectedItem()) || isTimelinesInRecording(), encodingRow);
        addSpan(optionsPanel, 5, encodingRow); // its own row: sharing the Preset row's cell drew one over the other
        JPanel bundleRow = row(bundleDataCheckBox, bundleSizeLabel);
        more.add("toggleBundleData", ExportBundle::enabled, bundleRow);
        addSpan(optionsPanel, 6, bundleRow);

        javax.swing.JCheckBox liveChanges = liveChangesCheckBox = new javax.swing.JCheckBox("Record live changes", CanvasKeys.liveWhileRecording());
        liveChanges.setFont(UIGlobals.uiFontSmall);
        liveChanges.setToolTipText("<html>Keep the canvas keys (W A S D Q E turn the scene) working while recording."
                + "<br>Off: they are ignored during a recording, so it stays reproducible from its record.<br>On: the turn is in the pixels, but a replay from the record cannot repeat it yet.</html>");
        liveChanges.addItemListener(e -> Settings.setProperty( // api: recordingSet.live_changes
                CanvasKeys.LIVE_WHILE_RECORDING, Boolean.toString(liveChanges.isSelected())));
        JPanel liveRow = row(liveChanges);
        more.add("toggleLiveChanges", CanvasKeys::liveWhileRecording, liveRow);
        addSpan(optionsPanel, 7, liveRow);

        syncPixelCombos();
        syncPresetList(null);
        addSpan(optionsPanel, 8, more.row()); // after the preset is known: a custom encoding stays on screen

        timeSelectorPanel.addListener(Layers.timeSelectionListener);

        // Upstream's dataset selector, which replaced ObservationDialog and the inline
        // ImageSelectorPanel and can take several datasets at once. It calls back through the
        // ImageDialog.Handler methods below.
        imageDialog = new ImageDialog(this);

        Player.addStatusListener(this);
        ExportMovie.addStatusListener(this);
        ViewState.addPlaybackConfigListener(this);
        ViewState.addRecordingConfigListener(this);

        applyRecordingConfig(ViewState.recordingData());
    }

    private static final Insets LABEL_INSETS = new Insets(2, 0, 2, 8);
    private static final Insets FIELD_INSETS = new Insets(2, 0, 2, 0);

    /** One labelled row: the label left-aligned in column 0, its controls in column 1. */
    private static JLabel addRow(JPanel panel, int gridy, String label, JComponent content) {
        JLabel jLabel = new JLabel(label);
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = gridy;
        c.anchor = GridBagConstraints.LINE_START;
        c.insets = LABEL_INSETS;
        panel.add(jLabel, c);

        c.gridx = 1;
        c.weightx = 1; // the content column takes the slack, so the labels stay put at the left
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = FIELD_INSETS;
        panel.add(content, c);
        return jLabel;
    }

    /** A row with no label of its own, across both columns. */
    private static void addSpan(JPanel panel, int gridy, JComponent content) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = gridy;
        c.gridwidth = 2;
        c.weightx = 1;
        c.anchor = GridBagConstraints.LINE_START;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = FIELD_INSETS;
        panel.add(content, c);
    }

    /** The controls of one row, packed to the left. */
    private static JPanel row(JComponent... items) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        for (JComponent item : items)
            panel.add(item);
        return panel;
    }

    private void applyPreset(ExportPreset preset) {
        // Written through Settings rather than by driving the combos: syncPixelCombos reads
        // Settings, so setting the stored values first and refreshing once is both shorter and
        // free of the half-applied states a sequence of setSelectedItem calls passes through.
        Settings.setProperty("video.format", preset.format().name());
        Settings.setProperty("video.chroma", preset.chroma().name());
        Settings.setProperty("video.depth", preset.depth().name());
        Settings.setProperty("video.allIntra", Boolean.toString(preset.allIntra()));

        syncingRecordFormat = true;
        try {
            recordFormatComboBox.setSelectedItem(preset.format());
            allIntraCheckBox.setSelected(preset.allIntra());
        } finally {
            syncingRecordFormat = false;
        }
        syncPixelCombos();
    }

    private void saveCurrentAsPreset() {
        Object current = recordPresetComboBox.getSelectedItem();
        String suggested = current == null || ExportPreset.CUSTOM.equals(current) ? "" : current.toString();
        String name = JOptionPane.showInputDialog(this, "Name for these settings:", suggested);
        if (name == null)
            return;
        name = name.strip();
        if (name.isEmpty() || ExportPreset.CUSTOM.equals(name)) {
            Message.warn("Preset", "That name is reserved.");
            return;
        }
        String note = JOptionPane.showInputDialog(this,
                "What is it for, and what does it give up?\n(Shown as the tooltip.)", "");
        savePreset(name, note == null ? "" : note);
    }

    /** Save the current encoding as preset {@code name} and select it: the Preset menu's Save without its two questions (exportPresetSave). */
    public void savePreset(String name, String note) {
        name = name.strip();
        if (name.isEmpty() || ExportPreset.CUSTOM.equals(name))
            throw new IllegalArgumentException("'" + name + "' is reserved; choose another preset name");
        ExportPreset.save(new ExportPreset(name, note.strip(), storedFormat(), storedChroma(), storedDepth(), isAllIntra(), false));
        syncPresetList(name);
    }

    /** The Preset menu's Delete without its question (exportPresetDelete): a built-in rung is refused, an overwritten one reverts. */
    public void deletePreset(String name) {
        ExportPreset existing = ExportPreset.byName(name);
        if (existing == null)
            throw new IllegalArgumentException("no export preset '" + name + "'");
        if (existing.builtIn())
            throw new IllegalArgumentException("'" + name + "' is a built-in preset and cannot be deleted");
        ExportPreset.delete(name);
        syncPresetList(null);
    }

    /** The preset the Preset box shows: a name, or Custom when the settings match none. */
    public String selectedPreset() {
        return String.valueOf(recordPresetComboBox.getSelectedItem());
    }

    /** The Clock row, set from the API (playbackSet) so the row shows it too. */
    public void selectClock(Player.Clock clock) {
        Player.setClock(clock);
        clockButtons.select(clock);
    }

    /**
     * recordingSet (the API): the pane's own controls, set the way a click sets them, so their listeners
     * run and the widgets and the settings stay one. Null leaves a control as it is. A colour sampling or
     * depth the format cannot carry is refused, never clamped.
     */
    public void apply(@javax.annotation.Nullable String preset, @javax.annotation.Nullable ExportFormat format,
                      @javax.annotation.Nullable ExportFormat.Chroma chroma, @javax.annotation.Nullable ExportFormat.Depth depth,
                      @javax.annotation.Nullable Boolean allIntra, @javax.annotation.Nullable Boolean timelines, @javax.annotation.Nullable Boolean bundle,
                      @javax.annotation.Nullable Boolean canvasAtSize, @javax.annotation.Nullable Boolean liveChanges, @javax.annotation.Nullable Boolean showFrame) {
        if (preset != null && ExportPreset.byName(preset) == null)
            throw new IllegalArgumentException("no export preset '" + preset + "'");
        ExportFormat f = format != null ? format : preset != null ? ExportPreset.byName(preset).format() : storedFormat();
        if (chroma != null && !f.chromas().contains(chroma))
            throw new IllegalArgumentException(f.name() + " does not carry " + chroma.name() + "; it carries " + f.chromas());
        if (depth != null && chroma != null && !f.depths(chroma).contains(depth))
            throw new IllegalArgumentException(f.name() + " at " + chroma.name() + " does not carry " + depth.name() + "; it carries " + f.depths(chroma));
        if (preset != null)
            recordPresetComboBox.setSelectedItem(preset);
        if (format != null)
            recordFormatComboBox.setSelectedItem(format);
        if (chroma != null)
            recordChromaComboBox.setSelectedItem(chroma);
        if (depth != null) {
            if (!storedFormat().depths(storedChroma()).contains(depth))
                throw new IllegalArgumentException(storedFormat().name() + " at " + storedChroma().name() + " does not carry " + depth.name());
            recordDepthComboBox.setSelectedItem(depth);
        }
        if (allIntra != null)
            allIntraCheckBox.setSelected(allIntra);
        if (timelines != null)
            timelinesCheckBox.setSelected(timelines);
        if (bundle != null)
            bundleDataCheckBox.setSelected(bundle);
        if (canvasAtSize != null)
            canvasAtSizeCheckBox.setSelected(canvasAtSize);
        if (liveChanges != null)
            liveChangesCheckBox.setSelected(liveChanges);
        if (showFrame != null)
            printableToggle.setSelected(showFrame);
    }

    private void deleteSelectedPreset() {
        Object sel = recordPresetComboBox.getSelectedItem();
        if (sel == null || ExportPreset.CUSTOM.equals(sel))
            return;
        String name = sel.toString();
        ExportPreset existing = ExportPreset.byName(name);
        if (existing != null && existing.builtIn()) {
            JOptionPane.showMessageDialog(this, "\"" + name + "\" is a built-in rung and cannot be removed.",
                    "Preset", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (JOptionPane.showConfirmDialog(this, "Delete the preset \"" + name + "\"?", "Preset",
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION)
            return;
        deletePreset(name);
    }

    /** Rebuild the preset list, then point it at {@code select} or at whatever the settings match. */
    private void syncPresetList(String select) {
        syncingRecordFormat = true;
        try {
            recordPresetComboBox.removeAllItems();
            recordPresetComboBox.addItem(ExportPreset.CUSTOM);
            ExportPreset.all().forEach(p -> recordPresetComboBox.addItem(p.name()));
        } finally {
            syncingRecordFormat = false;
        }
        if (select != null && ExportPreset.byName(select) != null) {
            ExportPreset p = ExportPreset.byName(select);
            applyPreset(p);
            syncingRecordFormat = true;
            try {
                recordPresetComboBox.setSelectedItem(select);
            } finally {
                syncingRecordFormat = false;
            }
        } else {
            syncPresetSelection();
        }
    }

    /**
     * Point the preset box at whichever rung the current settings are, or at Custom when they are
     * none of them. Called after every change to the four controls a preset covers, so the box is
     * a readout of the settings rather than a separate thing that can disagree with them.
     */
    private void syncPresetSelection() {
        ExportPreset match = ExportPreset.matching(storedFormat(), storedChroma(), storedDepth(), isAllIntra());
        syncingRecordFormat = true;
        try {
            recordPresetComboBox.setSelectedItem(match == null ? ExportPreset.CUSTOM : match.name());
            recordPresetComboBox.setToolTipText(match == null
                    ? "The controls below do not match any saved preset."
                    : "<html><body style='width:340px'>" + match.description() + "</body></html>");
        } finally {
            syncingRecordFormat = false;
        }
    }

    /** Whether the keyframe choice means anything: a series and FFV1 are all-intra by definition. */
    private static boolean takesKeyframeChoice(ExportFormat format) {
        return !format.isSeries() && format != ExportFormat.FFV1;
    }

    /**
     * Which of the encoding controls the current format actually offers a choice in. A series
     * fixes sampling and depth both; leaving live combos there would imply a choice that is not
     * offered. One method rather than three scattered setEnabled calls, because the recording-time
     * blanket enable has to be able to put this rule back.
     */
    private void applyFormatEnablement(ExportFormat format) {
        allIntraCheckBox.setEnabled(takesKeyframeChoice(format));
        boolean configurable = format.isConfigurable();
        recordChromaComboBox.setEnabled(configurable);
        recordDepthComboBox.setEnabled(configurable);
    }

    /**
     * The one line the collapsed encoding disclosure carries as its header.
     *
     * <p>ExportMovie reads Settings rather than these widgets, so a hidden format still governs
     * the recording. Summarising it in the header is what keeps the collapsed section from hiding
     * a decision: the alternative is a recording that comes out 4:2:0 8-bit because a control the
     * user cannot see says so.
     */
    static String encodingSummary(ExportFormat format, ExportFormat.Chroma chroma, ExportFormat.Depth depth, boolean allIntra) {
        // ExportFormat.toString appends the extension and lossy/lossless after two spaces, which
        // is a combo entry's worth of text and far too much for a section header.
        StringBuilder summary = new StringBuilder(format.toString().split(" {2}")[0]);
        if (format.isConfigurable()) // a series carries exactly one sampling, so naming it says nothing
            summary.append(", ").append(switch (chroma) {
                case YUV420 -> "4:2:0";
                case YUV444 -> "4:4:4";
                case RGB -> "RGB";
            });
        summary.append(", ").append(depth.bits).append("-bit");
        if (allIntra && takesKeyframeChoice(format))
            summary.append(", all-I");
        return summary.toString();
    }

    /** Read the size an export would bundle, off the event thread; the scene and frames are read here. Nothing when the box is off. */
    private void refreshBundleEstimate() {
        if (!bundleDataCheckBox.isSelected()) {
            bundleSizeLabel.setText("");
            return;
        }
        bundleSizeLabel.setText("estimating...");
        try {
            org.helioviewer.jhv.thread.Task.submitBackground(
                    ExportBundle.estimateTask(ViewState.recordingData().mode() == ViewState.RecordingMode.SHOT),
                    e -> java.awt.EventQueue.invokeLater(() -> bundleSizeLabel.setText(e.files() == 0 ? "no local files to pack"
                            : "about " + org.helioviewer.jhv.gui.ExportSessionWithData.humanBytes(e.bytes()) + ", " + e.files() + " file(s)")),
                    t -> java.awt.EventQueue.invokeLater(() -> bundleSizeLabel.setText("size unknown")));
        } catch (RuntimeException e) {
            bundleSizeLabel.setText("size unknown");
        }
    }

    /**
     * Whether the encoding choices apply at all. A screenshot is written as a 16-bit RGB PNG
     * whatever the video settings say (see ExportMovie.start), so in that mode the preset row and
     * the encoding disclosure describe something that will not happen.
     */
    static boolean showsEncoding(ViewState.RecordingMode mode) {
        return mode != ViewState.RecordingMode.SHOT;
    }

    /**
     * Hide, rather than grey, what the current mode and aspect make irrelevant: the sidebar's
     * width is frozen at startup from the widest row and only ever grows, so a greyed row goes on
     * costing its full width forever, and neither of the two things hidden here reaches the
     * output in the state that hides it.
     */
    private void applyRecordingConfig(ViewState.RecordingData data) {
        boolean encoding = showsEncoding(data.mode());
        presetLabel.setVisible(encoding);
        presetRow.setVisible(encoding);
        encodingPane.setVisible(encoding);
        if (bundleDataCheckBox != null) // null while the constructor is still building the panel
            refreshBundleEstimate();

        // With "On screen" the long side is not consulted at all: RecordingAspect.sizeFor returns
        // the viewport, so nothing is left invisibly in force.
        boolean fixed = data.aspect().isFixed();
        recordLongSideLabel.setVisible(fixed);
        recordLongSideComboBox.setVisible(fixed);
    }

    /**
     * Refill the colour and depth combos with what the current codec can carry, keeping the user's
     * choice where it survives and falling to the nearest legal one where it does not.
     *
     * <p>The guard matters: removeAllItems and addItem both fire the listeners, so without it a
     * repopulation writes whatever lands in the box first back into Settings, and switching to a
     * codec that cannot do the user's depth silently rewrites their preference rather than just
     * greying it out for the moment.
     */
    private void syncPixelCombos() {
        ExportFormat format = storedFormat();
        ExportFormat.Chroma chroma = storedChroma();
        ExportFormat.Depth depth = storedDepth();

        syncingRecordFormat = true;
        try {
            recordChromaComboBox.removeAllItems();
            format.chromas().forEach(recordChromaComboBox::addItem);
            recordChromaComboBox.setSelectedItem(chroma);

            recordDepthComboBox.removeAllItems();
            format.depths(chroma).forEach(recordDepthComboBox::addItem);
            recordDepthComboBox.setSelectedItem(depth);
        } finally {
            syncingRecordFormat = false;
        }

        applyFormatEnablement(format);

        // Write back the clamped pair, so what is shown and what a recording will use agree even
        // when the stored setting was impossible under this codec.
        Settings.setProperty("video.chroma", chroma.name());
        Settings.setProperty("video.depth", depth.name());

        syncPresetSelection();
    }

    public void setTime(long start, long end) {
        timeSelectorPanel.setTime(start, end);
    }

    public long getStartTime() {
        return timeSelectorPanel.getStartTime();
    }

    public long getEndTime() {
        return timeSelectorPanel.getEndTime();
    }

    public TimeSelectorPanel getTimeSelectorPanel() {
        return timeSelectorPanel;
    }

    // The always-visible top transport bar (scrubber + play/prev/next/record + frame counter).
    // MainFrame docks this at the top so playback is reachable whether or not the sidebar is open.
    public JComponent getNorthTransport() {
        return northTransport;
    }

    private static class RecordButton extends JToggleButton {

        // Armed and rolling, as on anything else that records. The dark red is the dot sitting
        // there available; the bright one is the dot meaning tape is moving. A toolbar toggle's
        // selected state is a faint background wash that reads as "this button has focus" rather
        // than as "you are recording right now", which is the one thing about this control that
        // has to be unmistakable from across a room. GlyphIcon paints in the component's own
        // foreground, so the colour is the whole change.
        private static final Color IDLE = Color.decode("#800000");
        private static final Color ROLLING = Color.decode("#FF3B30");

        RecordButton(float size) {
            super(Buttons.record.derive(size));
            putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
            setRequestFocusEnabled(false);
            setForeground(IDLE);
            setToolTipText("Record movie");
            addActionListener(Actions.RECORD); // one place decides start or stop, shared with the Movie menu and its shortcut
        }

        void setRolling(boolean rolling) {
            setForeground(rolling ? ROLLING : IDLE);
            setToolTipText(rolling ? "Recording; click to stop" : "Record movie");
        }

    }

    /**
     * The cadence new layers are requested at.
     *
     * <p>Upstream reads this off a SamplingPanel of its own; here it is the master cadence beside
     * the time range in the Layers section. That panel does not exist while the window is still
     * being built, or at all when headless, so fall back to the default for the range.
     */
    private int getCadence() {
        LayersSectionPanel panel = MainFrame.getLayersSectionPanel();
        return panel == null ? TimeUtils.defaultCadence(getStartTime(), getEndTime()) : panel.getCadence();
    }

    /** Whether one frame was asked for, in which case a load collapses the range to its start. */
    private boolean isSingleFrame() {
        LayersSectionPanel panel = MainFrame.getLayersSectionPanel();
        return panel != null && panel.isSingleFrame();
    }

    // The newest-data default arrives whenever Helioviewer's source list does, which at startup is
    // often after the session has loaded; it used to overwrite the session's range with the last
    // two days. A session that has been opened keeps its own range.
    private boolean sessionRange;

    public void keepSessionRange() {
        sessionRange = true;
    }

    @Override
    public void setDefaultTimeRange(long start, long end) {
        if (!sessionRange)
            setTime(start, end);
    }

    @Override
    public void loadDatasets(List<DataSourcesTree.SourceItem> items, long start, long end, int cadence) {
        ImageLayer target = layerToReplace;
        layerToReplace = null;
        if (start > end) {
            Message.err("Error", "End date is before start date"); // with Report this...
            return;
        }
        for (DataSourcesTree.SourceItem item : items) {
            ImageLayer imageLayer = target == null ? ImageLayer.create(null) : target;
            imageLayer.load(new APIRequest(item.server, item.sourceId, start, end, cadence));
        }
    }

    public void showNewLayerSelector() {
        layerToReplace = null;
        imageDialog.showDialog(false);
    }

    public void changeDataset(ImageLayer layer) {
        layerToReplace = layer;
        APIRequest req = layer.getView().getAPIRequest();
        if (req != null)
            imageDialog.selectDataset(req.server(), req.sourceId());
        imageDialog.showDialog(true);
    }

    private boolean checkSanity() {
        long start = getStartTime();
        long end = getEndTime();
        if (start > end) {
            setTime(end, end);
            Message.err("Error", "End date is before start date"); // with Report this...
            return false;
        }
        return true;
    }

    public void syncLayersSpan(long start, long end) {
        setTime(start, end);
        syncLayersSpan();
    }

    private void syncLayersSpan() {
        if (checkSanity()) {
            long start = getStartTime();
            long end = isSingleFrame() ? start : getEndTime();
            DrawController.setSelectedInterval(start, end);
            ImageLayers.syncLayersSpan(start, end, getCadence());
        }
    }

    // The playback speed / advance-mode / recording settings, shown as the "Playback options" pane.
    // The master time range is exposed separately and placed atop the Image Layers pane.
    public JComponent getPlaybackOptions() {
        return optionsPanel;
    }

    public void setFixedPreferredWidth(int width) {
        fixedPreferredWidth = width;
    }

    @Override
    public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        if (fixedPreferredWidth > 0)
            size.width = fixedPreferredWidth;
        return size;
    }

    private void updatePlaybackConfig() {
        int speed = ((Number) speedSpinner.getValue()).intValue();
        ViewState.PlaybackSpeedUnit unit = (ViewState.PlaybackSpeedUnit) speedUnitComboBox.getSelectedItem();
        if (unit == null)
            return;
        ViewState.setPlaybackSpeed(speed, unit);
    }

    public static TimeSlider getTimeSlider() {
        return timeSlider;
    }

    @Override
    public void movieStatusChanged() {
        boolean playing = Player.isPlaying();

        if (playing) {
            playButton.setIcon(Buttons.pause.derive(BIG));
            playButton.setToolTipText("Pause movie");
        } else {
            playButton.setIcon(Buttons.play.derive(BIG));
            playButton.setToolTipText("Play movie");
        }
    }

    @Override
    public void recordingStatusChanged() {
        boolean recording = ExportMovie.isRecording();
        if (recordButton.isSelected() != recording)
            recordButton.setSelected(recording);
        recordButton.setRolling(recording);
        ComponentUtils.setEnabled(optionsPanel, !recording); // every control of the pane lives in here
        // The blanket enable recurses with no memory of what was deliberately disabled, so without
        // this a finished recording hands back a live keyframe box and live pixel combos on a
        // format that offers neither.
        if (!recording)
            applyFormatEnablement(storedFormat());
    }

    @Override
    public void playbackConfigChanged() {
        ViewState.PlaybackData playbackData = ViewState.playbackData();

        advanceModeButtons.select(playbackData.advanceMode());

        int speed = playbackData.speed();
        // Do not call speedSpinner.getValue() here: JHVSpinner commits editor text on read,
        // and this passive UI sync must not force-commit an in-progress edit.
        Number spinnerSpeed = ((SpinnerNumberModel) speedSpinner.getModel()).getNumber();
        if (spinnerSpeed.intValue() != speed)
            speedSpinner.setValue(speed);

        if (speedUnitComboBox.getSelectedItem() != playbackData.speedUnit())
            speedUnitComboBox.setSelectedItem(playbackData.speedUnit());
    }

    @Override
    public void recordingConfigChanged() {
        ViewState.RecordingData recordingData = ViewState.recordingData();
        recordModeButtons.select(recordingData.mode());
        applyRecordingConfig(recordingData);
        syncingRecordSize = true;
        try {
            if (recordAspectComboBox.getSelectedItem() != recordingData.aspect())
                recordAspectComboBox.setSelectedItem(recordingData.aspect());
            // SAMP and old sessions can still carry an off-list long side; show the nearest
            // choice without writing it back, and let the derived label report the true size.
            Integer shown = nearestLongSide(recordingData.longSide());
            if (!shown.equals(recordLongSideComboBox.getSelectedItem()))
                recordLongSideComboBox.setSelectedItem(shown);
        } finally {
            syncingRecordSize = false;
        }
        boolean fixed = recordingData.aspect().isFixed();
        ViewState.Size out = recordingData.size();
        recordDerivedLabel.setText(fixed ? out.width() + " \u00d7 " + out.height() : "follows the window");
        org.helioviewer.jhv.display.DisplayController.display(); // the capture overlay moved
    }

    /**
     * Resize the view so its aspect matches the output, so composition is not done inside a
     * letterbox. A button rather than automatic, because reshaping on every aspect change would
     * fight presentation mode.
     */
    private static Integer nearestLongSide(int longSide) {
        Integer best = LONG_SIDE_CHOICES[0];
        for (Integer choice : LONG_SIDE_CHOICES)
            if (Math.abs(choice - longSide) < Math.abs(best - longSide))
                best = choice;
        return best;
    }

    /**
     * One choice out of a few, drawn as a single segmented control.
     *
     * <p>The JToolBar is what draws it that way: FlatToolBarUI gives the buttons inside it the
     * borderless toolbar treatment and paints one rounded background behind a whole ButtonGroup,
     * which a plain panel of toggles does not get. JIDE's toggle buttons ignore those FlatLaf
     * properties, so they are not an option here.
     *
     * <p>setSelected fires no ActionEvent, so {@link #select} cannot loop back into the listener
     * the way a combo box's setSelectedItem would, and needs no syncing guard around it.
     */
    private static final class Segmented<E> extends JToolBar {

        private final Map<E, JToggleButton> buttons = new LinkedHashMap<>();

        Segmented(E[] values, E selected, Consumer<E> onSelect) {
            setFloatable(false);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder());
            ButtonGroup group = new ButtonGroup();
            for (E value : values) {
                JToggleButton button = new JToggleButton(value.toString(), value == selected);
                button.setFont(UIGlobals.uiFontSmall);
                button.addActionListener(e -> onSelect.accept(value)); // api: none: one segment of a row, whose construction names its command
                group.add(button);
                add(button);
                buttons.put(value, button);
            }
        }

        /** The group's tooltip on every segment too, since a pointer rests on a segment, not on the bar. */
        @Override
        public void setToolTipText(String text) {
            super.setToolTipText(text);
            for (JToggleButton button : buttons.values())
                button.setToolTipText(text);
        }

        /**
         * Show {@code value} as the live segment. A value with no segment of its own leaves the
         * control alone, which is what the player's SwingDown needs: it is a state the playback
         * enters by itself, not a fourth choice, and it must not clear the visible one.
         */
        void select(E value) {
            JToggleButton button = buttons.get(value);
            if (button != null && !button.isSelected())
                button.setSelected(true);
        }
    }

}
