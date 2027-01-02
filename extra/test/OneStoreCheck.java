package org.helioviewer.jhv.io;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.helioviewer.jhv.app.Settings;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One data folder per computer (OneStore, issue 451), on made-up homes: this process is a debug build with a home of its
 * own, a second process is the regular install, and a third home is an older build's. Exports, downloads, models and
 * catalogues of all go to the regular data folder; a download any of them has is not fetched again; the older exports are
 * copied beside their records, once, and go on after a kill; nothing in an old folder changes; a folder choice
 * and a cache cap are for all of them; and a file another install's session names is not evicted.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.io.OneStoreCheck
 */
public final class OneStoreCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            regular(args);
            return;
        }
        if (System.getenv("HFS_HOME") != null || System.getenv("HFS_DATA") != null || System.getenv("HFCORE_HOME") != null) {
            System.out.println("SKIP: HFS_HOME, HFS_DATA or HFCORE_HOME is set, so homes do not follow user.home");
            return;
        }
        Path user = Files.createTempDirectory("hfs-onestore").toRealPath();
        Path data = user.resolve("HFStudio"), own = user.resolve("HFStudio-debug"), older = user.resolve("HFStudio-older");
        System.setProperty("user.home", user.toString()); // before Directories loads
        System.setProperty("hfs.home", own.toString());

        // What was there before: a regular install, an older build, and this one's own files.
        write(data.resolve("Settings/user.properties"), "");
        write(data.resolve("Exports/movie.mp4"), "the regular one");
        write(older.resolve("Settings/user.properties"), "");
        write(own.resolve("Settings/user.properties"), "");
        write(own.resolve("Exports/movie.mp4"), "the debug one");
        write(own.resolve("Exports/movie.mp4.hfrec"), "{\"of\":\"movie.mp4\"}");
        write(own.resolve("Exports/python-1/x.fits"), "fits");
        write(own.resolve("Exports/python-1/hfrecord.json"), "{}");
        write(own.resolve("Exports/dl1.tmp"), "half");
        Files.setLastModifiedTime(own.resolve("Exports/movie.mp4"), FileTime.fromMillis(1_700_000_000_000L));
        URI inOlder = URI.create("https://x.example/older.fits.txt"), inOwn = URI.create("https://x.example/own.txt");
        write(older.resolve("FileCache").resolve(NetFileCache.cacheNames(inOlder).getFirst()), "from the older build");
        write(own.resolve("FileCache").resolve(NetFileCache.cacheNames(inOwn).getLast()), "from this build, by its old name");
        write(own.resolve("Catalogs/stars.csv"), "stars");
        write(own.resolve("Catalogs/Comets/c.json"), "{}");
        Map<String, String> before = contents(own), beforeOlder = contents(older);
        Path home = data.resolve("Installs/debug"); // where its settings and sessions are now (InstallHomeCheck)

        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        String sep = File.separator;
        for (Object[] d : new Object[][]{{Directories.EXPORTS, "Exports"}, {Directories.FILECACHE, "FileCache"},
                {Directories.JPEG2000, "JPEG2000"}, {Directories.MODELS, "Models"}, {Directories.CATALOGS, "Catalogs"}})
            expect(d[0] + " is in the shared folder", ((Directories) d[0]).getPath().equals(data + sep + d[1] + sep));
        for (Directories d : new Directories[]{Directories.SETTINGS, Directories.STATES, Directories.TEMPLATES, Directories.LOGS})
            expect(d + " is in this install's own folder, inside the data folder", Path.of(d.getPath()).startsWith(home));

        // Downloads: what any install has is not fetched again (these addresses do not exist).
        expect("a download an older build has is found where it is", NetFileCache.cachedFile(inOlder).toPath().startsWith(older));
        DataUri got = NetFileCache.get(inOlder);
        expect("and copied into the shared cache when it is asked for", got.file().toPath().startsWith(data.resolve("FileCache"))
                && Files.readString(got.file().toPath()).equals("from the older build"));
        got = NetFileCache.get(inOwn);
        expect("this install's own older cache too, also by the name of before 2026-09-28", got.file().toPath().startsWith(data.resolve("FileCache"))
                && Files.readString(got.file().toPath()).startsWith("from this build"));
        expect("then it is found in the shared one", NetFileCache.cachedFile(inOlder).toPath().startsWith(data.resolve("FileCache")));
        expect("no unfinished copy is left", names(data.resolve("FileCache")).stream().noneMatch(n -> n.endsWith(".tmp")));

        AtomicInteger asked = new AtomicInteger();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", e -> {
            asked.incrementAndGet();
            byte[] body = "served".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200, body.length);
            e.getResponseBody().write(body);
            e.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/new.txt";
        NetFileCache.get(URI.create(url));
        expect("a new download is fetched once (asked " + asked + ")", asked.get() == 1);

        // The regular install, a process of its own, while this one runs.
        String said = other(user, url, inOlder.toString());
        expect("the regular install has the same folders and finds both files without asking a server, said: " + said,
                said.contains("exports=" + data + sep + "Exports" + sep) && said.contains("new=served") && said.contains("older=from the older build") && asked.get() == 1);
        server.stop(0);
        expect("it writes to the one list of moved files", Files.isRegularFile(data.resolve("FileCache").resolve(LibraryStore.MOVES)));

        // Catalogues and models.
        expect("a catalogue is brought over", Files.readString(OneStore.catalog("stars.csv")).equals("stars") && Files.exists(data.resolve("Catalogs/stars.csv")));
        expect("and a folder of them", Files.exists(OneStore.catalogFolder("Comets").resolve("c.json")) && Files.exists(data.resolve("Catalogs/Comets/c.json")));
        write(data.resolve("Catalogs/names.txt"), "shared");
        write(own.resolve("Catalogs/names.txt"), "own");
        expect("one that is there already is not replaced", Files.readString(OneStore.catalog("names.txt")).equals("shared"));
        Files.delete(own.resolve("Catalogs/names.txt"));

        exports(own, home, data);
        expect("nothing in this install's old folder changed", before.equals(contents(own)));
        expect("nor in the older build's", beforeOlder.equals(contents(older)));

        choices(home, data);
        cap(data, older);
        legacy(user);

        System.out.println(failures == 0 ? "OneStoreCheck: all passed" : "OneStoreCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void exports(Path own, Path home, Path data) throws IOException {
        Path from = own.resolve("Exports"), exports = data.resolve("Exports"), to = exports.resolve("From HFStudio-debug");
        boolean threw = false;
        try {
            OneStore.bringExports(from, home, exports, Long.MAX_VALUE / 2);
        } catch (IOException e) {
            threw = e.getMessage().contains("not enough room");
        }
        expect("with too little room nothing is copied, and it says so", threw && !Files.exists(to));
        threw = false;
        try {
            OneStore.bringExports(from, home, data.resolve("not-connected"), 0);
        } catch (IOException e) {
            threw = true;
        }
        expect("a folder that is not there is not made", threw && !Files.exists(data.resolve("not-connected")));

        // A run that was killed: one file written down, one copied but not written down, one half copied.
        write(home.resolve(OneStore.BROUGHT), "folder\tFrom HFStudio-debug\nfile\tpython-1/x.fits\nfile\tpyth");
        write(to.resolve("python-1/x.fits"), "fits");
        write(to.resolve("movie.mp4.hfrec"), "{\"of\":\"movie.mp4\"}");
        write(to.resolve("hfs-copy-123.tmp"), "ha");
        try (FileChannel c = FileChannel.open(home.resolve(OneStore.BROUGHT), StandardOpenOption.WRITE); FileLock held = c.lock()) {
            expect("two at once: the second leaves it to the first", held.isValid() && OneStore.bringExports(from, home, exports, 0) == null);
        }
        OneStore.Brought b = OneStore.bringExports(from, home, exports, 0);
        expect("it goes on where it stopped, got " + b, b != null && b.copied() == 2 && b.failed() == 0 && b.left() == 0);
        expect("each export is beside its record, in a folder named after the install", Files.readString(to.resolve("movie.mp4")).equals("the debug one")
                && Files.exists(to.resolve("movie.mp4.hfrec")) && Files.exists(to.resolve("python-1/hfrecord.json")));
        expect("with its own date", Files.getLastModifiedTime(to.resolve("movie.mp4")).toMillis() == 1_700_000_000_000L);
        expect("the regular install's export of the same name is as it was", Files.readString(exports.resolve("movie.mp4")).equals("the regular one"));
        expect("no unfinished copy is left, and a download in flight is not an export", names(to).equals(List.of("movie.mp4", "movie.mp4.hfrec", "python-1")));

        Files.delete(to.resolve("movie.mp4"));
        b = OneStore.bringExports(from, home, exports, 0);
        expect("an export deleted from the shared folder stays deleted", b != null && b.copied() == 0 && !Files.exists(to.resolve("movie.mp4")));
        write(from.resolve("later.png"), "later");
        write(to.resolve("later.png"), "another");
        b = OneStore.bringExports(from, home, exports, 0);
        expect("a file that has the name already is not replaced", b != null && b.left() == 1 && Files.readString(to.resolve("later.png")).equals("another"));
        Files.delete(from.resolve("later.png"));
        write(from.resolve("whole.png"), "whole");
        write(to.resolve("whole.png"), "whole");
        b = OneStore.bringExports(from, home, exports, Long.MAX_VALUE / 2);
        expect("one copied just before a kill needs no room to be written down", b != null && b.copied() == 0 && b.left() == 0
                && Files.readString(home.resolve(OneStore.BROUGHT)).contains("file\twhole.png"));
        Files.delete(from.resolve("whole.png"));
        expect("a folder is never copied into itself", OneStore.bringExports(from, home, from.resolve("python-1"), 0) == null);
    }

    private static void choices(Path own, Path data) throws IOException {
        Path drive = Files.createTempDirectory("hfs-onestore-drive").toRealPath().resolve("ex");
        StorageFolders.choose(StorageFolders.EXPORTS, drive.toString());
        expect("a folder chosen in one Studio is written where all read it", Directories.EXPORTS.getPath().equals(drive + File.separator)
                && Files.readString(data.resolve("storage.properties")).contains("exports=")
                && !Files.exists(own.resolve("storage.properties")) && StorageFolders.shared(StorageFolders.EXPORTS));
        Path mine = drive.resolveSibling("mine");
        write(own.resolve("storage.properties"), "exports=" + mine.toString().replace("\\", "\\\\") + "\n");
        StorageFolders.reset();
        expect("a choice this install made for itself is still followed", Directories.EXPORTS.getPath().equals(mine + File.separator) && !StorageFolders.shared(StorageFolders.EXPORTS));
        StorageFolders.choose(StorageFolders.EXPORTS, null);
        expect("Use default takes it back to what every Studio uses", Directories.EXPORTS.getPath().equals(drive + File.separator));
        write(own.resolve("storage.properties"), "exports=" + mine.toString().replace("\\", "\\\\") + "\n");
        StorageFolders.reset();
        Path third = drive.resolveSibling("third");
        StorageFolders.choose(StorageFolders.EXPORTS, third.toString());
        expect("and a new choice is for every Studio", Directories.EXPORTS.getPath().equals(third + File.separator) && StorageFolders.shared(StorageFolders.EXPORTS));
        StorageFolders.choose(StorageFolders.EXPORTS, null);
        expect("the default is the shared folder", Directories.EXPORTS.getPath().equals(data.resolve("Exports") + File.separator));
        Files.delete(own.resolve("storage.properties"));
    }

    private static void cap(Path data, Path older) throws IOException {
        Settings.setProperty(CacheCap.KEY, "0.000001");
        expect("a cap in this install's own settings does not empty the shared cache", CacheCap.capBytes() == 0);
        URI used = URI.create("https://x.example/used.txt");
        String keep = NetFileCache.cacheNames(used).getFirst();
        write(data.resolve("FileCache").resolve(keep), "x".repeat(2000));
        write(data.resolve("FileCache/unused"), "x".repeat(2000));
        String session = new JSONObject().put("imageLayers", new JSONArray().put(new JSONObject().put("uri", used.toString()))).toString();
        write(older.resolve("States/Recovery/autosave.jhv"), session);
        Settings.setProperty(Siblings.ENABLED_KEY, "false");
        CacheCap.set("0.000001"); // about 1 KB
        expect("a cap set here is for every Studio", CacheCap.capBytes() > 0 && Files.readString(data.resolve("storage.properties")).contains(CacheCap.KEY));
        CacheCap.enforce();
        expect("over it, a file another install's session names stays", Files.exists(data.resolve("FileCache").resolve(keep)));
        expect("and one nobody names goes", !Files.exists(data.resolve("FileCache/unused")));
        CacheCap.set("");
        Settings.setProperty(Siblings.ENABLED_KEY, "true");
        expect("blank means no cap again", CacheCap.capBytes() == 0 && CacheCap.setting() == null);
        expect("also for the regular install, which may have one in its own settings", "0".equals(StorageFolders.sharedValue(CacheCap.KEY)));
        Files.delete(older.resolve("States/Recovery/autosave.jhv"));
    }

    /** A debug build ran first on a computer whose ~/HFStudio does not exist yet: the regular one still carries the old settings over. */
    private static void legacy(Path user) throws Exception {
        Path home = Files.createTempDirectory("hfs-onestore-legacy").toRealPath();
        write(home.resolve("JHelioviewer-SWHV/Settings/user.properties"), "a=b\n");
        for (String shared : new String[]{"JPEG2000", "Exports", "FileCache", "Models", "Catalogs", "Installs/debug/Settings"})
            Files.createDirectories(home.resolve("HFStudio").resolve(shared));
        write(home.resolve("HFStudio/storage.properties"), "");
        other(home);
        expect("a folder with nothing but shared data does not count as an install", Files.exists(home.resolve("HFStudio/Settings/user.properties")));
        expect("and the test's own home is another one", !home.equals(user));
    }

    // ---- the regular install ----

    private static String other(Path user, String... urls) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Djava.awt.headless=true", "-Duser.home=" + user));
        if (Runtime.version().feature() < 25)
            cmd.add("--enable-preview");
        cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), OneStoreCheck.class.getName(), "regular"));
        cmd.addAll(List.of(urls));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return p.waitFor() == 0 ? out : "FAILED " + out;
    }

    private static void regular(String[] args) throws Exception {
        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        System.out.println("exports=" + Directories.EXPORTS.getPath());
        if (args.length < 3)
            return;
        System.out.println("new=" + Files.readString(NetFileCache.get(URI.create(args[1])).file().toPath()));
        System.out.println("older=" + Files.readString(NetFileCache.get(URI.create(args[2])).file().toPath()));
        LibraryStore.remember(Path.of(System.getProperty("user.home"), "Lib"), "abc", "store/a.fits");
        System.exit(0); // the cache's threads
    }

    // ---- files ----

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static Map<String, String> contents(Path dir) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.filter(Files::isRegularFile).toList())
                out.put(dir.relativize(p).toString(), Files.getLastModifiedTime(p) + " " + Files.readString(p, StandardCharsets.ISO_8859_1));
        }
        return out;
    }

    private OneStoreCheck() {}
}
