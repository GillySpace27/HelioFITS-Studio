package org.helioviewer.jhv.activity;

import java.awt.EventQueue;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.UnaryOperator;

import org.helioviewer.jhv.activity.HealthRules.Finding;
import org.helioviewer.jhv.activity.HealthRules.Level;
import org.helioviewer.jhv.activity.HealthRules.Row;

import okhttp3.OkHttpClient;
import okhttp3.Request;

/**
 * The health timelines (docs/health-timelines.md): each trouble, fed to the rules as readings, is named and
 * no other is, a missing number is never a trouble, and the recorder sees what the footer's lights could not:
 * a download's bytes while they arrive, a server that has gone quiet, and a window that has stopped answering.
 */
public final class HealthCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    /** Readings under construction: a well machine playing a movie, changed by one trouble at a time. */
    private static final class B {
        double window = 12, fps = 20, ask = 20, cpu = 0.2, all = 0.3, heap = 0.4, gc = 0.01, memory = 0.6, upload = 5, replaced, gpu = Double.NaN, net, read, written, free = 400;
        int open, decodes;
        String work = "", detail = "";

        Health at(int second) {
            return new Health(1_000_000L + second * 1000L, window, fps, ask, cpu, all, heap, gc, memory, upload, replaced, gpu, net, open, read, written, decodes, free, work, detail);
        }

        B stopped() {
            fps = ask = Double.NaN;
            return this;
        }
    }

    /** Five minutes, well until {@code from} seconds before the end. */
    private static List<Health> story(int from, UnaryOperator<B> trouble) {
        List<Health> out = new ArrayList<>();
        for (int i = 0; i < HealthRecorder.SECONDS; i++)
            out.add((i < HealthRecorder.SECONDS - from ? new B() : trouble.apply(new B())).at(i));
        return out;
    }

    private static Finding first(List<Health> h) {
        return HealthRules.judge(h).getFirst();
    }

    private static void named(String what, List<Health> h, Level level, Row row, String says) {
        List<Finding> all = HealthRules.judge(h);
        Finding f = all.getFirst();
        expect(what + ": " + f.title() + " | " + f.detail(), all.size() == 1 && f.level() == level && f.row() == row && (f.title() + ' ' + f.detail()).contains(says));
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-health").toString());
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createPersistentDirs();

        rules();
        edges();
        download();
        frozenWindow();
        machine();

        System.out.println(failures == 0 ? "HealthCheck: ok" : "HealthCheck: " + failures + " FAIL");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void rules() {
        named("a well machine", story(0, b -> b), Level.OK, Row.WORK, "All well");
        named("a server that has gone quiet", story(60, b -> {
            b.stopped().open = 4;
            b.work = "Loading LASCO C3";
            return b;
        }), Level.LOOK, Row.NETWORK, "nothing for 1 min");
        named("a slow download is not a quiet one", story(60, b -> {
            b.stopped().open = 4;
            b.net = 0.35;
            b.work = "Loading LASCO C3";
            b.detail = "Downloading 31 of 97 frames";
            return b;
        }), Level.INFO, Row.NETWORK, "31 of 97");
        named("decoding behind", story(60, b -> {
            b.fps = 6;
            b.decodes = 4;
            b.cpu = 0.8;
            b.all = 0.9;
            return b;
        }), Level.LOOK, Row.CPU, "decoding can't keep up");
        named("another program", story(60, b -> {
            b.fps = 8;
            b.decodes = 4;
            b.cpu = 0.1;
            b.all = 0.97;
            return b;
        }), Level.LOOK, Row.CPU, "another program");
        named("graphics memory", story(60, b -> {
            b.fps = 7;
            b.upload = b.replaced = 900;
            return b;
        }), Level.LOOK, Row.GRAPHICS, "graphics memory");
        named("a slow movie nothing explains", story(60, b -> {
            b.fps = 7;
            return b;
        }), Level.LOOK, Row.MOVIE, "Nothing measured here explains it");
        named("Java memory", story(60, b -> {
            b.heap = 0.94;
            b.gc = 0.3;
            b.fps = 9;
            return b;
        }), Level.ACT, Row.MEMORY, "94% full");
        named("the disk, with how long is left", story(60, b -> {
            b.free = 3.1;
            b.written = 20;
            return b;
        }), Level.LOOK, Row.SPACE, "fills it in about 2 min 35 s");
        named("the disk below what Studio needs", story(60, b -> {
            b.free = 2;
            return b;
        }), Level.ACT, Row.SPACE, "2.0 GB");
        named("an export that stands still", story(70, b -> {
            b.stopped().cpu = 0.01;
            b.work = Health.EXPORT;
            b.detail = "Encoding movie: 412 of 900 frames";
            return b;
        }), Level.LOOK, Row.WORK, "1 min 10 s");
        List<Health> froze = new ArrayList<>(story(0, b -> b));
        for (int i = 0; i < 14; i++) {
            B b = new B();
            b.window = 1000 * (i + 1);
            b.gc = 0.8;
            froze.set(230 + i, b.at(230 + i));
        }
        named("a window that froze and came back", froze, Level.LOOK, Row.WINDOW, "froze for 14 s, 56 s ago");
        expect("and what went with it", first(froze).detail().contains("Clearing Java memory took 80%"));
        List<Finding> two = HealthRules.judge(story(60, b -> {
            b.free = 3;
            b.heap = 0.95;
            return b;
        }));
        expect("two troubles are both told, the worse one first", two.size() == 2 && two.getFirst().row() == Row.MEMORY && two.getLast().row() == Row.SPACE);
    }

    private static void edges() {
        expect("no readings is not a trouble", first(List.of()).level() == Level.OK);
        B none = new B().stopped();
        none.window = none.cpu = none.all = none.heap = none.gc = none.memory = none.upload = none.replaced = none.net = none.read = none.written = none.free = Double.NaN;
        expect("numbers a system does not give are never a trouble", first(List.of(none.at(1))).level() == Level.OK);
        boolean calm = true;
        for (Row r : Row.values())
            calm &= HealthRules.severity(r, none.at(1)) == 0;
        expect("nor are they coloured as one", calm);
        expect("a server quiet for 14 s is not reported yet", first(story(14, b -> {
            b.stopped().open = 1;
            return b;
        })).level() == Level.OK);
        expect("a movie slow for 9 s is not reported yet", first(story(9, b -> {
            b.fps = 5;
            return b;
        })).level() == Level.OK);
        expect("nor is one at 81% of its rate", first(story(60, b -> {
            b.fps = 16.2;
            return b;
        })).level() == Level.OK);
        expect("a movie being exported may play slowly", first(story(60, b -> {
            b.fps = 3;
            b.work = Health.EXPORT;
            b.detail = "Recording movie: frame 7";
            return b;
        })).level() == Level.OK);
        expect("closing a movie file has no count, so it is never stuck", first(story(100, b -> {
            b.stopped().cpu = 0;
            b.work = Health.EXPORT;
            b.detail = "Writing the movie file";
            return b;
        })).level() == Level.OK);
        expect("an export that computes is not stuck", first(story(100, b -> {
            b.stopped().cpu = 0.5;
            b.work = Health.EXPORT;
            b.detail = "Encoding movie: 412 of 900 frames";
            return b;
        })).level() == Level.OK);
        expect("a large disk with 9% free is fine", first(story(60, b -> {
            b.free = 360;
            return b;
        })).level() == Level.OK);
        for (int i = 0; i < HealthRecorder.SECONDS + 5; i++)
            HealthRecorder.add(new B().at(i));
        expect("five minutes are kept, the oldest dropped", HealthRecorder.history().size() == HealthRecorder.SECONDS && HealthRecorder.history().getFirst().timeMillis() == 1_005_000L);
    }

    /** Through the interceptor and listener NetClientRemote uses: 40 kB, a pause, 40 kB. */
    private static void download() throws Exception {
        CountDownLatch half = new CountDownLatch(1), go = new CountDownLatch(1);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread.ofPlatform().daemon().start(() -> {
                try (Socket s = server.accept()) {
                    s.getInputStream().read(new byte[4096]);
                    OutputStream out = s.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 80000\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    out.write(new byte[40000]);
                    out.flush();
                    half.countDown();
                    go.await();
                    out.write(new byte[40000]);
                    out.flush();
                } catch (java.io.IOException | InterruptedException e) {
                    System.out.println("  (server) " + e);
                }
            });
            OkHttpClient client = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).eventListenerFactory(NetActivity.OKHTTP).addNetworkInterceptor(NetActivity.COUNT).build();
            long before = Activity.netBytesTotal();
            int[] got = {0};
            Thread reader = Thread.ofPlatform().start(() -> {
                try (var r = client.newCall(new Request.Builder().url("http://127.0.0.1:" + server.getLocalPort() + "/").build()).execute()) {
                    got[0] = r.body().bytes().length;
                } catch (java.io.IOException e) {
                    System.out.println("  (client) " + e);
                }
            });
            half.await();
            for (int i = 0; i < 100 && Activity.netBytesTotal() - before < 40000; i++)
                Thread.sleep(20);
            expect("half of a download counts while the rest is outstanding", Activity.netBytesTotal() - before == 40000);
            expect("and the request is open", Activity.level(Activity.Kind.NET) == 1);
            HealthRecorder.tick(() -> Health.Facts.NONE);
            Thread.sleep(50);
            HealthRecorder.tick(() -> Health.Facts.NONE);
            expect("a reading taken now is waiting", HealthRecorder.history().getLast().waiting());
            go.countDown();
            reader.join();
            expect("the whole body arrives and is counted once", got[0] == 80000 && Activity.netBytesTotal() - before == 80000);
            expect("and nothing is open after it", Activity.level(Activity.Kind.NET) == 0);
            client.connectionPool().evictAll();
        }
    }

    private static void frozenWindow() throws Exception {
        Health.Facts movie = new Health.Facts(19.5, 20, "Loading AIA 171", "Downloading 3 of 9 frames");
        CountDownLatch thaw = new CountDownLatch(1), stuck = new CountDownLatch(1);
        EventQueue.invokeAndWait(() -> { });
        EventQueue.invokeLater(() -> {
            stuck.countDown();
            try {
                thaw.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        stuck.await();
        HealthRecorder.tick(() -> movie);
        Thread.sleep(300);
        HealthRecorder.tick(() -> movie); // on this thread: it must not wait for the event thread
        double silent = HealthRecorder.history().getLast().window();
        expect("a window that does not answer is recorded while it is stuck, " + Math.round(silent) + " ms", silent >= 290);
        thaw.countDown();
        EventQueue.invokeAndWait(() -> { });
        HealthRecorder.tick(() -> movie);
        Health after = HealthRecorder.history().getLast();
        expect("its whole silence is kept once it answers, " + Math.round(after.window()) + " ms", after.window() >= silent);
        expect("and so is what only the event thread knows", after.fps() == 19.5 && after.work().equals("Loading AIA 171"));
        EventQueue.invokeAndWait(() -> { });
        HealthRecorder.tick(() -> movie);
        expect("then it answers quickly again, " + HealthRecorder.history().getLast().window() + " ms", HealthRecorder.history().getLast().window() < silent);
    }

    private static void machine() {
        long total = org.helioviewer.jhv.app.MemoryBudget.physical(), available = Machine.availableMemory();
        expect("available memory is between nothing and all of it: " + (available >> 20) + " of " + (total >> 20) + " MiB", available > 0 && available <= total);
        expect("macOS and Linux are asked for available memory, not free memory", Machine.knowsAvailable() || org.helioviewer.jhv.app.Platform.isWindows());
        long free = ((com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean()).getFreeMemorySize();
        System.out.println("       (Java calls " + (free >> 20) + " MiB free)");
        expect("ioreg's load is read", Machine.parseIoreg("  \"PerformanceStatistics\" = {\"Device Utilization %\"=53,\"Tiler Utilization %\"=9}") == 0.53);
        expect("nvidia-smi's load is read", Machine.parseNvidia("41\n") == 0.41);
        expect("neither tool's silence is a number", Double.isNaN(Machine.parseIoreg("")) && Double.isNaN(Machine.parseNvidia("NVIDIA-SMI has failed")));
        Health h = HealthRecorder.history().getLast();
        expect("a real reading has Studio within the whole computer: " + h, h.cpu() >= 0 && h.cpu() <= h.cpuAll() && h.cpuAll() <= 1 && h.memory() >= 0 && h.memory() < 1);
    }

}
