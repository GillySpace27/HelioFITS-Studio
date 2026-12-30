package org.helioviewer.jhv.timelines.chart;

import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Transparency;
import java.awt.event.ComponentEvent;
import java.awt.event.ComponentListener;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.List;

import javax.annotation.Nullable;
import javax.swing.JComponent;
import javax.swing.event.MouseInputListener;

import org.helioviewer.jhv.automation.Track;
import org.helioviewer.jhv.event.EventCache;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.timelines.AutomationTimelineLayer;
import org.helioviewer.jhv.timelines.TimelineLayer;
import org.helioviewer.jhv.timelines.TimelineLayers;
import org.helioviewer.jhv.timelines.band.Band;
import org.helioviewer.jhv.timelines.draw.ClickableDrawable;
import org.helioviewer.jhv.timelines.draw.DrawConstants;
import org.helioviewer.jhv.timelines.draw.DrawController;
import org.helioviewer.jhv.timelines.draw.GraphGeometry;
import org.helioviewer.jhv.timelines.draw.TimeAxis;
import org.helioviewer.jhv.timelines.radio.RadioData;

@SuppressWarnings("serial")
final class ChartDrawGraphPane extends JComponent implements MouseInputListener, MouseWheelListener, ComponentListener, DrawController.Listener {

    private enum DragMode {
        MOVIELINE, CHART, TRIM, KEYFRAME, RESIZE, NODRAG
    }

    private Point mousePressedPosition;
    private Point dragTargetPosition;
    @Nullable private AutomationTimelineLayer.Drag keyDrag; // live only between press and release on a lane
    private int resizeGap = -1; // the stacked-panel gap a RESIZE drag holds
    private boolean trimDraggingEnd; // which trim handle an Option-drag is moving

    private BufferedImage screenImage;
    private final ExportMovie.TimelineFrameSource recordingSource =
            () -> screenImage == null ? null : new ExportMovie.TimelineFrame(screenImage, DrawController.getMovieLinePosition());

    private final TimelineLabelPainter labelPainter = new TimelineLabelPainter();
    private final List<TimelineLayer> layers = TimelineLayers.get();
    private Point mousePosition;

    private boolean redrawGraphArea;

    private DragMode dragMode = DragMode.NODRAG;

