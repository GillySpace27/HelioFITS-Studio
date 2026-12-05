package org.helioviewer.jhv.movie;

import java.lang.reflect.Proxy;
import java.net.URI;

import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.metadata.Region;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.view.View;

/**
 * The deadline of a capture that waits for the scene to settle: a visible layer that never shows the
 * frame gives a failure message naming the layer (the session then ends as failed instead of leaving
 * "already in progress" for good), and without one the capture is taken as it is.
 *
 * <p>Not covered: the session itself, whose constructor snapshots the whole scene and needs a display.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.movie.SettleTimeoutCheck
 */
public final class SettleTimeoutCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    // A view that never publishes, which is all "a layer that never shows the frame" needs.
    private static Object stub(Class<?> type, Object metaData) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> {
            Class<?> r = m.getReturnType();
            if (r == MetaData.class)
                return metaData;
            if (r == Region.class)
                return new Region(-16, -16, 32, 32);
            if (r == org.helioviewer.jhv.time.JHVTime.class)
                return new org.helioviewer.jhv.time.JHVTime(1_700_000_000_000L);
            if (r == org.helioviewer.jhv.astronomy.Position.class)
                return new org.helioviewer.jhv.astronomy.Position(new org.helioviewer.jhv.time.JHVTime(1_700_000_000_000L), 1, 0, 0);
            if (r == URI.class)
                return URI.create("file:///stub.fits");
            if (r == boolean.class)
                return false;
            if (r == int.class)
                return 0;
            if (r == double.class)
                return 1.0;
            if (r == float.class)
                return 1f;
            if (r == long.class)
                return 0L;
            if (r == String.class)
                return "";
            return null;
        });
    }

    public static void main(String[] args) throws Exception {
        Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        AppInit.loadSpice();

        JHVTime t = new JHVTime(1_700_000_000_000L);
        expect("with no layer there is nothing to give up on", ExportMovie.giveUpMessage(t) == null);

        SwingUtilities.invokeAndWait(() -> {
            ImageLayer layer = ImageLayer.create(null);
            try {
                var setView = ImageLayer.class.getDeclaredMethod("setView", View.class); // package-private
                setView.setAccessible(true);
                setView.invoke(layer, (View) stub(View.class, stub(MetaData.class, null)));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            Layers.add(layer);
            layer.setVisible(0);
            String message = ExportMovie.giveUpMessage(t);
            expect("a visible layer that never shows the frame ends the capture (" + message + ")",
                    message != null && message.contains("Gave up") && message.contains("layer"));
            layer.setVisible(-1);
            expect("a layer nobody can see does not block it", ExportMovie.giveUpMessage(t) == null);
        });
        System.out.println(failures == 0 ? "SettleTimeoutCheck: PASS" : "SettleTimeoutCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private SettleTimeoutCheck() {}

}
