package org.helioviewer.jhv.gui.status;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.function.ToDoubleFunction;

import javax.annotation.Nullable;

import org.helioviewer.jhv.activity.Health;
import org.helioviewer.jhv.activity.HealthRecorder;
import org.helioviewer.jhv.activity.HealthRules;
import org.helioviewer.jhv.activity.HealthRules.Finding;
import org.helioviewer.jhv.activity.HealthRules.Level;
import org.helioviewer.jhv.activity.HealthRules.Row;
import org.helioviewer.jhv.app.Theme;

/**
 * Draws health readings: one row of the panel, one small graph or one letter of the footer. All share the
 * same time axis and the same colours, so the footer is the panel made small.
 *
 * <p>Position along the axis is the time of the reading and not its number, and the line breaks where the
 * computer slept. Colours come from the theme and are pushed until they can be told from its background:
 * the accent for Studio, grey for the whole computer, amber and red for trouble. Trouble never shows by
 * colour alone: the panel adds a mark and a sentence, the letters are filled in, and waiting is hatched.
 */
final class HealthPaint {

    private static final double GAP_MS = 3500; // a line does not cross a gap longer than this
    private static final int PAST_S = 60; // how long a letter stays outlined after its trouble

    final List<Health> h;
    final List<Finding> findings;
    final Color quiet; // the second line of the sentence: softer than the first, and still easy to read
    private final long end;
    private final Color back, fore, studio, rest, idle, easy, hard, loading, look, act;

    HealthPaint(List<Health> _h) {
        this(_h, Theme.current());
    }

    HealthPaint(List<Health> _h, Theme theme) {
        h = _h;
        findings = HealthRules.judge(h);
        end = h.isEmpty() ? 0 : h.getLast().timeMillis();
        back = theme.get(Theme.Token.Background);
        fore = theme.get(Theme.Token.Foreground);
        quiet = Theme.legibleOn(Theme.mix(back, fore, 0.7), back, 4.5);
        studio = Theme.legibleOn(theme.get(Theme.Token.Accent), back, 4);
        rest = Theme.mix(back, fore, 0.3);
        idle = Theme.legibleOn(Theme.mix(back, fore, 0.45), back, 3);
        easy = Theme.legibleOn(new Color(0x35A692), back, 3);
        hard = Theme.legibleOn(new Color(0x6FF0B4), back, 4.5);
        loading = Theme.legibleOn(new Color(0x58A6FF), back, 4.5);
        look = Theme.legibleOn(new Color(0xE3B341), back, 3);
        act = Theme.legibleOn(new Color(0xFF6B62), back, 3);
    }

    static Graphics2D smooth(java.awt.Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g2;
    }

    Color tone(int severity) {
        return severity == 2 ? act : severity == 1 ? look : studio;
    }

    Color tone(Level level) {
        return level == Level.OK ? idle : tone(HealthRules.severity(level));
    }

    Color restTone() {
        return rest;
    }

    @Nullable
    Finding finding(Row row) {
        for (Finding f : findings)
            if (f.row() == row && f.level().compareTo(Level.LOOK) >= 0)
                return f;
        return null;
    }

    // the numbers -----------------------------------------------------------------------------------

    /** A row's height, 0 to 1. Rates have no top, so they take the largest seen, and a square root to keep small ones in sight. */
    private double height(Row row, Health x) {
        return switch (row) {
            case WINDOW -> Math.sqrt(x.window() / 8000);
            case MOVIE -> 0.8 * x.fps() / x.ask();
            case CPU -> x.cpu();
            case MEMORY -> x.heap();
            case GRAPHICS -> Math.sqrt(x.upload() / Math.max(1000, peak(Health::upload)));
            case NETWORK -> Math.sqrt(x.net() / Math.max(10, peak(Health::net)));
            case DISK -> Math.sqrt(disk(x) / Math.max(30, peak(HealthPaint::disk)));
            case WORK, SPACE -> Double.NaN;
        };
    }

