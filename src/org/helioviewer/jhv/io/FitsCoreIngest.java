package org.helioviewer.jhv.io;

import java.awt.EventQueue;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

import javax.annotation.Nullable;

import org.helioviewer.jhv.activity.Activity;
import org.helioviewer.jhv.activity.OutputTail;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Settings;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Hands each FITS file Studio downloads to HelioFITS Core, so it lands in the FITS library too.
 *
 * <p>Studio keeps its own archive clients and its own cache: a download goes into
 * {@code ~/HFStudio/FileCache} exactly as before and loads from there. When a FITS library exists
 * ({@link FitsLibrary#find}) and a HelioFITS Core can be found, the new file is also offered to the
 * core's {@code ingest.path}, which copies it into the library (an APFS clone on a Mac, so no extra
 * disk there), deduplicates it by checksum and serves the newest version of each observation. The
 * core is the library's only writer; Studio starts one with {@code hfcore serve}, which relays to
 * the Cache Manager's core when the app is open. Without a library or a core nothing happens, and a
 * failed ingest is logged and never reaches the download.
 *
 * <p>Files already in the cache are offered too, once: {@link #importCacheInBackground} at launch
 * offers every FITS file the library has not been offered yet, which is all of them the first
 * time and afterwards only those that arrived while HelioFITS Core was absent.
 *
 * <p>The core is found by the rules the HelioFITS Cache Manager uses, minus its development fallback:
 * {@code HFCORE_CORE} or, from before the rename, {@code HELIAD_CORE} (the {@code hfcore} command, or a
 * Python with HelioFITS Core installed), then the core this Studio was packaged with
 * ({@link #studioCore}), then the Python inside an installed HelioFITS Cache Manager (or Heliad.app).
 * By default (setting {@link #CORE_KEY} {@code auto}) Studio's own core comes before the app's, so a Studio
 * speaks to the core it was released with, whatever app is installed; the setting can pin
 * {@code studio} or {@code app} instead, and {@code HFCORE_CORE} wins over all three. The setting
 * governs the core that serves the library, not {@link #runCommand}, which always runs the auto choice.
 */
public final class FitsCoreIngest {

    /** Long enough to checksum and copy a large file on a slow disk. */
    private static final Duration TIMEOUT = Duration.ofMinutes(2);
    private static final byte[] FITS_MAGIC = "SIMPLE  =".getBytes(StandardCharsets.US_ASCII);
    /** Query parameters that may carry a credential, kept out of the library's provenance. */
    private static final Pattern SECRET_PARAM = Pattern.compile(
            "(?i).*(token|key|sig|pass|secret|auth|credential|session|cookie).*|x-(amz|goog)-.*");

    /** The thread QUEUE runs on, so a call made on it does not wait for itself. */
    private static final AtomicReference<Thread> QUEUE_THREAD = new AtomicReference<>();
    private static final ExecutorService QUEUE = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "FITS core ingest");
        t.setDaemon(true);
        QUEUE_THREAD.set(t);
        return t;
    });
    private static final AtomicReference<Core> CORE = new AtomicReference<>(); // touched only on QUEUE
    private static final AtomicReference<String> CORE_CHOICE = new AtomicReference<>(); // the setting CORE was started under
    private static final AtomicBoolean NO_CORE = new AtomicBoolean(); // looked once and found none
    /** Whether this session's core takes ingest.path's consume (pyHelioFITS schema 6); cleared at its first refusal. */
    private static final AtomicBoolean CONSUME = new AtomicBoolean(true);

    /**
     * The library root, and whether every FITS file in Studio's cache has been moved into it
     * ({@link LibraryStore}), as {@code "<epoch ms> <root>"}: the one-store migration, once per library.
     */
    static final String MOVED_KEY = "fitscore.cacheMoved";

    /**
     * The library root, and the launch time up to which every file in Studio's cache was offered
     * to it, as {@code "<epoch ms> <root>"}. Another root starts over: HelioFITS Core stores a file once
     * by checksum, so offering one twice costs a read, never a second copy.
     */
    static final String IMPORTED_KEY = "fitscore.cacheImported";
    /** The key's name before HelioFITS Core was renamed (it was Heliad): read while the new one is unset. */
    static final String LEGACY_IMPORTED_KEY = "heliad.cacheImported";

    /**
     * The core's Python package: {@code pyheliofits.core} from pyHelioFITS #44 on, {@code heliofits_core}
     * before it (and the default when a Python cannot be asked), {@code heliad} from before the rename to
     * HelioFITS Core. {@link #moduleOf} tells which one a given Python has.
     */
    static final String PYHELIOFITS_MODULE = "pyheliofits.core";
    static final String MODULE = "heliofits_core";
    static final String LEGACY_MODULE = "heliad";
    /**
     * The file a bundled core carries beside its Python (Windows) or above its {@code bin} (macOS, Linux)
     * naming the module to run, written by release/deploy_release.sh and release/bundle_core.py. Bundles
     * from before it have none; their Python is asked, and runs {@link #MODULE} when it cannot say.
     */
    static final String MODULE_MARK = "HFCORE_MODULE";
    private static final Pattern MODULE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");
    private static final Map<Path, String> MODULES = new ConcurrentHashMap<>();
    /** How long asking a Python which module it has may take (a cold start of a bundled Python). */
    private static final Duration ASK_WAIT = Duration.ofSeconds(20);

    /**
     * The module the Python at python runs HelioFITS Core as: what its bundle's {@link #MODULE_MARK} says
     * when there is one, else what the Python itself says it has (asked once, isolated the way the core is
     * run), else {@link #MODULE}, which every Studio before this one assumed.
     */
    static String moduleOf(Path python) {
        return MODULES.computeIfAbsent(python.toAbsolutePath().normalize(), p -> {
            String marked = markedModule(p);
            if (marked != null)
                return marked;
            String asked = askModule(p);
            return asked != null ? asked : MODULE;
        });
    }

    /** The module named by a {@link #MODULE_MARK} file beside python or one folder up, or null. */
    @Nullable
    static String markedModule(Path python) {
        Path dir = python.getParent();
        Path up = dir == null ? null : dir.getParent();
        for (Path at : new Path[]{dir, up}) {
            if (at == null)
                continue;
            Path mark = at.resolve(MODULE_MARK);
            if (!Files.isRegularFile(mark))
                continue;
            try {
                String name = Files.readString(mark, StandardCharsets.UTF_8).strip();
                if (MODULE_NAME.matcher(name).matches())
                    return name;
                Log.warn(mark + " names no module: '" + name + "'");
            } catch (IOException e) {
                Log.warn("Could not read " + mark, e);
            }
        }
        return null;
    }

    /** Ask the Python which core package it has, newest name first; null when it cannot run or has neither. */
    @Nullable
    private static String askModule(Path python) {
        if (!Files.isExecutable(python))
            return null;
        String probe = "import importlib.util as u; print('" + PYHELIOFITS_MODULE + "' if u.find_spec('pyheliofits') else '"
                + MODULE + "' if u.find_spec('" + MODULE + "') else '')";
        try {
            Process p = new ProcessBuilder(python.toString(), "-s", "-P", "-c", probe).redirectErrorStream(true).start();
            if (!p.waitFor(ASK_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                Log.warn(python + " did not say which HelioFITS Core module it has in time; running " + MODULE);
                return null;
            }
            String out;
            try (InputStream in = p.getInputStream()) {
                out = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
            }
            if (p.exitValue() == 0 && MODULE_NAME.matcher(out).matches())
                return out;
            Log.info(python + " has no HelioFITS Core package it could name (" + out + "); running " + MODULE);
            return null;
        } catch (IOException e) {
            Log.warn("Could not ask " + python + " which HelioFITS Core module it has", e);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    @Nullable
    private static String importedMark() {
        String mark = Settings.getProperty(IMPORTED_KEY);
        return mark != null ? mark : Settings.getProperty(LEGACY_IMPORTED_KEY);
    }

    private FitsCoreIngest() {}

    /**
     * Move {@code file} into the library at root ({@code ingest.path} with {@code consume}) and return
     * its path in the library, or null when it was not moved: not FITS, no core, an older core
     * without consume (remembered for the session), or a refusal. A duplicate of a stored file is
     * removed and the stored one returned. Blocks for up to TIMEOUT; safe on the ingest thread too.
     */
    @Nullable
    static String consume(Path root, @Nullable URI source, File file) {
        if (NO_CORE.get() || !CONSUME.get() || !isFits(file))
            return null;
        if (Thread.currentThread() == QUEUE_THREAD.get())
            return consumeHere(root, source, file);
        try {
            return QUEUE.submit(() -> consumeHere(root, source, file)).get(TIMEOUT.toMillis() * 2, TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException e) {
            Log.warn("HelioFITS Core did not take " + file.getName() + " in time; it stays in Studio's cache", e);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    @Nullable
    private static String consumeHere(Path root, @Nullable URI source, File file) {
        if (!file.isFile())
            return null;
        Core core = core(root);
        if (core == null)
            return null;
        JSONObject params = new JSONObject().put("path", file.getAbsolutePath()).put("consume", true);
        String url = source == null ? null : provenance(source);
        if (url != null)
            params.put("source_url", url);
        try {
            String rel = core.call("ingest.path", params, TIMEOUT).optString("relpath", "");
            return rel.isEmpty() ? null : rel;
        } catch (RpcError e) {
            if (e.code == RpcError.INVALID_PARAMS) {
                CONSUME.set(false);
                Log.info("This HelioFITS Core cannot take files over (no consume); Studio keeps its downloads in its own cache too");
            } else
                Log.warn("HelioFITS Core did not take " + file.getName() + ": " + e.getMessage());
            return null;
        } catch (IOException e) {
            Log.warn("Lost the HelioFITS Core while moving " + file.getName(), e);
            CORE.set(null);
            core.close();
            return null;
        }
    }

    /** Whether downloads go into the library and leave Studio's cache (a library and a core that can take them over). */
    public static boolean consumes() {
        return CONSUME.get() && !NO_CORE.get();
    }

    /**
     * Queue a just-downloaded file for the FITS library. False when nothing was queued: not a
     * FITS file, no FITS library, or no core this session.
     */
    public static boolean offer(URI source, File file) {
        if (NO_CORE.get() || !isFits(file))
            return false;
        FitsLibrary.Location lib = FitsLibrary.find();
        if (lib == null)
            return false;
        QUEUE.execute(() -> ingest(lib.root(), source, file));
        return true;
    }

    /**
     * At launch, queue every FITS file in Studio's cache that the FITS library has not been
     * offered yet ({@link #IMPORTED_KEY}). Returns at once; the files go one by one on the ingest
     * thread, and the mark moves past a file only once the core has settled it ({@link Outcome}).
     */
    public static void importCacheInBackground() {
        FitsLibrary.Location lib = FitsLibrary.find();
        if (lib == null)
            return;
        long launched = System.currentTimeMillis();
        long since = importedThrough(importedMark(), lib.root());
        File dir = Directories.FILECACHE.getFile();
        if (Files.isDirectory(lib.root()) && importedThrough(Settings.getProperty(MOVED_KEY), lib.root()) == Long.MIN_VALUE) {
            QUEUE.execute(() -> moveCache(lib.root(), dir, launched));
            return;
        }
        QUEUE.execute(() -> {
            List<File> files = pending(dir, since);
            if (files.isEmpty())
                return;
            Log.info("Adding " + files.size() + " file(s) from Studio's cache to the FITS library at " + lib.root());
            long next = importFiles(files, file -> ingest(lib.root(), null, file), launched);
            Log.info("HelioFITS Core cache import: " + (next == launched ? "done" : "some files are left for the next launch"));
            if (next > since) {
                String mark = next + " " + lib.root();
                EventQueue.invokeLater(() -> Settings.setProperty(IMPORTED_KEY, mark)); // Settings is written on the EDT
            }
        });
    }

    /**
     * The one-store migration: move every FITS file in Studio's cache into the library at root, oldest
     * first, each recorded in {@link LibraryStore} so Studio finds it there by its URL's cache name.
     * Falls back to today's copying import when the core cannot take files over. Runs on the ingest
     * thread; a file a layer has open is safe on macOS and Linux (a move leaves an open file readable),
     * and NetFileCache asks the library first whenever the cache no longer has a file.
     */
    private static void moveCache(Path root, File dir, long launched) {
        List<File> files = pending(dir, Long.MIN_VALUE);
        int moved = 0, kept = 0;
        for (File file : files) {
            String rel = consumeHere(root, null, file);
            if (rel != null) {
                LibraryStore.remember(root, file.getName(), rel);
                moved++;
            } else if (!CONSUME.get() || NO_CORE.get() || CORE.get() == null) {
                break; // an older core, or none: the copying import below takes over next launch
            } else
                kept++;
        }
        if (moved > 0)
            Log.info("Moved " + moved + " file(s) from Studio's cache into the FITS library at " + root
                    + (kept > 0 ? "; " + kept + " stayed (see above)" : ""));
        if (CONSUME.get() && !NO_CORE.get() && kept == 0) {
            String mark = launched + " " + root;
            EventQueue.invokeLater(() -> {
                Settings.setProperty(MOVED_KEY, mark);
                Settings.setProperty(IMPORTED_KEY, mark); // nothing left to copy either
            });
        }
    }

    /** Whether a HelioFITS Core can be found to serve the library at root, without starting one. */
    public static boolean coreFound(Path root) {
        return command(root) != null;
    }

    /** Whether a HelioFITS Core can be found to run a command line ({@link #runCommand}), without starting one. */
    public static boolean coreFound() {
        return command(Path.of(System.getProperty("user.home")), CORE_AUTO) != null;
    }

    /**
     * Run one HelioFITS Core command line ({@code hfcore <args>}, no library named) with the core
     * {@link #command} finds, and return what it printed. Throws with the core's error output when
     * it exits nonzero, takes longer than {@code wait}, or no core is found. Blocks: call it off
     * the event thread.
     */
    public static String runCommand(Duration wait, String... args) throws IOException {
        List<String> serve = command(Path.of(System.getProperty("user.home")), CORE_AUTO); // command-line work needs the newest core
        if (serve == null)
            throw new IOException("no HelioFITS Core was found");
        List<String> line = new ArrayList<>(serve.subList(0, serve.size() - 3)); // without --library <root> serve
        line.addAll(List.of(args));
        Path out = Files.createTempFile("hfcore-out", ".txt"); // files, so a chatty core cannot fill a pipe and hang
        Path err = Files.createTempFile("hfcore-err", ".txt");
        try {
            ProcessBuilder builder = new ProcessBuilder(line).redirectOutput(out.toFile()).redirectError(err.toFile());
            builder.environment().putAll(coreEnv(FitsLibrary.configDir()));
            builder.environment().put("PYTHONIOENCODING", "utf-8");
            Process process = builder.start();
            process.getOutputStream().close();
            String what = "hfcore " + String.join(" ", args);
            Activity.event(Activity.Kind.CORE, "core", "$ " + what);
            OutputTail stdout = new OutputTail(out, "core"), stderr = new OutputTail(err, "core stderr");
            long start = System.nanoTime(), deadline = start + wait.toNanos();
            try {
                // Polled rather than one waitFor, so the Activity window shows Core's output as it is written.
                while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                    stdout.drain(false);
                    stderr.drain(false);
                    if (System.nanoTime() > deadline) {
                        process.destroyForcibly();
                        throw new IOException(what + " did not finish in " + wait.toSeconds() + " s");
                    }
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new InterruptedIOException(what);
            } finally {
                stdout.drain(true);
                stderr.drain(true);
            }
            Activity.event(Activity.Kind.CORE, "core", String.format(java.util.Locale.ROOT, "exit %d in %.1f s: %s",
                    process.isAlive() ? -1 : process.exitValue(), (System.nanoTime() - start) / 1e9, what));
            if (process.exitValue() != 0)
                throw new IOException("HelioFITS Core failed (exit " + process.exitValue() + "): " + Files.readString(err, StandardCharsets.UTF_8).strip());
            return Files.readString(out, StandardCharsets.UTF_8);
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    @Nullable
    private static List<String> command(Path root) {
        return command(root, Settings.getProperty(CORE_KEY));
    }

    @Nullable
    private static List<String> command(Path root, @Nullable String choice) {
        return command(System.getenv("HFCORE_CORE"), System.getenv("HELIAD_CORE"),
                studioCore(System.getProperty("jpackage.app-path"), System.getProperty("os.name", "")),
                FitsLibrary.app(), Path.of(System.getProperty("user.home")), root, p -> Files.isExecutable(p), FitsCoreIngest::moduleOf,
                choice);
    }

    /** The setting that says which core serves the FITS library: {@link #CORE_AUTO}, {@link #CORE_STUDIO} or {@link #CORE_APP}. */
    public static final String CORE_KEY = "fits.core";
    /** Studio's own core, else the one in an installed HelioFITS Cache Manager. */
    public static final String CORE_AUTO = "auto";
    /** Only the core packaged with this Studio. */
    public static final String CORE_STUDIO = "studio";
    /** Only the core in the installed HelioFITS Cache Manager. */
    public static final String CORE_APP = "app";

    /** After the core setting changed: drop the running core, so the next call starts the one now chosen. */
    public static void coreChoiceChanged() {
        NO_CORE.set(false); // at once, so a download finishing meanwhile is not skipped
        CONSUME.set(true); // the chosen core is asked afresh whether it takes files over
        QUEUE.execute(() -> {
            Core core = CORE.getAndSet(null);
            if (core != null)
                core.close();
        });
    }

    /**
     * The Python of the HelioFITS Core packaged inside this Studio, or null when Studio runs from a
     * build tree (no {@code jpackage.app-path}). On macOS, release/deploy_release.sh puts it at
     * {@code Contents/Resources/heliofits-core}; in the Windows and Linux packages,
     * release/bundle_core.py puts it at {@code heliofits-core} beside the launcher and at
     * {@code lib/heliofits-core}.
     *
     * @param appPath the launcher's own path, the {@code jpackage.app-path} property
     */
    @Nullable
    static Path studioCore(@Nullable String appPath, String osName) {
        if (appPath == null || appPath.isEmpty())
            return null;
        Path dir = Path.of(appPath).getParent();
        if (dir == null)
            return null;
        if (osName.startsWith("Windows")) // <package>/HFStudio.exe
            return dir.resolve("heliofits-core").resolve("python.exe");
        Path up = dir.getParent(); // <app>/Contents/MacOS/<launcher> or <package>/bin/HFStudio
        if (up == null)
            return null;
        if (osName.startsWith("Mac"))
            return up.resolve("Resources").resolve("heliofits-core").resolve("bin").resolve("python3");
        if (osName.startsWith("Linux"))
            return up.resolve("lib").resolve("heliofits-core").resolve("bin").resolve("python3");
        return null;
    }

    /**
     * The HelioFITS Core commit packaged inside this Studio (the {@code HFCORE_COMMIT} file that
     * release/bundle_core.py writes at the core's root), or null when Studio runs from a build
     * tree or the file is unreadable. For the processing record's environment block.
     */
    @Nullable
    public static String bundledCommit() {
        try {
            Path python = studioCore(System.getProperty("jpackage.app-path"), System.getProperty("os.name", ""));
            if (python == null)
                return null;
            Path bin = python.getParent();
            Path root = python.getFileName().toString().endsWith(".exe") || bin == null ? bin : bin.getParent();
            if (root == null)
                return null;
            Path file = root.resolve("HFCORE_COMMIT");
            if (!Files.isRegularFile(file))
                return null;
            String commit = Files.readString(file, StandardCharsets.UTF_8).strip();
            return commit.matches("[0-9a-f]{40}") ? commit : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** How long making a library may take: the core creates an empty index and writes HelioFITS Core's config. */
    private static final Duration INIT_WAIT = Duration.ofMinutes(1);

    /**
     * Make a FITS library at root and point HelioFITS Core's config at it ({@code hfcore init}), for a
     * computer where HelioFITS Core has no config yet. Never called when a config exists: init rewrites it.
     */
    public static void makeLibrary(Path root) throws IOException {
        makeLibrary(command(root));
    }

    /**
     * Make root the FITS library Studio and HelioFITS Core use from now on ({@code hfcore --library
     * root init}): it opens the library there, or makes one in an empty or new folder, and points
     * HelioFITS Core's config at it. It never empties a library; the one used before stays where it
     * is. Returns HelioFITS Core's warnings about the place (a sync folder, a network drive), empty
     * when it has none or a core too old to give them. Blocks: call it off the event thread.
     */
    public static List<String> useLibrary(Path root) throws IOException {
        String out = runCommand(INIT_WAIT, "--library", root.toAbsolutePath().toString(), "--json", "init");
        List<String> warnings = new ArrayList<>();
        try {
            org.json.JSONArray list = new JSONObject(out.strip()).optJSONArray("location_warnings");
            if (list != null)
                for (int i = 0; i < list.length(); i++)
                    warnings.add(list.optString(i));
        } catch (JSONException e) {
            Log.warn("HelioFITS Core made the library at " + root + " but its answer was not JSON", e);
        }
        return warnings;
    }

    /** {@link #makeLibrary(Path)} with the serve command already found (null when there is no core). */
    static void makeLibrary(@Nullable List<String> command) throws IOException {
        if (command == null)
            throw new IOException("no HelioFITS Core was found");
        init(command, coreEnv(FitsLibrary.configDir()));
    }

    /**
     * The environment every core Studio starts gets: HFCORE_HOME (and HELIAD_HOME, for a core older
     * than the rename) naming the folder Studio reads config.json from. Without it the core finds
     * its folder from HOME, and Studio from user.home; when the two differ (a dev build run with
     * -Duser.home=<scratch>), init wrote the config where Studio never looks, into the real home
     * (2026-10-26).
     */
    static Map<String, String> coreEnv(Path configDir) {
        String dir = configDir.toAbsolutePath().toString();
        return Map.of("HFCORE_HOME", dir, "HELIAD_HOME", dir);
    }

    /** Run {@code hfcore init} with the core a serve command names, its environment added to Studio's. */
    static void init(List<String> serveCommand, Map<String, String> env) throws IOException {
        List<String> init = new ArrayList<>(serveCommand.subList(0, serveCommand.size() - 1));
        init.add("init");
        Path log = Files.createTempFile("hfcore-init", ".log"); // a file, so a hung core cannot block the wait below
        try {
            ProcessBuilder builder = new ProcessBuilder(init).redirectErrorStream(true).redirectOutput(log.toFile());
            builder.environment().putAll(env);
            Process process = builder.start();
            process.getOutputStream().close();
            try {
                if (!process.waitFor(INIT_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    throw new IOException("hfcore init did not finish in " + INIT_WAIT.toSeconds() + " s");
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("hfcore init");
            }
            if (process.exitValue() != 0)
                throw new IOException("hfcore init failed (exit " + process.exitValue() + "): " + Files.readString(log).strip());
        } finally {
            Files.deleteIfExists(log);
        }
    }

    /** When Studio's cache was last offered in full to the library at root, or MIN_VALUE for never. */
    public static long cacheOfferedThrough(Path root) {
        return importedThrough(importedMark(), root);
    }

    /**
     * Ask the core that serves the library its {@code core.hello} (docs/api.md in the HelioFITS
     * Core repository), or {@code heliad.hello} from a core older than the rename: its version, the library it serves and whether it may write. Starts the core the
     * downloads use when none is running yet. Null when no core can be found. Blocks for up to
     * {@code wait}, behind any files already queued: call it off the event thread.
     */
    @Nullable
    public static JSONObject hello(Path root, Duration wait) throws IOException {
        try {
            return call(root, "core.hello", new JSONObject(), wait);
        } catch (RpcError e) {
            if (e.code != RpcError.METHOD_NOT_FOUND)
                throw e;
            return call(root, "heliad.hello", new JSONObject(), wait); // a core from before the rename
        }
    }

    /**
     * Any method of the core that serves the library (docs/api.md in the HelioFITS Core
     * repository), the way {@link #hello} asks for {@code core.hello}: null when no core can be found, an
     * IOException when the core answers with an error or is lost. Blocks for up to {@code wait},
     * behind any files already queued: call it off the event thread.
     */
    @Nullable
    public static JSONObject call(Path root, String method, JSONObject params, Duration wait) throws IOException {
        try {
            return QUEUE.submit(() -> {
                Core core = core(root);
                if (core == null)
                    return null;
                try {
                    return core.call(method, params, wait);
                } catch (RpcError e) {
                    throw e;
                } catch (IOException e) {
                    CORE.set(null);
                    core.close();
                    throw e;
                }
            }).get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("HelioFITS Core is still busy with Studio's files", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException(method);
        }
    }

    /**
     * Ask the core that serves the library at root for {@code template.refresh} (docs/api.md in
     * the heliad repository): for each Heliad dataset the session shows, the archive's newest
     * frame against the library's, and a job queued for the span before it when the library is
     * behind. One entry per layer; layers that are not Heliad datasets come back "skipped". Null
     * when no core can be found. Blocks: call it off the event thread.
     */
    @Nullable
    public static org.json.JSONArray templateRefresh(Path root, JSONObject session, Duration wait) throws IOException {
        try {
            return QUEUE.submit(() -> {
                Core core = core(root);
                if (core == null)
                    return null;
                try {
                    JSONObject reply = core.call("template.refresh", new JSONObject().put("session", session), wait);
                    org.json.JSONArray list = reply.optJSONArray("value");
                    return list == null ? new org.json.JSONArray() : list;
                } catch (RpcError e) {
                    throw e;
                } catch (IOException e) {
                    CORE.set(null);
                    core.close();
                    throw e;
                }
            }).get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("Heliad is still busy with Studio's files", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("template.refresh");
        }
    }

    /** The time from which cache files still need offering to the library at root; MIN_VALUE for all of them. */
    static long importedThrough(@Nullable String mark, Path root) {
        if (mark == null)
            return Long.MIN_VALUE;
        int space = mark.indexOf(' ');
        if (space < 0 || !Path.of(mark.substring(space + 1)).equals(root))
            return Long.MIN_VALUE;
        try {
            return Long.parseLong(mark.substring(0, space));
        } catch (NumberFormatException e) {
            return Long.MIN_VALUE;
        }
    }

    /** The FITS files in the cache folder written at or after since, oldest first. */
    static List<File> pending(File dir, long since) {
        File[] files = dir.listFiles(f -> f.isFile() && f.lastModified() >= since && !f.getName().endsWith(".tmp"));
        if (files == null)
            return List.of();
        List<File> out = new ArrayList<>();
        for (File f : files)
            if (isFits(f))
                out.add(f);
        out.sort(java.util.Comparator.comparingLong(File::lastModified).thenComparing(File::getName));
        return out;
    }

    /** What became of one file offered to the core. */
    enum Outcome {
        /** Taken (added, or already there), or refused for good: offering it again cannot help. */
        SETTLED,
        /** Refused for a reason that may pass (a full disk, say): offered again at the next launch. */
        RETRY,
        /** No core, or the core was lost: the import stops here. */
        LOST
    }

    /**
     * Offer each file (oldest first) until the core is lost. Returns the time from which files
     * still need offering: launched when every file was settled, else the time of the oldest one
     * that was not, so the next launch starts there and nothing unsettled is skipped.
     */
    static long importFiles(List<File> files, Function<File, Outcome> ingest, long launched) {
        long next = launched;
        for (File file : files) {
            Outcome outcome = ingest.apply(file);
            if (outcome != Outcome.SETTLED)
                next = Math.min(next, file.lastModified());
            if (outcome == Outcome.LOST)
                break;
        }
        return next;
    }

    private static Outcome ingest(Path root, @Nullable URI source, File file) {
        Core core = core(root);
        if (core == null)
            return Outcome.LOST;
        JSONObject params = new JSONObject().put("path", file.getAbsolutePath());
        String url = source == null ? null : provenance(source);
        if (url != null)
            params.put("source_url", url);
        try {
            core.call("ingest.path", params, TIMEOUT);
            return Outcome.SETTLED;
        } catch (RpcError e) { // the core is still running
            Log.warn("HelioFITS Core did not take " + file.getName() + ": " + e.getMessage());
            return e.code == RpcError.UNSTORABLE ? Outcome.SETTLED : Outcome.RETRY;
        } catch (IOException e) {
            Log.warn("Lost the HelioFITS Core while adding " + file.getName(), e);
            CORE.set(null);
            core.close();
            return Outcome.LOST;
        }
    }

    /**
     * The download URL as the library records it: without user info, fragment or any query
     * parameter whose name suggests a credential, since anyone given the library can read it.
     * Null when it is not a URL with a host.
     */
    @Nullable
    static String provenance(URI source) {
        if (source.isOpaque() || source.getScheme() == null || source.getHost() == null)
            return null;
        StringBuilder url = new StringBuilder(source.getScheme()).append("://").append(source.getHost());
        if (source.getPort() != -1)
            url.append(':').append(source.getPort());
        if (source.getRawPath() != null)
            url.append(source.getRawPath());
        String query = source.getRawQuery();
        if (query != null) {
            String kept = Arrays.stream(query.split("&"))
                    .filter(p -> !p.isEmpty() && !SECRET_PARAM.matcher(URLDecoder.decode(p.split("=", 2)[0], StandardCharsets.UTF_8)).matches())
                    .collect(Collectors.joining("&"));
            if (!kept.isEmpty())
                url.append('?').append(kept);
        }
        return url.toString();
    }

    @Nullable
    private static Core core(Path root) {
        Core core = CORE.get();
        String choice = Settings.getProperty(CORE_KEY);
        if (core != null && core.alive() && core.root.equals(root) && java.util.Objects.equals(CORE_CHOICE.get(), choice))
            return core;
        if (core != null)
            core.close();
        CORE.set(null);
        List<String> command = command(root);
        if (command == null) {
            NO_CORE.set(true);
            Log.info("FITS library found but no HelioFITS Core (install the HelioFITS Cache Manager or set HFCORE_CORE); Studio downloads stay in its own cache");
            return null;
        }
        try {
            core = new Core(command, coreEnv(FitsLibrary.configDir()), root);
        } catch (IOException e) {
            NO_CORE.set(true);
            Log.warn("Could not start the HelioFITS Core " + command.getFirst(), e);
            return null;
        }
        CORE.set(core);
        CORE_CHOICE.set(choice);
        NO_CORE.set(false); // found after all (Settings asked again, say), so downloads go to it too
        return core;
    }

    /**
     * The command that starts a core serving the library at root, or null when no core is found.
     *
     * @param coreVar       the {@code HFCORE_CORE} variable
     * @param legacyCoreVar {@code HELIAD_CORE}, its name before the rename, read when coreVar is unset; a
     *                      Python named there runs {@code -m heliad}, which cores from before the rename have
     * @param studioCore    the Python of the core packaged with this Studio ({@link #studioCore}), if any
     * @param app           the installed HelioFITS Cache Manager (or Heliad.app from before the rename), if any
     * @param executable    whether a path is a program that can be run
     * @param moduleOf      the module a Python runs the core as ({@link #moduleOf}; a constant in checks)
     */
    @Nullable
    static List<String> command(@Nullable String coreVar, @Nullable String legacyCoreVar, @Nullable Path studioCore, @Nullable Path app,
                                Path home, Path root, Predicate<Path> executable, Function<Path, String> moduleOf) {
        return command(coreVar, legacyCoreVar, studioCore, app, home, root, executable, moduleOf, CORE_AUTO);
    }

    /**
     * As above, with the user's choice of core ({@code CORE_*}, null or unknown meaning auto) for when no
     * environment variable names one: {@code studio} and {@code app} look only at that core, and find none
     * when it is missing, so the choice is never silently overridden.
     */
    @Nullable
    static List<String> command(@Nullable String coreVar, @Nullable String legacyCoreVar, @Nullable Path studioCore, @Nullable Path app,
                                Path home, Path root, Predicate<Path> executable, Function<Path, String> moduleOf, @Nullable String choice) {
        boolean onlyApp = CORE_APP.equals(choice), onlyStudio = CORE_STUDIO.equals(choice);
        List<String> command = new ArrayList<>();
        boolean legacy = coreVar == null || coreVar.isEmpty();
        String named = legacy ? legacyCoreVar : coreVar;
        if (named != null && !named.isEmpty()) {
            Path path = named.equals("~") ? home : named.startsWith("~/") ? home.resolve(named.substring(2)) : Path.of(named);
            if (executable.test(path)) {
                command.add(path.toString());
                // -s, -P as for the bundled Pythons: a named Python runs its own packages, never ones in
                // ~/.local (an astropy there whose asdf_astropy lacked asdf broke every download,
                // 2026-10-25). A core installed with pip --user is named by its command instead.
                if (path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).startsWith("python"))
                    command.addAll(List.of("-s", "-P", "-m", legacy ? LEGACY_MODULE : moduleOf.apply(path)));
            }
        }
        if (command.isEmpty() && !onlyApp && studioCore != null && executable.test(studioCore))
            command.addAll(List.of(studioCore.toString(), "-B", "-s", "-P", "-m", moduleOf.apply(studioCore)));
        if (command.isEmpty() && !onlyStudio && app != null) {
            Path python = app.resolve("Contents").resolve("Resources").resolve("python").resolve("bin").resolve("python3");
            boolean oldApp = app.getFileName().toString().equals(FitsLibrary.LEGACY_APP);
            if (executable.test(python))
                // -B: writing bytecode into a signed app would break its signature.
                // -s, -P: no user site-packages, no current folder on sys.path.
                command.addAll(List.of(python.toString(), "-B", "-s", "-P", "-m", oldApp ? LEGACY_MODULE : moduleOf.apply(python)));
        }
        if (command.isEmpty())
            return null;
        command.addAll(List.of("--library", root.toString(), "serve"));
        return command;
    }

    /** Whether the file starts the way every FITS file must, once unwrapped if it is gzip-compressed. */
    static boolean isFits(File file) {
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(file.toPath()))) {
            raw.mark(2);
            boolean gzip = raw.read() == 0x1f && raw.read() == 0x8b;
            raw.reset();
            if (!gzip)
                return Arrays.equals(raw.readNBytes(FITS_MAGIC.length), FITS_MAGIC);
            try (InputStream in = new GZIPInputStream(raw)) {
                return Arrays.equals(in.readNBytes(FITS_MAGIC.length), FITS_MAGIC);
            }
        } catch (IOException e) { // unreadable, or a broken gzip stream
            return false;
        }
    }

    /** An error the core answered with, as opposed to losing the core. */
    static final class RpcError extends IOException {
        private static final long serialVersionUID = 1L;
        /** ingest.path: the file can never enter the library (cut off, or not FITS); docs/api.md in HelioFITS Core. */
        static final int UNSTORABLE = -32001;
        /** JSON-RPC's code for a method the core does not have: an older core. */
        static final int METHOD_NOT_FOUND = -32601;
        /** JSON-RPC's code for params the core does not take: consume, on a core older than schema 6. */
        static final int INVALID_PARAMS = -32602;

        final int code;

        RpcError(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** One {@code hfcore serve} process, spoken to in JSON-RPC lines over its stdin and stdout. */
    static final class Core implements AutoCloseable {

        final Path root;
        private final Process process;
        private final Writer in;
        private final Map<Integer, CompletableFuture<JSONObject>> waiting = new ConcurrentHashMap<>();
        private final AtomicInteger ids = new AtomicInteger();
        private final AtomicBoolean ended = new AtomicBoolean();

        Core(List<String> command, Map<String, String> env, Path root) throws IOException {
            this.root = root;
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.environment().putAll(env);
            builder.environment().put("PYTHONUNBUFFERED", "1");
            process = builder.start();
            in = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            daemon("HelioFITS Core replies", this::readReplies);
            daemon("HelioFITS Core messages", this::readMessages);
        }

        private static void daemon(String name, Runnable body) {
            Thread t = new Thread(body, name);
            t.setDaemon(true);
            t.start();
        }

        private void readReplies() {
            try (BufferedReader out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
                    JSONObject message;
                    try {
                        message = new JSONObject(line);
                    } catch (JSONException e) {
                        continue;
                    }
                    if (!message.has("id") || message.isNull("id"))
                        continue; // a notification (download progress and the like): nothing here waits for one
                    CompletableFuture<JSONObject> reply = waiting.get(message.optInt("id", -1));
                    if (reply == null)
                        continue;
                    JSONObject error = message.optJSONObject("error");
                    if (error != null)
                        reply.completeExceptionally(new RpcError(error.optInt("code"), error.optString("message", "error " + error.optInt("code"))));
                    else
                        // A list result (template.refresh) comes back under "value"; an object as itself.
                        reply.complete(message.opt("result") instanceof JSONObject result ? result
                                : new JSONObject().putOpt("value", message.opt("result")));
                }
            } catch (IOException e) {
                // the pipe broke: the same as the core ending, below
            }
            ended.set(true);
            IOException gone = new IOException("HelioFITS Core ended");
            waiting.values().forEach(reply -> reply.completeExceptionally(gone));
        }

        private void readMessages() {
            try (BufferedReader err = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = err.readLine()) != null)
                    Log.warn("HelioFITS Core: " + line);
            } catch (IOException e) {
                // the core has gone; readReplies reports that
            }
        }

        boolean alive() {
            return process.isAlive() && !ended.get();
        }

        JSONObject call(String method, JSONObject params, Duration timeout) throws IOException {
            int id = ids.incrementAndGet();
            CompletableFuture<JSONObject> reply = new CompletableFuture<>();
            waiting.put(id, reply);
            try {
                if (!alive()) // checked after waiting holds this call, so an ending core cannot strand it
                    throw new IOException("HelioFITS Core ended");
                String request = new JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params).toString();
                synchronized (in) {
                    in.write(request);
                    in.write('\n');
                    in.flush();
                }
                return reply.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (ExecutionException e) {
                throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
            } catch (TimeoutException e) {
                throw new IOException("no answer from HelioFITS Core to " + method + " in " + timeout.toSeconds() + " s", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException(method);
            } finally {
                waiting.remove(id);
            }
        }

        /**
         * Ends the core's input, which is how a core is told to finish: it answers what it was
         * asked first. Never killed: if it is the library's writer, the HelioFITS Cache Manager may be relaying
         * through it, and it stays up until the app has let go.
         */
        @Override
        public void close() {
            try {
                synchronized (in) {
                    in.close();
                }
            } catch (IOException e) {
                // already closed, or the core has gone
            }
        }

        /** The core's exit code once it has ended. */
        int waitForExit() throws InterruptedException {
            return process.waitFor();
        }
    }

}
