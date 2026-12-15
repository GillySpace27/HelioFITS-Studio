package org.helioviewer.jhv.timelines;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Stroke;
import java.util.Arrays;
import java.util.List;

import javax.annotation.Nullable;
import javax.swing.JPanel;
import javax.swing.Timer;

import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.timelines.draw.DrawController;
import org.helioviewer.jhv.timelines.draw.TimeAxis;
import org.helioviewer.jhv.timelines.draw.YAxis;
import org.helioviewer.jhv.timelines.draw.YAxis.YAxisIdentityScale;
import org.helioviewer.jhv.view.View;

import org.json.JSONObject;

// A timeline track per loaded image layer showing frame coverage across time, so it is easy to
// see which datasets have frames where. Three states, distinguished by line style:
//   solid  = frame present and downloaded (available),
//   dashed = a frame that was requested but failed to download — known to exist, retryable
//            (a short tick at its parsed timestamp, drawn over any gap it falls inside),
//   dotted = a gap in the archive itself (unavailable — no data was ever requested there).
// A skipped frame (HS-20) is drawn greyed with a strike, never hidden; clicking it brings it back.
// has to be public for state restore
public final class CoverageTimelineLayer extends TimelineLayer {

    private static final Color GAP_COLOR = new Color(120, 120, 120);
    
