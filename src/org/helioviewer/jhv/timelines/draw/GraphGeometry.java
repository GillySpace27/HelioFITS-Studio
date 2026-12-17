package org.helioviewer.jhv.timelines.draw;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.annotation.Nullable;

import org.helioviewer.jhv.timelines.AutomationTimelineLayer;
import org.helioviewer.jhv.timelines.TimelineLayer;

public final class GraphGeometry {

    private static final int MINIMUM_HEIGHT = 50;
    private static final int MINIMUM_STACKED_LAYER_HEIGHT = 64;
    private static final int STACKED_SEPARATOR = 8;
    private static final int MIN_STRIP_HEIGHT = 32;
    private static final int MIN_SHARED_HEIGHT = 30; // what the band leaves the HEK, coverage and curve layers

    private final Rectangle size = new Rectangle();
    private Rectangle area = new Rectangle();
    // The animation lanes' own band, carved off the top of the plot so they never share pixels with
    // the HEK event bands (which fill down from the top of area) or the coverage rows (which fill
    // up from its bottom). Empty when nothing is animated.
    private Rectangle automationArea = new Rectangle();
    private int automationLanes;
    private boolean stacked;
    private final java.util.Map<TimelineLayer, Rectangle> reservedAreas = new java.util.LinkedHashMap<>();
    private int reservedTotal;
    private final ArrayList<LayerLayout> layerLayouts = new ArrayList<>();
    // Every stacked panel, in layer order: time series (also in layerLayouts) and row layers
    // (coverage, events, intervals), which have no y axis. Dragging, equalizing and the separators
    // work on this list so every active layer is treated the same.
    private final ArrayList<TimelineLayer> stripLayers = new ArrayList<>();
    private final ArrayList<Rectangle> stripRects = new ArrayList<>();
    private final java.util.Map<TimelineLayer, Rectangle> rowStrips = new java.util.LinkedHashMap<>();
    private final ArrayList<TimelineLayer> propagatedLayers = new ArrayList<>();
    private final List<LayerLayout> exposedLayerLayouts = Collections.unmodifiableList(layerLayouts);
    private final List<TimelineLayer> exposedPropagatedLayers = Collections.unmodifiableList(propagatedLayers);

    public record LayerLayout(TimelineLayer layer, YAxis yAxis, Rectangle area, int axisIndex) {}

    private record AxisLayer(TimelineLayer layer, YAxis yAxis) {}

    public void setSize(int width, int height) {
        size.setBounds(0, 0, Math.max(1, width), Math.max(1, height));
    }

    void setStacked(boolean _stacked) {
        stacked = _stacked;
    }

