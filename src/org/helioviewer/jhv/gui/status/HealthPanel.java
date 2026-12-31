package org.helioviewer.jhv.gui.status;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.annotation.Nullable;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.Timer;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;

import org.helioviewer.jhv.activity.Activity;
import org.helioviewer.jhv.activity.Health;
import org.helioviewer.jhv.activity.HealthRecorder;
import org.helioviewer.jhv.activity.HealthRules;
import org.helioviewer.jhv.activity.HealthRules.Finding;
import org.helioviewer.jhv.activity.HealthRules.Fix;
import org.helioviewer.jhv.activity.HealthRules.Row;
import org.helioviewer.jhv.activity.Machine;
import org.helioviewer.jhv.app.Theme;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.component.JobQueuePanel;
import org.helioviewer.jhv.gui.component.MenuBar;
import org.helioviewer.jhv.gui.dialog.ActivityWindow;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.movie.ExportMovie;

/**
 * The last five minutes of Studio and the computer on one time axis (docs/health-timelines.md): what is
 * wrong in a sentence with a button that does something about it, then nine rows, from what Studio was
 * doing and whether it kept up down to what the machine was doing meanwhile. Pointing at a moment reads
 * every row there; clicking a row opens {@link ActivityPopover} for that kind of work.
 */
public final class HealthPanel {

    private static final int LABELS = 96, VALUES = 176, ROW = 27, PAD = 5, WIDTH = 700, MARKS = 12;
    private static final int WORDS = (int) ((WIDTH - 230) / 1.3); // Swing's HTML draws one CSS px as 1.3 pixels
    private static final long REOPEN_NS = 300_000_000L;
    private static final int REFRESH_MS = 500;
    private static final AtomicReference<HealthPanel> shown = new AtomicReference<>();
    private static final AtomicLong closed = new AtomicLong(System.nanoTime() - REOPEN_NS);

    private final JPopupMenu popup = new JPopupMenu();
    private final JPanel root = new JPanel(new BorderLayout(0, 6));
    private final Chart chart = new Chart();
    private final JLabel title = new JLabel(), detail = new JLabel();
    private final JButton fix = new JButton();
    private final Timer timer = new Timer(REFRESH_MS, e -> refresh());
    private HealthPaint paint = new HealthPaint(List.of());
    private long seen = -1;

    /** Opens the panel above the footer, or closes it when it is open. */
    public static void open() {
        HealthPanel was = shown.getAndSet(null);
        if (was != null && was.popup.isVisible()) {
            was.popup.setVisible(false);
            return;
        }
        if (System.nanoTime() - closed.get() < REOPEN_NS)
            return; // the same click that has just closed it
        HealthPanel p = new HealthPanel();
        p.refresh();
        Dimension size = p.popup.getPreferredSize();
        Component anchor = HealthFooter.anchor();
        if (anchor != null)
            p.popup.show(anchor, 0, -size.height - 6);
        else // the footer or this part of it is hidden
            p.popup.show(MainFrame.get().getRootPane(), 12, Math.max(0, MainFrame.get().getRootPane().getHeight() - size.height - 36));
        shown.set(p);
        p.timer.start();
    }

