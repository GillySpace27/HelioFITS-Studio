package org.helioviewer.jhv.timelines;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Path2D;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import javax.annotation.Nullable;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.helioviewer.jhv.display.CmeFronts;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.timelines.draw.DrawController;
import org.helioviewer.jhv.timelines.draw.TimeAxis;
import org.helioviewer.jhv.timelines.draw.YAxis;
import org.helioviewer.jhv.timelines.draw.YAxis.YAxisPositiveIdentityScale;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Plane-of-sky height against time for each selected CME front (CmeFronts), all on one axis in solar
 * radii: a dot at each given time, or at each frame's own measurement for a front FrontMeasure found,
 * solid between them, dashed across a gap of over an hour between measurements and where the height is only carried on at a constant speed. A front with a
 * first guess shows that dotted and only the points of what was measured, so the two can be told apart. The row is there while there are fronts, and a session keeps
 * the fronts in it.
 */
// has to be public for state restore
public final class CmeHeightTimelineLayer extends TimelineLayer {

    private static final Color AXIS = new Color(170, 60, 230); // the circles' purple
    private static final Color[] CURVES = {new Color(0x3987E5), new Color(0xD95926), new Color(0x199E70),
            new Color(0xC98500), new Color(0xD55181), new Color(0x9085E9)};
    private static final Stroke GIVEN = new BasicStroke(2);
    private static final Stroke CARRIED_ON = new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1, new float[]{6, 4}, 0);

    private static final Stroke GUESSED = new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{0.1f, 6}, 0);

    private final YAxis yAxis = new YAxis(0, 30, new YAxisPositiveIdentityScale("R☉"));
    private final JPanel options = new JPanel(new FlowLayout(FlowLayout.LEADING));

    public CmeHeightTimelineLayer() {
        options.add(new JLabel("Dots are the given or measured heights (projected, plane of sky). Dashed is not measured: carried across a gap of over an hour, or on at a constant speed. Dotted is the catalogue's constant speed, where a tracked CME is measured."));
        fit();
    }

    /** Keeps the row in step with the fronts: there when there are any, its axis shown when one is selected. */
    static void sync() {
        CmeHeightTimelineLayer row = null;
        for (TimelineLayer l : TimelineLayers.get())
            if (l instanceof CmeHeightTimelineLayer c)
                row = c;
        boolean wanted = !CmeFronts.get().isEmpty();
        if (row == null && wanted)
            Timelines.getLayers().add(new CmeHeightTimelineLayer());
        else if (row != null && !wanted)
            Timelines.getLayers().remove(row);
        else if (row != null) {
            row.fit();
            DrawController.layoutChanged();
        }
    }

    public static TimelineLayer deserialize(JSONObject jo) { // for state restore
        CmeFronts.set(jo.optJSONArray("fronts", new JSONArray()));
        return new CmeHeightTimelineLayer();
    }

    @Override
    public void serialize(JSONObject jo) {
        jo.put("fronts", CmeFronts.toJson());
    }

    private static List<CmeFronts.Front> selected() {
        return CmeFronts.get().stream().filter(f -> CmeFronts.isSelected(f.name())).toList();
    }

    // From the Sun to the highest selected front by the end of the movie (or of its own showing), or to the edge of the loaded field if that is nearer
    private void fit() {
        double top = selected().stream().mapToDouble(CmeHeightTimelineLayer::top).max().orElse(30) * 1.05; // room for the last dots
        double field = ImageLayers.getLargestRadialSize();
        yAxis.reset(0, Math.max(10, field > 1 ? Math.min(top, field) : top));
    }

    // Beside a guess only the points are plotted, so the guess counts no further than them once there are some
    private static double top(CmeFronts.Front f) {
        long end = Math.min(Player.getEndTime(), f.until());
        if (f.guess() == null)
            return f.height(end);
        if (f.points().isEmpty())
            return f.guess().height(end);
        double highest = f.points().stream().mapToDouble(CmeFronts.Height::rsun).max().orElse(0);
        return Math.max(highest, f.guess().height(f.points().getLast().milli()));
    }

    @Override
    public void zoomToFitAxis() {
        fit();
        DrawController.drawRequest();
    }

    @Override
    public void resetAxis() {
        zoomToFitAxis();
    }

    @Override
    public void draw(Graphics2D g, Rectangle graphArea, TimeAxis xAxis, Point mousePosition) {
        TimeAxis.Mapper x = xAxis.mapper(graphArea.x, graphArea.width);
        YAxis.Mapper y = yAxis.mapper(graphArea.y, graphArea.height);
        Stroke savedStroke = g.getStroke();
        Object savedHint = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        List<CmeFronts.Front> all = CmeFronts.get();
        FontMetrics fm = g.getFontMetrics();
        int keyX = graphArea.x + 6; // the names in a row at the top left, where no curve has got to yet
        for (CmeFronts.Front f : selected()) {
            g.setColor(f.color() != null ? f.color() : CURVES[all.indexOf(f) % CURVES.length]);
            drawFront(g, graphArea, x, y, f);
            g.drawString(f.name(), keyX, graphArea.y + fm.getAscent() + 2);
            keyX += fm.stringWidth(f.name()) + 12;
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, savedHint);
        g.setStroke(savedStroke);
    }

    private static void drawFront(Graphics2D g, Rectangle area, TimeAxis.Mapper x, YAxis.Mapper y, CmeFronts.Front f) {
        if (f.guess() != null) {
            Path2D guessed = new Path2D.Double();
            for (int px = area.x; px <= area.x + area.width; px++) {
                long t = x.toValue(px);
                double r = f.guess().height(t);
                if (r < 1 || !f.shownAt(t))
                    continue;
                if (guessed.getCurrentPoint() == null)
                    guessed.moveTo(px, y.dataToPixel(r));
                else
                    guessed.lineTo(px, y.dataToPixel(r));
            }
            g.setStroke(GUESSED);
            g.draw(guessed);
            dots(g, x, y, f.points(), 3);
            return;
        }
        Path2D given = new Path2D.Double(), carriedOn = new Path2D.Double();
        Path2D path = null;
        for (int px = area.x; px <= area.x + area.width; px++) {
            long t = x.toValue(px);
            double r = f.height(t);
            if (r < 1 || !f.shownAt(t)) { // still inside the Sun: no front yet
                path = null;
                continue;
            }
            int py = y.dataToPixel(r);
            Path2D want = f.measuredAt(t) ? given : carriedOn;
            if (path != null)
                path.lineTo(px, py); // also joins the two styles where they meet
            if (path != want)
                want.moveTo(px, py);
            path = want;
        }
        g.setStroke(GIVEN);
        g.draw(given);
        g.setStroke(CARRIED_ON);
        g.draw(carriedOn);
        boolean measured = !f.points().isEmpty(); // one to a frame: smaller, or they hide the line
        dots(g, x, y, measured ? f.points() : f.heights(), measured ? 2 : 4);
    }

    private static void dots(Graphics2D g, TimeAxis.Mapper x, YAxis.Mapper y, List<CmeFronts.Height> heights, int radius) {
        for (CmeFronts.Height h : heights)
            g.fillOval(x.toPixel(h.milli()) - radius, y.dataToPixel(h.rsun()) - radius, 2 * radius + 1, 2 * radius + 1);
    }

    @Nullable
    @Override
    public String getStringValue(long ts) {
        String s = selected().stream().filter(f -> f.height(ts) >= 1 && f.shownAt(ts))
                .map(f -> String.format(Locale.ROOT, "%s %.1f", f.name(), f.height(ts))).collect(Collectors.joining(", "));
        return s.isEmpty() ? null : s + " R☉";
    }

    @Nullable
    @Override
    public YAxis getYAxis() {
        return selected().isEmpty() ? null : yAxis;
    }

    @Override
    public void fetchData(TimeAxis selectedAxis) {} // nothing to fetch: the fronts are the data

    @Override
    public void remove() {}

    @Override
    public String getName() {
        return "CME Heights";
    }

    @Override
    public Color getDataColor() {
        return AXIS;
    }

    @Override
    public boolean isDownloading() {
        return false;
    }

    @Override
    public JPanel getOptionsPanel() {
        return options;
    }

    @Override
    public boolean hasData() {
        return !selected().isEmpty();
    }

    @Override
    public boolean isDeletable() {
        return false;
    }
}
