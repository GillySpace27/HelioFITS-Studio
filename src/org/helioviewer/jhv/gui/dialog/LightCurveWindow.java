package org.helioviewer.jhv.gui.dialog;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.image.RegionStats;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.FitsExport;
import org.helioviewer.jhv.io.NetFileCache;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.thread.Task;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Layers &gt; Measure Region: statistics of the active layer's physical values in a region of the
 * sky (a rectangle or circle in helioprojective arcsec, or a position-angle and height sector),
 * per frame, plotted against time, by {@link RegionStats}. The region and the statistic shown are
 * remembered between uses. Exports a CSV with every statistic, and a PNG of the plot.
 */
public final class LightCurveWindow {

    static final String REGION_KEY = "analysis.region", STAT_KEY = "analysis.statistic";
    private static final String[] SHAPES = {"sector", "rectangle", "circle"};
    private static final String[][] LABELS = {
            {"PA from (deg)", "PA to", "height from (R_sun)", "to"},
            {"Tx from (arcsec)", "Tx to", "Ty from", "Ty to"},
            {"centre Tx (arcsec)", "centre Ty", "radius", ""}};
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final int LEFT = 80, RIGHT = 16, TOP = 12, BOTTOM = 40;

    private final JDialog dialog;
    private final List<File> files;
    private java.util.function.Supplier<java.util.Set<Long>> skipped = java.util.Set::of; // the layer's skipped frames (HS-20), read at each measure
    private final String layerName;
    private final JComboBox<String> shape = new JComboBox<>(SHAPES);
    private final JComboBox<String> statistic = new JComboBox<>(RegionStats.STATISTICS.toArray(new String[0]));
    private final SpinnerNumberModel[] values = new SpinnerNumberModel[4];
    private final JLabel[] labels = new JLabel[4];
    private final JSpinner[] spinners = new JSpinner[4];
    private final JButton build = new JButton("Measure");
    private final JLabel status = new JLabel(" ");
    private final JLabel readout = new JLabel(" ");
    private final Plot plot = new Plot();
    @Nullable
    private RegionStats.Series series;
    private boolean remember = true; // false for the API's off-screen copy, which never changes the person's settings