    ChartDrawGraphPane() {
        setPreferredSize(new Dimension(-1, 50));
        setOpaque(true);
        setDoubleBuffered(false);

        addMouseListener(this);
        addMouseMotionListener(this);
        addMouseWheelListener(this);
        addComponentListener(this);
        // The graph is painted once into an offscreen image and reused until something dirties it.
        // A theme switch changes every colour it was painted with and dirties nothing, so the old
        // theme's pixels survived into the new one until the next pan, zoom or frame change.
        UIGlobals.themed(this, c -> drawRequest());
        DrawController.setGraphSize(getWidth(), getHeight());

        // Same trim keys as the top scrubber: click the timeline to move the playhead to (say) an
        // instrument's first frame in the coverage track, then I/O to trim there.
        setFocusable(true);
        addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                requestFocusInWindow();
            }
        });
        getInputMap(WHEN_FOCUSED).put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_I, 0), "trimStart");
        getActionMap().put("trimStart", org.helioviewer.jhv.gui.Actions.TRIM_START);
        getInputMap(WHEN_FOCUSED).put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_O, 0), "trimEnd");
        getActionMap().put("trimEnd", org.helioviewer.jhv.gui.Actions.TRIM_END);

        // Show the crop cursor the instant Option is pressed while hovering, not just once the
        // mouse next moves. WHEN_IN_FOCUSED_WINDOW so it fires regardless of which component has
        // keyboard focus; purely visual, so it's safe to bind window-wide.
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ALT, 0, false), "altDown");
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ALT, 0, true), "altUp");
        getActionMap().put("altDown", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (getMousePosition() != null)
                    setCursor(org.helioviewer.jhv.gui.component.TrimCursor.get());
            }
        });
        getActionMap().put("altUp", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (getMousePosition() != null)
                    setCursor(Cursor.getDefaultCursor()); // next mouseMoved refines it further
            }
        });
    }

    @Override
    public void addNotify() {
        super.addNotify();
        DrawController.addDrawListener(this);
        drawRequest();
    }

    @Override
    public void removeNotify() {
        DrawController.removeDrawListener(this);
        super.removeNotify();
    }

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        if (visible) {
            ExportMovie.setTimelineFrameSource(recordingSource);
            DrawController.start();
        } else {
            ExportMovie.setTimelineFrameSource(null);
            DrawController.stop();
        }
    }

    @Override
    protected void paintComponent(Graphics g1) {
        super.paintComponent(g1);
        GraphGeometry geometry = DrawController.getGeometry();
        Graphics2D g = (Graphics2D) g1;

        if (redrawGraphArea) {
            redrawGraphArea = false;
            redrawGraph(g, geometry);
        }

        if (screenImage != null) {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.drawImage(screenImage, 0, 0, getWidth(), getHeight(), null);
            drawMovieLine(g);
            drawMovieEndpoints(g);
            labelPainter.drawMouseValues(g, geometry, DrawController.selectedAxis, mousePosition, layers);
        }
        if (layers.isEmpty())
            drawEmptyState(g1);
    }

    // Half the vertical space with no data and no explanation is worse than an empty half.
    private void drawEmptyState(Graphics g1) {
        String text = "No timelines loaded. Add one under Timeline Layers.";
        g1.setFont(UIGlobals.uiFont);
        g1.setColor(java.awt.Color.GRAY);
        java.awt.FontMetrics fm = g1.getFontMetrics();
        g1.drawString(text, (getWidth() - fm.stringWidth(text)) / 2, getHeight() / 2);
    }

    private void redrawGraph(Graphics2D target, GraphGeometry geometry) {
        Rectangle graphSize = geometry.size();
        AffineTransform targetTransform = target.getTransform();
        double sx = targetTransform.getScaleX(), sy = targetTransform.getScaleY();
        int width = (int) (sx * graphSize.getWidth() + .5);
        int height = (int) (sy * graphSize.getHeight() + .5);

        if (screenImage == null || width != screenImage.getWidth() || height != screenImage.getHeight()) {
            screenImage = target.getDeviceConfiguration().createCompatibleImage(width, height, Transparency.OPAQUE);
        }

        Graphics2D fullG = screenImage.createGraphics();
        drawBackground(fullG, screenImage.getWidth(), screenImage.getHeight());

        fullG.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        fullG.setTransform(AffineTransform.getScaleInstance(sx, sy));

        drawChart(fullG, geometry, DrawController.selectedAxis);
        fullG.dispose();
    }

    private void drawChart(Graphics2D g, GraphGeometry geometry, TimeAxis timeAxis) {
        Rectangle graphArea = geometry.area();
        g.setFont(DrawConstants.font);
        // Radio fills its plot area. Put the grid over it, then paint foreground data.
        for (TimelineLayer layer : layers) {
            if (layer instanceof RadioData && layer.isEnabled()) {
                Rectangle area = geometry.getLayerArea(layer);
                if (area != null) {
                    g.setClip(area);
                    layer.draw(g, area, timeAxis, mousePosition);
                }
            }
        }
        g.setClip(null);
        labelPainter.drawStaticLabels(g, geometry, timeAxis);

        boolean stackedMode = geometry.isStacked();
        boolean warningBandDrawn = false;

        for (TimelineLayer layer : layers) {
            if (!layer.isEnabled() || layer instanceof RadioData)
                continue;

            Rectangle area = graphArea;
            if (layer instanceof AutomationTimelineLayer) {
                area = geometry.automationArea(); // its own band: never under the HEK or coverage rows
                if (area.isEmpty())
                    continue;
            } else if (layer.getYAxis() != null) {
                area = geometry.getLayerArea(layer);
                if (area == null)
                    continue;
            } else if (stackedMode && geometry.rowStrip(layer) != null) {
                area = geometry.rowStrip(layer); // coverage, events, intervals: a panel like any other
            }

            g.setClip(area);
            if (layer instanceof Band band) {
                boolean drawWarnings = stackedMode || !warningBandDrawn;
                warningBandDrawn |= band.hasWarningLevels();
                band.draw(g, area, drawWarnings);
            } else {
                layer.draw(g, area, timeAxis, mousePosition);
            }
        }
    }

    private static void drawBackground(Graphics2D g, int width, int height) {
        g.setColor(UIGlobals.TL_SELECTED_INTERVAL_BACKGROUND_COLOR);
        g.fillRect(0, 0, width, height);
    }

    private static void drawMovieLine(Graphics2D g) {
        int movieLinePosition = DrawController.getMovieLinePosition();
        if (movieLinePosition < 0) {
            return;
        }
        g.setColor(UIGlobals.TL_MOVIE_FRAME_COLOR);
        g.drawLine(movieLinePosition, 0, movieLinePosition, DrawController.getGeometry().size().height);
    }

    // Mark the movie's trim (in/out) points as vertical guides with handle triangles, shading the
    // trimmed-away regions. Same playback range as the top scrubber, so trimming from either shows
    // here. Toggled by the "Trim" button.
    private static void drawMovieEndpoints(Graphics2D g) {
        if (!DrawController.isShowMovieEndpoints())
            return;
        long inTime = org.helioviewer.jhv.movie.Player.getPlaybackFirstTime();
        long outTime = org.helioviewer.jhv.movie.Player.getPlaybackLastTime();
        if (outTime <= inTime)
            return;
        Rectangle area = DrawController.getGeometry().plotArea(); // the animation band is trimmed too
        TimeAxis.Mapper m = DrawController.selectedAxis.mapper(area.x, area.width);
        int h = DrawController.getGeometry().size().height;
        int xIn = m.toPixel(inTime);
        int xOut = m.toPixel(outTime);

        // dim the trimmed-away regions (outside [in, out]) within the plot
        g.setColor(new java.awt.Color(0, 0, 0, 90));
        if (xIn > area.x)
            g.fillRect(area.x, area.y, Math.min(xIn, area.x + area.width) - area.x, area.height);
        if (xOut < area.x + area.width)
            g.fillRect(Math.max(xOut, area.x), area.y, area.x + area.width - Math.max(xOut, area.x), area.height);

        g.setColor(UIGlobals.TL_MOVIE_FRAME_COLOR);
        java.awt.Stroke saved = g.getStroke();
        g.setStroke(new java.awt.BasicStroke(1.5f));
        for (int x : new int[]{xIn, xOut}) {
            if (x >= area.x && x <= area.x + area.width) {
                g.drawLine(x, 0, x, h);
                g.fillPolygon(new int[]{x - 4, x + 4, x}, new int[]{area.y, area.y, area.y + 6}, 3); // handle
            }
        }
        g.setStroke(saved);
    }

    @Override
    public void mouseClicked(MouseEvent e) {
        Point p = e.getPoint();
        if (e.getClickCount() == 2) {
            // A lane gets first refusal on a double-click, because the two gestures collide: the
            // plot's own double-click resets the y-axis under the cursor, and an automation lane
            // has no y-axis to reset (hasYAxis is false), so nothing is lost by answering here
            // first. Off a lane, resetAxis is untouched.
            AutomationTimelineLayer.Hit hit = AutomationTimelineLayer.hitTest(p);
            if (hit != null) {
                if (hit.onKey())
                    AutomationTimelineLayer.deleteKey(hit);
                else
                    AutomationTimelineLayer.insertKeyAt(hit, p);
                return;
            }
            if (DrawController.getGeometry().separatorAt(p) >= 0) {
                DrawController.getGeometry().equalizeStrips(); // double-click a gap: equal heights
                DrawController.layoutChanged();
                return;
            }
            DrawController.resetAxis(p);
            return;
        }

        ClickableDrawable element = getDrawableUnderMouse();
        if (element != null) {
            element.clicked(e.getLocationOnScreen(), DrawController.getGeometry().xMapper(DrawController.selectedAxis).toValue(p.x));
        } else {
            DrawController.setMovieFrame(p);
        }
    }

    @Override
    public void mouseEntered(MouseEvent e) {}

    @Override
    public void mouseExited(MouseEvent e) {
        EventCache.highlight(null);
        mousePosition = null;
        if (!DrawController.getGeometry().isStacked() && DrawController.setYAxisHighlight(null)) {
            drawRequest();
            return;
        }
        repaint();
    }

    @Override
    public void mousePressed(MouseEvent e) {
        Point p = e.getPoint();
        mousePressedPosition = p;
        dragTargetPosition = p;
        // Animation lanes first, and only on a plain press: a press on a key has to be claimed
        // here or the MOVIELINE branch below scrubs the movie for the whole of the drag. Option
        // and Shift keep their meanings everywhere in the plot, lanes included, so trimming and
        // panning still work over one.
        if (!e.isAltDown() && !e.isShiftDown() && !e.isPopupTrigger() && javax.swing.SwingUtilities.isLeftMouseButton(e)) {
            AutomationTimelineLayer.Hit hit = AutomationTimelineLayer.hitTest(p);
            if (hit != null) {
                keyDrag = AutomationTimelineLayer.beginDrag(hit, p);
                if (keyDrag != null) {
                    dragMode = DragMode.KEYFRAME;
                    return;
                }
            }
        }
        if (e.isPopupTrigger() && showInterpMenu(e))
            return;
        resizeGap = e.isAltDown() || e.isShiftDown() ? -1 : DrawController.getGeometry().separatorAt(p);
        if (resizeGap >= 0) { // the gap between stacked panels: drag to resize them
            dragMode = DragMode.RESIZE;
        } else if (e.isAltDown()) { // Option-drag trims the movie, like the top scrubber's ends
            dragMode = DragMode.TRIM;
            trimDraggingEnd = nearerToTrimEnd(p.x);
            setTrimAt(p.x);
        } else if (e.isShiftDown() && !overMovieLine(p)) {
            // Shift-drag pans the time axis, as Shift-wheel does. A plain drag used to pan, and
            // with the axis locked to the layers every pan re-queried every dataset. The one
            // thing a drag on a timeline is expected to do is move the playhead, so that is what
            // it does; panning is the gesture that has to be asked for.
            setCursor(UIGlobals.closedHandCursor);
            dragMode = DragMode.CHART;
        } else {
            dragMode = DragMode.MOVIELINE;
        }
    }

    /**
     * Right-click on a key: how the segment leaving it reaches the next one.
     *
     * <p>Returns whether it opened, so the caller can leave the press alone when it did. Built on
     * the spot rather than kept around, because the item that should be ticked is a property of
     * whichever key was hit.
     */
    private boolean showInterpMenu(MouseEvent e) {
        AutomationTimelineLayer.Hit hit = AutomationTimelineLayer.hitTest(e.getPoint());
        if (hit == null || !hit.onKey())
            return false;
        Track.Interp current = hit.lane().interpAt(hit.keyIndex());
        javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
        for (Track.Interp interp : Track.Interp.values()) {
            javax.swing.JRadioButtonMenuItem item =
                    new javax.swing.JRadioButtonMenuItem(INTERP_LABELS.get(interp), interp == current);
            item.addActionListener(a -> AutomationTimelineLayer.setInterp(hit, interp));
            menu.add(item);
        }
        menu.show(this, e.getX(), e.getY());
        return true;
    }

    // Named for what the segment does, not for the algorithm: "Smooth" is a smoothstep and "Hold"
    // a step, and neither word is what a curve editor calls them out loud.
    private static final java.util.Map<Track.Interp, String> INTERP_LABELS = java.util.Map.of(
            Track.Interp.HOLD, "Hold until the next key",
            Track.Interp.LINEAR, "Straight to the next key",
            Track.Interp.SMOOTH, "Ease into the next key");

    // True if x is nearer the current out-point than the in-point.
    private static boolean nearerToTrimEnd(int x) {
        Rectangle area = DrawController.getGeometry().area();
        TimeAxis.Mapper m = DrawController.selectedAxis.mapper(area.x, area.width);
        int xIn = m.toPixel(org.helioviewer.jhv.movie.Player.getPlaybackFirstTime());
        int xOut = m.toPixel(org.helioviewer.jhv.movie.Player.getPlaybackLastTime());
        return Math.abs(x - xOut) <= Math.abs(x - xIn);
    }

    // Set the trim in/out (whichever this drag owns) to the frame nearest the cursor time.
    private void setTrimAt(int x) {
        Rectangle area = DrawController.getGeometry().area();
        TimeAxis.Mapper m = DrawController.selectedAxis.mapper(area.x, area.width);
        long t = m.toValue(Math.clamp(x, area.x, area.x + area.width));
        int frame = org.helioviewer.jhv.movie.Player.frameForTime(t);
        org.helioviewer.jhv.app.state.ViewState.PlaybackData d = org.helioviewer.jhv.app.state.ViewState.playbackData();
        if (trimDraggingEnd)
            org.helioviewer.jhv.app.Commands.setPlaybackRange(d.firstFrame(), Math.max(frame, d.firstFrame()));
        else
            org.helioviewer.jhv.app.Commands.setPlaybackRange(Math.min(frame, d.lastFrame()), d.lastFrame());
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        Point p = e.getPoint();

        switch (dragMode) {
            case CHART -> {
                setCursor(UIGlobals.openHandCursor);
                if (mousePressedPosition != null)
                    moveChart(p);
            }
            case MOVIELINE -> DrawController.setMovieFrame(p);
            case TRIM -> setTrimAt(p.x);
            case KEYFRAME -> {
                if (keyDrag != null)
                    keyDrag.end();
            }
            case RESIZE, NODRAG -> {}
        }
        if (e.isPopupTrigger())
            showInterpMenu(e); // macOS delivers the popup trigger on press, X11 on release
        keyDrag = null;
        dragMode = DragMode.NODRAG;
        mousePressedPosition = null;
        dragTargetPosition = null;
    }

    @Override
    public void mouseDragged(MouseEvent e) {
        Point p = e.getPoint();
        if (mousePressedPosition != null) {
            switch (dragMode) {
                case CHART -> {
                    setCursor(UIGlobals.closedHandCursor);
                    moveChart(p);
                }
                case MOVIELINE -> DrawController.setMovieFrame(p);
                case TRIM -> setTrimAt(p.x);
                case KEYFRAME -> {
                    if (keyDrag != null)
                        keyDrag.update(p, !e.isShiftDown()); // Shift drops the snap to frame times
                }
                case RESIZE -> {
                    DrawController.getGeometry().resizeStrips(resizeGap, p.y - mousePressedPosition.y);
                    DrawController.layoutChanged();
                }
                case NODRAG -> {}
            }
        }
        mousePressedPosition = p;
    }

    private void moveChart(Point p) {
        DrawController.moveX(mousePressedPosition.x - p.x);
        DrawController.moveY(dragTargetPosition, p.y - mousePressedPosition.y);
    }

    private static boolean overMovieLine(Point p) {
        int movieLinePosition = DrawController.getMovieLinePosition();
        return movieLinePosition >= 0 && movieLinePosition - 3 <= p.x && p.x <= movieLinePosition + 3;
    }

    @Override
    public void mouseMoved(MouseEvent e) {
        mousePosition = e.getPoint();
        boolean eventHighlightChanged = highlightChanged(mousePosition);

        GraphGeometry geometry = DrawController.getGeometry();
        if (e.isAltDown()) {
            // Option held anywhere over the timeline: crop cursor, matching the top scrubber. The
            // same trim gesture (Option-drag) works here.
            setCursor(org.helioviewer.jhv.gui.component.TrimCursor.get());
        } else if (geometry.separatorAt(mousePosition) >= 0) {
            setCursor(Cursor.getPredefinedCursor(Cursor.N_RESIZE_CURSOR)); // drag to resize the panels either side
        } else if (overMovieLine(mousePosition)) {
            setCursor(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR));
        } else if (AutomationTimelineLayer.hitTest(mousePosition) != null) {
            // The only thing that says a curve is grabbable before you try to grab it.
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        } else if (getDrawableUnderMouse() != null) {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        } else if (geometry.area().contains(mousePosition)) {
            setCursor(e.isShiftDown() ? UIGlobals.openHandCursor : Cursor.getDefaultCursor()); // the hand means pan, which is Shift
        } else {
            setCursor(Cursor.getDefaultCursor());
        }

        boolean axisHighlightChanged = !geometry.isStacked()
                && DrawController.setYAxisHighlight(geometry.yAxisHit(mousePosition));
        if (axisHighlightChanged || eventHighlightChanged)
            drawRequest();
        else
            repaint();
    }

    @Override
    public void mouseWheelMoved(MouseWheelEvent e) {
        if (e.getScrollType() == MouseWheelEvent.WHEEL_UNIT_SCROLL) {
            int scrollDistance = e.getWheelRotation() * e.getScrollAmount();
            DrawController.zoomXY(e.getPoint(), scrollDistance, e.isShiftDown(), e.isAltDown(), e.isControlDown());
        }
    }

    @Nullable
    private ClickableDrawable getDrawableUnderMouse() {
        for (TimelineLayer layer : layers) {
            if (!layer.isEnabled())
                continue;
            ClickableDrawable drawable = layer.getDrawableUnderMouse();
            if (drawable != null)
                return drawable;
        }
        return null;
    }

    private boolean highlightChanged(Point p) {
        boolean changed = false;
        for (TimelineLayer layer : layers)
            changed = layer.highlightChanged(p) || changed;
        return changed;
    }

    @Override
    public void componentHidden(ComponentEvent e) {}

    @Override
    public void componentMoved(ComponentEvent e) {}

    @Override
    public void componentResized(ComponentEvent e) {
        DrawController.setGraphSize(getWidth(), getHeight());
        if (mousePosition != null && !DrawController.getGeometry().isStacked())
            DrawController.setYAxisHighlight(DrawController.getGeometry().yAxisHit(mousePosition));
    }

    @Override
    public void componentShown(ComponentEvent e) {}

    @Override
    public void drawRequest() {
        redrawGraphArea = true;
        repaint();
    }

    @Override
    public void drawMovieLineRequest() {
        repaint();
    }

    @Override
    public void layoutChanged() {
        Dimension preferredSize = getPreferredSize();
        int minimumHeight = DrawController.getGeometry().minimumHeight();
        if (preferredSize.height != minimumHeight) {
            setPreferredSize(new Dimension(preferredSize.width, minimumHeight));
            revalidate();
        }
    }

}
