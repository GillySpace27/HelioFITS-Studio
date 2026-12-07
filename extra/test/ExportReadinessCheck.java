package org.helioviewer.jhv.app;

import java.awt.EventQueue;
import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.NetFileCache;
import org.helioviewer.jhv.thread.LatestWorker;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.view.View;
import org.helioviewer.jhv.view.uri.URIView;

/** The two things a batch export trusts before it shoots early: the pixels are current, and they held still. */
public class ExportReadinessCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", java.nio.file.Files.createTempDirectory("hfs-ready").toString());
        Platform.init();
        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        AppInit.loadSpice();

        ExportReadiness wait = new ExportReadiness("jhv.noSuchProperty", ExportReadiness.DEFAULT_SETTLE_MS, 0);
        expect("not due on the first sight of a picture", !wait.due(List.of("a")));
        expect("not due when it changed since", !wait.due(List.of("b")));
        expect("due when it held still", wait.due(List.of("b")));
        expect("never due while something is on the way", !wait.due((List<Object>) null) && !wait.due((List<Object>) null));

        File fits = new File("extra/test/data/syn_AIA_171_2026-01-12T00-00-00_f_V3.fits").getAbsoluteFile();
        ImageProcessingSettings settings = new ImageProcessingSettings(() -> {});
        URIView view = new URIView(new LatestWorker<>("ready"), NetFileCache.get(fits.toURI()), settings);
        AtomicReference<View.ImageData> shown = new AtomicReference<>();
        view.setDataHandler(shown::set);

        expect("nothing shown is not current", !view.isCurrentDecode(null));
        View.ImageData plain = decode(view, shown);
        expect("the delivered decode is current", view.isCurrentDecode(plain));
        settings.setFilter(ImageFilter.Type.RHEF);
        expect("it is stale once the filter changes", !view.isCurrentDecode(plain));
        View.ImageData filtered = decode(view, shown);
        expect("the filtered decode is current", view.isCurrentDecode(filtered));
        expect("and the unfiltered one still is not", !view.isCurrentDecode(plain));

        System.exit(failures == 0 ? 0 : 1);
    }

    private static View.ImageData decode(URIView view, AtomicReference<View.ImageData> shown) throws Exception {
        shown.set(null);
        Position viewpoint = view.getMetaData(new JHVTime(0)).getViewpoint();
        EventQueue.invokeAndWait(() -> view.decode(viewpoint, 1, 1, null));
        for (long end = System.currentTimeMillis() + 60_000; shown.get() == null && System.currentTimeMillis() < end; )
            Thread.sleep(10);
        if (shown.get() == null)
            throw new IllegalStateException("no decode arrived");
        return shown.get();
    }

}