    private final java.util.Map<ToDoubleFunction<Health>, Double> peaks = new java.util.IdentityHashMap<>();

    private double peak(ToDoubleFunction<Health> what) {
        return peaks.computeIfAbsent(what, w -> h.stream().mapToDouble(w).filter(v -> !Double.isNaN(v)).max().orElse(0));
    }

    static double disk(Health x) {
        return x.read() + x.written();
    }

    /** What the whole computer does behind Studio's line; NaN for rows that have no such figure. */
    private static double whole(Row row, Health x) {
        return switch (row) {
            case CPU -> x.cpuAll();
            case MEMORY -> x.memory();
            case GRAPHICS -> x.gpu();
            default -> Double.NaN;
        };
    }

    /** One reading's colour. A row that is why the movie is slow takes the movie's colour, second by second. */
    private int severity(Row row, Health x) {
        int s = HealthRules.severity(row, x);
        return s == 0 && (row == Row.CPU || row == Row.GRAPHICS) && finding(row) != null ? HealthRules.severity(Row.MOVIE, x) : s;
    }

    // the time axis ---------------------------------------------------------------------------------

    double x(long timeMillis, double x0, double w) {
        return x0 + w * (1 - (end - timeMillis) / (HealthRecorder.SECONDS * 1000.));
    }

    /** The reading nearest to {@code part} of the way along the axis, or null where there is none. */
    @Nullable
    Health at(double part) {
        long t = end - Math.round((1 - part) * HealthRecorder.SECONDS * 1000);
        Health best = null;
        for (Health x : h)
            if (best == null || Math.abs(x.timeMillis() - t) < Math.abs(best.timeMillis() - t))
                best = x;
        return best != null && Math.abs(best.timeMillis() - t) <= GAP_MS ? best : null;
    }

    // one row ---------------------------------------------------------------------------------------

