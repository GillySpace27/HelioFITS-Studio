package org.helioviewer.jhv.layers.filters;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.concurrent.Future;

import javax.annotation.Nullable;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.gui.ComponentUtils;
import org.helioviewer.jhv.gui.component.Buttons;
import org.helioviewer.jhv.gui.component.CircularProgressUI;
import org.helioviewer.jhv.gui.component.JHVSlider;
import org.helioviewer.jhv.gui.component.Palette;
import org.helioviewer.jhv.gui.component.SplitButton;
import org.helioviewer.jhv.gui.component.TerminatedFormatterFactory;
import org.helioviewer.jhv.image.fourier.FourierFilter;
import org.helioviewer.jhv.image.fourier.FrameStack;
import org.helioviewer.jhv.image.fourier.FourierParams;
import org.helioviewer.jhv.image.fourier.FourierPreview;
import org.helioviewer.jhv.image.fourier.NoiseGateParams;
import org.helioviewer.jhv.image.fourier.SequenceParams;
import org.helioviewer.jhv.image.fourier.TemporalParams;
import org.helioviewer.jhv.image.fourier.TemporalRank;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.thread.AppThread;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.view.ComputedView;
import org.helioviewer.jhv.view.View;

import com.formdev.flatlaf.FlatClientProperties;

/**
 * The "Fourier" row: a filter computed over every frame of the layer (a radial or angular
 * velocity filter, or the noise gate), chosen in the combo, set up in the popup, run with Apply.
 * Off swaps the original frames back in place at once; a kind change only edits the popup.
 *
 * <p>The row is live only for a fully loaded FITS or PNG movie of at least eight frames: a JPEG
 * 2000 stream cannot hand over whole frames. While a job runs the Apply button shows its progress
 * and cancels on a click.
 */
public class SequencePanel implements FilterDetails {

    private static final String OFF = "Off", RADIAL = "Radial velocity", ANGULAR = "Angular velocity", GATE = "Noise gate", TEMPORAL = "Temporal statistic";
    private static final double DEG_PER_HOUR = 3600 * 180 / Math.PI; // rad/s to deg/hour

    private final ImageLayer layer;
    private final JLabel title = new JLabel("Fourier ", JLabel.RIGHT);
    private final JPanel second = new JPanel(new BorderLayout());
    private final JPanel third = new JPanel(new BorderLayout());
    private final JComboBox<String> kindCombo = new JComboBox<>(new String[]{OFF, RADIAL, ANGULAR, GATE, TEMPORAL});
    private final SplitButton settingsButton = new SplitButton("…");
    private final JButton applyButton = Buttons.flat("Apply");
    private final JButton openButton = Buttons.flat("Off\u2026");
    private final JProgressBar spinner = new JProgressBar(0, 100);        // the row's
    private final JProgressBar paletteSpinner = new JProgressBar(0, 100); // the palette's
    private final CardLayout cards = new CardLayout();
    private final JPanel cardPanel = new JPanel(cards);
    private final JLabel readout = new JLabel();
    private final JPanel settings = new JPanel(new BorderLayout()); // the card stack plus the readout
    private boolean syncing;

    // velocity settings
    private final JRadioButton passButton = new JRadioButton("Pass", true);
    private final JRadioButton notchButton = new JRadioButton("Notch");
    private final JFormattedTextField loField = new JFormattedTextField();
    private final JFormattedTextField hiField = new JFormattedTextField();
    private final JFormattedTextField periodField = new JFormattedTextField(new TerminatedFormatterFactory("%.1f", " min", 1, 1e6));
    private final JLabel periodLabel = new JLabel("Period ");
    private final JComboBox<String> directionCombo = new JComboBox<>();
    private final JComboBox<Integer> nRCombo = new JComboBox<>(new Integer[]{512, 1024, 2048});
    private final JComboBox<Integer> nPhiCombo = new JComboBox<>(new Integer[]{256, 512, 1024});
    private final JButton spectrumButton = Buttons.flat("Spectrum…");
    private SpectrumDialog spectrumDialog;

    // The live preview: one coarse-grid frame, recomputed while a band is dragged. Prepared when
    // the spectrum dialog opens and dropped when it closes, because it holds a second copy of the
    // movie's polar cube and there is no reason to carry that around the rest of the time.
    @Nullable
    private FourierPreview preview;
    @Nullable
    private Future<?> previewPrep;
    @Nullable
    private FourierParams pendingPreview; // the latest request; older ones are simply dropped
    private boolean previewBusy;

    // noise gate settings
    private final JComboBox<NoiseGateParams.Model> modelCombo = new JComboBox<>(NoiseGateParams.Model.values());
    private final JComboBox<NoiseGateParams.Gate> gateCombo = new JComboBox<>(NoiseGateParams.Gate.values());
    private final JHVSlider gammaSlider = new JHVSlider(0, 60, 30);
    private final JLabel gammaLabel = new JLabel("3.0", JLabel.RIGHT);
    private final JHVSlider percentileSlider = new JHVSlider(10, 50, 50);
    private final JLabel percentileLabel = new JLabel("50", JLabel.RIGHT);
    private final JComboBox<Integer> nCombo = new JComboBox<>(new Integer[]{8, 16});
    private final JCheckBox residualBox = new JCheckBox("Show the residual (what was removed)");
    private final JCheckBox radialBox = new JCheckBox("Noise level varies with radius", true);

    // temporal statistic settings
    private static final String PRESET_CUSTOM = "Custom", PRESET_2OF7 = "2 of 7 (DeForest running filter)", PRESET_MIN5 = "Minus 5% over 36 h (DeForest background)";
    private final JComboBox<String> presetCombo = new JComboBox<>(new String[]{PRESET_CUSTOM, PRESET_2OF7, PRESET_MIN5});
    private final JComboBox<String> statCombo = new JComboBox<>(new String[]{"Percentile", "k-th lowest"});
    private final JSpinner valueSpinner = new JSpinner(new SpinnerNumberModel(5.0, 0.5, 100.0, 0.5));
    private final JComboBox<String> unitCombo = new JComboBox<>(new String[]{"frames", "hours"});
    private final JSpinner windowSpinner = new JSpinner(new SpinnerNumberModel(36.0, 0.1, 999.0, 1.0));
    private final JComboBox<String> outputCombo = new JComboBox<>(new String[]{"Replace the frame by it", "Subtract it from the frame"});

