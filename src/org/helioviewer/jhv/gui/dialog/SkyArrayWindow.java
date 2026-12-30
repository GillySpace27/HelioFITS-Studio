package org.helioviewer.jhv.gui.dialog;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.SkyArrayExport;
import org.helioviewer.jhv.gui.TransferAccess;
import org.helioviewer.jhv.io.SkyArray;
import org.helioviewer.jhv.movie.Provenance;
import org.helioviewer.jhv.thread.Task;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Layers &gt; Array for Python: every layer that is on, resampled to one sky grid as one array per
 * frame, by {@link SkyArray}, with code for matplotlib on the clipboard. The skyArray command does
 * the same for a script.
 */
public final class SkyArrayWindow {

    private static final String TITLE = "Array for Python";

    private final JDialog dialog;
    private final JComboBox<String> layers = new JComboBox<>(new String[]{"Separate, one plane each", "Flat, topmost layer wins"});
    private final JComboBox<String> frames = new JComboBox<>(new String[]{"This frame", "The whole movie"});
    private final JComboBox<String> field = new JComboBox<>(new String[]{"What the view shows", "All of every layer", "A square about the Sun"});
    private final SpinnerNumberModel radius = new SpinnerNumberModel(5., 0.1, 9999., 1.);
    private final JSpinner radiusSpinner = new JSpinner(radius);
    private final SpinnerNumberModel side = new SpinnerNumberModel(SkyArrayExport.DEFAULT_SIDE, SkyArrayExport.MIN_SIDE, SkyArrayExport.MAX_SIDE, 256);
    private final JCheckBox perSecond = new JCheckBox("Count rate: divide raw counts by the exposure time", true);
    private final JCheckBox originals = new JCheckBox("Also write the original frames, not resampled", true);
    private final JButton write = new JButton("Write");
    private final JLabel status = new JLabel(" ");

    private SkyArrayWindow() {
        dialog = new JDialog(MainFrame.get(), TITLE, false);
        JPanel form = new JPanel(new GridLayout(0, 1, 0, 2));
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        form.add(row("Layers", layers));
        form.add(row("Frames", frames));
        form.add(row("Field", field, radiusSpinner, new JLabel("solar radii each way")));
        form.add(row("Longer side", new JSpinner(side), new JLabel("pixels")));
        form.add(row("", perSecond));
        form.add(row("", originals));

        layers.setToolTipText("Separate: layers x rows x columns. Flat: rows x columns, each pixel from the layer on top there; layers can be in different units");
        perSecond.setToolTipText("Only files in raw counts with an exposure time in the header. Files already per second, or in brightness units such as PUNCH's, stay as they are");
        originals.setToolTipText("Resampling changes pixel values: measure brightness on these");
        layers.addActionListener(e -> describe()); // api: skyArray.layers
        frames.addActionListener(e -> describe()); // api: skyArray.frames
        field.addActionListener(e -> describe()); // api: skyArray.field
        radius.addChangeListener(e -> describe()); // api: skyArray.radius_rsun
        side.addChangeListener(e -> describe()); // api: skyArray.long_side
        originals.addActionListener(e -> describe()); // api: skyArray.originals
        write.addActionListener(e -> write()); // api: skyArray

        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(BorderFactory.createEmptyBorder(4, 14, 8, 8));
        south.add(status, BorderLayout.CENTER);
        south.add(write, BorderLayout.EAST);
        JPanel content = new JPanel(new BorderLayout());
        content.add(form, BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        describe();
        dialog.pack();
        dialog.setLocationRelativeTo(MainFrame.get());
    }

    private static JPanel row(String label, java.awt.Component... parts) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        JLabel l = new JLabel(label);
        l.setPreferredSize(new java.awt.Dimension(90, l.getPreferredSize().height));
        row.add(l);
        for (java.awt.Component c : parts)
            row.add(c);
        return row;
    }

    public static void open() {
        try {
            SkyArrayExport.request(new SkyArrayExport.Options(false, SkyArrayExport.DEFAULT_SIDE, SkyArrayExport.Field.VIEW, 0, false, true, false));
        } catch (IllegalStateException e) {
            Message.warn(TITLE, e.getMessage());
            return;
        }
        new SkyArrayWindow().dialog.setVisible(true);
    }

