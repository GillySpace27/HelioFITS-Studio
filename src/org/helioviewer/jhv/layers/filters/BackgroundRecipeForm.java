package org.helioviewer.jhv.layers.filters;

import java.awt.BorderLayout;
import java.awt.GridLayout;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import org.helioviewer.jhv.io.BackgroundMethod;
import org.helioviewer.jhv.io.FrameBackground;
import org.helioviewer.jhv.io.MovieBackground;

/** The choices behind "Build from this movie": the method and its value, and which frames each background draws on. */
final class BackgroundRecipeForm extends JPanel {

    private static final double HOUR = 3_600_000;

    final JComboBox<BackgroundMethod> method = new JComboBox<>(BackgroundMethod.values());
    final JLabel valueLabel = new JLabel();
    final JSpinner value = new JSpinner();
    final JComboBox<String> scope = new JComboBox<>(new String[]{"Every N hours, blended in time", // in the order of MovieBackground.Scope
            "Every frame, its own window (exact, slower)", "One for the whole movie"});
    final JSpinner stride = new JSpinner(new SpinnerNumberModel(1, 0.01, 240, 0.25));
    final JSpinner window = new JSpinner(new SpinnerNumberModel(36, 0.01, 2000, 1.));
    private final JLabel about = new JLabel();
    private final JPanel rows = new JPanel(new GridLayout(0, 2, 6, 4));

    /** Starts from {@code last}, the recipe used before, or from the defaults when null. */
    BackgroundRecipeForm(MovieBackground.Recipe last) {
        super(new BorderLayout(0, 8));
        if (last != null) {
            method.setSelectedItem(last.method());
            scope.setSelectedIndex(last.scope().ordinal());
            stride.setValue(last.strideMillis() / HOUR);
            window.setValue(last.windowMillis() / HOUR);
        }
        methodChanged();
        if (last != null && last.method().takesValue())
            value.setValue(last.value());
        method.addActionListener(e -> methodChanged()); // api: layerBackground.method
        scope.addActionListener(e -> enableRows()); // api: layerBackground.scope
        scope.setToolTipText("<html>Every N hours: a background at each step, each frame takes off the two around it, blended. Fast, and follows slow change.<br>"
                + "Every frame: one background per frame from its own window; exact, and as slow as the frames are many.<br>"
                + "Whole movie: a single background from every frame, the same for all.");
        stride.setToolTipText("Hours between backgrounds, for \"Every N hours\"");
        window.setToolTipText("Hours of frames each background draws on, centred on its time");
        row(new JLabel("Method"), method);
        row(valueLabel, value);
        row(new JLabel("Backgrounds"), scope);
        row(new JLabel("Hours between backgrounds"), stride);
        row(new JLabel("Window, hours"), window);
        add(rows, BorderLayout.CENTER);
        add(about, BorderLayout.SOUTH);
        about.setVerticalAlignment(JLabel.TOP);
        int height = 0; // room for the longest description, so the dialog fits every method
        for (BackgroundMethod m : BackgroundMethod.values()) {
            about.setText(html(m));
            height = Math.max(height, about.getPreferredSize().height);
        }
        about.setPreferredSize(new java.awt.Dimension(about.getPreferredSize().width, height));
        about.setText(html(selected()));
    }

    private void row(JLabel label, java.awt.Component field) {
        rows.add(label);
        rows.add(field);
    }

    private static String html(BackgroundMethod m) {
        return "<html><div width=440>" + m.description + "</div>";
    }

    private BackgroundMethod selected() {
        return (BackgroundMethod) method.getSelectedItem();
    }

    private void methodChanged() {
        BackgroundMethod m = selected();
        if (m.takesValue())
            value.setModel(new SpinnerNumberModel(m.defaultValue, m.min, m.max, m.step));
        valueLabel.setText(m.takesValue() ? m.valueLabel : "Value");
        method.setToolTipText(html(m));
        value.setToolTipText(method.getToolTipText());
        about.setText(html(m));
        enableRows();
    }

    private void enableRows() {
        boolean windowed = selected() != BackgroundMethod.PCA;
        value.setEnabled(selected().takesValue());
        scope.setEnabled(windowed);
        stride.setEnabled(windowed && scope.getSelectedIndex() == MovieBackground.Scope.STRIDE.ordinal());
        window.setEnabled(windowed && scope.getSelectedIndex() != MovieBackground.Scope.WHOLE_VIDEO.ordinal());
    }

    MovieBackground.Recipe recipe(FrameBackground.Channel channel) {
        BackgroundMethod m = selected();
        return new MovieBackground.Recipe(m, m.takesValue() ? Math.round(number(value) * 100) / 100. : 0, Math.round(number(window) * HOUR),
                Math.round(number(stride) * HOUR), MovieBackground.Scope.values()[scope.getSelectedIndex()], channel);
    }

    private static double number(JSpinner spinner) {
        return ((Number) spinner.getValue()).doubleValue();
    }
}