    void row(Graphics2D g, Row row, double x0, double y, double w, double height, float stroke) {
        Shape clip = g.getClip();
        g.clip(new Rectangle2D.Double(x0, y - 1, w, height + 2));
        if (row == Row.WORK)
            work(g, x0, y, w, height);
        else if (row == Row.SPACE)
            space(g, x0, y, w, height);
        else {
            g.setColor(Theme.mix(back, fore, 0.15));
            g.setStroke(new BasicStroke(1));
            g.draw(new Line2D.Double(x0, y + height, x0 + w, y + height));
            area(g, x -> whole(row, x), x0, y, w, height, rest);
            if (row == Row.NETWORK)
                waits(g, x0, y, w, height);
            if (row == Row.MOVIE) { // the rate asked for
                g.setColor(idle);
                g.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{2, 4}, 0));
                g.draw(new Line2D.Double(x0, y + height * 0.2, x0 + w, y + height * 0.2));
            } else
                area(g, x -> height(row, x), x0, y, w, height, Theme.mix(back, studio, 0.35));
            line(g, row, x0, y, w, height, stroke);
        }
        g.setClip(clip);
    }

    private void area(Graphics2D g, ToDoubleFunction<Health> what, double x0, double y, double w, double height, Color c) {
        g.setColor(c);
        Path2D p = null;
        double lastX = 0;
        Health was = null;
        for (Health x : h) {
            double v = what.applyAsDouble(x);
            boolean gone = Double.isNaN(v) || was != null && x.timeMillis() - was.timeMillis() > GAP_MS;
            if (p != null && gone) {
                fill(g, p, lastX, y + height);
                p = null;
            }
            was = x;
            if (Double.isNaN(v))
                continue;
            double px = x(x.timeMillis(), x0, w), py = y + height * (1 - Math.clamp(v, 0, 1));
            if (p == null) {
                p = new Path2D.Double();
                p.moveTo(px, y + height);
            }
            p.lineTo(px, py);
            lastX = px;
        }
        if (p != null)
            fill(g, p, lastX, y + height);
    }

    private static void fill(Graphics2D g, Path2D p, double x, double base) {
        p.lineTo(x, base);
        p.closePath();
        g.fill(p);
    }

    private void line(Graphics2D g, Row row, double x0, double y, double w, double height, float stroke) {
        g.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Health was = null;
        for (Health x : h) {
            if (was != null && x.timeMillis() - was.timeMillis() <= GAP_MS) {
                double a = height(row, was), b = height(row, x);
                if (!Double.isNaN(a) && !Double.isNaN(b)) {
                    g.setColor(tone(severity(row, x)));
                    g.draw(new Line2D.Double(x(was.timeMillis(), x0, w), y + height * (1 - Math.clamp(a, 0, 1)), x(x.timeMillis(), x0, w), y + height * (1 - Math.clamp(b, 0, 1))));
                }
            }
            was = x;
        }
    }

    /** Hatched where something was asked for and nothing came for five seconds or more. */
    private void waits(Graphics2D g, double x0, double y, double w, double height) {
        long from = -1, to = -1;
        int n = 0;
        for (Health x : h) {
            if (x.waiting()) {
                from = n++ == 0 ? x.timeMillis() : from;
                to = x.timeMillis();
            } else {
                hatch(g, n, x(from, x0, w), x(to, x0, w), y, height);
                n = 0;
            }
        }
        hatch(g, n, x(from, x0, w), x(to, x0, w), y, height);
    }

    private void hatch(Graphics2D g, int seconds, double from, double to, double y, double height) {
        if (seconds < 5)
            return;
        Shape clip = g.getClip();
        g.clip(new Rectangle2D.Double(from, y, to - from, height));
        g.setColor(look);
        g.setStroke(new BasicStroke(1.4f));
        for (double x = from - height; x < to; x += 4.5)
            g.draw(new Line2D.Double(x, y + height, x + height, y));
        g.setClip(clip);
    }

    private void work(Graphics2D g, double x0, double y, double w, double height) {
        FontMetrics fm = g.getFontMetrics();
        for (int i = 0; i < h.size(); ) {
            Health first = h.get(i);
            int j = i;
            while (j + 1 < h.size() && h.get(j + 1).work().equals(first.work()) && h.get(j + 1).timeMillis() - h.get(j).timeMillis() <= GAP_MS)
                j++;
            if (!first.work().isEmpty()) {
                double from = x(first.timeMillis() - 1000, x0, w), to = x(h.get(j).timeMillis(), x0, w);
                g.setColor(Theme.mix(back, studio, 0.35));
                g.fill(new Rectangle2D.Double(from, y, to - from, height));
                int still = j == h.size() - 1 ? HealthRules.still(h) : 0;
                double free = still >= 5 ? x(end - still * 1000L, x0, w) : to;
                hatch(g, still, free, to, y, height);
                if (free - from > 24) {
                    g.setColor(fore);
                    g.drawString(fit(first.work(), fm, (int) (free - from) - 8), (float) from + 4, (float) (y + (height + fm.getAscent() - fm.getDescent()) / 2));
                }
            }
            i = j + 1;
        }
    }

    /** How much room is left on a scale of 1 to 1000 GB, a tenfold to each third: percent would call a large disk full with hundreds left. */
    private void space(Graphics2D g, double x0, double y, double w, double height) {
        double gb = h.isEmpty() ? Double.NaN : h.getLast().freeGb(), mid = y + height / 2 - 3;
        g.setColor(Theme.mix(back, fore, 0.15));
        g.fill(new RoundRectangle2D.Double(x0, mid, w, 6, 6, 6));
        if (Double.isNaN(gb))
            return;
        g.setColor(tone(HealthRules.severity(Row.SPACE, h.getLast())));
        g.fill(new RoundRectangle2D.Double(x0, mid, Math.max(6, w * Math.clamp(Math.log10(Math.max(1, gb)) / 3, 0, 1)), 6, 6, 6));
    }

    static String fit(String s, FontMetrics fm, int width) {
        if (fm.stringWidth(s) <= width)
            return s;
        int n = s.length();
        while (n > 0 && fm.stringWidth(s.substring(0, n) + "…") > width)
            n--;
        return n == 0 ? "" : s.substring(0, n) + "…";
    }

    // the footer ------------------------------------------------------------------------------------

    /** Trouble a footer letter or graph stands for now; a freeze that is over is not one. */
    int now(Row letter) {
        int s = 0;
        for (Finding f : findings)
            if (f.row() != Row.WINDOW && HealthRules.footer(f.row()) == letter)
                s = Math.max(s, HealthRules.severity(f.level()));
        return s;
    }

    /** Trouble it had in the last minute. */
    int lately(Row letter) {
        List<Health> last = h.subList(Math.max(0, h.size() - PAST_S), h.size());
        int s = 0, silent = 0;
        for (Health x : last) {
            silent = x.waiting() ? silent + 1 : 0;
            s = Math.max(s, switch (letter) {
                case NETWORK -> silent >= 15 ? 1 : 0;
                case CPU -> Math.max(HealthRules.severity(Row.CPU, x), HealthRules.severity(Row.WINDOW, x) == 2 ? 1 : 0); // a short hitch is not worth a mark
                default -> HealthRules.severity(letter, x);
            });
        }
        return s;
    }

    /** How hard the thing behind a letter works, 0 to 1, over the last three seconds so that a short burst is seen. */
    double busy(Row letter) {
        double most = 0;
        for (Health x : h.subList(Math.max(0, h.size() - 3), h.size())) {
            double v = letter == Row.MEMORY ? x.heap() * 0.55 : letter == Row.GRAPHICS ? Math.max(height(letter, x), Double.isNaN(x.gpu()) ? 0 : x.gpu()) : height(letter, x);
            most = v > most ? v : most;
        }
        return Math.min(1, most);
    }

    /** The colour of a letter that is well: grey idle, teal to mint by how hard it works, blue while something loads. */
    Color well(Row letter) {
        if (letter == Row.NETWORK && !h.isEmpty() && h.getLast().open() > 0)
            return loading;
        double b = busy(letter);
        return b < 0.08 ? idle : Theme.mix(easy, hard, b);
    }

    void letter(Graphics2D g, Row row, int x, int y, int size) {
        int now = now(row), was = lately(row);
        RoundRectangle2D box = new RoundRectangle2D.Double(x + 0.75, y + 0.75, size - 1.5, size - 1.5, 6, 6);
        if (now > 0) {
            g.setColor(tone(now));
            g.fill(box);
        } else if (was > 0) {
            g.setColor(tone(was));
            g.setStroke(new BasicStroke(1.4f));
            g.draw(box);
        }
        g.setColor(now > 0 ? Theme.legibleOn(back, tone(now), 4.5) : well(row));
        FontMetrics fm = g.getFontMetrics();
        g.drawString(row.letter, x + (size - fm.stringWidth(row.letter)) / 2f, y + (size + fm.getAscent() - fm.getDescent()) / 2f);
    }

    void mark(Graphics2D g, Level level, double x, double y, double size) {
        g.setColor(tone(level));
        if (level == Level.ACT)
            g.fill(new Rectangle2D.Double(x + 1, y + 1, size - 2, size - 2));
        else if (level == Level.LOOK) {
            Path2D p = new Path2D.Double();
            p.moveTo(x + size / 2, y);
            p.lineTo(x + size, y + size);
            p.lineTo(x, y + size);
            p.closePath();
            g.fill(p);
        } else if (level == Level.INFO) { // arriving
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Line2D.Double(x + size / 2, y, x + size / 2, y + size));
            g.draw(new Line2D.Double(x + size / 2, y + size, x + 1, y + size / 2));
            g.draw(new Line2D.Double(x + size / 2, y + size, x + size - 1, y + size / 2));
        } else {
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Line2D.Double(x, y + size * 0.55, x + size * 0.35, y + size * 0.9));
            g.draw(new Line2D.Double(x + size * 0.35, y + size * 0.9, x + size, y + size * 0.1));
        }
    }

}