    private SkyArrayExport.Options options() {
        return new SkyArrayExport.Options(layers.getSelectedIndex() == 1, side.getNumber().intValue(), SkyArrayExport.Field.values()[field.getSelectedIndex()],
                radius.getNumber().doubleValue(), frames.getSelectedIndex() == 1, perSecond.isSelected(), originals.isSelected());
    }

    /** Says what Write would make, before it makes it. */
    private void describe() {
        radiusSpinner.setEnabled(field.getSelectedIndex() == 2);
        try {
            SkyArray.Request r = SkyArrayExport.request(options());
            SkyArray.Grid g = r.grid();
            int n = r.layers().size(), t = r.times().size();
            double mb = (r.flat() ? 1.5 : n) * 4. * g.width() * g.height() * t / 1e6; // the flat array's layer map is 2 bytes a pixel
            status.setText(String.format(Locale.ROOT, "%s%d x %d, %d frame%s, about %s MB%s", r.flat() ? "" : n + " x ", g.height(), g.width(), t, t == 1 ? "" : "s",
                    mb < 10 ? String.format(Locale.ROOT, "%.1f", mb) : String.valueOf(Math.round(mb)), r.originals() ? " plus the originals" : ""));
            status.setToolTipText(r.leftOut().isEmpty() ? null : "<html>" + String.join("<br>", r.leftOut()) + "</html>");
        } catch (IllegalStateException | IllegalArgumentException e) {
            status.setText("Select a FITS image layer that is on");
            status.setToolTipText(e.getMessage());
        }
    }

    private void write() {
        SkyArray.Request r;
        try {
            r = SkyArrayExport.request(options());
        } catch (IllegalStateException | IllegalArgumentException e) {
            Message.warn(TITLE, e.getMessage());
            return;
        }
        Path out;
        try {
            out = SkyArrayExport.folder();
        } catch (IOException e) {
            Message.err(TITLE, "Cannot make a folder in Exports: " + e.getMessage(), e);
            return;
        }
        write.setEnabled(false);
        int total = r.times().size();
        Task.submitBackground("array-for-python", () -> SkyArray.write(r, out, Provenance.session(),
                        n -> SwingUtilities.invokeLater(() -> status.setText("Writing frame " + n + " of " + total + "...")), () -> !dialog.isDisplayable()),
                manifest -> {
                    write.setEnabled(true);
                    describe();
                    TransferAccess.writeClipboard(SkyArray.snippet(out, manifest));
                    Message.info(TITLE, done(out, manifest));
                },
                (ctx, t) -> {
                    write.setEnabled(true);
                    describe();
                    if (dialog.isDisplayable()) // closing the window is how it is cancelled
                        Message.err(TITLE, "Cannot write the array: " + t.getMessage(), t);
                });
    }

    static String done(Path out, JSONObject manifest) {
        int n = manifest.getJSONArray("frames").length();
        JSONArray shape = manifest.getJSONArray("shape"), warnings = manifest.getJSONArray("warnings");
        StringBuilder sb = new StringBuilder().append(n).append(n == 1 ? " array (" : " arrays (each ").append(String.join(" x ", manifest.getJSONArray("axes").toList().stream().map(String::valueOf).toList()))
                .append(": ").append(String.join(" x ", shape.toList().stream().map(String::valueOf).toList())).append(") written to ").append(out)
                .append("\n\nPython code that draws ").append(n == 1 ? "it" : "the first one").append(" with matplotlib is on the clipboard.")
                .append("\n\nThe values are the files' own, resampled to one grid in solar radii. manifest.json gives each layer's unit and time and what was done to it.");
        if (manifest.has("originals"))
            sb.append(" Measure brightness on the original frames, in the originals folder.");
        int shown = Math.min(4, warnings.length());
        for (int i = 0; i < shown; i++)
            sb.append(i == 0 ? "\n\n" : "\n").append(warnings.getString(i)).append('.');
        if (warnings.length() > shown)
            sb.append("\n").append(warnings.length() - shown).append(" more notes are in the manifest.");
        return sb.toString();
    }
}
