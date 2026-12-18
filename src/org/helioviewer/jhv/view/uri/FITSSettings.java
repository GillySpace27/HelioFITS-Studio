package org.helioviewer.jhv.view.uri;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.EnumMap;
import java.util.List;
import java.util.function.DoubleConsumer;

import javax.annotation.Nullable;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JComboBox;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;

import org.helioviewer.jhv.gui.component.JHVSlider;
import org.helioviewer.jhv.gui.component.TerminatedFormatterFactory;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.layers.FilterPreview;
import org.helioviewer.jhv.layers.ImageLayer;

import com.formdev.flatlaf.FlatClientProperties;

@SuppressWarnings("serial")
public final class FITSSettings extends JPanel implements ImageProcessingSettings.FITSListener {

    private final ImageProcessingSettings state;
    @Nullable
    private final ImageLayer layer;
    private boolean syncing;
    private boolean selectingForSlider;
    private final JRadioButton gammaButton = new JRadioButton("γ");
    private final JRadioButton betaButton = new JRadioButton("β");
    private final JRadioButton alphaButton = new JRadioButton("α");
    private final JHVSlider gammaSlider;
    private final JLabel gammaLabel = new JLabel("", JLabel.RIGHT);
    private final JHVSlider betaSlider;
    private final JLabel betaLabel = new JLabel("", JLabel.RIGHT);
    private final JHVSlider alphaSlider;
    private final JLabel alphaLabel = new JLabel("", JLabel.RIGHT);
    private final JFormattedTextField minClip = new JFormattedTextField(new TerminatedFormatterFactory("%g", "", -ImageProcessingSettings.CLIP_LIMIT, ImageProcessingSettings.CLIP_LIMIT));
    private final JFormattedTextField maxClip = new JFormattedTextField(new TerminatedFormatterFactory("%g", "", -ImageProcessingSettings.CLIP_LIMIT, ImageProcessingSettings.CLIP_LIMIT));
    private final EnumMap<ImageProcessingSettings.ClippingMode, JRadioButton> clippingButtons = new EnumMap<>(ImageProcessingSettings.ClippingMode.class);