    public SequencePanel(ImageLayer _layer) {
        layer = _layer;

        // velocity card
        ButtonGroup modes = new ButtonGroup();
        modes.add(passButton);
        modes.add(notchButton);
        JPanel modeRow = new JPanel(new GridLayout(1, 2));
        modeRow.add(passButton);
        modeRow.add(notchButton);
        setVelocityFormats(FourierParams.Kind.RADIAL);
        loField.setValue(200.);
        hiField.setValue(800.);
        periodField.setValue(FourierParams.PUNCH_ORBIT_MINUTES_ASSUMED);
        periodField.setToolTipText("Assumed PUNCH orbit; verify with Spectrum before trusting a notch set from it");
        periodField.addPropertyChangeListener("value", e -> {
            if (syncing || !(periodField.getValue() instanceof Number minutes))
                return;
            double omega = 2 * Math.PI / (minutes.doubleValue() * 60);
            syncing = true;
            loField.setValue(omega * 0.85 * DEG_PER_HOUR);
            hiField.setValue(omega * 1.15 * DEG_PER_HOUR);
            syncing = false;
        });
        nRCombo.setSelectedItem(1024);
        nPhiCombo.setSelectedItem(512);
        spectrumButton.setEnabled(false);
        spectrumButton.addActionListener(e -> showSpectrum());

        loField.addPropertyChangeListener("value", e -> markBand());
        hiField.addPropertyChangeListener("value", e -> markBand());
        markBand();

        JPanel velocity = new JPanel(new GridLayout(0, 1));
        velocity.add(modeRow);
        velocity.add(row("From ", loField));
        velocity.add(row("To ", hiField));
        velocity.add(row(periodLabel, periodField));
        velocity.add(row("Direction ", directionCombo));
        velocity.add(row("Radial bins ", nRCombo));
        velocity.add(row("Angular bins ", nPhiCombo));
        velocity.add(spectrumButton);

        // noise gate card
        gammaSlider.addChangeListener(e -> gammaLabel.setText(String.format("%.1f", gammaSlider.getValue() / 10.)));
        percentileSlider.addChangeListener(e -> percentileLabel.setText(String.valueOf(percentileSlider.getValue())));
        nCombo.setSelectedItem(16);
        modelCombo.setToolTipText("Shot: noise grows with the square root of intensity (photon counting). Additive: one level everywhere (a background-subtracted product, a magnetogram)");
        gammaSlider.setToolTipText("Threshold factor over the estimated noise; 3 is the paper's solar default");
        percentileSlider.setToolTipText("Percentile across neighbourhoods that estimates the noise; lower it for highly structured data");
        JLabel caveat = new JLabel("<html><i>Strict gating removes weak signal below the noise floor: read faint features off the original too.</i></html>");
        JPanel gate = new JPanel(new GridLayout(0, 1));
        gate.add(row("Noise ", modelCombo));
        gate.add(row("Gate ", gateCombo));
        gate.add(row("Gamma ", gammaSlider, gammaLabel));
        gate.add(row("Percentile ", percentileSlider, percentileLabel));
        gate.add(row("Size ", nCombo));
        radialBox.setToolTipText("Estimate the noise in radial bands (interpolated in radius) instead of one level for the whole image; right for a coronagraph, which gets darker and noisier outward");
        gate.add(radialBox);
        gate.add(residualBox);
        gate.add(caveat);

        // temporal statistic card: per pixel, a low percentile or the k-th lowest over a window of frames around each one
        presetCombo.setToolTipText("<html>2 of 7: each pixel becomes its second-lowest over the 7 frames around it (removes transients, keeps slow structure).<br>"
                + "Minus 5% over 36 h: the frame minus its per-pixel 5th percentile over the 36 hours around it (a running background).<br>"
                + "For a long window that does not fit in memory, use Background, Build from this movie.");
        statCombo.setToolTipText("Percentile uses the nearest-rank rule: the lowest valid sample whose rank is at or above the percent. k-th lowest counts from the lowest, 1 being the minimum");
        outputCombo.setToolTipText("Replace: the statistic is the picture. Subtract: the frame minus the statistic, in the frame's own values, centred on mid-grey");
        presetCombo.addActionListener(e -> {
            if (syncing)
                return;
            if (PRESET_2OF7.equals(presetCombo.getSelectedItem()))
                loadTemporal(TemporalParams.twoOfSeven());
            else if (PRESET_MIN5.equals(presetCombo.getSelectedItem()))
                loadTemporal(TemporalParams.runningPercentile(5, 36));
        });
        statCombo.addActionListener(e -> {
            if (!syncing)
                valueSpinner.setModel(statCombo.getSelectedIndex() == 0 ? new SpinnerNumberModel(5.0, 0.5, 100.0, 0.5) : new SpinnerNumberModel(2, 1, 999, 1));
        });
        unitCombo.addActionListener(e -> {
            if (!syncing)
                windowSpinner.setModel(unitCombo.getSelectedIndex() == 0 ? new SpinnerNumberModel(7, 3, 999, 2) : new SpinnerNumberModel(36.0, 0.1, 999.0, 1.0));
        });
        JPanel temporal = new JPanel(new GridLayout(0, 1));
        temporal.add(row("Preset ", presetCombo));
        temporal.add(row("Statistic ", statCombo));
        temporal.add(row("Value ", valueSpinner));
        temporal.add(row("Window ", windowSpinner, unitCombo));
        temporal.add(row("Output ", outputCombo));

        cardPanel.add(velocity, RADIAL);
        cardPanel.add(gate, GATE);
        cardPanel.add(temporal, TEMPORAL);
        settings.add(cardPanel, BorderLayout.CENTER);
        readout.setBorder(BorderFactory.createEmptyBorder(4, 2, 2, 2));
        settings.add(readout, BorderLayout.PAGE_END);
        settingsButton.setAlwaysDropdown(true);
        settingsButton.setToolTipText("Settings of the sequence filter");
        kindCombo.setToolTipText("The filter computed over every frame: a radial or angular velocity filter, or the noise gate. Off puts the original frames back");
        settingsButton.addItem(settings);

        kindCombo.addActionListener(e -> {
            if (syncing)
                return;
            String kind = (String) kindCombo.getSelectedItem();
            showCard(kind);
            if (OFF.equals(kind)) {
                Layers.applyToSelectedLayers(layer, il -> il.setSequence(null));
                DisplayController.render(1);
            }
            refresh(layer); // regates the settings and the run button for the new kind
        });

        setRunning(false);
        applyButton.addActionListener(e -> {
            ComputedView running = layer.getComputedView();
            if (running != null && running.isRunning()) {
                Layers.applyToSelectedLayers(layer, il -> il.setSequence(null));
                syncing = true;
                kindCombo.setSelectedItem(OFF);
                syncing = false;
                DisplayController.render(1);
                return;
            }
            apply();
        });

        // The row does not carry the settings: they are in the palette, and two copies of a
        // control that edit the same layer are two chances to disagree. What the row keeps is what
        // a row is for: what the filter currently is, a way to open the palette, and run/stop.
        openButton.setToolTipText("Open the sequence filter palette for this layer");
        openButton.addActionListener(e -> Palette.open("Filters"));
        second.add(openButton, BorderLayout.CENTER);

        spinner.setUI(new CircularProgressUI());
        spinner.setPreferredSize(new Dimension(18, 18));
        spinner.setVisible(false);
        JPanel run = new JPanel(new FlowLayout(FlowLayout.TRAILING, 2, 0));
        run.setOpaque(false);
        run.add(spinner);
        run.add(applyButton);
        third.add(run, BorderLayout.CENTER);

        syncFromLayer();
    }

