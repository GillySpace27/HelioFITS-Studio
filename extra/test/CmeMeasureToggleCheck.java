package org.helioviewer.jhv.event.info;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.List;

import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;

import org.helioviewer.jhv.display.CMETracker;
import org.helioviewer.jhv.display.CmeFronts;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.timelines.CmeHeightTimelineLayer;
import org.helioviewer.jhv.timelines.TimelineLayers;
import org.helioviewer.jhv.timelines.Timelines;
import org.helioviewer.jhv.timelines.draw.TimeAxis;

/**
 * Ticking "Measure the front" acts on the CME being tracked, at once. It used to act only on the
 * next Track, so ticking it mid-track did nothing and said nothing (Gilly, 2026-12-29). The catalogue's
 * height is plotted from the tick on, dotted, and the measured heights beside it as points alone.
 *
 * <p>Run (the timeline panel needs a display): java -Dapple.awt.UIElement=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.event.info.CmeMeasureToggleCheck
 */
public final class CmeMeasureToggleCheck {

    private static final long HOUR = 3_600_000;
    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) < 1e-6;
    }

    private static CmeHeightTimelineLayer row() {
        return TimelineLayers.get().stream().filter(CmeHeightTimelineLayer.class::isInstance).map(CmeHeightTimelineLayer.class::cast).findFirst().orElse(null);
    }

    // The row drawn for onset to onset + 10 h: 600 px wide, so a pixel is a minute; names are kept off the picture's lower part
    private static BufferedImage plot(long onset) {
        BufferedImage im = new BufferedImage(600, 400, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = im.createGraphics();
        CmeHeightTimelineLayer row = row();
        row.zoomToFitAxis();
        row.draw(g, new Rectangle(0, 0, 600, 400), new TimeAxis(onset, onset + 10 * HOUR), null);
        g.dispose();
        return im;
    }

    // Columns of a stretch, below the names, that hold any ink
    private static int inked(BufferedImage im, int from, int to) {
        int n = 0;
        for (int x = from; x < to; x++)
            for (int y = 30; y < im.getHeight(); y++)
                if (new Color(im.getRGB(x, y), true).getAlpha() > 128) {
                    n++;
                    break;
                }
        return n;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", java.nio.file.Files.createTempDirectory("hfs-cme-toggle").toString());
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.io.Directories.SETTINGS.getFile().mkdirs();
        org.helioviewer.jhv.io.Directories.createPersistentDirs();
        org.helioviewer.jhv.app.AppInit.loadSpice();

        long onset = new JHVTime("2025-09-21T23:48:07").milli;
        SwingUtilities.invokeAndWait(() -> {
            try {
                org.helioviewer.jhv.gui.UIGlobals.setLaf(); // the timeline panel draws its buttons with the icon font
                new Timelines(); // the row comes and goes by its listener
                Constructor<CactusTrackPanel> ctor = CactusTrackPanel.class.getDeclaredConstructor();
                ctor.setAccessible(true);
                CactusTrackPanel panel = ctor.newInstance();
                Field f = CactusTrackPanel.class.getDeclaredField("measure");
                f.setAccessible(true);
                JCheckBox box = (JCheckBox) f.get(panel);

                box.doClick();
                expect("ticked with nothing tracked: no front is made up", box.isSelected() && CmeFronts.get().isEmpty() && row() == null);
                box.doClick();

                CMETracker.setMode(CMETracker.Mode.CROP); // the one mode that acts in the Orthographic view a bare run starts in
                CMETracker.track(359, onset, 314);
                expect("tracking with the box off adds nothing", CmeFronts.get().isEmpty());
                box.doClick();
                expect("ticked while a CME is tracked: its height is in the timelines at once",
                        CmeFronts.get().size() == 1 && row() != null && row().hasData() && CmeFronts.isSelected(CmeFronts.get().getFirst().name()));
                CmeFronts.Front guess = CmeFronts.get().getFirst();
                expect("at the catalogue's onset, speed and angle", guess.angleDeg() == 314 && guess.guess().onsetMilli() == onset && guess.guess().speedKmSec() == 359);

                int dotted = inked(plot(onset), 100, 500);
                expect("the guess is plotted, dotted: " + dotted + " of 400 columns", dotted > 120 && dotted < 360);

                // What a measurement that finds the front does; there are no images here to find one in
                List<CmeFronts.Height> points = List.of(new CmeFronts.Height(onset + 2 * HOUR, 12), new CmeFronts.Height(onset + 4 * HOUR, 20), new CmeFronts.Height(onset + 6 * HOUR, 28));
                CmeFronts.put(new CmeFronts.Front(guess.name(), 314, points, points));
                CmeFronts.Front measured = CmeFronts.get().getFirst();
                CMETracker.follow(t -> measured.height((long) t));
                expect("measured: the guess is kept beside the points", CmeFronts.get().size() == 1 && guess.guess().equals(measured.guess()) && measured.points().size() == 3);
                String saved = CmeFronts.toJson().toString();
                CmeFronts.set(CmeFronts.toJson());
                expect("and a session reads both back", saved.equals(CmeFronts.toJson().toString()) && guess.guess().equals(CmeFronts.get().getFirst().guess()));

                BufferedImage both = plot(onset);
                int off = 0; // ink well above the guess, between the first two points and between the last two: a joining line would be there
                for (int x : new int[]{180, 300})
                    for (int y = 30; y < guessPixel(both, x) - 12; y++)
                        off += new Color(both.getRGB(x, y), true).getAlpha() > 128 ? 1 : 0;
                expect("no line joins the measured points", off == 0);
                int dots = 0;
                for (int x : new int[]{120, 240, 360})
                    for (int y = x < 200 ? 30 : 0; y < guessPixel(both, x) - 12; y++)
                        if (new Color(both.getRGB(x, y), true).getAlpha() > 128) {
                            dots++;
                            break;
                        }
                expect("each measured point is plotted, above the guess here: " + dots + " of 3", dots == 3);

                if (args.length > 0)
                    javax.imageio.ImageIO.write(both, "png", new java.io.File(args[0])); // to look at
                box.doClick();
                expect("unticked: the circle and curve go", CmeFronts.get().isEmpty() && row() == null);
                expect("and the view follows the catalogue's speed again", CMETracker.isTracking()
                        && near(CMETracker.currentFront(), guess.guess().height(org.helioviewer.jhv.movie.Player.getTime().milli)));

                box.doClick();
                CMETracker.stop();
                box.doClick();
                expect("unticked after tracking stopped: the circle and curve go too", CmeFronts.get().isEmpty() && row() == null);

                CMETracker.track(t -> 5, t -> 0); // a comet
                box.doClick();
                expect("ticked while a comet is tracked: nothing is measured", CmeFronts.get().isEmpty() && CMETracker.currentFront() == 5);
                CMETracker.cancel();
            } catch (ReflectiveOperationException | java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        });
        System.out.println(failures == 0 ? "CmeMeasureToggleCheck: PASS" : "CmeMeasureToggleCheck: " + failures + " FAILURE(S)");
        System.exit(failures == 0 ? 0 : 1);
    }

    // The guess's own ink is the lowest in a column, a gap in the dots taken from its neighbours
    private static int guessPixel(BufferedImage im, int x) {
        for (int y = im.getHeight() - 1; y >= 0; y--)
            for (int dx = -4; dx <= 4; dx++)
                if (new Color(im.getRGB(x + dx, y), true).getAlpha() > 128)
                    return y;
        return 0;
    }

    private CmeMeasureToggleCheck() {}
}
