package org.helioviewer.jhv.layers;

import java.awt.EventQueue;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.io.DataSources;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.View;

import org.json.JSONObject;

/**
 * A Helioviewer (JPEG 2000) layer opened by one Studio opens in another without downloading its frames,
 * and with the server gone. Each Studio is a process of its own with a home of its own, and loads the
 * layer the way a session or an export record does: from its request. The Helioviewer server is made up,
 * on this computer: it answers getJPX and speaks enough JPIP to send three frames, each made of the data
 * bins a real server sent for a LASCO C2 frame.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.layers.JpipReopenCheck
 */
public final class JpipReopenCheck {

    private static final int FRAMES = 3;
    private static final Path FIXTURE = Path.of("extra", "test", "j2k", "lasco-c2-jpip-bins.bin");
    private static final long START = TimeUtils.parse("2026-10-23T15:00:00"), END = TimeUtils.parse("2026-10-23T16:00:00");

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    // ---- the made-up server ----------------------------------------------------------------------

    private static final class Server implements AutoCloseable {
        final ServerSocket listener = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        final AtomicInteger movies = new AtomicInteger(), sessions = new AtomicInteger(), frames = new AtomicInteger();
        volatile boolean streams = true;

        Server() throws IOException {
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Socket s = listener.accept();
                        Thread.ofVirtual().start(() -> serve(s));
                    }
                } catch (IOException e) {
                    // closed
                }
            });
        }

        int port() {
            return listener.getLocalPort();
        }

        private void serve(Socket socket) {
            try (socket; BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))) {
                String request;
                while ((request = in.readLine()) != null) {
                    for (String line = in.readLine(); line != null && !line.isEmpty(); line = in.readLine()) {
                        // headers
                    }
                    if (request.contains("getJPX")) {
                        movies.incrementAndGet();
                        byte[] json = new JSONObject().put("uri", "jpip://127.0.0.1:" + port() + "/movie.jpx").toString().getBytes(StandardCharsets.UTF_8);
                        reply(socket, "application/json", "Connection: close\r\n", json);
                        return;
                    }
                    if (!streams || request.contains("cclose"))
                        return;
                    if (request.contains("cnew=")) {
                        sessions.incrementAndGet();
                        reply(socket, "image/jpp-stream", "JPIP-cnew: cid=1,transport=http,path=jpip\r\n", END_OF_WINDOW);
                    } else if (request.contains("metareq="))
                        reply(socket, "image/jpp-stream", "", concat(metadata(), END_OF_WINDOW));
                    else {
                        int frame = Integer.parseInt(request.replaceFirst(".*stream=(\\d+).*", "$1"));
                        if (!request.contains("fsiz=64,64")) // that one is part of opening the session
                            frames.incrementAndGet();
                        reply(socket, "image/jpp-stream", "", concat(frame(frame), END_OF_WINDOW));
                    }
                }
            } catch (IOException e) {
                // the client went away
            }
        }

        private static void reply(Socket socket, String type, String headers, byte[] body) throws IOException {
            socket.getOutputStream().write(concat(("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\n" + headers + "Content-Length: " + body.length + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII), body));
        }

        @Override
        public void close() throws IOException {
            listener.close();
        }
    }

    private static final int[] WIRE = {0, 2, 4, 6, 8}; // precinct, tile header, tile, main header, metadata
    private static final byte[] END_OF_WINDOW = {0, 2, 0};

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts)
            out.writeBytes(p);
        return out.toByteArray();
    }

    private static byte[] vbas(long value) {
        byte[] out = {(byte) (value & 0x7F)};
        for (value >>>= 7; value != 0; value >>>= 7)
            out = concat(new byte[]{(byte) (0x80 | value & 0x7F)}, out);
        return out;
    }

    /** One whole data bin as a JPP-stream message, its class and codestream spelt out. */
    private static byte[] message(int wireClass, long frame, long id, long offset, byte[] data, boolean last) {
        byte[] first = {(byte) (0x60 | (last ? 0x10 : 0))};
        if (id < 16)
            first[0] |= (byte) id;
        else
            throw new IllegalArgumentException("bin " + id);
        return concat(first, vbas(wireClass), vbas(frame), vbas(offset), vbas(data.length), data);
    }

    private static byte[] frame(int frame) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataInputStream in = new DataInputStream(Files.newInputStream(FIXTURE))) {
            while (in.available() > 0) {
                int klass = in.readInt();
                in.readLong();
                long id = in.readLong(), offset = in.readLong();
                byte[] data = new byte[in.readInt()];
                in.readFully(data);
                boolean last = in.readBoolean();
                if (klass != 4) // that server's own metadata: this one has three frames, below
                    out.writeBytes(message(WIRE[klass], frame, id, offset, data, last));
            }
        }
        return out.toByteArray();
    }

    private static byte[] box(String type, byte[]... content) {
        byte[] body = concat(content);
        return concat(new byte[]{(byte) (body.length + 8 >>> 24), (byte) (body.length + 8 >>> 16), (byte) (body.length + 8 >>> 8), (byte) (body.length + 8)},
                type.getBytes(StandardCharsets.ISO_8859_1), body);
    }

    private static byte[] metadata() {
        byte[] boxes = concat(box("jP  ", new byte[]{0x0D, 0x0A, (byte) 0x87, 0x0A}), box("ftyp", "jpx \0\0\0\0jpx ".getBytes(StandardCharsets.ISO_8859_1)));
        for (int i = 0; i < FRAMES; i++)
            boxes = concat(boxes, box("asoc", box("nlst", new byte[]{1, 0, 0, (byte) i}), box("xml ", ("<meta>\n<fits>\n<DATE-OBS>2026-10-23T15:3" + i
                    + ":00</DATE-OBS>\n<INSTRUME>LASCO</INSTRUME>\n<DETECTOR>C2</DETECTOR>\n<TELESCOP>SOHO</TELESCOP>\n<NAXIS1>1024</NAXIS1>\n<NAXIS2>1024</NAXIS2>\n"
                    + "<CDELT1>11.9</CDELT1>\n<CDELT2>11.9</CDELT2>\n<CRPIX1>512</CRPIX1>\n<CRPIX2>512</CRPIX2>\n</fits>\n</meta>").getBytes(StandardCharsets.UTF_8))));
        return message(8, 0, 0, 0, boxes, true);
    }

    // ---- one Studio ------------------------------------------------------------------------------

    /** Load the layer and wait for its frames; prints what came of it. */
    private static void studio(String... args) throws Exception {
        Platform.init();
        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        Files.writeString(Path.of(Directories.SETTINGS.getPath(), "sources.json"), new JSONObject().put("org.helioviewer.jhv.source.image",
                new org.json.JSONArray().put(new JSONObject().put("name", "TEST").put("label", "Test").put("api", "http://127.0.0.1:" + args[0] + "/"))).toString());
        DataSources.initSources();
        AppInit.loadSpice(); // a view's metadata asks where Earth is

        CompletableFuture<View> loaded = new CompletableFuture<>();
        ImageLayerLoader loader = new ImageLayerLoader(new ImageProcessingSettings(() -> {}), loaded::complete, v -> {}, () -> loaded.complete(null), s -> {}, f -> {}, () -> {});
        EventQueue.invokeAndWait(() -> loader.load(new APIRequest("TEST", 4, START, END, Integer.parseInt(args[1]))));
        View view = loaded.get(30, TimeUnit.SECONDS);
        if (view == null) {
            System.out.println("NOT LOADED");
            return;
        }
        int complete = 0;
        for (int i = 0; i < 100 && complete < FRAMES; i++) {
            if (i % 20 == 0) // as the canvas does while the frames come in
                EventQueue.invokeAndWait(() -> view.decode(Sun.StartEarth, 1, 1, null));
            Thread.sleep(50);
            complete = 0;
            for (int f = 0; f <= view.getMaximumFrameNumber(); f++)
                complete += view.getFrameCompletion(f) != null && view.getFrameCompletion(f).get() ? 1 : 0;
        }
        System.out.println(view.getMaximumFrameNumber() + 1 + " FRAMES, " + complete + " COMPLETE, first " + view.getFirstTime());
    }

    private static String run(Path userHome, String install, int port, int cadence) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream().filter(a -> a.startsWith("--enable")).forEach(cmd::add);
        cmd.addAll(List.of("-Djava.awt.headless=true", "-Duser.home=" + userHome, "-Dhfs.home=" + userHome.resolve(install),
                "-cp", System.getProperty("java.class.path"), JpipReopenCheck.class.getName(), String.valueOf(port), String.valueOf(cadence)));
        Path log = userHome.resolve(install + ".log");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return "HUNG";
        }
        String said = "";
        for (String line : Files.readAllLines(log))
            if (line.contains("COMPLETE") || line.equals("NOT LOADED"))
                said = line;
        if (said.isEmpty())
            System.out.println(Files.readString(log));
        return said;
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            studio(args);
            System.exit(0);
        }
        if (System.getenv("HFS_HOME") != null || System.getenv("HFS_DATA") != null) {
            System.out.println("  FAIL HFS_HOME or HFS_DATA is set: this check would leave its temporary home");
            System.exit(1);
        }
        Path home = Files.createTempDirectory("hfs-reopen").toRealPath();
        String whole = FRAMES + " FRAMES, " + FRAMES + " COMPLETE, first 2026-10-23T15:30:00";

        int port;
        try (Server server = new Server()) {
            port = server.port();
            String first = run(home, "dev", port, 1800);
            expect("a dev build loads the layer: " + first, first.startsWith(whole));
            expect("and downloads each frame once: " + server.frames, server.frames.get() == FRAMES);

            String second = run(home, "release", port, 1800);
            expect("another install, with a home of its own, loads it: " + second, second.startsWith(whole));
            expect("asking the server for the movie (" + server.movies + ") but for no frame (" + server.frames + ")",
                    server.movies.get() == 2 && server.frames.get() == FRAMES);

            String overlap = run(home, "release", port, 900);
            expect("frames are shared by movies, not only by the same request: " + overlap, overlap.startsWith(whole) && server.frames.get() == FRAMES);

            server.streams = false;
            String noStream = run(home, "release", port, 1800);
            expect("the image stream is down: it opens from disk: " + noStream, noStream.startsWith(whole));
        }

        String offline = run(home, "third", port, 1800);
        expect("the server is gone: a third install opens it from disk: " + offline, offline.startsWith(whole));
        String never = run(home, "third", port, 60);
        expect("a request nobody opened before does not load: " + never, never.equals("NOT LOADED"));

        Files.move(home.resolve("HFStudio/JPEG2000"), home.resolve("away"));
        String without = run(home, "third", port, 1800);
        expect("nor does the first one without the shared folder: " + without, without.equals("NOT LOADED"));

        System.out.println(failures == 0 ? "JpipReopenCheck: PASS" : "JpipReopenCheck: " + failures + " FAILURE(S)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private JpipReopenCheck() {}
}