    private static JPanel row(String label, Component c) {
        return row(new JLabel(label), c);
    }

    private static JPanel row(JLabel label, Component c) {
        JPanel p = new JPanel(new BorderLayout());
        p.add(label, BorderLayout.LINE_START);
        p.add(c, BorderLayout.CENTER);
        return p;
    }

    private static JPanel row(String label, Component c, Component readout) {
        JPanel p = row(label, c);
        p.add(readout, BorderLayout.LINE_END);
        return p;
    }

    /** What the row says the filter is, without opening anything. */
    private String describeCurrent() {
        SequenceParams params = layer.getSequence();
        return params == null ? "Off\u2026" : params.describe() + '\u2026';
    }

    /** Put a preset's values in the widgets, as an edit the person then applies. */
    private void loadTemporal(TemporalParams t) {
        syncing = true;
        try {
            loadTemporalWidgets(t);
        } finally {
            syncing = false;
        }
        refresh(layer);
    }

    private void loadTemporalWidgets(TemporalParams t) {
        boolean percentile = t.spec().statistic() == TemporalRank.Statistic.PERCENTILE;
        statCombo.setSelectedIndex(percentile ? 0 : 1);
        valueSpinner.setModel(percentile ? new SpinnerNumberModel(t.spec().value(), 0.5, 100.0, 0.5) : new SpinnerNumberModel((int) t.spec().value(), 1, 999, 1));
        boolean frames = t.windowFrames() > 0;
        unitCombo.setSelectedIndex(frames ? 0 : 1);
        windowSpinner.setModel(frames ? new SpinnerNumberModel(t.windowFrames(), 3, 999, 2) : new SpinnerNumberModel(t.windowSeconds() / 3600, 0.1, 999.0, 1.0));
        outputCombo.setSelectedIndex(t.output() == TemporalParams.Output.REPLACE ? 0 : 1);
    }

    private void showCard(String kind) {
        cards.show(cardPanel, GATE.equals(kind) ? GATE : TEMPORAL.equals(kind) ? TEMPORAL : RADIAL);
        boolean angular = ANGULAR.equals(kind);
        periodLabel.setVisible(angular);
        periodField.setVisible(angular);
        if (!OFF.equals(kind) && !GATE.equals(kind) && !TEMPORAL.equals(kind))
            setVelocityFormats(angular ? FourierParams.Kind.ANGULAR : FourierParams.Kind.RADIAL);
    }

    private FourierParams.Kind currentVelocityKind;

    private void setVelocityFormats(FourierParams.Kind kind) {
        if (kind == currentVelocityKind)
            return;
        currentVelocityKind = kind;
        boolean angular = kind == FourierParams.Kind.ANGULAR;
        syncing = true;
        Object lo = loField.getValue(), hi = hiField.getValue();
        loField.setFormatterFactory(new TerminatedFormatterFactory(angular ? "%.2f" : "%.0f", angular ? " °/h" : " km/s", 0, 1e7));
        hiField.setFormatterFactory(new TerminatedFormatterFactory(angular ? "%.2f" : "%.0f", angular ? " °/h" : " km/s", 0, 1e7));
        directionCombo.removeAllItems();
        for (String s : angular ? new String[]{"Both", "Prograde", "Retrograde"} : new String[]{"Both", "Outward", "Inward"})
            directionCombo.addItem(s);
        directionCombo.setSelectedIndex(angular ? 0 : 1);
        if (angular) {
            double omega = 2 * Math.PI / (FourierParams.PUNCH_ORBIT_MINUTES_ASSUMED * 60);
            loField.setValue(omega * 0.85 * DEG_PER_HOUR);
            hiField.setValue(omega * 1.15 * DEG_PER_HOUR);
            notchButton.setSelected(true);
        } else {
            loField.setValue(lo instanceof Number ? 200. : 200.);
            hiField.setValue(hi instanceof Number ? 800. : 800.);
            passButton.setSelected(true);
        }
        syncing = false;
    }

    /**
     * Outline From and To when they do not make a band.
     *
     * <p>FourierParams refuses anything but 0 <= lo < hi, and until now that refusal only arrived
     * as a warning dialog on Apply, after the settings had been filled in and the button pressed.
     * An error outline says it while the pair is being typed. It is an error rather than a
     * warning because the filter genuinely cannot run with it.
     */
    private void markBand() {
        boolean bad = loField.getValue() instanceof Number lo && hiField.getValue() instanceof Number hi
                && badBand(lo.doubleValue(), hi.doubleValue());
        Object outline = bad ? FlatClientProperties.OUTLINE_ERROR : null;
        loField.putClientProperty(FlatClientProperties.OUTLINE, outline);
        hiField.putClientProperty(FlatClientProperties.OUTLINE, outline);
    }

