package org.helioviewer.jhv.gui.component;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JComponent;
import javax.swing.JSlider;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import javax.swing.plaf.basic.BasicGraphicsUtils;
import javax.swing.plaf.basic.BasicSliderUI;

import org.helioviewer.jhv.app.Commands;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.gui.Actions;
import org.helioviewer.jhv.gui.Interfaces;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.UITimer;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.View;

// Extension of JSlider displaying the caching status on the track.
// This element provides its own look and feel. Therefore, it is independent
// of the global look and feel.
@SuppressWarnings("serial")
public final class TimeSlider extends JSlider implements Interfaces.LazyComponent, MouseListener, MouseMotionListener, MouseWheelListener, KeyListener, Player.Listener, Player.StatusListener, ViewState.PlaybackRangeListener, ViewState.PlaybackConfigListener {

    private enum DragMode {
        Frame, Range, RangeStart, RangeEnd
    }

    private static final int RANGE_MARKER_SIZE = 6;
    private static final int MENU_SHORTCUT_MASK = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx(); // Cmd on macOS, Ctrl elsewhere
    // Human names for the range-gesture modifiers, so the tooltip documents the otherwise-hidden
    // trim/move gestures in the user's own platform vocabulary.
    private static final String ALT_KEY = Platform.isMacOS() ? "⌥ Option" : "Alt";
    private static final String MENU_KEY = Platform.isMacOS() ? "⌘ Cmd" : "Ctrl";

    private final TimeSliderUI sliderUI;
    private final FrameNumberPanel frameNumberPanel;
    private boolean dirty;
    private boolean wasPlaying;
    private boolean allowSetFrame = true;
    private int dragAnchorValue;
    private int dragRangeMin;
    private int dragRangeMax;
    private DragMode dragMode = DragMode.Frame;
    private boolean dragging; // true between press and release, so the move gesture can close the hand
    private boolean hovering;  // mouse is over the track, so key press/release should refresh the cursor
    private int lastX;         // last hover x, so a modifier keypress can recompute the cursor in place

