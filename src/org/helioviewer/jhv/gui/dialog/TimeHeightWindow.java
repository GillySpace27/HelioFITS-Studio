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
import java.util.ArrayList;
import java.util.Arrays;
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

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;

import org.helioviewer.jhv.app.AppInfo;
import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.FitsExport;
import org.helioviewer.jhv.io.NetFileCache;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.movie.ProcessingRecord;
import org.helioviewer.jhv.movie.TimeHeight;
import org.helioviewer.jhv.thread.Task;

/**
 * Analysis &gt; Time-Height Map: a map of the active layer's physical values in a position-angle
 * wedge, height against time, built from its FITS files by {@link TimeHeight}. Click points on a
 * feature and fit them for its plane-of-sky speed (and acceleration); export the map as PNG, FITS
 * or CSV into the Exports folder. The grey scale (linear, log, or each height divided by its median
 * over time) runs from the 1st to the 99th percentile, for looking only: the exported FITS and CSV
 * carry the means themselves.
 */
public final class TimeHeightWindow {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final int LEFT = 64, RIGHT = 16, TOP = 12, BOTTOM = 40;

    private final JDialog dialog;
    private final List<File> files;
    private final java.util.function.Supplier<java.util.Set<Long>> skipped; // the layer's skipped frames (HS-20), read at each build
    private final String layerName;
    private final SpinnerNumberModel paFrom = new SpinnerNumberModel(80., 0., 360., 1.);
    private final SpinnerNumberModel paTo = new SpinnerNumberModel(100., 0., 360., 1.);
    private final SpinnerNumberModel hMin = new SpinnerNumberModel(2., 0., 1000., .5);
    private final SpinnerNumberModel hMax = new SpinnerNumberModel(15., 0., 1000., .5);
    private final SpinnerNumberModel bins = new SpinnerNumberModel(200, 1, 4000, 10);
    private final JComboBox<TimeHeight.Axis> axis = new JComboBox<>(TimeHeight.Axis.values());
    private final JComboBox<String> scale = new JComboBox<>(new String[]{"Linear", "Log", "Each height / its median"});
    private final JButton build = new JButton("Build");
    private final JLabel status = new JLabel(" ");
    private final JLabel readout = new JLabel(" ");
    private final JLabel fitText = new JLabel(" ");
    private final MapPanel map = new MapPanel();
    private final List<double[]> points = new ArrayList<>(); // {seconds since the first frame, height}
    @Nullable
    private TimeHeight.Result result;
    @Nullable
    private TimeHeight.HeightFit fit;
    private int generation; // bumped by each build; a partial map from an older one is dropped. Event thread only.

    private TimeHeightWindow(List<File> _files, String _layerName) {
        this(_files, java.util.Set::of, _layerName);
    }