    HealthPanel() {
        title.setFont(UIGlobals.uiFontBold);
        fix.setFocusable(false);
        fix.addActionListener(e -> act(paint.findings.getFirst().fix())); // api: healthFix, recordStop, activityWindow, taskManager

        JPanel words = new JPanel(new BorderLayout(0, 2));
        words.add(title, BorderLayout.PAGE_START);
        words.add(detail, BorderLayout.CENTER);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 0, 0));
        right.add(fix);
        JPanel head = new JPanel(new BorderLayout(10, 0));
        head.add(new Mark(), BorderLayout.LINE_START);
        head.add(words, BorderLayout.CENTER);
        head.add(right, BorderLayout.LINE_END);

        JPanel links = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        links.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, -6)); // the layout's gap at the right edge
        links.add(link("Commands…", "Which script or assistant drives Studio, and what it asked for", () -> details(Activity.Kind.CMD)));
        links.add(link("Task Manager…", "What is queued or running, with progress and cancel", JobQueuePanel::open));
        links.add(link("Show log…", "Every line of what Studio did, in the Activity window", () -> ActivityWindow.open(null)));
        JPanel foot = new JPanel(new BorderLayout());
        foot.add(new Key(), BorderLayout.CENTER);
        foot.add(links, BorderLayout.LINE_END);

        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 8, 12));
        root.add(head, BorderLayout.PAGE_START);
        root.add(chart, BorderLayout.CENTER);
        root.add(foot, BorderLayout.PAGE_END);
        popup.add(root);
        popup.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {}

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                timer.stop();
                shown.set(null);
                closed.set(System.nanoTime());
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {}
        });
    }

    JComponent content() {
        return root;
    }

    private JButton link(String text, String tip, Runnable action) {
        JButton b = new JButton(text);
        b.setToolTipText(tip);
        b.setFocusable(false);
        b.addActionListener(e -> { // api: activityWindow, taskManager
            popup.setVisible(false);
            action.run();
        });
        return b;
    }

    private void refresh() {
        Machine.wantGpu();
        if (HealthRecorder.count() != seen || seen < 0)
            show(HealthRecorder.history());
        seen = HealthRecorder.count();
    }

    void show(List<Health> history) {
        paint = new HealthPaint(history);
        Finding f = paint.findings.getFirst();
        title.setText(f.title());
        detail.setForeground(paint.quiet);
        String also = paint.findings.size() > 1 ? " Also: " + paint.findings.get(1).title() + '.' : "";
        detail.setText("<html><body style='width:" + WORDS + "px'>" + HealthFooter.escape(f.detail() + also) + "</body></html>");
        fix.setVisible(f.fix() != Fix.NONE);
        fix.setText(label(f.fix()));
        fix.setToolTipText(tip(f.fix()));
        Dimension before = root.getPreferredSize();
        root.setPreferredSize(null);
        Dimension size = root.getPreferredSize();
        root.setPreferredSize(new Dimension(WIDTH + 24, Math.max(size.height, before.height))); // never shrinks under the pointer
        root.revalidate();
        if (popup.isVisible() && root.getPreferredSize().height != before.height)
            popup.pack();
        root.repaint();
    }

    // what can be done -------------------------------------------------------------------------------

    private static String label(Fix f) {
        return switch (f) {
            case NONE -> "";
            case STOP_DOWNLOADS -> "Stop downloads";
            case STOP_EXPORT -> ExportMovie.isRecording() ? "Stop recording" : "Task Manager…";
            case FREE_MEMORY -> "Free up memory";
            case MEMORY_SETTINGS -> "Memory settings…";
            case STORAGE_SETTINGS -> "Choose another folder…";
            case TASK_MANAGER -> "Task Manager…";
            case SHOW_LOG -> "Show log…";
        };
    }

    @Nullable
    private static String tip(Fix f) {
        return switch (f) {
            case STOP_DOWNLOADS -> "Stop every layer's download; the frames already here stay";
            case STOP_EXPORT -> ExportMovie.isRecording() ? "Stop capturing; the frames so far are encoded into the movie" : "The export, with cancel";
            case FREE_MEMORY -> "Empty the decoded-frame cache and ask for a collection. Nothing is lost: frames decode again when they are next shown.";
            case MEMORY_SETTINGS -> "How much of the computer's memory Studio may use for cached frames";
            case STORAGE_SETTINGS -> "Where exports, downloads and Helioviewer frames are kept";
            case TASK_MANAGER -> "What is queued or running, with progress and cancel";
            case SHOW_LOG -> "Every line of what Studio did, in the Activity window";
            case NONE -> null;
        };
    }

    /** Stops every layer's download, keeping the frames that came; returns how many layers that was. */
    public static int stopDownloads() {
        List<ActivityRows.Row> loading = ActivityRows.rows().stream().filter(r -> r.layer() != null && !r.failed()).toList();
        loading.forEach(r -> r.layer().stopDownloading());
        return loading.size();
    }

    private void act(Fix f) {
        switch (f) {
            case STOP_DOWNLOADS -> stopDownloads();
            case FREE_MEMORY -> Layers.freeDecodedFrames();
            case STOP_EXPORT -> {
                if (ExportMovie.isRecording())
                    ExportMovie.shallStop();
                else
                    away(JobQueuePanel::open);
            }
            case MEMORY_SETTINGS -> away(() -> MenuBar.openSettingsTab("Network"));
            case STORAGE_SETTINGS -> away(() -> MenuBar.openSettingsTab("Storage"));
            case TASK_MANAGER -> away(JobQueuePanel::open);
            case SHOW_LOG -> away(() -> ActivityWindow.open(null));
            case NONE -> {}
        }
    }

    private void away(Runnable open) {
        popup.setVisible(false);
        open.run();
    }

    private void details(Activity.Kind kind) {
        Component anchor = HealthFooter.anchor();
        popup.setVisible(false);
        ActivityPopover.show(kind, anchor != null ? anchor : MainFrame.get().getRootPane(), 220);
    }

    /** A click on a row goes to where that kind of work is managed. */
    private void details(Row row) {
        switch (row) {
            case WORK, MOVIE -> away(JobQueuePanel::open);
            case WINDOW -> away(() -> ActivityWindow.open(Activity.Kind.LOG));
            case CPU -> details(Activity.Kind.CPU);
            case MEMORY, GRAPHICS -> details(Activity.Kind.MEM);
            case NETWORK -> details(Activity.Kind.NET);
            case DISK -> details(Activity.Kind.DISK);
            case SPACE -> away(() -> MenuBar.openSettingsTab("Storage"));
        }
    }

    // the readings in words --------------------------------------------------------------------------

    static String value(Row row, Health x) {
        String all = switch (row) {
            case CPU -> x.cpuAll() >= 0 ? ", " + HealthRules.percent(x.cpuAll()) + " all" : "";
            case MEMORY -> x.memory() >= 0 ? ", " + HealthRules.percent(x.memory()) + " all" : "";
            case GRAPHICS -> x.gpu() >= 0 ? ", " + HealthRules.percent(x.gpu()) + " all" : "";
            default -> "";
        };
        return switch (row) {
            case WORK -> !x.work().isEmpty() ? x.work() : Double.isNaN(x.fps()) ? "idle" : "playing";
            case WINDOW -> Double.isNaN(x.window()) ? "n/a" : x.window() >= 1000 ? HealthRules.span(x.window() / 1000) + " to answer" : String.format(Locale.ROOT, "%.0f ms", x.window());
            case MOVIE -> Double.isNaN(x.fps()) ? "stopped" : String.format(Locale.ROOT, "%.0f", x.fps()) + (Double.isNaN(x.ask()) ? " fps" : String.format(Locale.ROOT, " of %.0f fps", x.ask()));
            case CPU -> HealthRules.percent(x.cpu()) + " Studio" + all;
            case MEMORY -> HealthRules.percent(x.heap()) + " Java" + all;
            case GRAPHICS -> HealthRules.rate(x.upload()) + all;
            case NETWORK -> x.waiting() ? "waiting" : HealthRules.rate(x.net());
            case DISK -> HealthRules.rate(HealthPaint.disk(x));
            case SPACE -> Double.isNaN(x.freeGb()) ? "n/a" : String.format(Locale.ROOT, x.freeGb() < 10 ? "%.1f GB" : "%.0f GB", x.freeGb());
        };
    }

    private static String meaning(Row row) {
        return switch (row) {
            case WORK -> "What Studio was loading, filtering or exporting. Marks under it: warnings and errors, and commands from outside.";
            case WINDOW -> "How long Studio's window took to answer. Over half a second is a hitch you can feel.";
            case MOVIE -> "Movie frames shown per second; the dotted line is the Play rate.";
            case CPU -> "Studio's part of the processors, in front of everything running on the computer.";
            case MEMORY -> "How full Studio's Java memory stays after it is cleared, in front of the computer's memory in use.";
            case GRAPHICS -> "Image data sent to the graphics card, in front of the card's load where the system gives it.";
            case NETWORK -> "What Studio is downloading. Hatched: asked for, and nothing arriving.";
            case DISK -> "What Studio reads from and writes to disk.";
            case SPACE -> "Free space on the fullest disk Studio writes to, " + HealthRecorder.fullestFolder() + ". The bar runs from 1 GB to 1000 GB, ten times more at each third.";
        };
    }

    // the drawing ------------------------------------------------------------------------------------

    @SuppressWarnings("serial")
    private final class Mark extends JComponent {
        Mark() {
            setPreferredSize(new Dimension(16, 20));
        }

        @Override
        protected void paintComponent(Graphics g1) {
            Graphics2D g = HealthPaint.smooth(g1);
            paint.mark(g, paint.findings.getFirst().level(), 1, 3, 13);
            g.dispose();
        }
    }

    @SuppressWarnings("serial")
    private final class Key extends JComponent {
        Key() {
            setPreferredSize(new Dimension(200, 20));
        }

        @Override
        protected void paintComponent(Graphics g1) {
            Graphics2D g = HealthPaint.smooth(g1);
            g.setFont(UIGlobals.uiFontSmall);
            FontMetrics fm = g.getFontMetrics();
            int x = 0, y = (getHeight() - 9) / 2;
            for (int i = 0; i < 2; i++) {
                g.setColor(i == 0 ? paint.tone(0) : paint.restTone());
                g.fill(new Rectangle2D.Double(x, y, 13, 9));
                String s = i == 0 ? "Studio" : "whole computer";
                g.setColor(javax.swing.UIManager.getColor("Label.disabledForeground"));
                g.drawString(s, x + 18, y + (9 + fm.getAscent() - fm.getDescent()) / 2);
                x += 18 + fm.stringWidth(s) + 16;
            }
            g.dispose();
        }
    }

    @SuppressWarnings("serial")
    private final class Chart extends JComponent {
        private double hover = -1; // part of the way along the axis, or -1

        Chart() {
            setPreferredSize(new Dimension(WIDTH, MARKS + Row.values().length * ROW + 20));
            setToolTipText("");
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    double part = (e.getX() - LABELS) / (double) tracks();
                    hover = part >= 0 && part <= 1 ? part : -1;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = -1;
                    repaint();
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    Row r = rowAt(e.getY());
                    if (r != null)
                        details(r);
                }
            };
            addMouseListener(mouse); // api: activityWindow, taskManager
            addMouseMotionListener(mouse);
        }

        private int tracks() {
            return getWidth() - LABELS - VALUES;
        }

        @Nullable
        private Row rowAt(int y) {
            int i = Math.floorDiv(y, ROW);
            return i >= 0 && i < Row.values().length ? Row.values()[i] : null;
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            Row r = rowAt(e.getY());
            if (r == null)
                return null;
            Activity.Event near = r == Row.WORK && hover >= 0 ? nearest(hover) : null;
            if (hover >= 0) // over the lines a tooltip would cover what is being read
                return near == null ? null : HealthFooter.escape(Activity.cut(near.source() + "  " + near.text()));
            return "<html><b>" + r.label + "</b>: " + HealthFooter.escape(meaning(r)) + "</html>";
        }

        /** Warnings, errors, failed downloads and commands from outside, which explain what the lines do next. */
        private List<Activity.Event> marks() {
            if (paint.h.isEmpty())
                return List.of();
            long from = paint.h.getFirst().timeMillis();
            return Activity.since(0, EnumSet.of(Activity.Kind.LOG, Activity.Kind.NET, Activity.Kind.CMD), Activity.CAPACITY).stream()
                    .filter(e -> e.timeMillis() >= from && (trouble(e) || e.kind() == Activity.Kind.CMD && e.text().startsWith("> "))).toList();
        }

        private static boolean trouble(Activity.Event e) {
            return e.kind() == Activity.Kind.LOG && (e.text().startsWith("WARNING ") || e.text().startsWith("SEVERE ")) || e.kind() == Activity.Kind.NET && e.text().contains(" failed");
        }

        @Nullable
        private Activity.Event nearest(double part) {
            Activity.Event best = null;
            double least = 6; // pixels
            for (Activity.Event e : marks()) {
                double d = Math.abs(paint.x(e.timeMillis(), 0, tracks()) - part * tracks());
                if (d < least) {
                    least = d;
                    best = e;
                }
            }
            return best;
        }

        @Override
        protected void paintComponent(Graphics g1) {
            Graphics2D g = HealthPaint.smooth(g1);
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Theme theme = Theme.current();
            Font plain = UIGlobals.uiFontSmall, bold = plain.deriveFont(Font.BOLD);
            int w = tracks(), bottom = Row.values().length * ROW;
            Health read = hover < 0 ? paint.h.isEmpty() ? null : paint.h.getLast() : paint.at(hover);
            for (Row r : Row.values()) {
                int y = r.ordinal() * ROW;
                Finding f = paint.finding(r);
                g.setFont(f == null ? plain : bold);
                FontMetrics fm = g.getFontMetrics();
                float base = y + (ROW + fm.getAscent() - fm.getDescent()) / 2f;
                if (f != null)
                    paint.mark(g, f.level(), 0, y + ROW / 2. - 5, 10);
                g.setColor(theme.get(Theme.Token.Foreground));
                g.drawString(r.label, f == null ? 0 : 15, base);
                g.setFont(plain);
                paint.row(g, r, LABELS, y + PAD, w, ROW - 2 * PAD, 1.6f);
                g.setColor(theme.get(Theme.Token.Foreground));
                String v = read == null ? "no reading" : HealthPaint.fit(value(r, read), fm, VALUES - 12);
                g.drawString(v, getWidth() - g.getFontMetrics().stringWidth(v), base);
            }
            for (Activity.Event e : marks()) { // small ticks under the first row, where they do not cover its words
                double x = paint.x(e.timeMillis(), LABELS, w);
                g.setColor(trouble(e) ? paint.tone(1) : theme.get(ActivityLightsPanel.driverToken()));
                g.fill(new Rectangle2D.Double(x - 1, ROW - PAD + 1, 2, 5));
            }
            g.setColor(paint.quiet);
            FontMetrics fm = g.getFontMetrics();
            if (hover < 0 || read == null) {
                g.drawString("5 min ago", LABELS, bottom + fm.getAscent() + 2);
                g.drawString("now", LABELS + w - fm.stringWidth("now"), bottom + fm.getAscent() + 2);
            } else {
                String when = HealthRules.span((paint.h.getLast().timeMillis() - read.timeMillis()) / 1000.) + " ago";
                int at = (int) (LABELS + hover * w) - fm.stringWidth(when) / 2;
                g.drawString(when, Math.clamp(at, LABELS, LABELS + w - fm.stringWidth(when)), bottom + fm.getAscent() + 2);
            }
            if (hover >= 0) {
                g.setColor(theme.get(Theme.Token.Foreground));
                g.setStroke(new java.awt.BasicStroke(1));
                g.draw(new Line2D.Double(LABELS + hover * w, 0, LABELS + hover * w, bottom));
            }
            g.dispose();
        }
    }

}
