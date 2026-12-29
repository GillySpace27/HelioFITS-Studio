package org.helioviewer.jhv.view.uri;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;

import org.helioviewer.jhv.gui.dialog.ImageDialog;
import org.helioviewer.jhv.io.FitsExport;
import org.helioviewer.jhv.io.LascoBackground;
import org.helioviewer.jhv.io.PythonHandoff;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Send to Python as the person meets it: the refusal names the FITS sources, the code opens every
 * frame in time order, and a LASCO layer shown without its background says so, with each frame's
 * background written beside files that are not changed by it. The values the code makes from the two
 * are compared here with what Studio's own decoder draws ({@link FITSImage#readData}), which is why
 * this check lives in this package.
 *
 * <p>Each export and its code goes to extra/test-classes/python-handoff/&lt;case&gt;/ (snippet.py,
 * expect.json), where extra/test/test_send_to_python.py runs the code with sunpy. All files are
 * synthetic, the backgrounds are a local file, and nothing here reaches NRL.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.view.uri.PythonHandoffCheck
 */
public final class PythonHandoffCheck {

    private static final int SIZE = 16;
    private static int failures;
    private static Path dir;
    private static final JSONObject SESSION = new JSONObject().put("writer", "HelioFITS Studio test").put("buildId", "b1").put("commit", "abc")
            .put("created", "2026-12-26T00:00:00Z");

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    /** A 16 x 16 frame with a helioprojective pointing sunpy accepts; a null value leaves its card out. */
    private static File write(String name, int base, Object... cards) throws Exception {
        short[][] pixels = new short[SIZE][SIZE];
        for (int j = 0; j < SIZE; j++)
            for (int i = 0; i < SIZE; i++)
                pixels[j][i] = (short) (base + j * SIZE + i);
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(pixels);
        Header h = hdu.getHeader();
        for (int axis = 1; axis <= 2; axis++) {
            h.addValue("CRPIX" + axis, 8.5, null);
            h.addValue("CRVAL" + axis, 0., null);
            h.addValue("CDELT" + axis, 56., null);
            h.addValue("CUNIT" + axis, "arcsec", null);
        }
        for (int i = 0; i < cards.length; i += 2) {
            if (cards[i + 1] instanceof Double d)
                h.addValue((String) cards[i], d, null);
            else if (cards[i + 1] != null)
                h.addValue((String) cards[i], (String) cards[i + 1], null);
        }
        File out = dir.resolve(name).toFile();
        try (Fits f = new Fits()) {
            f.addHDU(hdu);
            f.write(out);
        }
        return out;
    }

    private static File plain(String name, int base, String date) throws Exception {
        return write(name, base, "CTYPE1", "HPLN-TAN", "CTYPE2", "HPLT-TAN", "INSTRUME", "SYNTHETIC", "DATE-OBS", date);
    }

    /** Dated as LASCO's own headers are: slashes in DATE-OBS, the time in TIME-OBS. */
    private static File lasco(String name, int base, String time, Double exptime) throws Exception {
        return write(name, base, "CTYPE1", "SOLAR-X", "CTYPE2", "SOLAR-Y", "TELESCOP", "SOHO", "INSTRUME", "LASCO", "DETECTOR", "C3",
                "FILTER", "Clear", "POLAR", "Clear", "DATE-OBS", "2026/01/02", "TIME-OBS", time, "OFFSET", 300., "EXPTIME", exptime);
    }

    private static double[][] pixels(Path file) throws Exception {
        try (Fits f = new Fits(file.toFile())) {
            Object k = f.readHDU().getKernel();
            if (k instanceof double[][] d)
                return d;
            float[][] rows = (float[][]) k;
            double[][] out = new double[rows.length][];
            for (int j = 0; j < rows.length; j++) {
                out[j] = new double[rows[j].length];
                for (int i = 0; i < rows[j].length; i++)
                    out[j][i] = rows[j][i];
            }
            return out;
        }
    }

    private static List<String> names(JSONObject manifest) {
        List<String> out = new ArrayList<>();
        for (Object o : manifest.getJSONArray("files"))
            out.add(((JSONObject) o).getString("file"));
        return out;
    }