    public void layout(List<TimelineLayer> layers) {
        layerLayouts.clear();
        propagatedLayers.clear();
        stripLayers.clear();
        stripRects.clear();
        rowStrips.clear();

        ArrayList<TimelineLayer> panels = new ArrayList<>();
        ArrayList<AxisLayer> axisLayers = new ArrayList<>();
        automationLanes = 0;
        for (TimelineLayer layer : layers) {
            if (layer.isEnabled() && layer instanceof AutomationTimelineLayer)
                automationLanes++;
            if (layer.isEnabled() && layer.isPropagated())
                propagatedLayers.add(layer);
            if (layer.isEnabled()) {
                YAxis yAxis = layer.getYAxis();
                if (yAxis != null)
                    axisLayers.add(new AxisLayer(layer, yAxis));
                if (yAxis != null || layer.stackable())
                    panels.add(layer);
            }
        }
        int yAxisCount = axisLayers.size();
        int panelCount = panels.size();

        int height = size.height - (DrawConstants.GRAPH_TOP_SPACE + DrawConstants.GRAPH_BOTTOM_SPACE
                + DrawConstants.GRAPH_BOTTOM_AXIS_SPACE * (propagatedLayers.size() + 1));
        // The band takes what it asks for while the rest of the plot keeps MIN_SHARED_HEIGHT. On a
        // plot shorter than that the lanes thin (AutomationTimelineLayer.strip), but never below
        // the height a thinned lane needs: a lane clipped to nothing looks like "Animate" failed.
        int bandH = automationLanes == 0 ? 0 : Math.min(AutomationTimelineLayer.bandHeight(automationLanes),
                Math.max(height - MIN_SHARED_HEIGHT, AutomationTimelineLayer.minBandHeight(automationLanes)));
        int top = DrawConstants.GRAPH_TOP_SPACE + bandH;
        height -= bandH;

        // layers that ask for rows above the plot (event intervals) get them under the animation band
        reservedAreas.clear();
        int reservedY = top;
        for (TimelineLayer layer : layers) {
            int reserve = layer.isEnabled() && !(stacked && layer.stackable()) ? layer.reservedTop() : 0; // stacked: it has a panel instead
            if (reserve > 0) {
                reservedAreas.put(layer, new Rectangle(DrawConstants.GRAPH_LEFT_SPACE, reservedY, 1, reserve));
                reservedY += reserve;
            }
        }
        reservedTotal = reservedY - top;
        top = reservedY;
        height -= reservedTotal;

        if (stacked && panelCount > 0) {
            int totalSeparatorHeight = STACKED_SEPARATOR * (panelCount - 1);
            int availableForStrips = Math.max(panelCount, height - totalSeparatorHeight);
            double weightSum = 0;
            for (TimelineLayer panel : panels)
                weightSum += panel.getStackWeight();
            int[] stripHeights = new int[panelCount];
            int used = 0;
            for (int i = 0; i < panelCount; i++) {
                stripHeights[i] = Math.max(1, (int) (availableForStrips * panels.get(i).getStackWeight() / weightSum));
                used += stripHeights[i];
            }
            stripHeights[panelCount - 1] = Math.max(1, stripHeights[panelCount - 1] + availableForStrips - used); // rounding
            if (availableForStrips >= MIN_STRIP_HEIGHT * panelCount)
                enforceMinimum(stripHeights, availableForStrips);
            fitTotal(stripHeights, availableForStrips);

            int totalHeight = availableForStrips + totalSeparatorHeight;
            int width = size.width - (DrawConstants.GRAPH_LEFT_SPACE + DrawConstants.GRAPH_RIGHT_SPACE);
            area = new Rectangle(DrawConstants.GRAPH_LEFT_SPACE, top,
                    Math.max(1, width), Math.max(1, totalHeight));

            int y = top;
            int axisIndex = -1;
            int strip = 0;
            for (TimelineLayer panel : panels) {
                Rectangle layerArea = new Rectangle(area.x, y, area.width, stripHeights[strip]);
                YAxis yAxis = panel.getYAxis();
                if (yAxis != null) {
                    layerLayouts.add(new LayerLayout(panel, yAxis, layerArea, axisIndex));
                    axisIndex++;
                } else {
                    rowStrips.put(panel, layerArea);
                }
                stripLayers.add(panel);
                stripRects.add(layerArea);
                y += stripHeights[strip++] + STACKED_SEPARATOR;
            }
        } else {
            int rightAxisCount = Math.max(0, yAxisCount - 1);
            int width = size.width - (DrawConstants.GRAPH_LEFT_SPACE + DrawConstants.GRAPH_RIGHT_SPACE + rightAxisCount * DrawConstants.RIGHT_AXIS_WIDTH);
            area = new Rectangle(DrawConstants.GRAPH_LEFT_SPACE, top, Math.max(1, width), Math.max(1, height));

            int axisIndex = -1;
            for (AxisLayer axisLayer : axisLayers) {
                layerLayouts.add(new LayerLayout(axisLayer.layer, axisLayer.yAxis, area, axisIndex));
                axisIndex++;
            }
        }
        automationArea = bandH == 0 ? new Rectangle()
                : new Rectangle(area.x, DrawConstants.GRAPH_TOP_SPACE, area.width, bandH);
    }

    /** The rows reserved above the plot for a layer (see {@link TimelineLayer#reservedTop}), or null. */
    @Nullable
    public Rectangle reservedArea(TimelineLayer layer) {
        Rectangle strip = rowStrips.get(layer);
        if (strip != null)
            return new Rectangle(strip);
        Rectangle r = reservedAreas.get(layer);
        return r == null ? null : new Rectangle(r.x, r.y, area.width, r.height);
    }

