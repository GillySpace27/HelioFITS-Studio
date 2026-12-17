package org.helioviewer.jhv.timelines.draw;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;

import javax.swing.JPanel;

import org.helioviewer.jhv.timelines.TimelineLayer;

import org.json.JSONObject;

/**
 * Stacked timeline panels: heights follow the layers' weights, dragging the gap between two
 * panels moves height from one to the other without changing the total, no panel drops below a
 * usable height, and a double-click's equalize puts them back.
 */
public final class StackedLayoutCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static final class Layer extends TimelineLayer {
        private final YAxis axis = new YAxis(0, 1, YAxis.generateScale("linear", "u"));

        @Override public void remove() {}
        @Override public String getName() { return "t"; }
        @Override public Color getDataColor() { return null; }
        @Override public boolean isDownloading() { return false; }
        @Override public boolean hasData() { return false; }
        @Override public JPanel getOptionsPanel() { return null; }
        @Override public boolean isDeletable() { return true; }
        @Override public void draw(Graphics2D g, Rectangle graphArea, TimeAxis timeAxis, Point mousePosition) {}
        @Override public YAxis getYAxis() { return axis; }
        @Override public void fetchData(TimeAxis selectedAxis) {}
        @Override public void serialize(JSONObject jo) {}
    }

    // A layer without a y axis (coverage, events, intervals): a panel only when it says stackable
    private static final class RowLayer extends TimelineLayer {
        private final boolean stackable;

        RowLayer(boolean _stackable) { stackable = _stackable; }

        @Override public boolean stackable() { return stackable; }
        @Override public void remove() {}
        @Override public String getName() { return "row"; }
        @Override public Color getDataColor() { return null; }
        @Override public boolean isDownloading() { return false; }
        @Override public boolean hasData() { return false; }
        @Override public JPanel getOptionsPanel() { return null; }
        @Override public boolean isDeletable() { return true; }
        @Override public void draw(Graphics2D g, Rectangle graphArea, TimeAxis timeAxis, Point mousePosition) {}
        @Override public YAxis getYAxis() { return null; }
        @Override public void fetchData(TimeAxis selectedAxis) {}
        @Override public void serialize(JSONObject jo) {}
    }

    private static void rowLayerChecks() {
        GraphGeometry g = new GraphGeometry();
        g.setSize(800, 600);
        g.setStacked(true);
        Layer a = new Layer(), c = new Layer();
        RowLayer row = new RowLayer(true), plain = new RowLayer(false);
        g.layout(List.of(a, row, plain, c));
        Rectangle strip = g.rowStrip(row);
        expect("a stackable row layer gets a panel in stacked mode", strip != null);
        expect("a layer that does not ask gets none", g.rowStrip(plain) == null);
        expect("three panels in all: time series, row, time series", g.stripAreas().size() == 3);
        int ha = g.getLayerLayouts().get(0).area().height;
        expect("every active layer gets the same share by default", strip != null && Math.abs(strip.height - ha) <= 3
                && Math.abs(g.getLayerLayouts().get(1).area().height - ha) <= 3);
        expect("the row panel sits between the two series panels", strip != null
                && g.getLayerLayouts().get(0).area().y < strip.y && strip.y < g.getLayerLayouts().get(1).area().y);

        int gap = g.stripAreas().get(0).y + g.stripAreas().get(0).height + 2;
        int sep = g.separatorAt(new Point(g.area().x + 5, gap));
        expect("the gap above the row panel can be grabbed", sep == 0);
        g.resizeStrips(sep, 20);
        g.layout(List.of(a, row, plain, c));
        expect("dragging it resizes the row panel", g.rowStrip(row).height < strip.height);
        g.equalizeStrips();
        g.layout(List.of(a, row, plain, c));
        expect("equalize resets it too", Math.abs(g.rowStrip(row).height - ha) <= 3);

        g.setStacked(false);
        g.layout(List.of(a, row, plain, c));
        expect("overlaid mode gives it no panel", g.rowStrip(row) == null);
    }

    private static int h(GraphGeometry g, int i) {
        return g.getLayerLayouts().get(i).area().height;
    }

    public static void main(String[] args) {
        rowLayerChecks();
        GraphGeometry g = new GraphGeometry();
        g.setSize(800, 600);
        g.setStacked(true);
        Layer a = new Layer(), b = new Layer(), c = new Layer();
        List<TimelineLayer> layers = List.of(a, b, c);
        g.layout(layers);

        int total = h(g, 0) + h(g, 1) + h(g, 2);
        expect("equal weights give near-equal heights", Math.abs(h(g, 0) - h(g, 1)) <= 1 && Math.abs(h(g, 1) - h(g, 2)) <= 3);

        a.setStackWeight(2);
        g.layout(layers);
        expect("a double weight gets about double the height", Math.abs(h(g, 0) - 2 * h(g, 1)) <= 3);
        expect("the heights still fill the same space", h(g, 0) + h(g, 1) + h(g, 2) == total);

        g.equalizeStrips();
        g.layout(layers);
        int hb = h(g, 1), hc = h(g, 2);
        g.resizeStrips(1, 20);
        g.layout(layers);
        expect("dragging a gap down grows the upper panel and shrinks the lower", Math.abs(h(g, 1) - (hb + 20)) <= 2 && Math.abs(h(g, 2) - (hc - 20)) <= 2);
        expect("the drag leaves the total unchanged", Math.abs(h(g, 0) + h(g, 1) + h(g, 2) - total) <= 1);

        g.resizeStrips(1, 10_000);
        g.layout(layers);
        expect("a huge drag leaves the lower panel the 32 px minimum", h(g, 2) >= 32);

        Rectangle r = g.getLayerLayouts().get(0).area();
        expect("the gap below panel 0 is found as separator 0", g.separatorAt(new Point(r.x + 10, r.y + r.height + 4)) == 0);
        expect("the middle of a panel is not a separator", g.separatorAt(new Point(r.x + 10, r.y + r.height / 2)) == -1);

        g.equalizeStrips();
        g.layout(layers);
        expect("equalize restores equal heights", Math.abs(h(g, 0) - h(g, 1)) <= 1 && Math.abs(h(g, 1) - h(g, 2)) <= 3);

        a.setStackWeight(Float.NaN);
        g.layout(layers);
        expect("a NaN weight is ignored", h(g, 0) >= 32);

        a.setStackWeight(0.05f);
        b.setStackWeight(0.05f);
        c.setStackWeight(50);
        g.layout(layers);
        expect("lopsided weights still leave every panel the minimum", h(g, 0) >= 32 && h(g, 1) >= 32 && h(g, 2) >= 32);

        // many panels in a short plot: the minimum cannot be honoured, but the panels must still fit inside it
        Layer[] many = new Layer[12];
        for (int i = 0; i < many.length; i++)
            many[i] = new Layer();
        many[0].setStackWeight(50);
        GraphGeometry small = new GraphGeometry();
        small.setSize(800, 300);
        small.setStacked(true);
        small.layout(List.of(many));
        Rectangle last = small.getLayerLayouts().getLast().area();
        expect("panels never extend past the plot area", last.y + last.height <= small.area().y + small.area().height);

        System.exit(failures > 0 ? 1 : 0);
    }
}