    private static final Stroke DASHED = new BasicStroke(1.6f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{4f, 3f}, 0f);
    private static final Stroke DOTTED = new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[]{1f, 4f}, 0f);
    private static final Color[] PALETTE = {
            new Color(80, 170, 255), new Color(255, 170, 60), new Color(120, 220, 120),
            new Color(230, 110, 230), new Color(240, 220, 90), new Color(240, 100, 100)};
    private static final int LANE_GAP = 4;    // tighter than the SWEK bands: coverage rows pack close
    private static final int BOTTOM_OFFSET = 6; // margin below the lowest coverage row

    private final YAxis yAxis = new YAxis(0, 0, new YAxisIdentityScale("Coverage"));

    private static final Color SKIPPED_COLOR = new Color(150, 150, 150);
    private static final int SKIP_HIT = 4; // pixels either side of a skipped mark that count as on it

    // Where the last draw put each skipped frame, for hover and click. EDT only.
    private record SkipMark(ImageLayer layer, long time, int x, int y0, int y1) {}

    private List<SkipMark> skipMarks = List.of();
    @Nullable
    private SkipMark hovered;

    // While any layer is still downloading, coverage changes as frames arrive; nudge a redraw.
    private final Timer repaint = new Timer(1000, e -> {
        if (enabled && anyDownloading())
            DrawController.drawRequest();
    });

    public CoverageTimelineLayer() {
        repaint.setRepeats(true);
        repaint.start();
    }

    public static TimelineLayer deserialize(JSONObject ignore) { // for state restore
        return new CoverageTimelineLayer();
    }

    @Override
    public void serialize(JSONObject jo) {}

    private static boolean anyDownloading() {
        for (ImageLayer layer : Layers.getImageLayers())
            if (layer.isDownloading() || layer.placeholderLabel() != null)
                return true;
        return false;
    }

    private static final int LABEL_H = 12; // label row height when the rows sit in reserved space, so layout and drawing agree

    private static int enabledImageLayers() {
        int n = 0;
        for (ImageLayer layer : Layers.getImageLayers())
            if (layer.isEnabled())
                n++;
        return n;
    }

    /** In stacked mode the coverage rows get their own space above the plot instead of overlapping the panels. */
    @Override
    public int reservedTop() {
        if (!enabled || !org.helioviewer.jhv.timelines.draw.DrawController.getGeometry().isStacked())
            return 0;
        int n = enabledImageLayers();
        return n == 0 ? 0 : n * (LABEL_H + org.helioviewer.jhv.timelines.draw.DrawConstants.getBarHeight() + LANE_GAP) + BOTTOM_OFFSET;
    }

    @Override
    public void draw(Graphics2D g, Rectangle graphArea, TimeAxis xAxis, Point mousePosition) {
        if (!enabled)
            return;
        List<ImageLayer> layers = Layers.getImageLayers();
        if (layers.isEmpty())
            return;
        int wanted = reservedTop();
        Rectangle reserved = wanted > 0 ? DrawController.getGeometry().reservedArea(this) : null;
        // The layout was made for an older row count or bar height (or mode): lay out again, draw once more.
        if (wanted != (reserved == null ? 0 : reserved.height))
            java.awt.EventQueue.invokeLater(DrawController::layoutChanged);

        TimeAxis.Mapper x = xAxis.mapper(graphArea.x, graphArea.width);
        Stroke savedStroke = g.getStroke();
        Font savedFont = g.getFont();
        java.awt.Shape savedClip = g.getClip();
        if (reserved != null)
            g.setClip(new Rectangle(graphArea.x, reserved.y, graphArea.width, reserved.height)); // replaces the plot clip: these rows are above the plot; restored below
        else
            g.clipRect(graphArea.x, graphArea.y, graphArea.width, graphArea.height); // never spill past the plot
        g.setFont(savedFont.deriveFont(Font.PLAIN, 9f));
        int labelH = reserved != null ? LABEL_H : g.getFontMetrics().getHeight();
        int barH = org.helioviewer.jhv.timelines.draw.DrawConstants.getBarHeight();
        int rowH = labelH + barH + LANE_GAP; // label sits directly above its bar; the pair moves together
        int right = graphArea.x + graphArea.width;
        int bottom = graphArea.y + graphArea.height;

        // Coverage lives in its own band at the BOTTOM of the plot, filling upward, so it no longer
        // overlaps the SWEK event bands that fill from the top down. Bottom-justify the whole block.
        int enabledCount = 0;
        for (ImageLayer layer : layers)
            if (layer.isEnabled())
                enabledCount++;
        int blockTop = reserved != null ? reserved.y + LANE_GAP / 2 : bottom - BOTTOM_OFFSET - enabledCount * rowH;

        List<SkipMark> marks = new java.util.ArrayList<>();
        int lane = 0;
        for (ImageLayer layer : layers) {
            if (!layer.isEnabled())
                continue;
            int yTop = blockTop + lane * rowH;
            int yBar = yTop + labelH + barH / 2;
            Color color = PALETTE[lane % PALETTE.length];
            lane++;

            long[] asked = layer.placeholderSpan(); // requested, the server has not answered: show what was asked for
            if (asked != null) {
                g.setColor(color);
                g.drawString(layer.getName(), graphArea.x + 2, yTop + labelH - 2);
                drawSegment(g, x.toPixel(asked[0]), x.toPixel(asked[1]), yBar, color, false, graphArea.x, right);
                continue;
            }

            View view = layer.getView();
            int max = view.getMaximumFrameNumber();
            long[] times = new long[max + 1];
            for (int i = 0; i <= max; i++)
                times[i] = view.getFrameTime(i).milli;
            // Cadence and gaps over every frame, skipped ones included: a skipped frame was downloaded,
            // so the interval around it is not an archive gap.
            long[] all = layer.frameMovie() != null ? layer.frameMovie().allFrameTimes() : times;
            long cadence = medianCadence(all);

            // dataset label directly above its own bar so the two always align
            g.setColor(color);
            g.drawString(layer.getName(), graphArea.x + 2, yTop + labelH - 2);

            if (max == 0) { // single frame: a downloaded/missing tick
                drawSegment(g, x.toPixel(times[0]) - 1, x.toPixel(times[0]) + 1, yBar, color, isComplete(view, 0), graphArea.x, right);
                drawSkipped(g, layer, color, x, yBar, barH, graphArea.x, right, marks);
                continue;
            }
            for (int i = 0; i < max; i++) {
                int x0 = x.toPixel(times[i]);
                int x1 = x.toPixel(times[i + 1]);
                if (x1 < graphArea.x || x0 > right) // off-screen
                    continue;
                if (isGap(times[i], times[i + 1], all, cadence)) { // gap larger than cadence: unavailable
                    g.setColor(GAP_COLOR);
                    g.setStroke(DOTTED);
                    g.drawLine(Math.max(x0, graphArea.x), yBar, Math.min(x1, right), yBar);
                } else {
                    drawSegment(g, x0, x1, yBar, color, isComplete(view, i), graphArea.x, right);
                }
            }

            // Failed downloads: known to exist (were requested), just not retrieved — distinct
            // from a genuine archive gap, drawn as short dashed ticks over the (dotted) gap.
            for (long t : failedTimes(layer)) {
                int fx = x.toPixel(t);
                if (fx < graphArea.x || fx > right)
                    continue;
                g.setColor(color);
                g.setStroke(DASHED);
                g.drawLine(fx, yBar - barH / 2, fx, yBar + barH / 2);
            }
            drawSkipped(g, layer, color, x, yBar, barH, graphArea.x, right, marks);
        }
        skipMarks = marks;
        g.setStroke(savedStroke);
        g.setFont(savedFont);
        g.setClip(savedClip);
    }

    // Each skipped frame as a grey tick struck through, taller than the bar so it reads over it. The
    // hovered one is drawn in the lane's colour: a click on it brings the frame back.
    private void drawSkipped(Graphics2D g, ImageLayer layer, Color color, TimeAxis.Mapper x, int yBar, int barH, int left, int right, List<SkipMark> marks) {
        if (layer.getSkippedFrames().isEmpty() || layer.frameMovie() == null)
            return;
        int half = Math.max(3, barH / 2 + 2);
        g.setStroke(new BasicStroke(1.4f));
        for (long t : layer.frameMovie().allFrameTimes()) {
            if (!layer.frameMovie().isSkipped(t))
                continue;
            int sx = x.toPixel(t);
            if (sx < left || sx > right)
                continue;
            SkipMark mark = new SkipMark(layer, t, sx, yBar - half, yBar + half);
            marks.add(mark);
            boolean hot = hovered != null && hovered.layer == layer && hovered.time == t;
            g.setColor(hot ? color : SKIPPED_COLOR);
            g.drawLine(sx, mark.y0, sx, mark.y1);
            g.drawLine(sx - half / 2, mark.y1, sx + half / 2, mark.y0); // the strike
        }
    }

    @Override
    public boolean highlightChanged(Point p) {
        SkipMark found = null;
        if (p != null)
            for (SkipMark m : skipMarks)
                if (Math.abs(p.x - m.x) <= SKIP_HIT && p.y >= m.y0 - 1 && p.y <= m.y1 + 1)
                    found = m;
        boolean changed = !java.util.Objects.equals(found, hovered);
        hovered = found;
        return changed;
    }

    @Nullable
    @Override
    public org.helioviewer.jhv.timelines.draw.ClickableDrawable getDrawableUnderMouse() {
        SkipMark m = hovered;
        if (m == null)
            return null;
        return (locationOnScreen, timestamp) -> {
            m.layer.setFrameSkipped(m.time, false);
            hovered = null;
        };
    }

    // Best-effort timestamp for each failed URI: PUNCH (and most solar-archive) filenames embed a
    // compact yyyyMMddHHmmss timestamp; URIs that don't match one are silently skipped rather than
    // guessed at.
    private static final java.util.regex.Pattern TIMESTAMP_14 = java.util.regex.Pattern.compile("(\\d{14})");

    private static List<Long> failedTimes(ImageLayer layer) {
        List<Long> out = new java.util.ArrayList<>();
        for (java.net.URI uri : layer.getFailedUris()) {
            java.util.regex.Matcher m = TIMESTAMP_14.matcher(uri.getPath() != null ? uri.getPath() : uri.toString());
            if (!m.find())
                continue;
            try {
                java.time.LocalDateTime t = java.time.LocalDateTime.parse(m.group(1), java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
                out.add(t.toInstant(java.time.ZoneOffset.UTC).toEpochMilli());
            } catch (Exception ignore) {
                // unparsable timestamp substring — skip rather than misplace the marker
            }
        }
        return out;
    }

    // Available (downloaded) → solid bar; present-but-not-downloaded → dashed line.
    private static void drawSegment(Graphics2D g, int x0, int x1, int yMid, Color color, boolean complete, int left, int right) {
        int a = Math.max(x0, left);
        int b = Math.min(Math.max(x1, x0 + 1), right);
        g.setColor(color);
        if (complete) {
            g.setStroke(new BasicStroke(Math.max(2f, org.helioviewer.jhv.timelines.draw.DrawConstants.getBarHeight() - 1)));
        } else {
            g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 150));
            g.setStroke(DASHED);
        }
        g.drawLine(a, yMid, b, yMid);
    }

    private static boolean isComplete(View view, int frame) {
        java.util.concurrent.atomic.AtomicBoolean done = view.getFrameCompletion(frame);
        return done != null && done.get();
    }

    /**
     * Whether the interval between two numbered frames is an archive gap: longer than 1.8 cadences
     * with no frame of the full list (a skipped one) inside it. {@code all} is sorted.
     */
    public static boolean isGap(long from, long to, long[] all, long cadence) {
        if (cadence <= 0 || to - from <= cadence * 1.8)
            return false;
        int i = Arrays.binarySearch(all, from);
        int next = i >= 0 ? i + 1 : -i - 1;
        return next >= all.length || all[next] >= to;
    }

    static long medianCadence(long[] times) {
        if (times.length < 2)
            return 0;
        long[] diffs = new long[times.length - 1];
        for (int i = 1; i < times.length; i++)
            diffs[i - 1] = times[i] - times[i - 1];
        Arrays.sort(diffs);
        return diffs[diffs.length / 2];
    }

    @Override
    public YAxis getYAxis() {
        return null; // no axis column: the coverage rows prints its own range, and every axis costs 30 px of plot width
    }

    @Override
    public void fetchData(TimeAxis selectedAxis) {} // data comes from the loaded image layers

    @Override
    public void remove() {
        repaint.stop();
    }

    @Override
    public String getName() {
        return "Dataset Coverage";
    }

    @Nullable
    @Override
    public Color getDataColor() {
        return null;
    }

    @Override
    public boolean isDownloading() {
        return false;
    }

    @Nullable
    @Override
    public JPanel getOptionsPanel() {
        return null;
    }

    @Override
    public boolean hasData() {
        return !Layers.getImageLayers().isEmpty();
    }

    @Override
    public boolean isDeletable() {
        return false; // a built-in default track; always present
    }

}
