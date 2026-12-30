package org.helioviewer.jhv.io;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;

import org.helioviewer.jhv.app.Platform;

import nom.tam.fits.Fits;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.util.FitsOutputStream;

/**
 * NRL's STEREO backgrounds against a local server with NRL's folder layout: which file a frame gets,
 * the blend, and that the result is in the raw frame's own values. The header values are those of
 * real frames of 21 September 2025; the images are made up.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.io.StereoBackgroundCheck
 */
public final class StereoBackgroundCheck {

    private static int failures;
    private static final List<String> asked = new CopyOnWriteArrayList<>();
    private static volatile int status = 200;
    private static final String COR1_IP = " 41 61 71  1 76  3 50  3 50  1106 97  0  0  0  0  0  0  0  0";
    private static final String COR2_IP = " 41 61 62 63 64 65 71 72 73 74 75 76130 93  0  0  0  0  0  0";

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static byte[] background(int size, float value, double ipsum) throws Exception {
        float[][] data = new float[size][size];
        for (float[] row : data)
            java.util.Arrays.fill(row, value);
        ImageHDU hdu = (ImageHDU) Fits.makeHDU(data);
        hdu.getHeader().addValue("EXPTIME", 1.0, "");
        hdu.getHeader().addValue("IPSUM", ipsum, "");
        hdu.getHeader().addValue("OFFSETCR", 2065.0, "");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (Fits fits = new Fits(); FitsOutputStream out = new FitsOutputStream(bytes)) {
            fits.addHDU(hdu);
            fits.write(out);
        }
        return bytes.toByteArray();
    }

    private static Header frame(String detector, String date, double polar, String program, double exposure, double bias, double ipsum, String ip) throws Exception {
        Header h = Fits.makeHDU(new float[2][2]).getHeader();
        h.addValue("OBSRVTRY", "STEREO_A", "");
        h.addValue("DETECTOR", detector, "");
        h.addValue("BUNIT", "DN", "");
        h.addValue("DATE-AVG", date, "");
        h.addValue("POLAR", polar, "");
        h.addValue("SEB_PROG", program, "");
        h.addValue("EXPTIME", exposure, "");
        h.addValue("BIASMEAN", bias, "");
        h.addValue("OFFSETCR", 0.0, "");
        h.addValue("IPSUM", ipsum, "");
        h.addValue("DIV2CORR", detector.equals("COR2"), "");
        h.addValue("IP_00_19", ip, "");
        return h;
    }