    private TimeHeightWindow(List<File> _files, java.util.function.Supplier<java.util.Set<Long>> _skipped, String _layerName) {
        files = _files;
        skipped = _skipped;
        layerName = _layerName;
        dialog = new JDialog(MainFrame.get(), "Time-Height Map: " + layerName, false);

        axis.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index, boolean selected, boolean focus) {
                Object v = value instanceof TimeHeight.Axis a ? a.label + " (" + a.unit + ")" : value;
                return super.getListCellRendererComponent(list, v, index, selected, focus);
            }
        });
        axis.addActionListener(e -> { // api: timeHeightMap.axis
            boolean deg = axis.getSelectedItem() == TimeHeight.Axis.ELONGATION;
            hMin.setValue(deg ? .5 : 2.);
            hMax.setValue(deg ? 4. : 15.);
        });
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        controls.add(new JLabel("Position angle from"));
        controls.add(spinner(paFrom, "Degrees counter-clockwise from solar north through east"));
        controls.add(new JLabel("to"));
        controls.add(spinner(paTo, "A range from 300 to 30 wraps through north"));
        controls.add(axis);
        controls.add(new JLabel("from"));
        controls.add(spinner(hMin, null));
        controls.add(new JLabel("to"));
        controls.add(spinner(hMax, null));
        controls.add(new JLabel("bins"));
        controls.add(spinner(bins, null));
        build.addActionListener(e -> build()); // api: timeHeightMap
        controls.add(build);
        scale.setToolTipText("How the grey is drawn, for looking only: the exports carry the means themselves. "
                + "Each height divided by its median over time takes out the steep fall with height, so a moving feature stands out.");
        scale.addActionListener(e -> map.render()); // api: timeHeightMap.grey
        controls.add(new JLabel("Grey"));
        controls.add(scale);

        JButton linear = new JButton("Fit line");
        linear.setToolTipText("Least-squares speed through the clicked points");
        linear.addActionListener(e -> fit(1)); // api: timeHeightMap.fit
        JButton quad = new JButton("Fit parabola");
        quad.setToolTipText("Least-squares speed and acceleration through the clicked points (three or more)");
        quad.addActionListener(e -> fit(2)); // api: timeHeightMap.fit
        JButton clear = new JButton("Clear points");
        clear.addActionListener(e -> { // api: timeHeightMap.points
            points.clear();
            fit = null;
            fitText.setText(" ");
            map.repaint();
        });
        JButton png = new JButton("PNG");
        png.addActionListener(e -> export("png")); // api: timeHeightMap
        JButton fits = new JButton("FITS");
        fits.addActionListener(e -> export("fits")); // api: timeHeightMap
        JButton csv = new JButton("CSV");
        csv.addActionListener(e -> export("csv")); // api: timeHeightMap
        JButton row = new JButton("Row to Timeline");
        row.setToolTipText("The map's values at the height of the last clicked point, against time, as a band in the timeline panel");
        row.addActionListener(e -> rowToTimeline()); // api: timeHeightMap.timeline_height
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        actions.add(row);
        actions.add(linear);
        actions.add(quad);
        actions.add(clear);
        actions.add(new JLabel("  Export:"));
        actions.add(png);
        actions.add(fits);
        actions.add(csv);

        JPanel south = new JPanel(new BorderLayout());
        south.add(actions, BorderLayout.NORTH);
        JPanel labels = new JPanel(new BorderLayout());
        labels.setBorder(BorderFactory.createEmptyBorder(2, 8, 4, 8));
        labels.add(readout, BorderLayout.NORTH);
        labels.add(fitText, BorderLayout.CENTER);
        labels.add(status, BorderLayout.SOUTH);
        south.add(labels, BorderLayout.SOUTH);

        map.setPreferredSize(new Dimension(900, 480));
        JPanel content = new JPanel(new BorderLayout());
        content.add(controls, BorderLayout.NORTH);
        content.add(map, BorderLayout.CENTER);
        content.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.pack();
        dialog.setLocationRelativeTo(MainFrame.get());
        status.setText(files.size() + " FITS file(s). Pick a wedge and Build. Click the map to mark a feature, then fit.");
    }

    private static JSpinner spinner(SpinnerNumberModel model, @Nullable String tip) {
        JSpinner s = new JSpinner(model);
        ((JSpinner.DefaultEditor) s.getEditor()).getTextField().setColumns(4);
        if (tip != null)
            s.setToolTipText(tip);
        return s;
    }

    /** Opens a window on the active image layer's FITS files. */
    public static void open() {
        ImageLayer layer = Layers.getActiveImageLayer();
        if (layer == null) {
            Message.warn("Time-Height Map", "Select an image layer first.");
            return;
        }
        List<File> files = FitsExport.fitsFiles(layer.getSourceUris(), NetFileCache::cachedFile);
        if (files.isEmpty()) {
            Message.warn("Time-Height Map", "This layer has no FITS source files on disk (a JPEG 2000 layer has none; a remote one must be downloaded first). "
                    + "The map is built from physical values, which only FITS files carry.");
            return;
        }
        new TimeHeightWindow(files, () -> java.util.Set.copyOf(layer.getSkippedFrames()), layer.getName()).dialog.setVisible(true);
    }

    /** A window on given files, not shown: for checks and scripted use. */
    static TimeHeightWindow forFiles(List<File> files, String name) {
        return new TimeHeightWindow(files, name);
    }

    void build() {
        TimeHeight.Spec spec;
        try {
            spec = new TimeHeight.Spec(paFrom.getNumber().doubleValue(), paTo.getNumber().doubleValue(),
                    hMin.getNumber().doubleValue(), hMax.getNumber().doubleValue(), bins.getNumber().intValue(), (TimeHeight.Axis) axis.getSelectedItem());
        } catch (IllegalArgumentException e) {
            status.setText("Cannot build: " + e.getMessage());
            return;
        }
        build.setEnabled(false);
        int total = files.size();
        int gen = ++generation;
        java.util.Set<Long> skip = skipped.get();
        result = null;
        points.clear();
        fit = null;
        fitText.setText(" ");
        map.render();
        status.setText("Reading 0 of " + total + "...");
        // One pass: the map is drawn after each file, so it fills in column by column like a timeline.
        // Only the newest partial is drawn; one that lands after the final map, or after another build, is dropped.
        java.util.concurrent.atomic.AtomicReference<TimeHeight.Result> latest = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.function.Consumer<TimeHeight.Result> partial = r -> {
            if (latest.getAndSet(r) == null)
                SwingUtilities.invokeLater(() -> {
                    TimeHeight.Result p = latest.getAndSet(null);
                    if (p != null && gen == generation && !build.isEnabled()) {
                        result = p;
                        map.render();
                    }
                });
        };
        Task.submitBackground("time-height", () -> TimeHeight.build(files, spec, skip,
                        n -> SwingUtilities.invokeLater(() -> status.setText("Reading " + n + " of " + total + "...")), () -> !dialog.isDisplayable(), partial),
                r -> {
                    if (gen != generation)
                        return;
                    build.setEnabled(true);
                    result = r;
                    map.render();
                    status.setText(r.frames().size() + " frame(s), " + r.spec().bins() + " bins. " + String.join("; ", r.notes()));
                },
                (ctx, t) -> {
                    if (gen != generation)
                        return;
                    build.setEnabled(true);
                    status.setText("Cannot build: " + t.getMessage());
                });
    }

    void fit(int order) {
        TimeHeight.Result r = result;
        if (r == null || points.size() < order + 1) {
            fitText.setText("Click at least " + (order + 1) + " points on the map first.");
            return;
        }
        double[] t = points.stream().mapToDouble(p -> p[0]).toArray();
        double[] h = points.stream().mapToDouble(p -> p[1]).toArray();
        fit = TimeHeight.fit(t, h, order);
        fitText.setText(fit == null ? "No fit: the points are all at one time." : describe(fit, r));
        map.repaint();
    }

    private void rowToTimeline() {
        TimeHeight.Result r = result;
        if (r == null || points.isEmpty()) {
            fitText.setText("Click a point at the height you want first.");
            return;
        }
        String why = addRow(r, points.getLast()[1], layerName);
        fitText.setText(why != null ? why : "Added the row at " + String.format(Locale.ROOT, "%.3f %s", points.getLast()[1], r.spec().axis().unit) + " to the timeline.");
    }

    /** The map's row at height {@code h} as a computed timeline band; null when added, else why not. On the event thread. */
    @Nullable
    static String addRow(TimeHeight.Result r, double h, String layerName) {
        int b = r.spec().bin(h);
        if (b < 0)
            return "That height is outside the map.";
        long[] dates = r.frames().stream().mapToLong(TimeHeight.Frame::timeMs).toArray();
        double[] v = r.frames().stream().mapToDouble(f -> f.mean()[b]).toArray();
        org.helioviewer.jhv.timelines.band.BandImporter.addComputed(String.format(Locale.ROOT, "%s at %s %.3f %s, PA %.1f to %.1f deg",
                layerName, r.spec().axis().label, r.spec().binCentre(b), r.spec().axis().unit, r.spec().paFrom(), r.spec().paTo()), r.unit(), dates, v);
        return null;
    }

    /** The fit in words, each number labelled computed. */
    static String describe(TimeHeight.HeightFit f, TimeHeight.Result r) {
        String speed;
        String accel = "";
        if (r.spec().axis() == TimeHeight.Axis.RSUN) {
            speed = "v = " + pm("%.1f", f.velocityKms(r.rsunKm()), f.sigmaVKms(r.rsunKm())) + " km/s";
            if (f.order() == 2)
                accel = ", a = " + pm("%.2f", f.accelerationMs2(r.rsunKm()), f.sigmaAMs2(r.rsunKm())) + " m/s²";
        } else {
            speed = pm("%.4f", f.v() * 3600, f.sigmaV() * 3600) + " deg/h";
            if (f.order() == 2)
                accel = ", " + pm("%.5f", f.a() * 3600 * 3600, f.sigmaA() * 3600 * 3600) + " deg/h²";
        }
        String sigma = Double.isFinite(f.sigmaV()) ? ", 1-sigma"
                : ", no 1-sigma: " + f.n() + " points for " + (f.order() + 1) + " parameters leave no residual to estimate it from";
        return "<html>" + speed + accel + " (computed: least squares on " + f.n() + " clicked points" + sigma
                + (f.order() == 2 ? "; speed at the points' mean time" : "") + "; plane-of-sky"
                + (r.spec().axis() == TimeHeight.Axis.RSUN ? ", R = " + r.rsunKm() + " km" : "") + ")</html>";
    }

    // a value and its 1-sigma, or the value alone when there is no 1-sigma
    private static String pm(String format, double v, double sigma) {
        return Double.isFinite(sigma) ? String.format(Locale.ROOT, format + " ± " + format, v, sigma) : String.format(Locale.ROOT, format, v);
    }

    void export(String kind) {
        TimeHeight.Result r = result;
        if (r == null) {
            status.setText("Build a map first.");
            return;
        }
        Path out = Path.of(Directories.EXPORTS.getPath(), "timeheight-" + STAMP.format(Instant.now()) + "." + kind);
        try {
            Files.createDirectories(out.getParent());
            switch (kind) {
                case "png" -> ImageIO.write(map.snapshot(), "png", out.toFile());
                case "fits" -> writeFits(r, out);
                default -> Files.writeString(out, csv(r), StandardCharsets.UTF_8);
            }
            status.setText("Wrote " + out);
            org.helioviewer.jhv.activity.Activity.event(org.helioviewer.jhv.activity.Activity.Kind.DISK, "export", "wrote time-height map " + out);
        } catch (IOException | RuntimeException e) { // nom.tam's FitsException is a RuntimeException
            Message.err("Time-Height Map", "Cannot write " + out + ": " + e.getMessage(), e);
        }
    }

    /**
     * The timeHeightMap command's work, on the event thread: the FITS at {@code fits}, the CSV and the
     * PNG beside it with the same stem, the points fitted when {@code order} is 1 or 2, the grey drawn
     * as the window's Grey choice {@code grey} (0 linear, 1 log, 2 each height over its median).
     */
    public static org.json.JSONObject write(TimeHeight.Result r, List<double[]> pts, int order, int grey, Path fits,
                                            @Nullable Double timelineHeight, String layerName) throws IOException {
        TimeHeightWindow w = new TimeHeightWindow(List.of(), "API");
        try {
            w.result = r;
            w.points.addAll(pts);
            w.scale.setSelectedIndex(grey);
            org.json.JSONObject out = new org.json.JSONObject();
            if (timelineHeight != null) {
                String why = addRow(r, timelineHeight, layerName);
                out.put("timeline", why == null ? "added" : why);
            }
            if (order == 1 || order == 2) {
                w.fit = TimeHeight.fit(pts.stream().mapToDouble(p -> p[0]).toArray(), pts.stream().mapToDouble(p -> p[1]).toArray(), order);
                TimeHeight.HeightFit f = w.fit;
                if (f == null)
                    out.put("fit_note", "no fit: " + (order + 1) + " points at two or more times are needed");
                else {
                    org.json.JSONObject j = new org.json.JSONObject().put("order", f.order()).put("n", f.n()).put("t0_s", f.t0())
                            .put("h0", f.h0()).put("v", f.v()).put("sigma_v", nan(f.sigmaV())).put("a", f.a()).put("sigma_a", nan(f.sigmaA()))
                            .put("rms", f.rms()).put("units", r.spec().axis().unit + ", seconds from the first frame")
                            .put("note", "computed: least squares, 1-sigma from the covariance; plane-of-sky");
                    if (r.spec().axis() == TimeHeight.Axis.RSUN)
                        j.put("velocity_km_s", f.velocityKms(r.rsunKm())).put("sigma_velocity_km_s", nan(f.sigmaVKms(r.rsunKm())))
                                .put("acceleration_m_s2", f.accelerationMs2(r.rsunKm())).put("sigma_acceleration_m_s2", nan(f.sigmaAMs2(r.rsunKm())));
                    out.put("fit", j);
                }
            }
            String name = fits.getFileName().toString();
            String stem = name.toLowerCase(Locale.ROOT).endsWith(".fits") ? name.substring(0, name.length() - 5) : name;
            Path csv = fits.resolveSibling(stem + ".csv"), png = fits.resolveSibling(stem + ".png");
            if (fits.getParent() != null)
                Files.createDirectories(fits.getParent());
            writeFits(r, fits);
            Files.writeString(csv, csv(r), StandardCharsets.UTF_8);
            w.map.setSize(900, 480);
            w.map.render();
            ImageIO.write(w.map.snapshot(), "png", png.toFile());
            org.helioviewer.jhv.activity.Activity.event(org.helioviewer.jhv.activity.Activity.Kind.DISK, "export", "wrote time-height map " + fits);
            return out.put("path", fits.toString()).put("csv", csv.toString()).put("png", png.toString()).put("frames", r.frames().size())
                    .put("bins", r.spec().bins()).put("unit", r.unit()).put("rsun_km", r.rsunKm()).put("notes", new org.json.JSONArray(r.notes()));
        } finally {
            w.dialog.dispose();
        }
    }

    private static Object nan(double v) {
        return Double.isFinite(v) ? v : org.json.JSONObject.NULL;
    }

    /** Long form: one row per frame and bin, the time as ISO and as seconds from the first frame. */
    static String csv(TimeHeight.Result r) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(spec(r)).append('\n');
        for (String n : r.notes())
            sb.append("# ").append(n).append('\n');
        sb.append("time_utc,seconds,").append(r.spec().axis() == TimeHeight.Axis.RSUN ? "height_rsun" : "elongation_deg")
                .append(",mean_").append(r.unit().replaceAll("[^A-Za-z0-9]+", "_")).append(",pixels,source\n");
        long t0 = r.frames().getFirst().timeMs();
        double[] heights = r.heights();
        for (TimeHeight.Frame f : r.frames())
            for (int b = 0; b < heights.length; b++)
                sb.append(Instant.ofEpochMilli(f.timeMs())).append(',').append((f.timeMs() - t0) / 1000.).append(',')
                        .append(heights[b]).append(',').append(Double.isNaN(f.mean()[b]) ? "" : String.valueOf(f.mean()[b])).append(',')
                        .append(f.count()[b]).append(',').append(f.source()).append('\n');
        return sb.toString();
    }

    private static String spec(TimeHeight.Result r) {
        TimeHeight.Spec s = r.spec();
        return String.format(Locale.ROOT, "time-height map: mean physical value (%s) of the pixels at position angle %.1f to %.1f deg"
                        + " (counter-clockwise from solar north), %s %.3f to %.3f %s in %d bins; %d frames. Written by %s.",
                r.unit(), s.paFrom(), s.paTo(), s.axis().label, s.hMin(), s.hMax(), s.axis().unit, s.bins(), r.frames().size(), AppInfo.programName);
    }

    /**
     * HDU 0: the map, NAXIS1 frames by NAXIS2 bins, with the height axis as a linear WCS axis. HDU 1
     * TIMES: each frame's time in seconds from DATE-BEG (the frames are not evenly spaced). HDU 2
     * COUNTS: the pixels behind each mean.
     */
    static void writeFits(TimeHeight.Result r, Path out) throws IOException {
        int nt = r.frames().size(), nb = r.spec().bins();
        double[][] img = new double[nb][nt];
        int[][] counts = new int[nb][nt];
        double[] seconds = new double[nt];
        long t0 = r.frames().getFirst().timeMs();
        for (int i = 0; i < nt; i++) {
            TimeHeight.Frame f = r.frames().get(i);
            seconds[i] = (f.timeMs() - t0) / 1000.;
            for (int b = 0; b < nb; b++) {
                img[b][i] = f.mean()[b];
                counts[b][i] = f.count()[b];
            }
        }
        try (Fits fits = new Fits()) {
            ImageHDU map = (ImageHDU) Fits.makeHDU(img);
            Header h = map.getHeader();
            h.addValue("BUNIT", r.unit(), "mean physical value of the source pixels");
            h.addValue("CTYPE1", "FRAME", "frame index; times in the TIMES extension");
            h.addValue("CTYPE2", r.spec().axis() == TimeHeight.Axis.RSUN ? "HEIGHT" : "ELONG", r.spec().axis().label);
            h.addValue("CUNIT2", r.spec().axis() == TimeHeight.Axis.RSUN ? "solRad" : "deg", null);
            h.addValue("CRPIX2", 1.0, null);
            h.addValue("CRVAL2", r.spec().binCentre(0), "centre of the first bin");
            h.addValue("CDELT2", r.spec().binWidth(), null);
            h.addValue("PAFROM", r.spec().paFrom(), "[deg] position angle, from solar north counter-clockwise");
            h.addValue("PATO", r.spec().paTo(), "[deg] position angle range end");
            h.addValue("DATE-BEG", Instant.ofEpochMilli(t0).toString().replace("Z", ""), "time of the first frame");
            h.addValue("RSUN_REF", r.rsunKm() * 1000, "[m] solar radius for km conversions");
            h.addValue("ORIGIN", ProcessingRecord.suiteOrigin(), "software that wrote this file");
            for (String line : FitsExport.wrapWords(spec(r)))
                h.insertHistory(line);
            for (String n : r.notes())
                for (String line : FitsExport.wrapWords(n))
                    h.insertHistory(line);
            for (String line : FitsExport.wrapWords("Physical values from the FITS files; no colour table, filter, clipping or RHEF."))
                h.insertHistory(line);
            fits.addHDU(map);
            ImageHDU times = (ImageHDU) Fits.makeHDU(seconds);
            times.getHeader().addValue("EXTNAME", "TIMES", null);
            times.getHeader().addValue("BUNIT", "s", "seconds from DATE-BEG of the primary HDU");
            fits.addHDU(times);
            ImageHDU count = (ImageHDU) Fits.makeHDU(counts);
            count.getHeader().addValue("EXTNAME", "COUNTS", null);
            fits.addHDU(count);
            fits.write(out.toFile());
        }
    }

    private final class MapPanel extends JPanel {

        @Nullable
        private BufferedImage image;
        private double lo, hi;

        MapPanel() {
            setBackground(Color.DARK_GRAY);
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    readout.setText(describeAt(e.getX(), e.getY()));
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    double[] th = toData(e.getX(), e.getY());
                    if (th == null)
                        return;
                    if (SwingUtilities.isRightMouseButton(e)) {
                        if (!points.isEmpty())
                            points.removeLast();
                    } else
                        points.add(th);
                    repaint();
                }
            };
            addMouseListener(mouse); // api: timeHeightMap.points
            addMouseMotionListener(mouse);
        }

        void render() {
            TimeHeight.Result r = result;
            if (r == null) { // a new build has started: clear the old map
                image = null;
                repaint();
                return;
            }
            int nt = r.frames().size(), nb = r.spec().bins();
            double[][] shown = shown(r, scale.getSelectedIndex());
            double[] all = new double[nt * nb];
            int n = 0;
            for (double[] col : shown)
                for (double v : col)
                    if (Double.isFinite(v))
                        all[n++] = v;
            Arrays.sort(all, 0, n);
            lo = n == 0 ? 0 : all[(int) (0.01 * (n - 1))];
            hi = n == 0 ? 1 : all[(int) (0.99 * (n - 1))];
            if (!(hi > lo))
                hi = lo + 1;
            BufferedImage img = new BufferedImage(nt, nb, BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < nt; i++) {
                double[] m = shown[i];
                for (int b = 0; b < nb; b++) {
                    double v = m[b];
                    int argb;
                    if (Double.isFinite(v)) {
                        int g = (int) Math.round(255 * Math.max(0, Math.min(1, (v - lo) / (hi - lo))));
                        argb = 0xff000000 | g << 16 | g << 8 | g;
                    } else
                        argb = 0x00000000;
                    img.setRGB(i, nb - 1 - b, argb);
                }
            }
            image = img;
            repaint();
        }

        /** What the grey shows, per frame and bin: 0 the means, 1 their log10 (positive only), 2 each bin over its median in time. */
        private static double[][] shown(TimeHeight.Result r, int mode) {
            int nt = r.frames().size(), nb = r.spec().bins();
            double[][] out = new double[nt][];
            for (int i = 0; i < nt; i++)
                out[i] = r.frames().get(i).mean().clone();
            if (mode == 1)
                for (double[] col : out)
                    for (int b = 0; b < nb; b++)
                        col[b] = col[b] > 0 ? Math.log10(col[b]) : Double.NaN;
            else if (mode == 2)
                for (int b = 0; b < nb; b++) {
                    double[] row = new double[nt];
                    int k = 0;
                    for (double[] col : out)
                        if (Double.isFinite(col[b]))
                            row[k++] = col[b];
                    Arrays.sort(row, 0, k);
                    double med = k == 0 ? Double.NaN : k % 2 == 1 ? row[k / 2] : (row[k / 2 - 1] + row[k / 2]) / 2;
                    for (double[] col : out)
                        col[b] = med != 0 ? col[b] / med : Double.NaN;
                }
            return out;
        }

        BufferedImage snapshot() {
            BufferedImage out = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            paint(g);
            g.dispose();
            return out;
        }

        // Frame i spans from halfway after frame i-1 to halfway before frame i+1, so gaps in time show as wider columns.
        private double tMax() {
            TimeHeight.Result r = result;
            if (r == null || r.frames().size() < 2)
                return 1;
            return (r.frames().getLast().timeMs() - r.frames().getFirst().timeMs()) / 1000.;
        }

        private double xOf(double seconds) {
            int w = getWidth() - LEFT - RIGHT;
            return LEFT + w * (seconds / tMax());
        }

        private double yOf(double h) {
            TimeHeight.Result r = result;
            int ph = getHeight() - TOP - BOTTOM;
            return r == null ? 0 : TOP + ph * (1 - (h - r.spec().hMin()) / (r.spec().hMax() - r.spec().hMin()));
        }

        @Nullable
        private double[] toData(int x, int y) {
            TimeHeight.Result r = result;
            int w = getWidth() - LEFT - RIGHT, ph = getHeight() - TOP - BOTTOM;
            if (r == null || x < LEFT || x > LEFT + w || y < TOP || y > TOP + ph)
                return null;
            double t = (x - LEFT) / (double) w * tMax();
            double h = r.spec().hMax() - (y - TOP) / (double) ph * (r.spec().hMax() - r.spec().hMin());
            return new double[]{t, h};
        }

        private String describeAt(int x, int y) {
            TimeHeight.Result r = result;
            double[] th = toData(x, y);
            if (r == null || th == null)
                return " ";
            long t0 = r.frames().getFirst().timeMs();
            int nearest = 0;
            for (int i = 1; i < r.frames().size(); i++)
                if (Math.abs((r.frames().get(i).timeMs() - t0) / 1000. - th[0]) < Math.abs((r.frames().get(nearest).timeMs() - t0) / 1000. - th[0]))
                    nearest = i;
            TimeHeight.Frame f = r.frames().get(nearest);
            int b = r.spec().bin(th[1]);
            String value = b < 0 || Double.isNaN(f.mean()[b]) ? "no pixels"
                    : String.format(Locale.ROOT, "%.4g %s (mean of %d pixels)", f.mean()[b], r.unit(), f.count()[b]);
            return String.format(Locale.ROOT, "%s UTC  %s %.3f %s  %s", FULL.format(Instant.ofEpochMilli(f.timeMs())),
                    r.spec().axis().label, th[1], r.spec().axis().unit, value);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            TimeHeight.Result r = result;
            BufferedImage img = image;
            int w = getWidth() - LEFT - RIGHT, ph = getHeight() - TOP - BOTTOM;
            g.setColor(Color.BLACK);
            g.fillRect(LEFT, TOP, w, ph);
            if (r == null || img == null)
                return;
            long t0 = r.frames().getFirst().timeMs();
            int nt = r.frames().size();
            for (int i = 0; i < nt; i++) {
                double s = (r.frames().get(i).timeMs() - t0) / 1000.;
                double prev = i == 0 ? s : (r.frames().get(i - 1).timeMs() - t0) / 1000.;
                double next = i == nt - 1 ? s : (r.frames().get(i + 1).timeMs() - t0) / 1000.;
                int x0 = (int) Math.floor(xOf(i == 0 ? 0 : (prev + s) / 2));
                int x1 = (int) Math.ceil(xOf(i == nt - 1 ? tMax() : (s + next) / 2));
                if (nt == 1) {
                    x0 = LEFT;
                    x1 = LEFT + w;
                }
                g.drawImage(img, x0, TOP, Math.max(x1, x0 + 1), TOP + ph, i, 0, i + 1, img.getHeight(), null);
            }
            g.setColor(Color.LIGHT_GRAY);
            g.drawRect(LEFT, TOP, w, ph);
            g.setFont(getFont().deriveFont(Font.PLAIN, 11f));
            for (int k = 0; k <= 5; k++) {
                double h = r.spec().hMin() + k * (r.spec().hMax() - r.spec().hMin()) / 5;
                int y = (int) yOf(h);
                g.drawLine(LEFT - 4, y, LEFT, y);
                g.drawString(String.format(Locale.ROOT, "%.2f", h), 4, y + 4);
            }
            for (int k = 0; k <= 6; k++) {
                double s = k * tMax() / 6;
                int x = (int) xOf(s);
                g.drawLine(x, TOP + ph, x, TOP + ph + 4);
                g.drawString(HM.format(Instant.ofEpochMilli(t0 + (long) (s * 1000))), x - 14, TOP + ph + 16);
            }
            g.drawString("UTC from " + FULL.format(Instant.ofEpochMilli(t0)) + "    " + r.spec().axis().label + " (" + r.spec().axis().unit + ")"
                    + String.format(Locale.ROOT, "    grey %.3g to %.3g %s", lo, hi, switch (scale.getSelectedIndex()) {
                        case 1 -> "log10 " + r.unit();
                        case 2 -> "x median at each height";
                        default -> r.unit();
                    }), LEFT, TOP + ph + 32);
            TimeHeight.HeightFit f = fit;
            if (f != null) {
                g.setColor(new Color(255, 160, 40));
                g.setStroke(new BasicStroke(1.5f));
                double s0 = points.stream().mapToDouble(p -> p[0]).min().orElse(0);
                double s1 = points.stream().mapToDouble(p -> p[0]).max().orElse(0);
                java.awt.geom.Path2D path = new java.awt.geom.Path2D.Double();
                for (int k = 0; k <= 50; k++) {
                    double s = s0 + (s1 - s0) * k / 50;
                    if (k == 0)
                        path.moveTo(xOf(s), yOf(f.at(s)));
                    else
                        path.lineTo(xOf(s), yOf(f.at(s)));
                }
                g.draw(path);
            }
            g.setColor(Color.CYAN);
            for (double[] p : points) {
                int x = (int) xOf(p[0]), y = (int) yOf(p[1]);
                g.drawLine(x - 4, y, x + 4, y);
                g.drawLine(x, y - 4, x, y + 4);
            }
        }
    }
}