    private static JPanel createScalingPanel(JRadioButton button, JHVSlider slider, JLabel label) {
        JPanel panel = new JPanel(new BorderLayout(5, 0));
        panel.setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 5));
        panel.add(button, BorderLayout.LINE_START);
        panel.add(slider, BorderLayout.CENTER);
        panel.add(label, BorderLayout.LINE_END);
        return panel;
    }

    private List<ImageLayer> previewTargets() {
        return layer == null ? List.of() : List.of(layer);
    }

    private void bindSelectionControls(JRadioButton button, boolean deferPrompt, Component... components) {
        for (Component component : components) {
            component.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (!button.isSelected()) {
                        if (deferPrompt) {
                            List<ImageLayer> targets = previewTargets();
                            if (FilterPreview.shouldPreview(targets))
                                FilterPreview.begin(targets);
                            selectingForSlider = true;
                            try {
                                button.setSelected(true);
                            } finally {
                                selectingForSlider = false;
                            }
                        } else {
                            button.setSelected(true);
                        }
                    }
                }
            });
        }
    }

    private void bindScalingMode(JRadioButton button, JHVSlider slider, ImageProcessingSettings.ScalingMode mode) {
        bindSelectionControls(button, true, slider);
        button.addItemListener(e -> {
            if (syncing || !button.isSelected())
                return;
            List<ImageLayer> targets = previewTargets();
            if (selectingForSlider || !FilterPreview.shouldPreview(targets)) {
                state.setScalingMode(mode);
            } else {
                FilterPreview.previewDiscrete(button, targets, "FITS scaling (" + mode + ")",
                        il -> state.setScalingMode(mode));
            }
        });
    }

    public FITSSettings(ImageProcessingSettings _state) {
        this(_state, null);
    }

    public FITSSettings(ImageLayer _layer) {
        this(_layer.getProcessingSettings(), _layer);
    }

    private FITSSettings(ImageProcessingSettings _state, @Nullable ImageLayer _layer) {
        state = _state;
        layer = _layer;
        ImageProcessingSettings.FITSParameters initialState = state.fitsParameters();
        gammaSlider = createSlider(gammaIndex(ImageProcessingSettings.GAMMA_MAX),
                gammaIndex(ImageProcessingSettings.GAMMA_MIN), gammaIndex(initialState.gamma()));
        betaSlider = createSlider(betaIndex(ImageProcessingSettings.BETA_MAX),
                betaIndex(ImageProcessingSettings.BETA_MIN), betaIndex(initialState.beta()));
        alphaSlider = createSlider(alphaIndex(ImageProcessingSettings.ALPHA_MIN),
                alphaIndex(ImageProcessingSettings.ALPHA_MAX), alphaIndex(initialState.alpha()));
        state.addFITSListener(this);

        gammaButton.setToolTipText("<html><body>pixel<sup>1/γ</sup>");
        betaButton.setToolTipText("<html><body>asinh(pixel / 2<sup>β</sup>)");
        alphaButton.setToolTipText("<html><body>log1p(10<sup>α</sup>⋅pixel) / log1p(10<sup>α</sup>)");
        gammaSlider.setToolTipText(gammaButton.getToolTipText());
        betaSlider.setToolTipText(betaButton.getToolTipText());
        alphaSlider.setToolTipText(alphaButton.getToolTipText());

        ButtonGroup scalingGroup = new ButtonGroup();
        scalingGroup.add(gammaButton);
        scalingGroup.add(betaButton);
        scalingGroup.add(alphaButton);

        gammaSlider.addChangeListener(e -> {
            int value = gammaSlider.getValue();
            gammaLabel.setText(String.valueOf(value / 10.));
            if (syncing)
                return;
            double g = 10. / value;
            applyStretchSlider(gammaSlider, "FITS Gamma = " + (value / 10.), () -> state.setGamma(g));
        });
        betaSlider.addChangeListener(e -> {
            int value = betaSlider.getValue();
            betaLabel.setText(String.valueOf(value));
            if (syncing)
                return;
            double b = 1. / (1 << value);
            applyStretchSlider(betaSlider, "FITS Beta = " + value, () -> state.setBeta(b));
        });
        alphaSlider.addChangeListener(e -> {
            int value = alphaSlider.getValue();
            alphaLabel.setText(String.valueOf(value));
            if (syncing)
                return;
            double a = Math.pow(10, value);
            applyStretchSlider(alphaSlider, "FITS Alpha = " + value, () -> state.setAlpha(a));
        });

        bindScalingMode(gammaButton, gammaSlider, ImageProcessingSettings.ScalingMode.Gamma);
        bindScalingMode(betaButton, betaSlider, ImageProcessingSettings.ScalingMode.Beta);
        bindScalingMode(alphaButton, alphaSlider, ImageProcessingSettings.ScalingMode.Alpha);

        JPanel gammaPanel = createScalingPanel(gammaButton, gammaSlider, gammaLabel);
        JPanel betaPanel = createScalingPanel(betaButton, betaSlider, betaLabel);
        JPanel alphaPanel = createScalingPanel(alphaButton, alphaSlider, alphaLabel);

        minClip.setColumns(5);
        minClip.addPropertyChangeListener("value", e -> {
            applyClipValue(minClip, state::setClippingMin);
            markClipRange();
        });
        maxClip.setColumns(5);
        maxClip.addPropertyChangeListener("value", e -> {
            applyClipValue(maxClip, state::setClippingMax);
            markClipRange();
        });

        JPanel rangePanel = new JPanel(new BorderLayout());
        rangePanel.add(minClip, BorderLayout.LINE_START);
        rangePanel.add(maxClip, BorderLayout.LINE_END);

        //
        JPanel content = new JPanel(new GridBagLayout());
        content.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));

        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.BOTH;
        c.gridx = 0;
        c.gridy = 0;
        content.add(new JLabel("Clipping:", JLabel.RIGHT), c);

        ButtonGroup clippingGroup = new ButtonGroup();
        c.gridx = 1;
        c.weightx = 1;
        for (ImageProcessingSettings.ClippingMode clipping : ImageProcessingSettings.ClippingMode.values()) {
            JRadioButton radio = new JRadioButton(clipping.toString(), clipping == initialState.clippingMode());
            clippingButtons.put(clipping, radio);
            boolean rangeMode = clipping == ImageProcessingSettings.ClippingMode.Range;
            if (rangeMode) {
                bindSelectionControls(radio, false, minClip, maxClip);
            }
            radio.addItemListener(e -> {
                if (!syncing && radio.isSelected()) {
                    List<ImageLayer> targets = previewTargets();
                    if (FilterPreview.shouldPreview(targets)) {
                        FilterPreview.previewDiscrete(radio, targets, "FITS clipping (" + clipping + ")",
                                il -> state.setClippingMode(clipping));
                    } else {
                        state.setClippingMode(clipping);
                    }
                }
            });
            clippingGroup.add(radio);

            JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
            panel.add(radio, c);
            if (rangeMode) {
                panel.add(rangePanel);
            }
            content.add(panel, c);
            c.gridy++;
        }

        c.gridx = 0;
        c.weightx = 0;
        content.add(new JLabel("Scaling:", JLabel.RIGHT), c);

        c.gridx = 1;
        c.weightx = 1;
        content.add(gammaPanel, c);
        c.gridy++;
        content.add(betaPanel, c);
        c.gridy++;
        content.add(alphaPanel, c);
        c.gridy++;

        setLayout(new BorderLayout());
        add(content);
        fitsParametersChanged();
    }

    @Override
    public void fitsParametersChanged() {
        syncing = true;
        try {
            ImageProcessingSettings.FITSParameters data = state.fitsParameters();

            gammaButton.setSelected(data.scalingMode() == ImageProcessingSettings.ScalingMode.Gamma);
            betaButton.setSelected(data.scalingMode() == ImageProcessingSettings.ScalingMode.Beta);
            alphaButton.setSelected(data.scalingMode() == ImageProcessingSettings.ScalingMode.Alpha);
            clippingButtons.forEach((mode, button) -> button.setSelected(mode == data.clippingMode()));

            if (!gammaSlider.getValueIsAdjusting())
                gammaSlider.setValue(gammaIndex(data.gamma()));
            if (!betaSlider.getValueIsAdjusting())
                betaSlider.setValue(betaIndex(data.beta()));
            if (!alphaSlider.getValueIsAdjusting())
                alphaSlider.setValue(alphaIndex(data.alpha()));
            gammaLabel.setText(String.valueOf(gammaSlider.getValue() / 10.));
            betaLabel.setText(String.valueOf(betaSlider.getValue()));
            alphaLabel.setText(String.valueOf(alphaSlider.getValue()));

            if (differentDoubleValue(minClip.getValue(), data.clippingMin()))
                minClip.setValue(data.clippingMin());
            if (differentDoubleValue(maxClip.getValue(), data.clippingMax()))
                maxClip.setValue(data.clippingMax());

            boolean rangeMode = data.clippingMode() == ImageProcessingSettings.ClippingMode.Range;
            minClip.setEditable(rangeMode);
            maxClip.setEditable(rangeMode);
            markClipRange(); // the mode decides whether the pair is in force, so it decides the outline
        } finally {
            syncing = false;
        }
    }

    private static boolean differentDoubleValue(Object value, double expected) {
        return !(value instanceof Number number) || number.doubleValue() != expected;
    }

    /**
     * Outline the pair when the low clip is not below the high one.
     *
     * <p>Nothing rejects it: both values are accepted independently and clamped only against
     * the absolute limit, so an inverted or empty range is taken as given and the image comes
     * out flat, with no indication that the two numbers are the reason. A warning rather than
     * an error, because the pair is legal to type and only wrong once it is used, which is why
     * it is only marked in Range mode, where the fields are live.
     */
    private void markClipRange() {
        boolean rangeMode = state.fitsParameters().clippingMode() == ImageProcessingSettings.ClippingMode.Range;
        boolean inverted = rangeMode
                && minClip.getValue() instanceof Number min && maxClip.getValue() instanceof Number max
                && min.doubleValue() >= max.doubleValue();
        Object outline = inverted ? FlatClientProperties.OUTLINE_WARNING : null;
        minClip.putClientProperty(FlatClientProperties.OUTLINE, outline);
        maxClip.putClientProperty(FlatClientProperties.OUTLINE, outline);
    }

    private void applyStretchSlider(JHVSlider slider, String summary, Runnable apply) {
        List<ImageLayer> targets = previewTargets();
        if (!FilterPreview.shouldPreview(targets)) {
            apply.run();
            return;
        }
        if (slider.getValueIsAdjusting()) {
            FilterPreview.liveUpdate(targets, il -> apply.run());
        } else {
            FilterPreview.finishSlider(slider, targets, summary, il -> apply.run());
        }
    }

    private void applyClipValue(JFormattedTextField field, DoubleConsumer setter) {
        Object value = field.getValue();
        if (!syncing && value instanceof Number number) {
            double v = number.doubleValue();
            List<ImageLayer> targets = previewTargets();
            if (FilterPreview.shouldPreview(targets)) {
                FilterPreview.previewDiscrete(field, targets, "FITS clipping range", il -> setter.accept(v));
            } else {
                setter.accept(v);
            }
        }
    }

    private static int gammaIndex(double value) {
        return (int) Math.round(10. / value);
    }

    private static int betaIndex(double value) {
        return (int) Math.round(Math.log(1 / value) / Math.log(2));
    }

    private static int alphaIndex(double value) {
        return (int) Math.round(Math.log10(value));
    }

    private static JHVSlider createSlider(int min, int max, int value) {
        JHVSlider slider = new JHVSlider(min, max, Math.clamp(value, min, max));
        slider.setPreferredSize(new Dimension(100, slider.getPreferredSize().height));
        return slider;
    }

}
