package org.helioviewer.jhv.io;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import org.helioviewer.jhv.app.Platform;

/**
 * Feedback #41: 752 LASCO frames took minutes to load while the background server was unreachable.
 * Every decoder queued behind the first failed fetch used to repeat it. Here the server answers 503
 * after a pause, eight decoders ask at once, and the server must be asked once, then not again while
 * the back-off lasts.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.io.LascoBackgroundBackoffCheck
 */
public final class LascoBackgroundBackoffCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-lascobg").toString());
        Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            try {
                Thread.sleep(400);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            LascoBackground.resetForCheck("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            AtomicInteger unavailable = new AtomicInteger(), other = new AtomicInteger();
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Thread t = new Thread(() -> {
                    try {
                        LascoBackground.perSecond("C3", "Clear", "Clear", 1_700_000_000_000L, 100);
                        other.incrementAndGet();
                    } catch (LascoBackground.Unavailable e) {
                        unavailable.incrementAndGet();
                    } catch (RuntimeException e) {
                        other.incrementAndGet();
                    }
                });
                threads.add(t);
                t.start();
            }
            for (Thread t : threads)
                t.join(20_000);
            expect("all 8 decoders were told the background is unavailable (" + unavailable + ")", unavailable.get() == 8 && other.get() == 0);
            expect("the server was asked once, not once per decoder (" + requests + ")", requests.get() == 1);
            try {
                LascoBackground.perSecond("C3", "Clear", "Clear", 1_700_000_000_000L, 100);
            } catch (LascoBackground.Unavailable e) {
                // expected
            }
            expect("a later frame during the back-off does not ask again (" + requests + ")", requests.get() == 1);
        } finally {
            LascoBackground.resetForCheck(null);
            server.stop(0);
        }
        System.exit(failures == 0 ? 0 : 1);
    }
}