    public TimeSlider(int min, int max, int value) {
        super(HORIZONTAL, min, max, value);
        setSnapToTicks(true);

        sliderUI = new TimeSliderUI(this);
        setUI(sliderUI);
        // remove all mouse listeners installed by BasicSliderUI.TrackListener
        for (MouseListener l : getMouseListeners())
            removeMouseListener(l);
        for (MouseMotionListener l : getMouseMotionListeners())
            removeMouseMotionListener(l);
        for (MouseWheelListener l : getMouseWheelListeners())
            removeMouseWheelListener(l);

        addMouseListener(this);
        addMouseMotionListener(this);
        addMouseWheelListener(this);
        addKeyListener(this);
        Player.addFrameListener(this);
        Player.addStatusListener(this);
        UITimer.register(this);
        ViewState.addPlaybackRangeListener(this);

        // Register with the tooltip manager; getToolTipText(MouseEvent) fills in the actual text.
        // The trim/move gestures are otherwise invisible, so this is their in-place documentation.
        setToolTipText("");

        getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0, false), "nextFrame");
        getActionMap().put("nextFrame", Actions.NEXT_FRAME);
        getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0, false), "previousFrame");
        getActionMap().put("previousFrame", Actions.PREVIOUS_FRAME);
        getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, false), "playPause");
        getActionMap().put("playPause", Actions.PLAY_PAUSE);
        getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_I, 0, false), "trimStart");
        getActionMap().put("trimStart", Actions.TRIM_START);
        getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_O, 0, false), "trimEnd");
        getActionMap().put("trimEnd", Actions.TRIM_END);

        frameNumberPanel = new FrameNumberPanel(getValue(), getMaximum());
        // A plain foreground, so updateComponentTreeUI leaves it in the old theme's colour.
        UIGlobals.themed(frameNumberPanel, c -> c.setForeground(UIGlobals.foreColor));
        // Registered after the panel exists: the video time it shows is derived from the playback
        // speed, and nothing else recomputes it at a standing frame. lazyRepaint only recomputes
        // when something has called repaint, and changing the speed while paused calls none.
        ViewState.addPlaybackConfigListener(this);
    }

    JComponent getFrameNumberPanel() {
        return frameNumberPanel;
    }

    void setAllowFrame(boolean _allowSetFrame) {
        allowSetFrame = _allowSetFrame;
    }

    @Override
    public void setMaximum(int maximum) {
        super.setMaximum(maximum);
        if (frameNumberPanel != null)
            frameNumberPanel.setFrame(getValue(), maximum);
        repaint();
    }

    private void setRange(int min, int max) {
        Commands.setPlaybackRange(
                Math.clamp(Math.min(min, max), getMinimum(), getMaximum()),
                Math.clamp(Math.max(min, max), getMinimum(), getMaximum()));
    }

    /**
     * Keep the custom SliderUI across a theme switch, but not at the cost of the colours.
     *
     * <p>Deliberately not calling super: that would install the look-and-feel's own SliderUI and
     * throw {@link TimeSliderUI} away. Swallowing the call whole, however, also swallowed the half
     * of it that re-reads the look-and-feel's colours, and {@code updateComponentTreeUI} has no
     * other way in. The track palette was covered by {@link #refreshColors}, but the strip the
     * thumb slides along is this component's own background, and it stayed in the previous theme
     * until the next restart. installColorsAndFont replaces only what is null or came from the
     * look-and-feel, so anything set deliberately survives.
     */
    @Override
    public void updateUI() {
        javax.swing.LookAndFeel.installColorsAndFont(this, "Slider.background", "Slider.foreground", "Slider.font");
    }

    /** Re-read the track palette after a theme switch; updateUI above is deliberately a no-op. */
    public static void refreshColors() {
        TimeSliderUI.refreshColors();
    }

    @Override
    public void repaint() {
        dirty = true;
    }

    @Override
    public void repaint(int x, int y, int width, int height) {
        dirty = true;
    }

    @Override
    public void lazyRepaint() {
        if (dirty) {
            super.repaint();
            frameNumberPanel.setFrame(getValue(), getMaximum());
            dirty = false;
        }
    }

    @Override
    public void setValue(int n) {
        super.setValue(n);
        if (allowSetFrame)
            Commands.seekFrame(n);
    }

    @Override
    public void frameChanged(int frame, boolean last) {
        setAllowFrame(false);
        setValue(frame);
        setAllowFrame(true);
    }

    @Override
    public void mouseWheelMoved(MouseWheelEvent e) {
        if (e.getWheelRotation() < 0)
            Commands.nextFrame();
        else if (e.getWheelRotation() > 0)
            Commands.previousFrame();
    }

    @Override
    public void mouseDragged(MouseEvent e) {
        setCursor(cursorFor(dragMode));
        int value = sliderUI.valueForXPosition(e.getX());
        switch (dragMode) {
            case Frame -> setValue(Math.clamp(value, getPlaybackFirstFrame(), getPlaybackLastFrame()));
            case Range -> dragRange(value);
            case RangeStart -> setRange(value, getPlaybackLastFrame());
            case RangeEnd -> setRange(getPlaybackFirstFrame(), value);
        }
    }

    @Override
    public void mouseMoved(MouseEvent e) {
        lastX = e.getX();
        setCursor(cursorFor(e));
    }

    @Override
    public void keyPressed(KeyEvent e) {
        refreshHoverCursor(e.getModifiersEx());
    }

    @Override
    public void keyReleased(KeyEvent e) {
        refreshHoverCursor(e.getModifiersEx());
    }

    @Override
    public void keyTyped(KeyEvent e) {}

    // Recompute the cursor from the live modifier state while hovering, so pressing or releasing
    // Option / Cmd updates it in place — no mouse move required.
    private void refreshHoverCursor(int modifiersEx) {
        if (hovering && !dragging)
            setCursor(cursorFor(dragModeFor(modifiersEx, lastX)));
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        // Spell out the hidden range gestures right where they live; note which end is nearer so an
        // Option-drag is unambiguous. Without this, trimming is a covert modifier no one discovers.
        String end = nearestBoundary(e.getX()) == DragMode.RangeStart ? "start" : "end";
        return "<html><b>Timeline</b>: drag to scrub.<br>"
                + "<b>" + ALT_KEY + "</b>-drag an end to <b>trim</b> the movie (nearest here: " + end + ").<br>"
                + "<b>" + MENU_KEY + "</b>-drag to slide the whole range.</html>";
    }

    @Override
    public void mouseClicked(MouseEvent e) {}

    @Override
    public void mouseEntered(MouseEvent e) {
        hovering = true;
        lastX = e.getX();
        requestFocusInWindow(); // so key press/release events arrive while hovering
    }

    @Override
    public void mouseExited(MouseEvent e) {
        hovering = false;
        setCursor(Cursor.getDefaultCursor());
    }

    @Override
    public void mousePressed(MouseEvent e) {
        wasPlaying = Player.isPlaying();
        if (wasPlaying)
            Commands.pause();
        dragging = true;
        dragMode = dragModeFor(e);
        dragAnchorValue = sliderUI.valueForXPosition(e.getX());
        dragRangeMin = getPlaybackFirstFrame();
        dragRangeMax = getPlaybackLastFrame();
        mouseDragged(e);
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        dragging = false;
        dragMode = DragMode.Frame;
        setCursor(cursorFor(e));
        if (wasPlaying)
            Commands.play();
    }

    private void dragRange(int value) {
        int delta = value - dragAnchorValue;
        int width = dragRangeMax - dragRangeMin;
        int min = getMinimum();
        int max = getMaximum();
        int newMin = dragRangeMin + delta;
        int newMax = dragRangeMax + delta;

        if (newMin < min) {
            newMin = min;
            newMax = min + width;
        } else if (newMax > max) {
            newMax = max;
            newMin = max - width;
        }

        setRange(newMin, newMax);
    }

    private DragMode dragModeFor(MouseEvent e) {
        return dragModeFor(e.getModifiersEx(), e.getX());
    }

    // Shared by mouse and key events so a modifier press/release refreshes the cursor without moving.
    private DragMode dragModeFor(int modifiersEx, int x) {
        if ((modifiersEx & MENU_SHORTCUT_MASK) != 0)
            return DragMode.Range;
        if ((modifiersEx & InputEvent.ALT_DOWN_MASK) != 0)
            return nearestBoundary(x);
        return DragMode.Frame;
    }

    private Cursor cursorFor(MouseEvent e) {
        return cursorFor(dragModeFor(e));
    }

    private Cursor cursorFor(DragMode dragMode) {
        return switch (dragMode) {
            // Open hand on Cmd-hover ("you can grab and slide the range"); closes to a fist while
            // actually dragging — the same grab affordance as panning the main view.
            case Range -> dragging ? UIGlobals.closedHandCursor : UIGlobals.openHandCursor;
            // A crop cursor reads as "trim" the instant Option is held — a stronger discovery cue
            // than a bare resize arrow for a gesture users don't know exists.
            case RangeStart, RangeEnd -> TrimCursor.get();
            // I-beam for plain scrubbing: it reads as "set the position here".
            case Frame -> Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR);
        };
    }

    private DragMode nearestBoundary(int x) {
        int rangeStartX = sliderUI.xPosition(getPlaybackFirstFrame());
        int rangeEndX = sliderUI.xPosition(getPlaybackLastFrame());
        return Math.abs(x - rangeStartX) <= Math.abs(x - rangeEndX) ? DragMode.RangeStart : DragMode.RangeEnd;
    }

    private static int getPlaybackFirstFrame() {
        return ViewState.playbackData().firstFrame();
    }

    private static int getPlaybackLastFrame() {
        return ViewState.playbackData().lastFrame();
    }

    @Override
    public void playbackRangeChanged() {
        repaint();
    }

    @Override
    public void playbackConfigChanged() {
        frameNumberPanel.setFrame(getValue(), getMaximum()); // the estimated video length moved under a fixed frame
    }

    @Override
    public void movieStatusChanged() {
        int maximum = Player.isAvailable() ? Player.getMaximumFrameNumber() : 0;
        if (getMaximum() != maximum)
            setMaximum(maximum);
    }

    private static final class FrameNumberPanel extends JComponent {

        private final Map<?, ?> desktopHints;
        private int frame = -1;
        private int maximum = -1;
        private String text = "";
        private String timeText = ""; // elapsed / total video time, under the frame count

        FrameNumberPanel(int _value, int _maximum) {
            Object hints = Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
            desktopHints = hints instanceof Map<?, ?> map ? map : null;
            setFont(UIGlobals.uiFontMonoSmall);
            setFrame(_value, _maximum);
        }

        void setFrame(int _value, int _maximum) {
            boolean maximumChanged = maximum != _maximum;
            frame = _value;
            maximum = _maximum;
            String newText = (frame + 1) + "/" + (maximum + 1);
            String newTimeText = computeTimeText(); // also tracks playback-speed changes at a fixed frame
            if (newText.equals(text) && newTimeText.equals(timeText) && !maximumChanged)
                return;

            text = newText;
            timeText = newTimeText;
            repaint();
            if (maximumChanged)
                revalidate();
        }

        // Video position as elapsed / total real-time, consistent with the frame count above it.
        // Units bind to their number ("5.08s"), duration-style, so the " / " stays the only gap.
        private String computeTimeText() {
            if (maximum < 1)
                return "";
            double total = ViewState.estimateVideoSeconds(maximum + 1, Player.getEndTime() - Player.getStartTime());
            double elapsed = total * (frame + 1) / (maximum + 1);
            return TimeUtils.formatDurationSig(Math.round(elapsed * 1000)).replace(" ", "")
                    + " / " + TimeUtils.formatDurationSig(Math.round(total * 1000)).replace(" ", "");
        }

        @Override
        public Dimension getPreferredSize() {
            Insets insets = getInsets();
            FontMetrics fm = getFontMetrics(getFont());
            String maximumText = (maximum + 1) + "/" + (maximum + 1);
            int width = Math.max(fm.stringWidth(maximumText), fm.stringWidth(timeText));
            return new Dimension(
                    insets.left + width + insets.right,
                    insets.top + 2 * fm.getHeight() + insets.bottom); // frame count + video time
        }

        @Override
        protected void paintComponent(Graphics g1) {
            if (text.isEmpty())
                return;

            Graphics2D g = (Graphics2D) g1.create();
            try {
                if (desktopHints != null)
                    g.addRenderingHints(desktopHints);

                g.setColor(getForeground());
                g.setFont(getFont());

                FontMetrics fm = g.getFontMetrics();
                Insets insets = getInsets();
                int lineHeight = fm.getHeight();
                int blockHeight = timeText.isEmpty() ? lineHeight : 2 * lineHeight;
                int top = insets.top + (getHeight() - insets.top - insets.bottom - blockHeight) / 2;

                int xFrame = getWidth() - insets.right - fm.stringWidth(text);
                BasicGraphicsUtils.drawString(this, g, text, xFrame, top + fm.getAscent());
                if (!timeText.isEmpty()) {
                    int xTime = getWidth() - insets.right - fm.stringWidth(timeText);
                    BasicGraphicsUtils.drawString(this, g, timeText, xTime, top + lineHeight + fm.getAscent());
                }
            } finally {
                g.dispose();
            }
        }

    }

    // Extension of BasicSliderUI overriding some drawing functions.
    // All functions for size calculations stay the same.
    private static class TimeSliderUI extends BasicSliderUI {

        private record Palette(Color complete, Color highlight, Color onDisk, Color partial, Color empty, Color range) {}

        // AtomicReference: this UI paints itself, so updateComponentTreeUI never reaches these and a
        // theme switch would leave the track in the previous theme's colours. See refreshColors.
        private static final java.util.concurrent.atomic.AtomicReference<Palette> PALETTE = new java.util.concurrent.atomic.AtomicReference<>();

        static {
            refreshColors();
        }

        private static Color blend(Color a, Color b, float weightA) {
            float weightB = 1f - weightA;
            return new Color(
                    Math.clamp(Math.round(a.getRed() * weightA + b.getRed() * weightB), 0, 255),
                    Math.clamp(Math.round(a.getGreen() * weightA + b.getGreen() * weightB), 0, 255),
                    Math.clamp(Math.round(a.getBlue() * weightA + b.getBlue() * weightB), 0, 255));
        }

        static void refreshColors() {
            Color complete = UIManager.getColor("Table.selectionBackground");
            Color empty = UIManager.getColor("ProgressBar.background");
            Color partial = blend(complete, empty, 0.25f);
            Color onDisk = blend(complete, empty, 0.45f);
            Color highlight = new Color(
                    Math.min(255, complete.getRed() + 75),
                    Math.min(255, complete.getGreen() + 75),
                    Math.min(255, complete.getBlue() + 75));
            Color range = new Color(complete.getRed(), complete.getGreen(), complete.getBlue(), 72);
            PALETTE.set(new Palette(complete, highlight, onDisk, partial, empty, range));
        }

        private static final BasicStroke thinStroke = new BasicStroke(1);

        TimeSliderUI(JSlider component) {
            super(component);
        }

        @Override
        public void paintThumb(Graphics g1) {
            Graphics2D g = (Graphics2D) g1;
            g.setStroke(thinStroke);
            g.setColor(UIGlobals.foreColor);
            g.drawRect(thumbRect.x, thumbRect.y, thumbRect.width - 1, thumbRect.height - 1);

            int x = thumbRect.x + (thumbRect.width - 1) / 2;
            g.drawLine(x, thumbRect.y, x, thumbRect.y + thumbRect.height - 1);
        }

        @Override
        public void paint(Graphics g, JComponent c) {
            super.paint(g, c);
            paintRangeMarkers((Graphics2D) g);
        }

        private record LayerSnapshot(View view, double pixFactor, float factor,
                                     @javax.annotation.Nullable org.helioviewer.jhv.view.ClipSet.Range clipRange) {}

        // Draws aggregate scene buffering along the track across all enabled image layers:
        // empty/partial download -> muted on-disk bar -> partial RAM stripe -> full vivid RAM bar.
        @Override
        public void paintTrack(Graphics g1) {
            Graphics2D g = (Graphics2D) g1;
            Palette pal = PALETTE.get();

            int yMid = slider.getSize().height / 2;
            ImageLayer active = Layers.getActiveImageLayer();
            if (active == null || trackRect.width <= 0) {
                g.setColor(pal.empty());
                g.fillRect(trackRect.x, yMid - 2, Math.max(0, trackRect.width), 4);
                return;
            }

            View masterView = active.getView();
            int len = masterView.getMaximumFrameNumber() + 1;
            java.util.List<ImageLayer> allLayers = Layers.getImageLayers();
            java.util.ArrayList<LayerSnapshot> enabled = new java.util.ArrayList<>(allLayers.size());
            for (ImageLayer l : allLayers) {
                if (l.isEnabled() && l.hasPixels() && l.getView().getMaximumFrameNumber() >= 0) {
                    enabled.add(new LayerSnapshot(l.getView(), l.effectivePixFactor(), l.effectiveDecodeFactor(), l.currentClipRange()));
                }
            }
            if (enabled.isEmpty() || len <= 0) {
                g.setColor(pal.empty());
                g.fillRect(trackRect.x, yMid - 2, trackRect.width, 4);
            } else {
                int widthPx = trackRect.width;
                // Sample by frame when fewer frames than pixels, or by pixel column for very long movies.
                int steps = Math.min(len, widthPx);
                org.helioviewer.jhv.layers.FrameBufferer.BufferState runState = null;
                int runStart = 0;
                int runEnd = 0;
                for (int s = 0; s < steps; s++) {
                    int frame = steps == len ? s : (int) ((long) s * (len - 1) / Math.max(1, steps - 1));
                    int begin = (int) ((long) s * widthPx / steps);
                    int end = (int) ((long) (s + 1) * widthPx / steps);
                    if (end <= begin)
                        end = begin + 1;

                    org.helioviewer.jhv.layers.FrameBufferer.BufferState st = evaluateAggregate(masterView, frame, enabled);
                    if (st == runState && begin <= runEnd) {
                        runEnd = end;
                    } else {
                        if (runState != null)
                            paintTrackRun(g, trackRect.x + runStart, runEnd - runStart, yMid, runState, pal);
                        runState = st;
                        runStart = begin;
                        runEnd = end;
                    }
                }
                if (runState != null)
                    paintTrackRun(g, trackRect.x + runStart, runEnd - runStart, yMid, runState, pal);
            }

            int rangeStartX = xPosition(getPlaybackFirstFrame());
            int rangeEndX = xPosition(getPlaybackLastFrame());
            int left = Math.min(rangeStartX, rangeEndX);
            int right = Math.max(rangeStartX, rangeEndX);
            int width = Math.max(1, right - left + 1);
            g.setColor(pal.range());
            g.fillRect(left, trackRect.y, width, trackRect.height);
        }

        private static org.helioviewer.jhv.layers.FrameBufferer.BufferState evaluateAggregate(View masterView, int masterFrame, java.util.List<LayerSnapshot> enabled) {
            org.helioviewer.jhv.time.JHVTime time = masterView.getFrameTime(masterFrame);
            int total = enabled.size();
            int onDisk = 0;
            int inRam = 0;
            for (int i = 0; i < total; i++) {
                LayerSnapshot ls = enabled.get(i);
                int idx = ls.view == masterView ? masterFrame : ls.view.nearestFrame(time);
                AtomicBoolean done = ls.view.getFrameCompletion(idx);
                if (done != null && done.get())
                    onDisk++;
                if (ls.view.isFrameBuffered(idx, ls.pixFactor, ls.factor, ls.clipRange))
                    inRam++;
            }
            return org.helioviewer.jhv.layers.FrameBufferer.aggregateState(total, onDisk, inRam);
        }

        private static void paintTrackRun(Graphics2D g, int x, int w, int yMid, org.helioviewer.jhv.layers.FrameBufferer.BufferState state, Palette pal) {
            if (w <= 0)
                return;
            switch (state) {
                case EMPTY -> {
                    g.setColor(pal.empty());
                    g.fillRect(x, yMid - 1, w, 3);
                }
                case PARTIAL_DISK -> {
                    g.setColor(pal.partial());
                    g.fillRect(x, yMid - 2, w, 4);
                }
                case ON_DISK -> {
                    g.setColor(pal.onDisk());
                    g.fillRect(x, yMid - 2, w, 4);
                }
                case PARTIAL_RAM -> {
                    g.setColor(pal.onDisk());
                    g.fillRect(x, yMid - 2, w, 4);
                    g.setColor(pal.complete());
                    g.fillRect(x, yMid, w, 2);
                }
                case FULL_SCENE_RAM -> {
                    g.setColor(pal.complete());
                    g.fillRect(x, yMid - 3, w, 6);
                    g.setColor(pal.highlight());
                    g.fillRect(x, yMid - 3, w, 1);
                }
            }
        }

        private void paintRangeMarkers(Graphics2D g) {
            int rangeStartX = xPosition(getPlaybackFirstFrame());
            int rangeEndX = xPosition(getPlaybackLastFrame());
            int left = Math.min(rangeStartX, rangeEndX);
            int right = Math.max(rangeStartX, rangeEndX);
            int markerY = trackRect.y + trackRect.height - 1;

            g.setColor(UIGlobals.foreColor);
            g.fillPolygon(upTriangle(left, markerY));
            g.fillPolygon(upTriangle(right, markerY));
        }

        private static Polygon upTriangle(int x, int y) {
            int half = RANGE_MARKER_SIZE / 2;
            return new Polygon(
                    new int[]{x - half, x + half, x},
                    new int[]{y, y, y - RANGE_MARKER_SIZE},
                    3);
        }

        int xPosition(int value) {
            return xPositionForValue(value);
        }

    }

}
