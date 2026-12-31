package org.helioviewer.jhv.gui.status;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import javax.annotation.Nullable;
import javax.swing.JPanel;

import org.helioviewer.jhv.activity.HealthRecorder;
import org.helioviewer.jhv.activity.HealthRules;
import org.helioviewer.jhv.activity.HealthRules.Finding;
import org.helioviewer.jhv.activity.HealthRules.Level;
import org.helioviewer.jhv.activity.HealthRules.Row;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.gui.InterfaceMode;
import org.helioviewer.jhv.gui.Interfaces;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.UITimer;
import org.helioviewer.jhv.gui.component.StatusPanel;

/**
 * The footer's view of Studio's health (docs/health-timelines.md). In the Advanced interface, five small
 * graphs of the last five minutes and, when there is something to say, a few words. In Simplified, the
 * letters alone, coloured by how each is doing (Gilly, 2026-12-31). Settings > General can choose the
 * letters, the older blinking lights ({@link ActivityLightsPanel}) or nothing for either interface.
 *
 * <p>A click opens {@link HealthPanel}. Repainted once a second, when there is a new reading.
 */
@SuppressWarnings("serial")
public final class HealthFooter extends StatusPanel.StatusPlugin implements Interfaces.LazyComponent {

    public static final String STYLE_KEY = "activity.footer";

    public enum Style {
        GRAPHS("Small graphs, and a few words when something needs you"), LETTERS("Letters only, coloured by how each is doing"),
        LIGHTS("The blinking lights (CMD, CPU, DISK, NET, MEM)"), NOTHING("Nothing");

        private final String label;

