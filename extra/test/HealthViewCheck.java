package org.helioviewer.jhv.gui.status;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.helioviewer.jhv.activity.Health;
import org.helioviewer.jhv.activity.HealthRules;
import org.helioviewer.jhv.activity.HealthRules.Row;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.app.Theme;
import org.helioviewer.jhv.gui.InterfaceMode;
import org.helioviewer.jhv.gui.UIGlobals;

/**
 * What the footer and the health panel draw (docs/health-timelines.md), read back from the pixels: a dead
 * server and a slow one no longer look alike, a letter in trouble is filled in, colours can be told from the
 * background in every theme, a sleep leaves a gap, and Simplified gives letters where Advanced gives graphs.
 *
 * <p>With a folder as argument it also writes the panel and the footer there as PNG files, one per trouble.
 */
public final class HealthViewCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static final double NO = Double.NaN;
    private static final long T0 = 1_700_000_000_000L;

    /** Five minutes that end in one trouble; made-up numbers, with a load in the first minute and a movie after it. */
    private static List<Health> story(String kind) {
        java.util.Random r = new java.util.Random(7);
        List<Health> out = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            boolean load = i > 12 && i < 78, late = i >= 210;
            double n = r.nextDouble();
            double window = 8 + 8 * n, fps = i < 84 ? NO : 19.6 + 0.4 * n, ask = i < 84 ? NO : 20, cpu = (load ? 0.35 : 0.17) + 0.06 * n, others = 0.08 + 0.03 * n, heap = 0.34 + 0.05 * (i % 40) / 40, gc = 0.01,
                    memory = 0.59, up = i > 84 && i < 110 ? 150 + 50 * n : 3 + 3 * n, repl = 0, gpu = i < 84 ? 0.1 : 0.4 + 0.05 * n, net = load ? 6 + 4 * n : 0, read = n < 0.06 ? 12 : 0, written = net, free = 412;
            int open = load ? 4 : 0, dec = 0;
            String work = load ? "Loading AIA 171" : "", detail = load ? "Downloading " + i + " of 97 frames" : "";
            if (late)
                switch (kind) {
                    case "server", "slow" -> {
                        fps = ask = NO;
                        cpu = 0.04;
                        open = 4;
                        net = "slow".equals(kind) ? 0.2 + 0.4 * n : i < 240 ? 2 + n : 0;
                        work = "Loading LASCO C3";
                        detail = "Downloading 31 of 97 frames";
                    }
                    case "decode" -> {
                        fps = 5 + 2 * n;
                        cpu = 0.8 + 0.08 * n;
                        dec = 5;
                    }
                    case "other" -> {
                        fps = 7 + 2 * n;
                        others = 0.82 + 0.05 * n;
                        cpu = 0.1;
                    }
                    case "heap" -> {
                        heap = Math.min(0.94, 0.45 + (i - 210) * 0.01);
                        gc = heap > 0.8 ? 0.3 : 0.02;
                        window = n < 0.3 ? 700 : 40;
                        fps = 9 + 3 * n;
                    }
                    case "graphics" -> {
                        fps = 6 + 2 * n;
                        up = repl = 800 + 200 * n;
                        gpu = 0.9;
                    }
                    case "space" -> {
                        free = 3.1;
                        written = 18 + 4 * n;
                        work = Health.EXPORT;
                        detail = "Recording movie: frame " + i + " of 900";
                    }
                    case "export" -> {
                        fps = ask = NO;
                        work = Health.EXPORT;
                        detail = "Encoding movie: " + Math.min(i, 230) + " of 900 frames";
                        cpu = i < 230 ? 0.4 : 0.01;
                        written = i < 230 ? 20 : 0;
                        read = 0;
                    }
                    case "froze" -> {
                        if (i >= 244 && i < 258) {
                            window = (i - 243) * 1000;
                            fps = 0;
                            gc = 0.8;
                        }
                    }
                    default -> {}
                }
            out.add(new Health(T0 + i * 1000L, window, fps, ask, cpu, Math.min(1, cpu + others), heap, gc, memory, up, repl, gpu, net, open, read, written, dec, free, work, detail));
        }
        return out;
    }

    private static BufferedImage paint(int w, int h, Color back, java.util.function.Consumer<Graphics2D> what) {
        BufferedImage im = new BufferedImage(w * 2, h * 2, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = HealthPaint.smooth(im.createGraphics());
        g.scale(2, 2);
        g.setColor(back);
        g.fillRect(0, 0, w, h);
        what.accept(g);
        g.dispose();
        return im;
    }

    private static BufferedImage letter(List<Health> h, Row row, Theme theme) {
        HealthPaint p = new HealthPaint(h, theme);
        return paint(18, 18, theme.get(Theme.Token.Background), g -> {
            g.setFont(UIGlobals.uiFontSmall.deriveFont(Font.BOLD));
            p.letter(g, row, 0, 0, 18);
        });
    }

    private static int count(BufferedImage im, Color c, int tolerance) {
        int n = 0;
        for (int y = 0; y < im.getHeight(); y++)
            for (int x = 0; x < im.getWidth(); x++) {
                Color p = new Color(im.getRGB(x, y));
                if (Math.abs(p.getRed() - c.getRed()) + Math.abs(p.getGreen() - c.getGreen()) + Math.abs(p.getBlue() - c.getBlue()) <= tolerance)
                    n++;
            }
        return n;
    }

    private static boolean same(BufferedImage a, BufferedImage b) {
        for (int y = 0; y < a.getHeight(); y++)
            for (int x = 0; x < a.getWidth(); x++)
                if (a.getRGB(x, y) != b.getRGB(x, y))
                    return false;
        return true;
    }

    private static void layout(Component c) {
        c.doLayout();
        if (c instanceof Container k)
            for (Component x : k.getComponents())
                layout(x);
    }

    private static BufferedImage panel(List<Health> h) {
        HealthPanel p = new HealthPanel();
        p.show(h);
        Component c = p.content();
        Dimension size = c.getPreferredSize();
        c.setSize(size);
        layout(c);
        return paint(size.width, size.height, Theme.current().get(Theme.Token.Background), c::paint);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-healthview").toString());
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createPersistentDirs();
        EventQueue.invokeAndWait(() -> {
            UIGlobals.applyTheme(); // not setLaf, whose cursors need a screen
            letters();
            rows();
            styles();
            if (args.length > 0) {
                pictures(new File(args[0], "dark"));
                Theme.setCurrent(Theme.lightChoice());
                UIGlobals.applyTheme();
                pictures(new File(args[0], "light"));
            }
        });
        System.out.println(failures == 0 ? "HealthViewCheck: ok" : "HealthViewCheck: " + failures + " FAIL");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void letters() {
        Theme t = Theme.current();
        Color back = t.get(Theme.Token.Background);
        BufferedImage dead = letter(story("server"), Row.NETWORK, t), slow = letter(story("slow"), Row.NETWORK, t);
        expect("a dead server and a slow one look different", !same(dead, slow));
        HealthPaint p = new HealthPaint(story("server"), t);
        expect("the dead one's letter is filled in", count(dead, p.tone(1), 6) > dead.getWidth() * dead.getHeight() / 2);
        expect("the slow one's is not", count(slow, back, 6) > slow.getWidth() * slow.getHeight() / 2);
        Map<String, Row> marks = new LinkedHashMap<>(Map.of("server", Row.NETWORK, "decode", Row.CPU, "other", Row.CPU, "heap", Row.MEMORY, "graphics", Row.GRAPHICS, "space", Row.DISK, "export", Row.DISK));
        marks.forEach((kind, row) -> {
            HealthPaint q = new HealthPaint(story(kind), t);
            boolean alone = true;
            for (Row r : new Row[]{Row.CPU, Row.MEMORY, Row.GRAPHICS, Row.NETWORK, Row.DISK})
                alone &= q.now(r) > 0 == (r == row);
            expect(kind + " fills in " + row.letter + " and no other", alone);
        });
        HealthPaint froze = new HealthPaint(story("froze"), t);
        expect("a freeze that is over outlines its letters and fills none", froze.now(Row.CPU) == 0 && froze.lately(Row.CPU) == 1 && froze.lately(Row.MEMORY) == 2);
        for (Theme theme : Theme.builtIns()) {
            String name = theme.toString();
            Color ground = theme.get(Theme.Token.Background);
            double least = 99;
            for (String kind : new String[]{"well", "slow", "server", "heap"}) {
                HealthPaint q = new HealthPaint(story(kind), theme);
                for (Row r : new Row[]{Row.CPU, Row.MEMORY, Row.GRAPHICS, Row.NETWORK, Row.DISK})
                    least = Math.min(least, Theme.contrast(q.now(r) > 0 ? q.tone(q.now(r)) : q.well(r), ground));
            }
            expect(name + ": every letter is at least 3 to 1 on the footer, " + String.format("%.1f", least), least >= 2.99);
        }
    }

    private static void rows() {
        Theme t = Theme.current();
        Color back = t.get(Theme.Token.Background);
        List<Health> slept = new ArrayList<>();
        for (Health x : story("well"))
            if (x.timeMillis() < T0 + 120_000 || x.timeMillis() > T0 + 200_000)
                slept.add(x);
        HealthPaint p = new HealthPaint(slept, t);
        BufferedImage im = paint(300, 20, back, g -> p.row(g, Row.CPU, 0, 0, 300, 18, 1.5f));
        expect("80 s asleep is a gap in the line, not a bridge", count(im.getSubimage(2 * 130, 0, 2 * 60, 34), back, 3) == 2 * 60 * 34);
        expect("with the line on either side of it", count(im.getSubimage(0, 0, 200, 36), p.tone(0), 60) > 50 && count(im.getSubimage(430, 0, 160, 36), p.tone(0), 60) > 50);
        expect("a moment in the gap has no reading", p.at(0.5) == null && p.at(1) != null);
        expect("nothing recorded yet draws nothing and does not fail", panel(List.of()).getWidth() > 0);
    }

    private static void styles() {
        expect("the footer reads the recorder and says it in words", new HealthFooter().read().startsWith("Studio's health: "));
        expect("a new setting starts with the graphs", HealthFooter.style() == HealthFooter.Style.GRAPHS);
        InterfaceMode.setSimplified(true);
        expect("Simplified shows the letters", HealthFooter.style() == HealthFooter.Style.LETTERS);
        HealthFooter.choose(HealthFooter.Style.LIGHTS);
        expect("the older lights can be had back, in Simplified too", HealthFooter.style() == HealthFooter.Style.LIGHTS);
        InterfaceMode.setSimplified(false);
        HealthFooter.choose(HealthFooter.Style.NOTHING);
        expect("and so can an empty footer", HealthFooter.style() == HealthFooter.Style.NOTHING);
        HealthFooter.choose(HealthFooter.Style.GRAPHS);
        Settings.setProperty(ActivityLightsPanel.VISIBLE_KEY, "false");
        expect("someone who had switched the lights off sees nothing new", HealthFooter.style() == HealthFooter.Style.NOTHING);
        Settings.setProperty(ActivityLightsPanel.VISIBLE_KEY, "true");
        String table = HealthRules.table(story("server"));
        expect("a feedback report's table has the numbers and no layer names", table.contains("netMB/s") && table.contains("Loading") && !table.contains("LASCO") && table.lines().count() == 62);
    }

    private static void pictures(File dir) {
        dir.mkdirs();
        try {
            for (String kind : new String[]{"well", "server", "slow", "decode", "other", "heap", "graphics", "space", "export", "froze"}) {
                List<Health> h = story(kind);
                javax.imageio.ImageIO.write(panel(h), "png", new File(dir, "panel-" + kind + ".png"));
                HealthPaint p = new HealthPaint(h);
                Row[] rows = {Row.CPU, Row.MEMORY, Row.GRAPHICS, Row.NETWORK, Row.DISK};
                BufferedImage foot = paint(420, 24, Theme.current().get(Theme.Token.Background), g -> {
                    g.setFont(UIGlobals.uiFontSmall.deriveFont(Font.BOLD));
                    for (int i = 0; i < rows.length; i++) {
                        p.letter(g, rows[i], i * 21, 3, 18);
                        p.row(g, rows[i], 140 + i * 52, 5, 34, 14, 1.2f);
                    }
                });
                javax.imageio.ImageIO.write(foot, "png", new File(dir, "foot-" + kind + ".png"));
            }
        } catch (java.io.IOException e) {
            expect("the pictures were written: " + e, false);
        }
    }

}