    private static String refused(Header h) {
        try {
            StereoBackground.resolve(h, 8, 8);
            return "";
        } catch (LascoBackground.Refused e) {
            return e.getMessage();
        }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-stereobg").toString());
        Platform.init();
        Directories.createCacheDirs();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            asked.add(path);
            byte[] body = null;
            try {
                if (path.endsWith("/202509/"))
                    body = ("<a href=\"mc1A_p000_250912.fts\">x</a> <a href=\"mc1A_p000_250922.fts\">x</a> <a href=\"mc1A_p120_250922.fts\">x</a> "
                            + "<a href=\"mc2A_dbDF_250917.fts\">x</a> <a href=\"mc2A_dbTB_250917.fts\">x</a> <a href=\"mc2A_dbTB_250924.fts\">x</a>").getBytes();
                else if (path.endsWith("/202305/"))
                    body = "<a href=\"mc1A_p000_230510.fts\">x</a>".getBytes();
                else if (path.contains("mc1A"))
                    body = background(8, path.contains("250922") ? 200 : 100, 3);
                else if (path.contains("mc2A_dbTB"))
                    body = background(4, 50, 1);
            } catch (Exception e) {
                throw new java.io.IOException(e);
            }
            int code = status != 200 ? status : body == null ? 404 : 200;
            byte[] answer = code == 200 ? body : ("<title>" + code + "</title>").getBytes();
            exchange.sendResponseHeaders(code, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        try {
            StereoBackground.resetForCheck(base);
            expect("COR1's onboard divisions: halved twice, quartered twice", StereoBackground.onboardFactor(COR1_IP, false, 3) == 64);
            expect("the same with the leading space lost", StereoBackground.onboardFactor(COR1_IP.trim(), false, 3) == 64);
            expect("COR2's: none", StereoBackground.onboardFactor(COR2_IP, true, 1) == 1);

            Header cor1 = frame("COR1", "2025-09-17T12:00:00.000", 0, "NORMAL", 1.4036, 1344.42, 3, COR1_IP);
            float[] got = StereoBackground.resolve(cor1, 8, 8).perSecond();
            // halfway between 100 and 200 DN/s; with no light at all this frame would read 1344.42 x 16 / 64 = 336.1, as its masked corners do
            expect("COR1: halfway between the two, in the frame's raw DN: " + got[9], Math.abs(got[9] - (150 * 1.4036 + 1344.42 * 16) / 64) < 1e-2);
            expect("of its own polarizer angle", asked.stream().anyMatch(p -> p.endsWith("mc1A_p000_250912.fts")) && asked.stream().noneMatch(p -> p.contains("p120")));
            int before = asked.size();
            StereoBackground.resolve(cor1, 8, 8);
            expect("the next frame asks the server for nothing", asked.size() == before);

            Header cor2 = frame("COR2", "2025-09-21T16:03:38.014", 1001, "DOUBLE", 36, 4130, 1, COR2_IP);
            got = StereoBackground.resolve(cor2, 8, 8).perSecond();
            expect("COR2 at 36 s: the double-exposure background enlarged and scaled: " + got[20], got.length == 64 && Math.abs(got[20] - (50 * 36 + 4130)) < 1e-2);
            expect("never the deep field series, which is in other units", asked.stream().noneMatch(p -> p.contains("dbDF")));

            Header moved = frame("COR1", "2023-05-20T00:00:00.000", 0, "NORMAL", 1.4, 1344, 3, COR1_IP);
            expect("a background from before a repointing is not used", refused(moved).contains("30 days"));
            cor2.addValue("BUNIT", "MSB", "");
            expect("a calibrated frame is refused", refused(cor2).contains("MSB"));
            cor1.addValue("DETECTOR", "EUVI", "");
            expect("so is an instrument with none", refused(cor1).startsWith("No archive"));

            float[] ramp = {0, 1, 2, 3, 0, 1, 2, 3, 0, 1, 2, 3, 0, 1, 2, 3};
            expect("reducing averages", java.util.Arrays.equals(StereoBackground.resize(ramp, 4, 4, 2, 2), new float[]{.5f, 2.5f, .5f, 2.5f}));
            expect("enlarging keeps pixel centres in place", StereoBackground.resize(ramp, 4, 4, 8, 8)[3] == 1.25f);

            float[] tall = {0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3};
            expect("both hold down the columns too", java.util.Arrays.equals(StereoBackground.resize(tall, 4, 4, 2, 2), new float[]{.5f, .5f, 2.5f, 2.5f})
                    && StereoBackground.resize(tall, 4, 4, 8, 8)[3 * 8] == 1.25f);

            StereoBackground.resetForCheck(base + "down/");
            status = 503;
            Header again = frame("COR1", "2025-09-17T12:00:00.000", 0, "NORMAL", 1.4036, 1344.42, 3, COR1_IP);
            before = asked.size();
            int unavailable = 0;
            for (int i = 0; i < 3; i++)
                try {
                    StereoBackground.resolve(again, 8, 8);
                } catch (LascoBackground.Unavailable e) {
                    unavailable++;
                }
            expect("an unwell server is unavailable, not \"no background\", and is asked once", unavailable == 3 && asked.size() == before + 1);
        } finally {
            server.stop(0);
        }
        System.out.println(failures == 0 ? "StereoBackgroundCheck: PASS" : "StereoBackgroundCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private StereoBackgroundCheck() {}
}