    /** FourierParams' own rule (0 <= lo < hi), asked rather than waited for. */
    static boolean badBand(double lo, double hi) {
        return !(lo >= 0) || !(hi > lo);
    }

    @Nullable
    private SequenceParams paramsFromWidgets() {
        String kind = (String) kindCombo.getSelectedItem();
        if (OFF.equals(kind) || kind == null)
            return null;
        try {
            if (TEMPORAL.equals(kind)) {
                boolean percentile = statCombo.getSelectedIndex() == 0;
                double value = ((Number) valueSpinner.getValue()).doubleValue();
                TemporalRank.Spec spec = percentile ? TemporalRank.Spec.percentile(value) : TemporalRank.Spec.rank((int) Math.round(value));
                double window = ((Number) windowSpinner.getValue()).doubleValue();
                boolean frames = unitCombo.getSelectedIndex() == 0;
                int odd = (int) Math.round(window) | 1; // an odd number of frames, centred on the one shown
                return new TemporalParams(spec, frames ? odd : 0, frames ? 0 : window * 3600,
                        outputCombo.getSelectedIndex() == 0 ? TemporalParams.Output.REPLACE : TemporalParams.Output.SUBTRACT);
            }
            if (GATE.equals(kind))
                return new NoiseGateParams((NoiseGateParams.Model) modelCombo.getSelectedItem(), (NoiseGateParams.Gate) gateCombo.getSelectedItem(),
                        gammaSlider.getValue() / 10., percentileSlider.getValue(), (Integer) nCombo.getSelectedItem(), residualBox.isSelected(),
                        radialBox.isSelected() ? NoiseGateParams.DEFAULT_BANDS : 0);
            boolean angular = ANGULAR.equals(kind);
            double lo = ((Number) loField.getValue()).doubleValue(), hi = ((Number) hiField.getValue()).doubleValue();
            if (angular) {
                lo /= DEG_PER_HOUR;
                hi /= DEG_PER_HOUR;
            }
            FourierParams.Direction direction = switch (directionCombo.getSelectedIndex()) {
                case 1 -> FourierParams.Direction.POSITIVE;
                case 2 -> FourierParams.Direction.NEGATIVE;
                default -> FourierParams.Direction.BOTH;
            };
            return new FourierParams(angular ? FourierParams.Kind.ANGULAR : FourierParams.Kind.RADIAL,
                    passButton.isSelected() ? FourierParams.Mode.PASS : FourierParams.Mode.NOTCH,
                    lo, hi, direction, 1, (Integer) nRCombo.getSelectedItem(), (Integer) nPhiCombo.getSelectedItem()); // contrast is the layer's Contrast row now
        } catch (Exception e) {
            Message.warn("Fourier Filter", "Check the settings: " + e.getMessage());
            return null;
        }
    }