        Style(String _label) {
            label = _label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static final List<Row> ROWS = List.of(Row.CPU, Row.MEMORY, Row.GRAPHICS, Row.NETWORK, Row.DISK);
    private static final int BOX = 18, STEP = 21; // a letter alone
    private static final int LETTER = 13, GRAPH = 32, CELL = LETTER + GRAPH + 7; // a letter and its graph
    private static final int WORDS_MAX = 240, ROOMY = 1400; // below this width of footer the graphs make way for letters

    private static final AtomicReference<HealthFooter> instance = new AtomicReference<>();

    private final ActivityLightsPanel lights = new ActivityLightsPanel();
    private final Strip strip = new Strip();

    public HealthFooter() {
        setName("healthFooter");
        setLayout(new BorderLayout());
        InterfaceMode.addListener(this::apply);
        apply();
        instance.set(this);
        UITimer.register(this);
    }

    /** What Settings asks for, whichever interface is on. The older switch for the lights still hides everything. */
    public static Style chosen() {
        if (!ActivityLightsPanel.shown())
            return Style.NOTHING;
        String s = Settings.getProperty(STYLE_KEY);
        for (Style style : Style.values())
            if (style.name().equalsIgnoreCase(s))
                return style;
        return Style.GRAPHS;
    }

    public static void choose(Style style) {
        Settings.setProperty(ActivityLightsPanel.VISIBLE_KEY, Boolean.toString(style != Style.NOTHING));
        if (style != Style.NOTHING)
            Settings.setProperty(STYLE_KEY, style.name().toLowerCase(java.util.Locale.ROOT));
        HealthFooter f = instance.get();
        if (f != null)
            f.apply();
    }

    /** What is drawn: the choice, with the letters for the graphs in Simplified. */
    static Style style() {
        Style s = chosen();
        return s == Style.GRAPHS && InterfaceMode.simplified() ? Style.LETTERS : s;
    }

    /** Where the panel opens from, or null before the window exists or when the footer shows nothing. */
    @Nullable
    static Component anchor() {
        HealthFooter f = instance.get();
        return f != null && f.isShowing() ? f : null;
    }

    private void apply() {
        Style s = style();
        removeAll();
        add(s == Style.LIGHTS ? lights : strip, BorderLayout.CENTER);
        setVisible(s != Style.NOTHING);
        revalidate();
        repaint();
    }

    @Override
    public Dimension getPreferredSize() { // a label's own answer is the size of its text
        return getComponentCount() == 0 ? new Dimension() : getComponent(0).getPreferredSize();
    }

    @Override
    public void lazyRepaint() {
        if (isShowing())
            read();
    }

    /** Takes the newest readings; returns what a screen reader says. */
    String read() {
        strip.update();
        return strip.getAccessibleContext().getAccessibleName();
    }

    private final class Strip extends JPanel { // not a bare JComponent, which has no accessible name to set

        private HealthPaint paint = new HealthPaint(List.of());
        private long seen = -1;

        Strip() {
            setOpaque(false);
            setToolTipText(""); // turns tooltips on; the text comes from getToolTipText(MouseEvent)
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() { // api: healthPanel
                @Override
                public void mousePressed(MouseEvent e) { // not clicked: a press outside the open panel has just closed it
                    HealthPanel.open();
                }
            });
        }

        void update() {
            long n = HealthRecorder.count();
            if (n == seen)
                return;
            seen = n;
            Dimension was = getPreferredSize();
            paint = new HealthPaint(HealthRecorder.history());
            getAccessibleContext().setAccessibleName("Studio's health: " + paint.findings.getFirst().title());
            if (!was.equals(getPreferredSize()))
                revalidate();
            repaint();
        }

        private boolean graphs() {
            return style() == Style.GRAPHS && (HealthFooter.this.getParent() == null || HealthFooter.this.getParent().getParent() == null
                    || HealthFooter.this.getParent().getParent().getWidth() >= ROOMY);
        }

        /** The few words beside the graphs; none in the letters-only view, and a freeze is old news after a minute. */
        @Nullable
        private Finding words() {
            Finding f = paint.findings.getFirst();
            return style() != Style.GRAPHS || f.level() == Level.OK || f.row() == Row.WINDOW && paint.lately(Row.CPU) == 0 ? null : f;
        }

        private Font bold() {
            return UIGlobals.uiFontSmall.deriveFont(Font.BOLD);
        }

        private int marksWidth() {
            return graphs() ? ROWS.size() * CELL : ROWS.size() * STEP;
        }

        @Override
        public Dimension getPreferredSize() {
            Finding f = words();
            int w = f == null ? 0 : 20 + Math.min(WORDS_MAX, getFontMetrics(bold()).stringWidth(f.brief()) + 2);
            return new Dimension(marksWidth() + w, BOX);
        }

        @Override
        protected void paintComponent(Graphics g1) {
            Graphics2D g = HealthPaint.smooth(g1);
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(bold());
            int y = (getHeight() - BOX) / 2;
            boolean graphs = graphs();
            FontMetrics fm = g.getFontMetrics();
            for (int i = 0; i < ROWS.size(); i++) {
                Row r = ROWS.get(i);
                if (!graphs) {
                    paint.letter(g, r, i * STEP, y, BOX);
                    continue;
                }
                int now = paint.now(r);
                g.setColor(now > 0 ? paint.tone(now) : paint.tone(Level.OK));
                g.drawString(r.letter, i * CELL, y + (BOX + fm.getAscent() - fm.getDescent()) / 2f);
                paint.row(g, r, i * CELL + LETTER, y + 1.5, GRAPH, BOX - 4, 1.2f);
            }
            Finding f = words();
            if (f != null) {
                int x = marksWidth() + 2;
                paint.mark(g, f.level(), x, y + 4, 10);
                g.setColor(getForeground());
                g.drawString(HealthPaint.fit(f.brief(), fm, WORDS_MAX), x + 16, y + (BOX + fm.getAscent() - fm.getDescent()) / 2f);
            }
            g.dispose();
        }

        @Override
        public java.awt.Color getForeground() {
            return HealthFooter.this.getForeground();
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            Finding f = paint.findings.getFirst();
            int i = e.getX() / (graphs() ? CELL : STEP);
            String row = "";
            if (i >= 0 && i < ROWS.size() && !paint.h.isEmpty()) {
                Row r = ROWS.get(i);
                row = "<br>" + r.label + ": " + escape(HealthPanel.value(r, paint.h.getLast()));
            }
            return "<html><b>" + escape(f.title()) + "</b><br>" + escape(f.detail()) + row
                    + (graphs() ? "" : "<br><small>Grey idle, teal to mint working, blue loading; filled in: look or act now; outlined: trouble in the last minute</small>")
                    + "<br>Click for the last five minutes.</html>";
        }
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;");
    }

}