    /** Export, describe and keep the code and what it should print, for test_send_to_python.py. */
    private static JSONObject export(String name, List<File> sources, PythonHandoff.Shown shown) throws Exception {
        Path out = Path.of("extra", "test-classes", "python-handoff", name).toAbsolutePath();
        JSONObject manifest = FitsExport.export(sources, out, SESSION, n -> {}, new FitsExport.Layer("layer-1", "Test layer", null),
                uri -> null);
        PythonHandoff.describe(out, manifest, sources, shown);
        Files.writeString(out.resolve("snippet.py"), FitsExport.snippet(out, manifest), StandardCharsets.UTF_8);
        return manifest;
    }

    private static void expectFile(String name, List<String> order, float[] shown) throws Exception {
        JSONArray values = new JSONArray();
        if (shown != null)
            for (float v : shown)
                values.put((double) v);
        Files.writeString(Path.of("extra", "test-classes", "python-handoff", name, "expect.json"),
                new JSONObject().put("files", order).put("shown", shown == null ? JSONObject.NULL : values).toString(1), StandardCharsets.UTF_8);
    }

    private static void refusals() {
        String streamed = PythonHandoff.refusal(true, List.of());
        expect("a Helioviewer layer's refusal names the tab it came from and the three FITS sources by their titles",
                List.of(ImageDialog.TAB_HV, ImageDialog.TAB_VSO, ImageDialog.TAB_DIRECT, ImageDialog.TAB_LIBRARY).stream().allMatch(streamed::contains));
        expect("and the layer's own FITS button", streamed.contains("press the FITS button"));
        String local = PythonHandoff.refusal(false, List.of(URI.create("file:/tmp/a%20b.JP2")));
        expect("a local JPEG 2000 file's refusal names the sources, and not the button that layer lacks",
                local.contains("JPEG 2000") && local.contains(ImageDialog.TAB_VSO) && !local.contains("FITS button"));
        String remote = PythonHandoff.refusal(false, List.of(URI.create("https://example.invalid/a.fits")));
        expect("a layer still downloading is told to try again when it has finished", remote.contains("still loading") && !remote.contains("JPEG 2000 pictures"));
    }

    private static void movie() throws Exception {
        File a = plain("a.fits", 100, "2026-01-01T00:00:00"), b = plain("b.fits", 200, "2026-01-01T00:10:00"), c = plain("c.fits", 300, "2026-01-01T00:20:00");
        File undated = plain("undated.fits", 400, null);
        JSONObject m = export("movie", List.of(c, undated, a, b), PythonHandoff.Shown.AS_SERVED);
        List<String> order = List.of("a_phys.fits", "b_phys.fits", "c_phys.fits", "undated_phys.fits");
        expect("the manifest lists the frames in time order, an undated one last (got " + names(m) + ")", order.equals(names(m)));
        expect("and gives each its time", "2026-01-01T00:10:00Z".equals(m.getJSONArray("files").getJSONObject(1).optString("time")));
        String py = FitsExport.snippet(Path.of("x"), m);
        expect("the code loops over every frame", py.contains("for frame in manifest[\"files\"]:  # all 4 frames"));
        expect("and says nothing of a background", !py.contains("background") && !py.contains("shown"));
        expect("the message says nothing of a background either", !PythonHandoff.done(Path.of("x"), m, "").contains("background"));
        expectFile("movie", order, null);

        m = export("single", List.of(a), PythonHandoff.Shown.AS_SERVED);
        py = FitsExport.snippet(Path.of("x"), m);
        expect("one frame is opened by name, with no loop", py.contains("a_phys.fits\")") && !py.contains("for ") && !py.contains("json.loads"));
        expectFile("single", List.of("a_phys.fits"), null);
    }

