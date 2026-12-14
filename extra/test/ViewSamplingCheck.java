package org.helioviewer.jhv.app;

import java.awt.EventQueue;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.NetFileCache;
import org.helioviewer.jhv.thread.LatestWorker;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.view.ClipSet;
import org.helioviewer.jhv.view.View;
import org.helioviewer.jhv.view.uri.URIView;

/**
 * Which block factor a FITS view decodes at, and when it calls a frame settled (plan D, after the
 * review of PR #414): a layer drawn through a categorical colour table is never averaged, eight-bit
 * data reports the full grid it was drawn at, and a grid narrower than the block is judged on both
 * of its sizes. The files are written here: a Carrington map, 64 x 64 of floats or bytes, and one
 * 1 pixel wide.
 */
public class ViewSamplingCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        File home = Files.createTempDirectory("hfs-viewsampling").toFile();
        System.setProperty("user.home", home.toString());
        Platform.init();
        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        AppInit.loadSpice();

        org.helioviewer.jhv.layers.ImageLayer fresh = org.helioviewer.jhv.layers.ImageLayer.createDetached(null);
        expect("a new layer uses Block mean with the footprint",
                fresh.getProcessingSettings().sampling() == ImageProcessingSettings.Sampling.BlockMean && fresh.footprintWidth() > 0);
        org.helioviewer.jhv.layers.ImageLayer old = org.helioviewer.jhv.layers.ImageLayer.createDetached(new org.json.JSONObject());
        expect("a saved layer with no imageParams draws as it was made: Nearest, no footprint",
                old.getProcessingSettings().sampling() == ImageProcessingSettings.Sampling.Nearest && old.footprintWidth() == 0);

        File floats = write(home, "floats.fits", -32, 64, 64);
        File bytes = write(home, "bytes.fits", 8, 64, 64);
        File narrow = write(home, "narrow.fits", -32, 1, 64);

        ImageProcessingSettings s = settings(4);
        Probe p = new Probe(floats, s);
        View.ImageData d = p.decode();
        expect("a float map at a fixed 4 decodes at 4, got " + p.view.blockFactor() + ", " + size(d),
                p.view.blockFactor() == 4 && d.imageBuffer().width == 16 && d.imageBuffer().height == 16);
        s.setCategorical(true);
        d = p.decode();
        expect("drawn through a categorical colour table it is never averaged, got " + p.view.blockFactor() + ", " + size(d),
                p.view.blockFactor() == 1 && d.imageBuffer().width == 64 && d.imageBuffer().height == 64);

        p = new Probe(bytes, settings(4));
        d = p.decode();
        expect("eight-bit data keeps its full grid, " + size(d), d.imageBuffer().width == 64 && d.imageBuffer().height == 64);
        expect("and says so: block factor " + p.view.blockFactor(), p.view.blockFactor() == 1);
        expect("and the frame is settled", p.view.isSettled(d, p.time));

        ImageProcessingSettings n = settings(4);
        p = new Probe(narrow, n);
        View.ImageData four = p.decode();
        expect("a map 1 pixel wide at 4 is 1 x 16, " + size(four), four.imageBuffer().width == 1 && four.imageBuffer().height == 16);
        expect("and settled", p.view.isSettled(four, p.time));
        n.setBlockFactor(8);
        p.ask(); // the view now wants factor 8; the frame on screen is still the factor 4 one
        expect("once 8 is asked, the 1 x 16 frame is not settled (same width, wrong height)", !p.view.isSettled(four, p.time));
        View.ImageData eight = p.await();
        expect("the 1 x 8 frame is, " + size(eight), eight.imageBuffer().height == 8 && p.view.isSettled(eight, p.time));

        ImageProcessingSettings filtered = settings(4);
        filtered.setFilter(org.helioviewer.jhv.image.ImageFilter.Type.MGN);
        p = new Probe(floats, filtered);
        p.ask(null); // no clip range yet: the decoder's empty frame, which the filter still runs over
        View.ImageData empty = p.await();
        expect("with a filter and no clip range the frame is the filter's output, reduced, " + size(empty) + " " + empty.imageBuffer().format,
                empty.imageBuffer().width == 16 && empty.imageBuffer().format == org.helioviewer.jhv.image.ImageBuffer.Format.Gray16F);
        expect("and it is settled, so an export does not wait out its timeout", p.view.isSettled(empty, p.time));

        System.exit(failures == 0 ? 0 : 1);
    }

    private static ImageProcessingSettings settings(int factor) {
        ImageProcessingSettings s = new ImageProcessingSettings(() -> {});
        s.setSampling(ImageProcessingSettings.Sampling.BlockMean);
        s.setBlockFactor(factor);
        return s;
    }

    private static String size(View.ImageData d) {
        return d.imageBuffer().width + " x " + d.imageBuffer().height;
    }

    private static final class Probe {
        final URIView view;
        final AtomicReference<View.ImageData> shown = new AtomicReference<>();
        final JHVTime time;
        final ImageProcessingSettings settings;

        Probe(File file, ImageProcessingSettings _settings) throws Exception {
            settings = _settings;
            view = new URIView(new LatestWorker<>("view-sampling"), NetFileCache.get(file.toURI()), settings);
            view.setDataHandler(shown::set);
            time = view.getMetaData(new JHVTime(0)).getViewpoint().time;
        }

        void ask() throws Exception {
            ask(settings.fitsParameters().clipRange(view.getClipSet())); // as ImageLayer.decode asks
        }

        void ask(@javax.annotation.Nullable ClipSet.Range range) throws Exception {
            shown.set(null);
            Position viewpoint = view.getMetaData(new JHVTime(0)).getViewpoint();
            EventQueue.invokeAndWait(() -> view.decode(viewpoint, 1, 1, range));
        }

        View.ImageData await() throws InterruptedException {
            for (long end = System.currentTimeMillis() + 60_000; shown.get() == null && System.currentTimeMillis() < end; )
                Thread.sleep(10);
            if (shown.get() == null)
                throw new IllegalStateException("no decode arrived");
            return shown.get();
        }

        View.ImageData decode() throws Exception {
            ask();
            return await();
        }
    }

    /** A primary HDU: a Carrington map of {@code w x h}, BITPIX -32 (a ramp) or 8 (a pattern of small integers). */
    private static File write(File dir, String name, int bitpix, int w, int h) throws Exception {
        String[] cards = {
                "SIMPLE  =                    T", "BITPIX  = " + pad(bitpix), "NAXIS   =                    2",
                "NAXIS1  = " + pad(w), "NAXIS2  = " + pad(h),
                "DATE-OBS= '2026-01-12T00:00:00.000Z'", "INSTRUME= 'AIA     '", "TELESCOP= 'SDO     '", "WAVELNTH=                  171",
                "CTYPE1  = 'CRLN-CAR'", "CRPIX1  =                  1.0", "CRVAL1  =                  0.0", "CDELT1  =                  1.0", "CUNIT1  = 'deg     '",
                "CTYPE2  = 'CRLT-CAR'", "CRPIX2  = " + pad((h + 1) / 2.0), "CRVAL2  =                  0.0", "CDELT2  =                  1.0", "CUNIT2  = 'deg     '",
                "END"};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String c : cards)
            out.write(String.format("%-80s", c).getBytes(StandardCharsets.US_ASCII));
        while (out.size() % 2880 != 0)
            out.write(' ');
        ByteBuffer data = ByteBuffer.allocate(w * h * Math.abs(bitpix) / 8); // big-endian, as FITS
        for (int i = 0; i < w * h; i++) {
            if (bitpix == 8)
                data.put((byte) (i % 7));
            else
                data.putFloat(1 + i % 97);
        }
        out.write(data.array());
        while (out.size() % 2880 != 0)
            out.write(0);
        File f = new File(dir, name);
        Files.write(f.toPath(), out.toByteArray());
        return f;
    }

    private static String pad(Object v) {
        return String.format("%20s", v);
    }
}