    public boolean isStacked() {
        return stacked;
    }

    /** The panel of a layer without a y axis (coverage, events, intervals) in stacked mode, or null. */
    @Nullable
    public Rectangle rowStrip(TimelineLayer layer) {
        return rowStrips.get(layer);
    }

    /** Every stacked panel's area, top to bottom. */
    public List<Rectangle> stripAreas() {
        return Collections.unmodifiableList(stripRects);
    }

    public int minimumHeight() {
        int band = automationLanes == 0 ? 0 : AutomationTimelineLayer.bandHeight(automationLanes);
        if (!stacked || stripLayers.isEmpty())
            return band + reservedTotal == 0 ? MINIMUM_HEIGHT : Math.max(MINIMUM_HEIGHT, DrawConstants.GRAPH_TOP_SPACE
                    + DrawConstants.GRAPH_BOTTOM_SPACE + DrawConstants.GRAPH_BOTTOM_AXIS_SPACE * (propagatedLayers.size() + 1)
                    + band + reservedTotal + MIN_SHARED_HEIGHT);

        return DrawConstants.GRAPH_TOP_SPACE + DrawConstants.GRAPH_BOTTOM_SPACE
                + DrawConstants.GRAPH_BOTTOM_AXIS_SPACE * (propagatedLayers.size() + 1)
                + MINIMUM_STACKED_LAYER_HEIGHT * stripLayers.size()
                + STACKED_SEPARATOR * (stripLayers.size() - 1) + band + reservedTotal;
    }

    public List<LayerLayout> getLayerLayouts() {
        return exposedLayerLayouts;
    }

    public List<TimelineLayer> getPropagatedLayers() {
        return exposedPropagatedLayers;
    }

    @Nullable
    public Rectangle getLayerArea(TimelineLayer layer) {
        for (LayerLayout layout : layerLayouts) {
            if (layout.layer == layer)
                return layout.area;
        }
        return null;
    }

    public Rectangle size() {
        return size;
    }

    public Rectangle area() {
        return area;
    }

    /** The animation lanes' band above {@link #area()}; zero height when nothing is animated. */
    public Rectangle automationArea() {
        return automationArea;
    }

    /** The shared plot and the animation band together: everything under the time axis's x range. */
    public Rectangle plotArea() {
        return automationArea.isEmpty() ? area : area.union(automationArea);
    }

    /** In the plot or in the animation band, for gestures (seeking) that mean the same in both. */
    public boolean inPlot(Point p) {
        return inGraph(p) || (!automationArea.isEmpty() && p.x >= automationArea.x && p.x <= graphRight()
                && p.y >= automationArea.y && p.y < automationArea.y + automationArea.height);
    }

    public int graphWidth() {
        return area.width;
    }

    public int graphHeight() {
        return area.height;
    }

    public int rightEdge() {
        return size.width - DrawConstants.GRAPH_RIGHT_SPACE;
    }

    public int graphRight() {
        return area.x + area.width;
    }

    public int graphBottom() {
        return area.y + area.height;
    }

    public boolean inGraph(Point p) {
        return p.x >= area.x && p.x <= graphRight() && p.y > area.y && p.y <= graphBottom();
    }

    public boolean inXAxisOrAboveGraph(Point p) {
        return p.x >= area.x && p.x <= graphRight() && (p.y <= area.y || p.y >= graphBottom());
    }

    public TimeAxis.Mapper xMapper(TimeAxis axis) {
        return axis.mapper(area.x, area.width);
    }

    public YAxis.Mapper yMapper(YAxis axis) {
        return axis.mapper(area.y, area.height);
    }

    public YAxis.Mapper yMapper(YAxis axis, Rectangle subArea) {
        return axis.mapper(subArea.y, subArea.height);
    }

    public int axisZoomY(Point p) {
        return graphBottom() - p.y;
    }

    @Nullable
    public LayerLayout getLayerLayout(Point p) {
        if (!stacked)
            return null;
        for (LayerLayout layout : layerLayouts) {
            Rectangle r = layout.area;
            if (p.x <= r.x + r.width && p.y >= r.y && p.y <= r.y + r.height)
                return layout;
        }
        return null;
    }

