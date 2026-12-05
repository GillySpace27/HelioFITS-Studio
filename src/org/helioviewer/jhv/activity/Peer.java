package org.helioviewer.jhv.activity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Platform;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The process on the other end of a local API connection, and the GUI app it runs under, so the
 * footer can say "Driven by python3 (Claude, pid 4123)" and offer to bring Claude to the front.
 *
 * <p>Found once per connection (keyed by the client's port), never by polling. The pid has to be
 * read while the connection is open, so that one step runs on the API's own thread before the first
 * request on a connection is answered: {@code netstat -anv} on macOS (about 15 ms), {@code lsof}
 * elsewhere. The rest, one {@code ps} for the process table and the walk up the parents to the first
 * process that is the main executable of an app bundle that shows in the Dock, runs on one
 * background thread, once per process. On Windows nothing is looked up and the footer keeps the
 * caller's own name or "a script".
 */
public record Peer(long pid, String process, String commandLine, @Nullable String app, @Nullable String appPath) {

    /** One row of the process table: pid, parent, and the command as ps names it. */
    public record Proc(long pid, long ppid, String comm) {}

    private static final int CACHED = 64;
    private static final Map<Integer, Optional<Peer>> byPort = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Optional<Peer>> e) {
            return size() > CACHED;
        }
    };
    private static final Map<String, Boolean> guiBundles = new ConcurrentHashMap<>();
    // Keyed by pid and start time, so a pid the system has handed to another process is not mistaken.
    private static final Map<String, Peer> byProcess = new ConcurrentHashMap<>();
    // One thread, one waiting lookup: a burst of new connections coalesces to the newest.
    private static final ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), r -> {
        Thread t = new Thread(r, "HFS-PeerLookup");
        t.setDaemon(true);
        return t;
    }, new ThreadPoolExecutor.DiscardOldestPolicy());
    private static final java.util.concurrent.atomic.AtomicLong lastLogged = new java.util.concurrent.atomic.AtomicLong(-1);

    static {
        pool.allowCoreThreadTimeOut(true);
    }

    /** "python3 (Claude, pid 4123)", or "python3 (pid 4123)" when no app was found. */
    public String describe() {
        return process + " (" + where() + ")";
    }

    /** "Claude, pid 4123" or "pid 4123". */
    public String where() {
        return (app == null ? "" : app + ", ") + "pid " + pid;
    }

    // lookup --------------------------------------------------------------------------------------

    /** The peer of this connection if its lookup has answered, else null. */
    @Nullable
    public static Peer known(int port) {
        synchronized (byPort) {
            Optional<Peer> p = byPort.get(port);
            return p == null ? null : p.orElse(null);
        }
    }

    /**
     * Find who is on the other end of a connection from this client port, once per connection. Call
     * it on the API's thread before answering: the pid is read here, while the socket is open; the
     * process and its app are found in the background, once per process.
     */
    public static void lookUp(int port) {
        if (port <= 0 || Platform.isWindows())
            return;
        synchronized (byPort) {
            if (byPort.containsKey(port))
                return;
            byPort.put(port, Optional.empty()); // asked once, whatever the answer
        }
        long self = ProcessHandle.current().pid();
        long pid;
        if (Platform.isMacOS()) {
            String out = run("netstat", "-anv", "-p", "tcp");
            pid = out == null ? -1 : netstatPid(out, port, self);
        } else {
            String out = run("lsof", "-nP", "-iTCP:" + port, "-sTCP:ESTABLISHED", "-Fp");
            pid = out == null ? -1 : peerPid(out, self);
        }
        if (pid < 0)
            return;
        String key = pid + "@" + ProcessHandle.of(pid).flatMap(h -> h.info().startInstant()).map(Object::toString).orElse("");
        Peer known = byProcess.get(key);
        if (known != null) {
            remember(port, known);
            return;
        }
        pool.execute(() -> {
            Peer p = find(pid);
            if (p == null)
                return;
            if (byProcess.size() > CACHED)
                byProcess.clear();
            byProcess.put(key, p);
            remember(port, p);
            if (lastLogged.getAndSet(p.pid()) != p.pid()) {
                Log.info("Local API: driven by " + p.describe() + ": " + p.commandLine());
            }
        });
    }

    private static void remember(int port, Peer p) {
        synchronized (byPort) {
            byPort.put(port, Optional.of(p));
        }
        Driver.resolved(port, p);
    }

    /** Bring the peer's app to the front: macOS only, through {@code open -a}, no permission needed. */
    public static void focus(Peer p) {
        if (p.appPath() == null || !Platform.isMacOS())
            return;
        Thread t = new Thread(() -> run("open", "-a", p.appPath()), "HFS-PeerFocus");
        t.setDaemon(true);
        t.start();
    }

    @Nullable
    private static Peer find(long pid) {
        String ps = run("ps", "-Ao", "pid=,ppid=,comm=");
        if (ps == null)
            return null;
        Peer p = resolve(pid, parsePs(ps), Peer::guiBundle);
        if (p == null)
            return null;
        String line = ProcessHandle.of(pid).flatMap(h -> h.info().commandLine()).orElse(p.commandLine());
        return new Peer(p.pid(), p.process(), line, p.app(), p.appPath());
    }

    private static boolean guiBundle(String bundle) {
        return guiBundles.computeIfAbsent(bundle, b -> {
            String json = Platform.isMacOS() ? run("plutil", "-convert", "json", "-o", "-", b + "/Contents/Info.plist") : null;
            try {
                return json == null || guiInfo(new JSONObject(json));
            } catch (JSONException e) {
                return true; // unreadable: an app bundle's main executable is a GUI app far more often than not
            }
        });
    }

    /** A command's standard output, or null if it could not run, failed, or took over two seconds. */
    @Nullable
    private static String run(String... cmd) {
        try {
            Process proc = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] out = proc.getInputStream().readAllBytes();
            if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return null;
            }
            // lsof exits 1 when it finds nothing, which is an answer, not a failure
            return new String(out, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    // the pure parts, for the check -------------------------------------------------------------

    /**
     * The pid, in macOS's {@code netstat -anv -p tcp}, of the process whose end of a connection is
     * at this local port and that is not {@code self}, or -1. The pid is the number after the last
     * colon of the process:pid column; a process name with spaces splits into several fields, of
     * which only the last carries the colon.
     */
    static long netstatPid(String netstat, int port, long self) {
        String end = "." + port;
        for (String line : netstat.split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 7 || !f[0].startsWith("tcp") || !f[3].endsWith(end))
                continue;
            for (int i = 5; i < f.length; i++) {
                int colon = f[i].lastIndexOf(':');
                if (colon < 0 || colon == f[i].length() - 1)
                    continue;
                try {
                    long pid = Long.parseLong(f[i].substring(colon + 1));
                    if (pid != self)
                        return pid;
                } catch (NumberFormatException e) {
                    continue;
                }
                break;
            }
        }
        return -1;
    }

    /** The pid in lsof's -F output that is not {@code self}, or -1. */
    static long peerPid(String lsof, long self) {
        for (String line : lsof.split("\n")) {
            if (line.length() < 2 || line.charAt(0) != 'p')
                continue;
            try {
                long pid = Long.parseLong(line.substring(1).trim());
                if (pid != self)
                    return pid;
            } catch (NumberFormatException e) {
                // not a pid line after all
            }
        }
        return -1;
    }

    /** {@code ps -Ao pid=,ppid=,comm=} to a table; the command is the rest of the line, spaces and all. */
    static Map<Long, Proc> parsePs(String ps) {
        Map<Long, Proc> table = new HashMap<>();
        for (String line : ps.split("\n")) {
            String[] f = line.trim().split("\\s+", 3);
            if (f.length < 3)
                continue;
            try {
                long pid = Long.parseLong(f[0]);
                table.put(pid, new Proc(pid, Long.parseLong(f[1]), f[2].trim()));
            } catch (NumberFormatException e) {
                // a header or a stray line
            }
        }
        return table;
    }

    /**
     * The app bundle whose main executable this is ("/Applications/Claude.app"), or null. Only an
     * outermost bundle counts: a helper app nested in another, or Python.app inside Python.framework,
     * is not what anyone would bring to the front.
     */
    @Nullable
    static String bundleOf(String exe) {
        String marker = ".app/Contents/MacOS/";
        int i = exe.indexOf(marker);
        if (i < 0 || exe.indexOf('/', i + marker.length()) >= 0)
            return null;
        String bundle = exe.substring(0, i + 4);
        if (bundle.contains(".app/") || bundle.contains(".framework/"))
            return null;
        return bundle;
    }

    /** From an app's Info.plist as JSON: whether it shows in the Dock (not background-only, not an agent). */
    static boolean guiInfo(JSONObject info) {
        return !truthy(info.opt("LSBackgroundOnly")) && !truthy(info.opt("LSUIElement"));
    }

    private static boolean truthy(@Nullable Object o) {
        return o instanceof Boolean b ? b : o != null && (o.toString().equals("1") || o.toString().equalsIgnoreCase("true"));
    }

    /** The process and the first GUI app among it and its parents; null if the pid is not in the table. */
    @Nullable
    static Peer resolve(long pid, Map<Long, Proc> table, Predicate<String> gui) {
        Proc me = table.get(pid);
        if (me == null)
            return null;
        String comm = me.comm();
        String process = comm.substring(comm.lastIndexOf('/') + 1).replaceFirst("^-", ""); // "-zsh", a login shell
        Set<Long> seen = new HashSet<>();
        for (Proc p = me; p != null && p.pid() > 1 && seen.add(p.pid()); p = table.get(p.ppid())) {
            String bundle = bundleOf(p.comm());
            if (bundle != null && gui.test(bundle)) {
                String name = bundle.substring(bundle.lastIndexOf('/') + 1);
                return new Peer(pid, process, comm, name.substring(0, name.length() - 4), bundle);
            }
        }
        return new Peer(pid, process, comm, null, null);
    }

}