    private void apply() {
        SequenceParams params = paramsFromWidgets();
        if (params == null)
            return;
        long budget = estimateBytes(params);
        Runtime rt = Runtime.getRuntime();
        long free = rt.maxMemory() - rt.totalMemory() + rt.freeMemory();
        if (budget > 0.6 * free) {
            Message.warn("Fourier Filter", String.format("This would need about %d MB of working memory and %d MB are free. Shorten the time range or lower the grid size.", budget >> 20, free >> 20));
            return;
        }
        // The output is off-heap and the view holds all of it at once, so the heap check above
        // says nothing about it. A full-resolution PUNCH mosaic movie is 33 MB a frame: the run
        // that prompted this check produced 8.2 GB of output from 245 of them.
        long output = outputBytes();
        if (output > (2L << 30) && JOptionPane.showConfirmDialog(second,
                String.format("This will hold about %.1f GB of filtered frames in memory for as long as the filter is on.\nShorten the time range to reduce it.\n\nContinue?", output / (double) (1L << 30)),
                "Fourier Filter", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION)
            return;
        Layers.applyToSelectedLayers(layer, il -> il.setSequence(params));
        DisplayController.render(1);
        updateReadout();
    }

    /** What the finished movie occupies off-heap, which is what the layer then holds. */
    private long outputBytes() {
        View.ImageData data = layer.getImageData();
        if (data == null)
            return 0;
        return 2L * (layer.getView().getMaximumFrameNumber() + 1) * data.imageBuffer().width * data.imageBuffer().height;
    }

    private static long[] frameMillis(View view) {
        long[] times = new long[view.getMaximumFrameNumber() + 1];
        for (int k = 0; k < times.length; k++)
            times[k] = view.getFrameTime(k).milli;
        return times;
    }

    // Working set of the job on this layer, in bytes, for the budget check and the readout.
    private long estimateBytes(SequenceParams params) {
        View view = layer.getView();
        int frames = view.getMaximumFrameNumber() + 1;
        View.ImageData data = layer.getImageData();
        long pixels = data == null ? 1L << 20 : (long) data.imageBuffer().width * data.imageBuffer().height;
        if (params instanceof FourierParams f)
            return 4L * f.nR() * f.nPhi() * Integer.highestOneBit(Math.max(1, frames) * 2 - 1) + 3 * 4 * pixels;
        if (params instanceof TemporalParams t) {
            long window = t.windowFrames() > 0 ? t.windowFrames() : Math.max(1, Math.round(t.windowSeconds() / Math.max(1, FrameStack.medianCadence(frameMillis(view)))));
            return 4L * Math.min(window, frames) * pixels;
        }
        return 4L * 2 * 288 * 288 * (frames + 32) + 33L << 20;
    }

    private void updateReadout() {
        View view = layer.getView();
        int frames = view.getMaximumFrameNumber() + 1;
        if (frames < 2) {
            readout.setText("<html>No movie loaded</html>");
            return;
        }
        long[] times = new long[frames];
        for (int k = 0; k < frames; k++)
            times[k] = view.getFrameTime(k).milli;
        double dt = org.helioviewer.jhv.image.fourier.FrameStack.medianCadence(times);
        double gap = org.helioviewer.jhv.image.fourier.FrameStack.maxGap(times);
        String kind = (String) kindCombo.getSelectedItem();
        StringBuilder sb = new StringBuilder("<html>").append(frames).append(" frames, cadence ").append(humanizeSeconds(dt));
        if (gap > 2 * dt)
            sb.append(" (largest gap ").append(humanizeSeconds(gap)).append(')');
        View.ImageData data = layer.getImageData();
        if (data != null && TEMPORAL.equals(kind) && paramsFromWidgets() instanceof TemporalParams t) {
            long window = t.windowFrames() > 0 ? t.windowFrames() : Math.max(1, Math.round(t.windowSeconds() / Math.max(1, dt)));
            long bytes = 4L * window * data.imageBuffer().width * data.imageBuffer().height;
            sb.append(String.format("<br>about %d frames per window, %.1f GB held while it runs", window, bytes / 1e9));
            if (bytes > Runtime.getRuntime().maxMemory() / 2)
                sb.append("<br>too large for memory: use Background, Build from this movie");
        } else if (data != null && !OFF.equals(kind) && !GATE.equals(kind)) {
            double kmPerPixel = data.metaData().getUnitPerPixelY() * FourierParams.KM_PER_RSUN;
            int nR = Math.min((Integer) nRCombo.getSelectedItem(), Math.min(data.imageBuffer().width, data.imageBuffer().height) / 2);
            int nT = Integer.highestOneBit(frames * 2 - 1);
            if (ANGULAR.equals(kind)) {
                double omegaMax = Math.PI / dt, omegaMin = 2 * Math.PI / (frames * dt) / ((Integer) nPhiCombo.getSelectedItem() / 2.);
                sb.append("<br>resolvable ").append(String.format("%.2f to %.0f °/h", omegaMin * DEG_PER_HOUR, omegaMax * DEG_PER_HOUR))
                        .append(String.format(" (periods %.0f min to %.0f h)", 2 * Math.PI / omegaMax / 60, 2 * Math.PI / omegaMin / 3600));
            } else {
                sb.append("<br>resolvable ").append(String.format("%.0f to %.0f km/s", 2 * kmPerPixel / (frames * dt), nR * kmPerPixel / (2 * dt)));
            }
            sb.append(String.format("<br>cube %d MB", 4L * nR * (Integer) nPhiCombo.getSelectedItem() * nT >> 20));
        } else if (data != null && GATE.equals(kind)) {
            int n = (Integer) nCombo.getSelectedItem();
            int nt = frames >= 32 ? n : frames >= 16 ? 8 : 1;
            sb.append("<br>neighbourhoods ").append(n).append(" x ").append(n).append(" x ").append(nt).append(nt == 1 ? " (2D, per frame)" : "");
            if (data.imageBuffer().width * data.imageBuffer().height > 3_000_000)
                sb.append("<br>a 4K movie takes minutes; Apply shows progress and cancels");
        }
        if (data != null)
            sb.append(String.format("<br>output %d MB", 2L * frames * data.imageBuffer().width * data.imageBuffer().height >> 20));
        readout.setText(sb.append("</html>").toString());
        // Choosing a kind adds two lines to this readout. In the palette that is a window that has
        // to grow, and nothing in Swing grows one on its own: without this the last line and the
        // run button below it were simply outside the window, which is how the palette shipped.
        Palette.repackAll();
    }

    private static String fmt(double seconds) {
        return seconds >= 100 ? String.format("%.0f", seconds) : String.format("%.1f", seconds);
    }

    /** A duration for someone reading it, not a raw second count: "48 min" and "1.8 h", not "2880 s". */
    private static String humanizeSeconds(double seconds) {
        if (seconds < 90)
            return Math.round(seconds) + " s";
        if (seconds < 5400)
            return Math.round(seconds / 60) + " min";
        return String.format("%.1f h", seconds / 3600);
    }

    private void showSpectrum() {
        ComputedView view = layer.getComputedView();
        FourierFilter.Spectrum spectrum = view == null ? null : view.spectrum();
        if (spectrum == null) {
            Message.warn("Spectrum", "Apply a velocity filter first: the spectrum is measured while it runs.");
            return;
        }
        if (spectrumDialog == null)
            spectrumDialog = new SpectrumDialog();
        spectrumDialog.show(spectrum, currentBand());
        startPreview();
    }

    /** Write a band (in the parameters' own units) into the fields the rest of the panel reads. */
    private void setBand(double lo, double hi) {
        boolean angular = ANGULAR.equals(kindCombo.getSelectedItem());
        double scale = angular ? DEG_PER_HOUR : 1;
        syncing = true;
        loField.setValue(lo * scale);
        hiField.setValue(hi * scale);
        if (angular)
            periodField.setValue(2 * Math.PI / Math.sqrt(lo * hi) / 60);
        syncing = false;
    }

    /**
     * Read the movie once onto a coarse polar grid, after which every band costs one frame.
     *
     * <p>The source is the view the computed one WRAPS: the preview filters the original movie,
     * not the output of the filter already applied to it.
     */
    private void startPreview() {
        ComputedView view = layer.getComputedView();
        if (view == null || preview != null || previewPrep != null || !(paramsFromWidgets() instanceof FourierParams p))
            return;
        spectrumDialog.setStatus("Preparing the live preview\u2026");
        previewPrep = Task.submitBackground("fourier preview prepare",
                () -> FourierPreview.prepare(view.wrapped(), p, st -> {}),
                fp -> {
                    previewPrep = null;
                    preview = fp;
                    spectrumDialog.setStatus("Live preview on a " + fp.grid() + " grid");
                    requestPreview();
                },
                (ctx, t) -> {
                    previewPrep = null;
                    spectrumDialog.setStatus("No live preview: " + t.getMessage());
                    if (!AppThread.isInterrupted(t))
                        Log.warn(t);
                });
    }

    /** Ask for a preview of the band as it stands. Requests coalesce: a drag produces one queue of depth one. */
    private void requestPreview() {
        if (preview == null || !(paramsFromWidgets() instanceof FourierParams p))
            return;
        pendingPreview = p;
        pumpPreview();
    }

    private void pumpPreview() {
        ComputedView view = layer.getComputedView();
        FourierPreview fp = preview;
        FourierParams p = pendingPreview;
        if (previewBusy || p == null || fp == null || view == null)
            return;
        pendingPreview = null;
        previewBusy = true;
        long started = System.currentTimeMillis();
        // The band change is one mask over the cube; the frames then come out of it in the
        // background (ComputedView.setPreviewSource), the one on screen first.
        Task.submitBackground("fourier preview", () -> { fp.filter(p); return fp; },
                filtered -> {
                    previewBusy = false;
                    if (preview == fp) { // still the same preview: the dialog has not closed
                        view.setPreviewSource(fp);
                        spectrumDialog.setStatus(String.format("Band %.2f s on a %s grid; play to see every frame",
                                (System.currentTimeMillis() - started) / 1000., fp.grid()));
                    }
                    pumpPreview();
                },
                (ctx, t) -> {
                    previewBusy = false;
                    if (!AppThread.isInterrupted(t))
                        Log.warn(t);
                    pumpPreview();
                });
    }

    /** Drop the preview and put the real frames back. */
    private void stopPreview() {
        if (previewPrep != null) {
            previewPrep.cancel(true);
            previewPrep = null;
        }
        pendingPreview = null;
        preview = null;
        ComputedView view = layer.getComputedView();
        if (view != null)
            view.clearPreview();
        // Exploring is not committing: a band dragged and not applied goes back to the one the
        // layer is actually filtered with, so the palette never describes a filter that is not on.
        synced = false;
        syncFromLayer();
    }

    private double[] currentBand() {
        try {
            double lo = ((Number) loField.getValue()).doubleValue(), hi = ((Number) hiField.getValue()).doubleValue();
            boolean angular = ANGULAR.equals(kindCombo.getSelectedItem());
            return angular ? new double[]{lo / DEG_PER_HOUR, hi / DEG_PER_HOUR} : new double[]{lo, hi};
        } catch (Exception e) {
            return new double[]{1, 2};
        }
    }

    private void setBandCentre(double rate) {
        double[] band = currentBand();
        double ratio = Math.sqrt(band[1] / band[0]);
        boolean angular = ANGULAR.equals(kindCombo.getSelectedItem());
        double scale = angular ? DEG_PER_HOUR : 1;
        syncing = true;
        loField.setValue(rate / ratio * scale);
        hiField.setValue(rate * ratio * scale);
        if (angular)
            periodField.setValue(2 * Math.PI / rate / 60);
        syncing = false;
    }

    /** Called on every layer update: gates the row, mirrors the layer's state, sets run or stop. */
    public void refresh(ImageLayer imageLayer) {
        String blocker = imageLayer.sequenceBlocker();
        boolean can = blocker == null;
        boolean off = OFF.equals(kindCombo.getSelectedItem());
        ComponentUtils.setEnabled(kindCombo, can);
        ComponentUtils.setEnabled(settingsButton, can && !off);
        settings.setVisible(!off); // Off has nothing to set, so the palette folds down to the kind and the run button
        // The reason, not a menu of four: "1 frame(s) loaded so far" and "JPX frames cannot be
        // handed over whole" call for entirely different things from the person reading it.
        title.setToolTipText(can ? null : "No sequence filter yet: " + blocker);
        ComputedView view = imageLayer.getComputedView();
        boolean running = view != null && view.isRunning();
        applyButton.setEnabled((can && !off) || running);
        setRunning(running);
        for (JProgressBar bar : new JProgressBar[]{spinner, paletteSpinner}) {
            bar.setVisible(running);
            if (running) {
                bar.setIndeterminate(view.progress() <= 0);
                bar.setValue((int) Math.round(100 * view.progress()));
            }
        }
        openButton.setText(describeCurrent());
        spectrumButton.setEnabled(view != null && view.spectrum() != null);
        if (spectrumDialog != null && spectrumDialog.isOpen() && view != null && view.spectrum() != null)
            spectrumDialog.show(view.spectrum(), currentBand()); // a finished run measures a new spectrum
        syncFromLayer();
        // The readout too: a panel built while the movie was still arriving said "No movie loaded"
        // and went on saying it after 245 frames had, because only a kind change rewrote it.
        updateReadout();
    }

    /**
     * Run and stop are the same button, which is what a transport control is.
     *
     * <p>It was the word "Apply" with a progress spinner parked inside it. Adding a component to
     * a button makes it a container, so its preferred size came from that 20-pixel child instead
     * of from its own text, and a filter row's third column takes the preferred size: the label
     * had nowhere to go and the row showed an unlabelled box. A glyph needs no room it does not
     * have, and play-then-stop says what the click will do without a word of explanation. The
     * progress itself goes to the layer's status line, where there is space to write it.
     */
    private void setRunning(boolean running) {
        if (running == showingStop)
            return;
        showingStop = running;
        applyButton.setIcon(running ? Buttons.stopFilter : Buttons.runFilter);
        applyButton.setToolTipText(running
                ? "Stop the filter that is running on this layer"
                : "Compute the filter over every frame of this layer");
        applyButton.revalidate();
        applyButton.repaint();
    }

    private boolean showingStop = true; // so the first setRunning(false) actually paints

    @Nullable
    private SequenceParams syncedParams;
    private boolean synced;

    /**
     * Mirror the layer's applied filter into the widgets, but only when the layer's filter has
     * actually changed.
     *
     * <p>This used to run unconditionally on every refresh, which is every layer update: choosing
     * a kind and typing a speed only survived until the next frame arrived, when the combo was put
     * back to Off and the fields to their defaults. The widgets are a pending edit, not a view of
     * the layer, so the layer only gets to overwrite them when it has something new to say.
     */
    private void syncFromLayer() {
        SequenceParams params = layer.getSequence();
        if (synced && java.util.Objects.equals(params, syncedParams))
            return;
        synced = true;
        syncedParams = params;
        syncing = true;
        if (params == null)
            kindCombo.setSelectedItem(OFF);
        else if (params instanceof NoiseGateParams g) {
            kindCombo.setSelectedItem(GATE);
            modelCombo.setSelectedItem(g.model());
            gateCombo.setSelectedItem(g.gate());
            gammaSlider.setValue((int) Math.round(g.gamma() * 10));
            percentileSlider.setValue(g.percentile());
            nCombo.setSelectedItem(g.n());
            residualBox.setSelected(g.residual());
            radialBox.setSelected(g.radialBands() > 0);
        } else if (params instanceof TemporalParams t) {
            kindCombo.setSelectedItem(TEMPORAL);
            loadTemporalWidgets(t);
        } else if (params instanceof FourierParams f) {
            boolean angular = f.kind() == FourierParams.Kind.ANGULAR;
            kindCombo.setSelectedItem(angular ? ANGULAR : RADIAL);
            setVelocityFormats(f.kind());
            (f.mode() == FourierParams.Mode.PASS ? passButton : notchButton).setSelected(true);
            double scale = angular ? DEG_PER_HOUR : 1;
            loField.setValue(f.lo() * scale);
            hiField.setValue(f.hi() * scale);
            if (angular)
                periodField.setValue(2 * Math.PI / Math.sqrt(f.lo() * f.hi()) / 60);
            directionCombo.setSelectedIndex(switch (f.direction()) {
                case POSITIVE -> 1;
                case NEGATIVE -> 2;
                default -> 0;
            });
            nRCombo.setSelectedItem(f.nR());
            nPhiCombo.setSelectedItem(f.nPhi());
        }
        showCard((String) kindCombo.getSelectedItem());
        syncing = false;
        updateReadout();
    }

    /**
     * The same controls laid out for a palette: the kind, the settings inline rather than behind
     * the dropdown, and Apply. Moves `settings` out of the split button, so one SequencePanel
     * serves either the layer row or the palette, never both at once.
     */
    public JComponent getPaletteContent() {
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.PAGE_AXIS));
        content.setOpaque(false);
        settingsButton.getPopupMenu().remove(settings);
        settingsButton.setVisible(false);
        JPanel run = new JPanel(new FlowLayout(FlowLayout.CENTER, 4, 0));
        run.setOpaque(false);
        run.add(paletteSpinner);
        run.add(applyButton);
        for (JComponent c : new JComponent[]{kindCombo, settings, run}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            content.add(c);
        }
        return content;
    }

    @Override
    public Component getFirst() {
        return title;
    }

    @Override
    public Component getSecond() {
        return second;
    }

    @Override
    public Component getThird() {
        return third;
    }

    /**
     * Power against rate, the two senses as two curves, the current band shaded: for the angular
     * kind a pattern turning with the spacecraft orbit is a peak, and clicking it sets the band.
     */
    private final class SpectrumDialog {
        private final JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(second), "Rate spectrum");
        private final Plot plot = new Plot();

        private final JRadioButton dialogPass = new JRadioButton("Pass");
        private final JRadioButton dialogNotch = new JRadioButton("Notch");
        private final JLabel status = new JLabel(" ");

        SpectrumDialog() {
            dialog.setModal(false);
            dialog.add(plot);

            // Pass and notch belong here as much as in the palette: which side of the band you keep
            // is the same decision as where the band is, and it is being made while looking at this
            // picture. Both copies drive the one pair of radio buttons the rest of the panel reads.
            ButtonGroup group = new ButtonGroup();
            group.add(dialogPass);
            group.add(dialogNotch);
            java.awt.event.ActionListener mode = e -> {
                passButton.setSelected(dialogPass.isSelected());
                notchButton.setSelected(dialogNotch.isSelected());
                plot.repaint();
                requestPreview();
            };
            dialogPass.addActionListener(mode);
            dialogNotch.addActionListener(mode);

            JButton applyAll = Buttons.flat("Apply to the movie");
            applyAll.setToolTipText("Run this band over every frame at full resolution. What you are watching is one frame on a coarse grid.");
            applyAll.addActionListener(e -> apply());

            JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 4));
            controls.add(dialogPass);
            controls.add(dialogNotch);
            controls.add(applyAll);
            controls.add(status);
            dialog.add(controls, BorderLayout.PAGE_END);

            // Closing the dialog is what says the exploring is over: drop the preview cube and put
            // the real frames back under the layer.
            dialog.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    stopPreview();
                }
            });
            dialog.setSize(720, 460);
            dialog.setLocationRelativeTo(second);
        }

        void setStatus(String text) {
            status.setText(text);
        }

        boolean isOpen() {
            return dialog.isVisible();
        }

        void show(FourierFilter.Spectrum spectrum, double[] band) {
            plot.spectrum = spectrum;
            plot.band = band;
            dialogPass.setSelected(passButton.isSelected());
            dialogNotch.setSelected(notchButton.isSelected());
            plot.repaint();
            dialog.setVisible(true);
        }

        private final class Plot extends JComponent {
            FourierFilter.Spectrum spectrum;
            double[] band;
            final int left = 60, right = 20, top = 30, bottom = 40;

            private static final int GRAB = 6; // px within which an edge is taken rather than the band
            private int drag; // 0 none, 1 the low edge, 2 the high edge, 3 the whole band
            private double dragAnchor;
            private double[] dragBand;

            /** Which part of the band the pointer is over: the edges first, then the body. */
            private int handleAt(int x) {
                if (band == null)
                    return 0;
                if (Math.abs(x - xOf(band[0])) <= GRAB)
                    return 1;
                if (Math.abs(x - xOf(band[1])) <= GRAB)
                    return 2;
                return x > xOf(band[0]) && x < xOf(band[1]) ? 3 : 0;
            }

            Plot() {
                MouseAdapter handler = new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        if (spectrum == null || band == null)
                            return;
                        drag = handleAt(e.getX());
                        dragAnchor = Math.log(Math.max(rateAt(e.getX()), 1e-30));
                        dragBand = band.clone();
                    }

                    @Override
                    public void mouseReleased(MouseEvent e) {
                        drag = 0;
                    }

                    @Override
                    public void mouseDragged(MouseEvent e) {
                        if (drag == 0 || dragBand == null)
                            return;
                        double r = rateAt(e.getX());
                        if (r <= 0)
                            return;
                        // The axis is logarithmic, so a drag is a ratio: the band keeps its shape
                        // when it is moved and its far edge when one edge is pulled.
                        double f = Math.exp(Math.log(r) - dragAnchor);
                        double lo = dragBand[0], hi = dragBand[1];
                        switch (drag) {
                            case 1 -> lo = Math.min(dragBand[0] * f, hi / 1.02);
                            case 2 -> hi = Math.max(dragBand[1] * f, lo * 1.02);
                            default -> {
                                lo = dragBand[0] * f;
                                hi = dragBand[1] * f;
                            }
                        }
                        setBand(lo, hi);
                        band = currentBand();
                        repaint();
                        requestPreview();
                    }

                    @Override
                    public void mouseMoved(MouseEvent e) {
                        setCursor(Cursor.getPredefinedCursor(switch (handleAt(e.getX())) {
                            case 1, 2 -> Cursor.E_RESIZE_CURSOR;
                            case 3 -> Cursor.MOVE_CURSOR;
                            default -> Cursor.DEFAULT_CURSOR;
                        }));
                    }

                    @Override
                    public void mouseClicked(MouseEvent e) {
                        if (spectrum == null || handleAt(e.getX()) != 0)
                            return; // a click on the band itself is the start of a drag, not a jump
                        double rate = rateAt(e.getX());
                        if (rate > 0) {
                            setBandCentre(rate);
                            band = currentBand();
                            repaint();
                            requestPreview();
                        }
                    }
                };
                addMouseListener(handler);
                addMouseMotionListener(handler);
            }

            private double logMin() {
                return Math.log(spectrum.rate()[0]);
            }

            private double logMax() {
                return Math.log(spectrum.rate()[spectrum.rate().length - 1]);
            }

            private int xOf(double rate) {
                double f = (Math.log(rate) - logMin()) / (logMax() - logMin());
                return left + (int) (f * (getWidth() - left - right));
            }

            private double rateAt(int x) {
                double f = (x - left) / (double) (getWidth() - left - right);
                return f < 0 || f > 1 ? -1 : Math.exp(logMin() + f * (logMax() - logMin()));
            }

            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0;
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(getBackground());
                g.fillRect(0, 0, getWidth(), getHeight());
                if (spectrum == null)
                    return;
                boolean angular = spectrum.kind() == FourierParams.Kind.ANGULAR;
                double unit = angular ? DEG_PER_HOUR : 1;
                int w = getWidth(), h = getHeight();
                int plotH = h - top - bottom;
                // log power range over both curves
                double pmax = 1e-300, pmin = Double.MAX_VALUE;
                for (int i = 0; i < spectrum.rate().length; i++) {
                    double a = spectrum.powerPositive()[i], b = spectrum.powerNegative()[i];
                    if (a > 0) { pmax = Math.max(pmax, a); pmin = Math.min(pmin, a); }
                    if (b > 0) { pmax = Math.max(pmax, b); pmin = Math.min(pmin, b); }
                }
                if (pmax <= pmin)
                    return;
                double lpmax = Math.log10(pmax), lpmin = Math.max(Math.log10(pmin), lpmax - 6);
                // band
                if (band != null) {
                    g.setColor(new Color(255, 200, 0, 60));
                    int x0 = xOf(Math.max(band[0], spectrum.rate()[0])), x1 = xOf(Math.min(band[1], spectrum.rate()[spectrum.rate().length - 1]));
                    g.fillRect(Math.min(x0, x1), top, Math.abs(x1 - x0), plotH);
                    g.setColor(new Color(255, 170, 0));
                    g.fillRect(x0 - 1, top, 3, plotH); // the edges, wide enough to see and to grab
                    g.fillRect(x1 - 1, top, 3, plotH);
                }
                // axes
                g.setColor(Color.GRAY);
                g.drawRect(left, top, w - left - right, plotH);
                for (int i = 0; i <= 5; i++) {
                    int x = left + i * (w - left - right) / 5;
                    double rate = Math.exp(logMin() + i / 5. * (logMax() - logMin())) * unit;
                    String label = angular ? String.format("%.2g °/h", rate) : String.format("%.3g km/s", rate);
                    g.drawString(label, x - 20, h - bottom + 15);
                    if (angular)
                        g.drawString(String.format("%.3g min", 2 * Math.PI / (rate / unit) / 60), x - 20, top - 8);
                }
                g.drawString("log10 power per cell", 4, top + 12);
                // curves
                drawCurve(g, spectrum.powerPositive(), lpmin, lpmax, plotH, new Color(30, 120, 220));
                drawCurve(g, spectrum.powerNegative(), lpmin, lpmax, plotH, new Color(220, 80, 30));
                g.setColor(new Color(30, 120, 220));
                g.drawString(angular ? "prograde" : "outward", w - right - 140, top + 14);
                g.setColor(new Color(220, 80, 30));
                g.drawString(angular ? "retrograde" : "inward", w - right - 70, top + 14);
                // peak of the positive curve, among the bins a cell landed in
                int peak = 0;
                for (int i = 0; i < spectrum.rate().length; i++)
                    if (spectrum.powerPositive()[i] > spectrum.powerPositive()[peak])
                        peak = i;
                double pr = spectrum.rate()[peak];
                g.setColor(Color.DARK_GRAY);
                g.drawString(angular
                        ? String.format("peak %.2f °/h = %.1f min", pr * unit, 2 * Math.PI / pr / 60)
                        : String.format("peak %.0f km/s", pr), left + 6, h - bottom - 6);
                g.drawString("drag an edge or the band; click elsewhere to centre it", left + 6, h - 6);
            }

            private void drawCurve(Graphics2D g, double[] power, double lpmin, double lpmax, int plotH, Color color) {
                g.setColor(color);
                int px = -1, py = -1;
                for (int i = 0; i < spectrum.rate().length; i++) {
                    if (power[i] <= 0) {
                        px = -1; // no cell landed in this bin: a gap in the curve, not a line across it
                        continue;
                    }
                    int x = xOf(spectrum.rate()[i]);
                    double f = (Math.log10(power[i]) - lpmin) / (lpmax - lpmin);
                    int y = top + plotH - (int) (Math.clamp(f, 0, 1) * plotH);
                    if (px >= 0)
                        g.drawLine(px, py, x, y);
                    px = x;
                    py = y;
                }
            }
        }
    }

}