    // However the shares rounded, the panels end up filling the strip area exactly: never past it
    private static void fitTotal(int[] heights, int total) {
        int sum = 0;
        for (int h : heights)
            sum += h;
        while (sum > total) {
            int tallest = 0;
            for (int i = 1; i < heights.length; i++)
                if (heights[i] > heights[tallest])
                    tallest = i;
            if (heights[tallest] <= 1)
                break;
            heights[tallest]--;
            sum--;
        }
        if (sum < total)
            heights[heights.length - 1] += total - sum;
    }

    // Lift panels under the minimum, taking the height from the tallest ones so the total stays put
    private static void enforceMinimum(int[] heights, int total) {
        for (int i = 0; i < heights.length; i++)
            heights[i] = Math.max(heights[i], MIN_STRIP_HEIGHT);
        int excess = 0;
        for (int h : heights)
            excess += h;
        excess -= total;
        while (excess > 0) {
            int tallest = 0;
            for (int i = 1; i < heights.length; i++)
                if (heights[i] > heights[tallest])
                    tallest = i;
            if (heights[tallest] <= MIN_STRIP_HEIGHT)
                break;
            heights[tallest]--;
            excess--;
        }
    }

    /** The gap between stacked panels i and i+1 under p (a few pixels of slack either side), or -1. */
    public int separatorAt(Point p) {
        if (!stacked || p.x < area.x || p.x > graphRight())
            return -1;
        for (int i = 0; i + 1 < stripRects.size(); i++) {
            Rectangle r = stripRects.get(i);
            int gapTop = r.y + r.height;
            if (p.y >= gapTop - 3 && p.y <= gapTop + STACKED_SEPARATOR + 3)
                return i;
        }
        return -1;
    }

    /**
     * Drag the gap between stacked panels i and i+1 by dy pixels: one grows, the other shrinks by
     * as much, and neither goes below a usable height. Weights stay proportional to pixel heights.
     */
    public void resizeStrips(int i, int dy) {
        if (i < 0 || i + 1 >= stripLayers.size())
            return;
        TimelineLayer a = stripLayers.get(i);
        TimelineLayer b = stripLayers.get(i + 1);
        int ha = stripRects.get(i).height;
        int hb = stripRects.get(i + 1).height;
        dy = Math.clamp(dy, MIN_STRIP_HEIGHT - ha, hb - MIN_STRIP_HEIGHT);
        if (dy == 0)
            return;
        a.setStackWeight(a.getStackWeight() * (ha + dy) / ha);
        b.setStackWeight(b.getStackWeight() * (hb - dy) / hb);
    }

    /** Back to equal heights. */
    public void equalizeStrips() {
        for (TimelineLayer layer : stripLayers)
            layer.setStackWeight(1);
    }

    public YAxisHit yAxisHit(Point p) {
        if (stacked) {
            return yAxisHitStacked(p);
        }
        boolean inYRange = p.y > area.y && p.y <= graphBottom();
        boolean rightAxes = inYRange && p.x > graphRight();
        boolean leftAxis = inYRange && p.x < area.x;
        int rightAxisNumber = (p.x - graphRight()) / DrawConstants.RIGHT_AXIS_WIDTH;
        if (leftAxis)
            return new YAxisHit(true, -1);
        if (rightAxes)
            return new YAxisHit(true, rightAxisNumber);
        return new YAxisHit(false, -1);
    }

    private YAxisHit yAxisHitStacked(Point p) {
        for (LayerLayout layout : layerLayouts) {
            Rectangle r = layout.area;
            if (p.y >= r.y && p.y <= r.y + r.height) {
                boolean leftAxis = p.x < r.x;
                return new YAxisHit(leftAxis, layout.axisIndex);
            }
        }
        return new YAxisHit(false, -1);
    }

    public record YAxisHit(boolean onAxis, int axisIndex) {
        public boolean outsideAxes() {
            return !onAxis;
        }

        public boolean targets(int axisIndex) {
            return onAxis && this.axisIndex == axisIndex;
        }
    }

}