    private LightCurveWindow(List<File> _files, String _layerName) {
        files = _files;
        layerName = _layerName;
        dialog = new JDialog(MainFrame.get(), "Measure Region: " + _layerName, false);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        controls.add(shape);
        for (int i = 0; i < 4; i++) {
            values[i] = new SpinnerNumberModel(0., -1e7, 1e7, 1.);
            labels[i] = new JLabel();
            JSpinner s = spinners[i] = new JSpinner(values[i]);
            ((JSpinner.DefaultEditor) s.getEditor()).getTextField().setColumns(6);
            controls.add(labels[i]);
            controls.add(s);
        }
        controls.add(new JLabel("plot"));
        controls.add(statistic);
        controls.add(build);

        RegionStats.Region saved = RegionStats.parseOrNull(Settings.getProperty(REGION_KEY));
        setRegion(saved != null ? saved : new RegionStats.Sector(80, 100, 3, 5));
        String stat = Settings.getProperty(STAT_KEY);
        statistic.setSelectedItem(stat != null && RegionStats.STATISTICS.contains(stat) ? stat : "mean");

        shape.addActionListener(e -> relabel()); // api: regionStats.region
        statistic.addActionListener(e -> { // api: regionStats.statistic
            if (remember)
                Settings.setProperty(STAT_KEY, (String) statistic.getSelectedItem());
            plot.repaint();
        });
        build.addActionListener(e -> measure()); // api: regionStats

        JButton csv = new JButton("CSV");
        csv.addActionListener(e -> export("csv")); // api: regionStats
        JButton png = new JButton("PNG");
        png.addActionListener(e -> export("png")); // api: regionStats
        JButton band = new JButton("Add to Timeline");
        band.setToolTipText("The plotted statistic as a band in the timeline panel, kept in the session");
        band.addActionListener(e -> addBand()); // api: regionStats.timeline
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        actions.add(band);
        actions.add(new JLabel("  Export:"));
        actions.add(csv);
        actions.add(png);
        JPanel labelsPanel = new JPanel(new BorderLayout());
        labelsPanel.setBorder(BorderFactory.createEmptyBorder(2, 8, 4, 8));
        labelsPanel.add(readout, BorderLayout.NORTH);
        labelsPanel.add(status, BorderLayout.SOUTH);
        JPanel south = new JPanel(new BorderLayout());
        south.add(actions, BorderLayout.NORTH);
        south.add(labelsPanel, BorderLayout.SOUTH);

        plot.setPreferredSize(new Dimension(900, 400));
        JPanel content = new JPanel(new BorderLayout());
        content.add(controls, BorderLayout.NORTH);
        content.add(plot, BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(MainFrame.get());
        status.setText(files.size() + " FITS file(s). A pixel counts when its centre is in the region; NaN and infinite pixels are left out.");
    }

    /** Opens a window on the active image layer's FITS files. */
    public static void open() {
        ImageLayer layer = Layers.getActiveImageLayer();
        if (layer == null) {
            Message.warn("Measure Region", "Select an image layer first.");
            return;
        }
        List<File> files = FitsExport.fitsFiles(layer.getSourceUris(), NetFileCache::cachedFile);
        if (files.isEmpty()) {
            Message.warn("Measure Region", "This layer has no FITS source files on disk (a JPEG 2000 layer has none; a remote one must be downloaded first). "
                    + "The statistics are of physical values, which only FITS files carry.");
            return;
        }
        LightCurveWindow w = new LightCurveWindow(files, layer.getName());
        w.skipped = () -> java.util.Set.copyOf(layer.getSkippedFrames());
        w.dialog.setVisible(true);
    }

    private void setRegion(RegionStats.Region r) {
        double[] v;
        switch (r) {
            case RegionStats.Sector s -> {
                shape.setSelectedItem("sector");
                v = new double[]{s.paFrom(), s.paTo(), s.hMin(), s.hMax()};
            }
            case RegionStats.Rect s -> {
                shape.setSelectedItem("rectangle");
                v = new double[]{s.txMin(), s.txMax(), s.tyMin(), s.tyMax()};
            }
            case RegionStats.Circle s -> {
                shape.setSelectedItem("circle");
                v = new double[]{s.tx(), s.ty(), s.radius(), 0};
            }
        }
        for (int i = 0; i < 4; i++)
            values[i].setValue(v[i]);
        relabel();
    }

    private void relabel() {
        String[] l = LABELS[shape.getSelectedIndex()];
        for (int i = 0; i < 4; i++)
            labels[i].setText(l[i]);
        boolean four = !"circle".equals(shape.getSelectedItem());
        labels[3].setVisible(four);
        spinners[3].setVisible(four);
    }

    private RegionStats.Region region() {
        double a = values[0].getNumber().doubleValue(), b = values[1].getNumber().doubleValue();
        double c = values[2].getNumber().doubleValue(), d = values[3].getNumber().doubleValue();
        return switch ((String) shape.getSelectedItem()) {
            case "rectangle" -> new RegionStats.Rect(a, b, c, d);
            case "circle" -> new RegionStats.Circle(a, b, c);
            default -> new RegionStats.Sector(a, b, c, d);
        };
    }

    void measure() {
        RegionStats.Region r;
        try {
            r = region();
        } catch (IllegalArgumentException e) {
            status.setText("Cannot measure: " + e.getMessage());
            return;
        }
        Settings.setProperty(REGION_KEY, r.toJson().toString());
        build.setEnabled(false);
        int total = files.size();
        java.util.Set<Long> skip = skipped.get();
        Task.submitBackground("measure-region", () -> RegionStats.lightCurve(files, r, skip,
                        n -> SwingUtilities.invokeLater(() -> status.setText("Reading " + n + " of " + total + "...")), () -> !dialog.isDisplayable()),
                s -> {
                    build.setEnabled(true);
                    series = s;
                    plot.repaint();
                    status.setText(s.rows().size() + " frame(s); " + s.region().describe() + (s.notes().isEmpty() ? "" : ". " + String.join("; ", s.notes())));
                },
                (ctx, t) -> {
                    build.setEnabled(true);
                    status.setText("Cannot measure: " + t.getMessage());
                });
    }

    void addBand() {
        RegionStats.Series s = series;
        if (s == null) {
            status.setText("Measure first.");
            return;
        }
        String stat = (String) statistic.getSelectedItem();
        addBand(s, stat, layerName);
        status.setText("Added " + stat + " to the timeline.");
    }

    /** The statistic {@code stat} of a light curve as a computed timeline band. On the event thread. */
    static void addBand(RegionStats.Series s, String stat, String layerName) {
        long[] dates = s.rows().stream().mapToLong(RegionStats.Row::timeMs).toArray();
        double[] v = s.rows().stream().mapToDouble(r -> RegionStats.pick(r.stats(), stat)).toArray();
        org.helioviewer.jhv.timelines.band.BandImporter.addComputed(stat + " of " + layerName + ": " + s.region().describe(),
                "valid".equals(stat) ? "pixels" : s.unit(), dates, v);
    }

    void export(String kind) {
        RegionStats.Series s = series;
        if (s == null) {
            status.setText("Measure first.");
            return;
        }
        Path out = Path.of(Directories.EXPORTS.getPath(), "region-" + STAMP.format(Instant.now()) + "." + kind);
        try {
            Files.createDirectories(out.getParent());
            if (kind.equals("png"))
                ImageIO.write(plot.snapshot(), "png", out.toFile());
            else
                Files.writeString(out, RegionStats.csv(s), StandardCharsets.UTF_8);
            status.setText("Wrote " + out);
        } catch (IOException | RuntimeException e) {
            Message.err("Measure Region", "Cannot write " + out + ": " + e.getMessage(), e);
        }
    }

    /**
     * The regionStats command's work, on the event thread: the CSV at {@code csv}; when {@code png},
     * the plot of {@code stat} beside it; when {@code timeline}, {@code stat} as a timeline band.
     */
    public static JSONObject write(RegionStats.Series s, String stat, Path csv, boolean png, boolean timeline, String layerName) throws IOException {
        if (timeline)
            addBand(s, stat, layerName);
        if (csv.getParent() != null)
            Files.createDirectories(csv.getParent());
        Files.writeString(csv, RegionStats.csv(s), StandardCharsets.UTF_8);
        JSONObject out = new JSONObject().put("path", csv.toString()).put("unit", s.unit()).put("region", s.region().toJson())
                .put("notes", new JSONArray(s.notes()));
        if (png) {
            LightCurveWindow w = new LightCurveWindow(List.of(), "API");
            try {
                w.remember = false;
                w.series = s;
                w.statistic.setSelectedItem(stat);
                w.plot.setSize(900, 400);
                String name = csv.getFileName().toString();
                Path p = csv.resolveSibling((name.toLowerCase(Locale.ROOT).endsWith(".csv") ? name.substring(0, name.length() - 4) : name) + ".png");
                ImageIO.write(w.plot.snapshot(), "png", p.toFile());
                out.put("png", p.toString());
            } finally {
                w.dialog.dispose();
            }
        }
        JSONArray rows = new JSONArray();
        for (RegionStats.Row r : s.rows()) {
            JSONObject j = new JSONObject().put("time", Instant.ofEpochMilli(r.timeMs()).toString()).put("source", r.source())
                    .put("pixels", r.stats().pixels());
            for (String k : RegionStats.STATISTICS) {
                double v = RegionStats.pick(r.stats(), k);
                j.put(k, Double.isFinite(v) ? v : JSONObject.NULL);
            }
            rows.put(j);
        }
        return out.put("rows", rows);
    }

    private final class Plot extends JPanel {

        Plot() {
            setBackground(Color.DARK_GRAY);
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    readout.setText(describeAt(e.getX()));
                }
            });
        }

        BufferedImage snapshot() {
            BufferedImage out = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            paint(g);
            g.dispose();
            return out;
        }

        private String stat() {
            return (String) statistic.getSelectedItem();
        }

        private double span(RegionStats.Series s) {
            return Math.max(1, s.rows().getLast().timeMs() - s.rows().getFirst().timeMs());
        }

        private String describeAt(int x) {
            RegionStats.Series s = series;
            if (s == null)
                return " ";
            int w = getWidth() - LEFT - RIGHT;
            long t = s.rows().getFirst().timeMs() + (long) ((x - LEFT) / (double) w * span(s));
            RegionStats.Row best = s.rows().getFirst();
            for (RegionStats.Row r : s.rows())
                if (Math.abs(r.timeMs() - t) < Math.abs(best.timeMs() - t))
                    best = r;
            RegionStats.Statistics st = best.stats();
            return String.format(Locale.ROOT, "%s UTC  mean %.5g  median %.5g  total %.5g  min %.5g  max %.5g  std %.5g %s  (%d of %d pixels valid)  %s",
                    FULL.format(Instant.ofEpochMilli(best.timeMs())), st.mean(), st.median(), st.total(), st.min(), st.max(), st.std(), s.unit(),
                    st.valid(), st.pixels(), best.source());
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth() - LEFT - RIGHT, h = getHeight() - TOP - BOTTOM;
            g.setColor(Color.BLACK);
            g.fillRect(LEFT, TOP, w, h);
            RegionStats.Series s = series;
            if (s == null)
                return;
            double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
            for (RegionStats.Row r : s.rows()) {
                double v = RegionStats.pick(r.stats(), stat());
                if (Double.isFinite(v)) {
                    lo = Math.min(lo, v);
                    hi = Math.max(hi, v);
                }
            }
            if (!(hi >= lo)) {
                lo = 0;
                hi = 1;
            }
            if (hi == lo) {
                lo -= 0.5 * Math.max(1, Math.abs(lo));
                hi += 0.5 * Math.max(1, Math.abs(hi));
            }
            double pad = 0.05 * (hi - lo);
            lo -= pad;
            hi += pad;
            long t0 = s.rows().getFirst().timeMs();
            double span = span(s);
            g.setColor(Color.LIGHT_GRAY);
            g.drawRect(LEFT, TOP, w, h);
            g.setFont(getFont().deriveFont(Font.PLAIN, 11f));
            for (int k = 0; k <= 5; k++) {
                double v = lo + k * (hi - lo) / 5;
                int y = (int) (TOP + h * (1 - (v - lo) / (hi - lo)));
                g.drawLine(LEFT - 4, y, LEFT, y);
                g.drawString(String.format(Locale.ROOT, "%.4g", v), 4, y + 4);
            }
            for (int k = 0; k <= 6; k++) {
                int x = LEFT + w * k / 6;
                g.drawLine(x, TOP + h, x, TOP + h + 4);
                g.drawString(HM.format(Instant.ofEpochMilli(t0 + (long) (span * k / 6))), x - 14, TOP + h + 16);
            }
            g.drawString("UTC from " + FULL.format(Instant.ofEpochMilli(t0)) + "    " + stat() + " (" + ("valid".equals(stat()) ? "pixels" : s.unit()) + ")    "
                    + s.region().describe(), LEFT, TOP + h + 32);
            g.setColor(new Color(255, 160, 40));
            g.setStroke(new BasicStroke(1.5f));
            int px = -1, py = -1;
            for (RegionStats.Row r : s.rows()) {
                double v = RegionStats.pick(r.stats(), stat());
                if (!Double.isFinite(v)) {
                    px = -1;
                    continue;
                }
                int x = (int) (LEFT + w * ((r.timeMs() - t0) / span));
                int y = (int) (TOP + h * (1 - (v - lo) / (hi - lo)));
                if (px >= 0)
                    g.drawLine(px, py, x, y);
                g.fillOval(x - 3, y - 3, 6, 6);
                px = x;
                py = y;
            }
        }
    }
}