    private static void background() throws Exception {
        File late = lasco("late.fts", 2000, "03:30:00.000", 20.), early = lasco("early.fts", 1000, "03:10:00.000", 10.), dark = lasco("dark.fts", 900, "03:20:00.000", null);
        File bkg = write("bkg.fts", 500, "DETECTOR", "C3", "FILTER", "Clear", "POLAR", "Clear", "DATE-OBS", "2026-01-01T00:00:00", "EXPTIME", 10., "OFFSET", 100.);
        LascoBackground.Choice choice = new LascoBackground.Choice(LascoBackground.Mode.LOCAL_FILE, bkg.getPath(), "");
        List<File> sources = List.of(late, dark, early);

        Path plainOut = dir.resolve("plain");
        JSONObject served = FitsExport.export(sources, plainOut, SESSION, n -> {});
        JSONObject m = export("lasco", sources, new PythonHandoff.Shown(choice, null));
        Path out = Path.of("extra", "test-classes", "python-handoff", "lasco").toAbsolutePath();
        List<String> order = List.of("early_phys.fits", "dark_phys.fits", "late_phys.fits");
        expect("LASCO frames are ordered by TIME-OBS, which their DATE-OBS leaves out (got " + names(m) + ")", order.equals(names(m)));

        boolean same = true;
        for (String name : order)
            same &= java.util.Arrays.deepEquals(pixels(plainOut.resolve(name)), pixels(out.resolve(name)));
        expect("the exported frames hold the same values whether or not a background is written beside them", same);
        expect("with nothing taken off on screen, no background is written or named", !Files.exists(plainOut.resolve("backgrounds")) && !served.has("backgrounds"));

        float[] drawn = null;
        for (int k : new int[]{0, 2}) {
            JSONObject entry = m.getJSONArray("files").getJSONObject(k);
            double[][] file = pixels(out.resolve(entry.getString("file"))), taken = pixels(out.resolve(entry.getString("background")));
            FITSData decoded = FITSImage.readData(k == 0 ? early : late, 0, true, choice);
            drawn = (float[]) decoded.pixels();
            double worst = 0;
            for (int j = 0; j < SIZE; j++)
                for (int i = 0; i < SIZE; i++)
                    worst = Math.max(worst, Math.abs(file[j][i] / entry.getDouble("exptime") - taken[j][i] - drawn[j * SIZE + i]));
            expect(entry.getString("file") + ": file / exptime - background is what Studio draws (worst difference " + worst + " DN/s)",
                    decoded.background().subtracted() && worst < 1e-4);
        }
        JSONObject noTime = m.getJSONArray("files").getJSONObject(1);
        expect("a frame with no exposure time, which Studio leaves as served, gets none and a warning says why",
                !noTime.has("background") && m.getJSONArray("warnings").toString().contains("dark_phys.fits: no exposure time"));
        JSONObject disk = new JSONObject(Files.readString(out.resolve("manifest.json")));
        expect("manifest.json on disk names the backgrounds and says what they are", disk.getJSONArray("files").getJSONObject(0).has("background")
                && disk.getString("backgrounds").contains("exptime"));
        String py = FitsExport.snippet(out, m), said = PythonHandoff.done(out, m, "");
        expect("the code says m is not the picture and takes the background off under another name",
                py.contains("m is not the picture") && py.contains("shown = m.data / frame[\"exptime\"]"));
        expect("the message says the files will not look like the picture, and why", said.contains("will not look like the picture")
                && said.contains("2 of the 3 frames") && said.contains("backgrounds folder"));
        expectFile("lasco", order, drawn);

        m = export("lasco-single", List.of(late), new PythonHandoff.Shown(choice, null));
        expectFile("lasco-single", List.of("late_phys.fits"), drawn);

        m = export("lasco-refused", List.of(late), new PythonHandoff.Shown(new LascoBackground.Choice(LascoBackground.Mode.LOCAL_FILE, "", ""), null));
        expect("a background that cannot be had is a warning, and the frame is still exported", m.getJSONArray("warnings").toString().contains("No file chosen")
                && Files.isRegularFile(Path.of("extra", "test-classes", "python-handoff", "lasco-refused", "late_phys.fits")) && !m.has("backgrounds"));
        expectFile("lasco-refused", List.of("late_phys.fits"), null);

        m = export("own", List.of(plain("own.fits", 100, "2026-01-01T00:00:00")), new PythonHandoff.Shown(null, "mine.fits"));
        expect("a background of the user's own on another layer is named in the code, the message and the warnings",
                FitsExport.snippet(out, m).contains("(mine.fits)") && PythonHandoff.done(out, m, "").contains("(mine.fits)")
                        && m.getJSONArray("warnings").toString().contains("mine.fits"));
        expectFile("own", List.of("own_phys.fits"), null);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-handoff-home").toString()); // no settings of Gilly's are read
        dir = Files.createTempDirectory("hfs-handoff");
        refusals();
        movie();
        background();
        if (failures > 0) {
            System.out.println("PythonHandoffCheck: " + failures + " failed");
            System.exit(1);
        }
        System.out.println("PythonHandoffCheck: all passed");
        System.exit(0); // the SourceIdentity worker thread
    }
}
