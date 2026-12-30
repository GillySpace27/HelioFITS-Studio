package org.helioviewer.jhv.io;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import com.sun.net.httpserver.HttpServer;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.time.TimeUtils;

/**
 * An error from the VSO is reported as an error, never as "no files in the selected time range".
 * A server of this check's own answers with an error page, a page that is not SOAP, a SOAP fault and
 * an honest empty answer; then a three-day query loses some or all of its days.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.io.VsoErrorAnswerCheck
 */
public final class VsoErrorAnswerCheck {

    private static final String EMPTY = "<soap:Envelope><soap:Body><QueryResponse/></soap:Body></soap:Envelope>";
    private static final String FAULT = "<soap:Envelope><soap:Body><soap:Fault><faultstring>bad detector</faultstring></soap:Fault></soap:Body></soap:Envelope>";

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-vsoerror").toString());
        Platform.init();
        Directories.createCacheDirs();

        expect("a 503 error page is an error", thrownBy(503, "<html>Service Unavailable</html>").contains("answered with an error"));
        expect("a 200 page that is not SOAP is an error", thrownBy(200, "<html>Down for maintenance</html>").contains("answered with an error"));
        expect("a SOAP fault under a 500 keeps the archive's own words", thrownBy(500, FAULT).contains("bad detector"));
        expect("an empty SOAP answer is an answer", thrownBy(200, EMPTY).isEmpty());

        long start = TimeUtils.parse("2026-01-01T00:00:00");
        FitsRequest threeDays = new FitsRequest(FitsRequest.Archive.VSO, "COR2", "secchi", "", 0, start, start + 3 * TimeUtils.DAY_IN_MILLIS);
        expect("every day failing is a failure", failed(threeDays, day -> {
            throw new IOException("down");
        }));
        expect("no files on two days and a failure on the third is a failure", failed(threeDays, day -> {
            if (day.startTime() == start)
                throw new IOException("down");
            return List.of();
        }));
        expect("no files on any day is an empty answer", VsoClient.queryChunked(threeDays, day -> List.of()).isEmpty());
        expect("one day lost out of three leaves the other two", VsoClient.queryChunked(threeDays, day -> {
            if (day.startTime() == start)
                throw new IOException("down");
            return List.of(new VsoClient.Record("/x.fts", "SDAC", day.startTime()));
        }).size() == 2);

        if (failures > 0)
            System.exit(1);
    }

    /** The message of the exception a query ends in when the server answers this, or "" when it ends in none. */
    private static String thrownBy(int status, String answer) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            VsoClient.post(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), "<query/>");
            return "";
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        } finally {
            server.stop(0);
        }
    }

    private static boolean failed(FitsRequest request, VsoClient.DayQuery archive) {
        try {
            VsoClient.queryChunked(request, archive);
            return false;
        } catch (Exception e) {
            return "down".equals(e.getMessage());
        }
    }

    private VsoErrorAnswerCheck() {}
}
