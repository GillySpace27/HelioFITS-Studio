package org.helioviewer.jhv.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.helioviewer.jhv.app.Platform;

/**
 * Every install's settings and sessions are in a folder of its own inside the one data folder (InstallHome, issue 451), on a
 * made-up home: which folder an install gets, and that a debug build's earlier ~/HFStudio-debug is copied there once,
 * with its settings pointing to the copies, the originals left alone and its sessions listed once.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.io.InstallHomeCheck
 */
public final class InstallHomeCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        if (System.getenv("HFS_HOME") != null || System.getenv("HFS_DATA") != null) {
            System.out.println("SKIP: HFS_HOME or HFS_DATA is set, so homes do not follow user.home");
            return;
        }
        Path user = Files.createTempDirectory("hfs-installs").toRealPath();
        Path data = user.resolve("HFStudio"), installs = data.resolve("Installs");

        // Which folder.
        expect("~/HFStudio-debug is the install called debug", InstallHome.folder(user.resolve("HFStudio-debug"), data, user, false).equals(installs.resolve("debug")));
        Path tmp = InstallHome.folder(user.resolve("tmp/a/home"), data, user, false), tmp2 = InstallHome.folder(user.resolve("tmp/b/home"), data, user, false);
        expect("a folder anywhere else gives its name, and two of the same name do not share, got " + tmp + ", " + tmp2,
                tmp.getParent().equals(installs) && tmp.getFileName().toString().startsWith("home-") && !tmp.equals(tmp2));
        expect("the same one always gets the same folder", tmp.equals(InstallHome.folder(user.resolve("tmp/a/../a/home"), data, user, false)));
        expect("a debug folder in another place is not ~/HFStudio-debug", !InstallHome.folder(user.resolve("x/HFStudio-debug"), data, user, false).equals(installs.resolve("debug")));
        expect("one that is in the data folder is taken as it is", InstallHome.folder(installs.resolve("dev-x"), data, user, false).equals(installs.resolve("dev-x")));
        expect("and any is when the run has a data folder of its own", InstallHome.folder(user.resolve("tmp/a"), user.resolve("tmp/data"), user, true).equals(user.resolve("tmp/a")));

        // A copy that fails (here a file stands where a folder should be; a full disk does the same) is finished by the next one.
        Path lost = user.resolve("lost-old"), lostHome = installs.resolve("lost");
        write(lost.resolve("Settings/user.properties"), "a=b\n");
        write(lost.resolve("States/s.jhv"), "{}");
        write(lost.resolve("Templates/t.jhv"), "t");
        write(lostHome.resolve("Templates"), "in the way");
        boolean threw = false;
        try {
            InstallHome.bring(lost, lostHome);
        } catch (IOException e) {
            threw = true;
        }
        expect("a copy that fails says so, and does not count as done", threw && InstallHome.broughtFrom(lostHome) == null && !Files.exists(lostHome.resolve("Settings/user.properties")));
        Files.delete(lostHome.resolve("Templates"));
        expect("the next one does the rest", InstallHome.bring(lost, lostHome) != null && Files.exists(lostHome.resolve("Templates/t.jhv"))
                && Files.exists(lostHome.resolve("Settings/user.properties")) && lost.equals(InstallHome.broughtFrom(lostHome)));
        Files.move(lostHome, user.resolve("lost-new")); // not in the way of what follows
        other(user, "blocked");

        // A debug build with what it had before.
        Path old = user.resolve("HFStudio-debug"), home = installs.resolve("debug");
        Path session = old.resolve("States/mine.jhv"), outside = user.resolve("Documents/other.jhv");
        write(session, "{\"mine\":1}");
        write(outside, "{}");
        write(old.resolve("States/Recovery/mine (debug) recovery 0.jhv"), "{}");
        write(old.resolve("States/running.json"), "{\"1\":{}}");
        write(old.resolve("Templates/t.jhv"), "template");
        write(old.resolve("Exports/a.png"), "export");
        write(old.resolve("Logs/a.log"), "log");
        Files.setLastModifiedTime(session, FileTime.fromMillis(1_700_000_000_000L));
        Properties p = new Properties();
        p.setProperty("session.mainFile", session.toString());
        p.setProperty("recentSessions", session + "\n" + outside);
        p.setProperty("path.state", old.resolve("States") + java.io.File.separator);
        p.setProperty("path.local", old.resolve("Downloads").toString());
        p.setProperty("display.theme", "caf\u00e9");
        Files.createDirectories(old.resolve("Settings"));
        try (java.io.Writer w = Files.newBufferedWriter(old.resolve("Settings/user.properties"), StandardCharsets.UTF_8)) {
            p.store(w, null);
        }
        write(home.resolve("States/t.jhv"), "from a first copy that was cut off");
        write(old.resolve("States/t.jhv"), "old");
        Map<String, String> before = contents(old);

        System.setProperty("user.home", user.toString()); // before Directories loads
        System.setProperty("hfs.home", home.toString()); // what release/debug-build.sh asks for
        Directories.createPersistentDirs();
        expect("a debug build lives in the data folder", Path.of(Directories.HOME.getPath()).equals(home) && Path.of(Directories.STATES.getPath()).equals(home.resolve("States")));
        expect("its session is there, with its date", Files.readString(home.resolve("States/mine.jhv")).equals("{\"mine\":1}")
                && Files.getLastModifiedTime(home.resolve("States/mine.jhv")).toMillis() == 1_700_000_000_000L);
        expect("and its autosaves and templates", Files.exists(home.resolve("States/Recovery/mine (debug) recovery 0.jhv")) && Files.exists(home.resolve("Templates/t.jhv")));
        expect("a file that was there is not replaced", Files.readString(home.resolve("States/t.jhv")).startsWith("from a first"));
        expect("logs, exports and the list of running copies are not copied", !Files.exists(home.resolve("Logs/a.log")) && !Files.exists(home.resolve("Exports"))
                && !Files.exists(home.resolve("States/running.json")));
        Properties now = new Properties();
        try (java.io.Reader r = Files.newBufferedReader(home.resolve("Settings/user.properties"), StandardCharsets.UTF_8)) {
            now.load(r);
        }
        expect("its settings came along, letters and all", "caf\u00e9".equals(now.getProperty("display.theme")));
        expect("the open session is the copy", home.resolve("States/mine.jhv").toString().equals(now.getProperty("session.mainFile")));
        expect("so is a recent one, and one kept elsewhere stays there", (home.resolve("States/mine.jhv") + "\n" + outside).equals(now.getProperty("recentSessions")));
        expect("new sessions are saved in the new folder", Path.of(now.getProperty("path.state")).equals(home.resolve("States")));
        Path downloads = Path.of(Directories.DOWNLOADS.getPath());
        expect("downloads are in one folder for every Studio, got " + downloads, Platform.isWindows() || downloads.equals(data.resolve("Downloads")));
        DataSources.initSources(); // as HFStudio.main: before the settings
        org.helioviewer.jhv.app.Settings.load();
        expect("the Open dialogs start there, not in the old folder's, got " + org.helioviewer.jhv.app.Settings.getProperty("path.local"),
                downloads.equals(Path.of(org.helioviewer.jhv.app.Settings.getProperty("path.local"))));
        expect("nor in the one a first test build made", Directories.isOwnDownloads(home.resolve("Downloads") + java.io.File.separator));
        expect("a folder the person opened files from stays", !Directories.isOwnDownloads(old.resolve("Downloads/mine").toString())
                && !Directories.isOwnDownloads(user.resolve("Downloads").toString()) && !Directories.isOwnDownloads(downloads.toString()));
        expect("nothing in the old folder changed", before.equals(contents(old)));
        expect("its older exports are found where they are", old.resolve("Exports").equals(OneStore.own(Directories.EXPORTS)));
        expect("the old folder is not listed as another install", Siblings.listed().isEmpty() && Siblings.states().isEmpty());
        expect("but its older downloads are still found", Siblings.homes().equals(List.of(old)));

        write(old.resolve("States/later.jhv"), "{}");
        Files.delete(home.resolve("States/mine.jhv"));
        Directories.createPersistentDirs();
        expect("it is copied once: a session deleted since stays deleted", !Files.exists(home.resolve("States/mine.jhv")) && !Files.exists(home.resolve("States/later.jhv")));

        write(installs.resolve("dev-x/Settings/user.properties"), "");
        write(installs.resolve("dev-x/States/x.jhv"), "{}");
        expect("another install in the data folder is found, by its name", Siblings.listed().equals(List.of(installs.resolve("dev-x")))
                && Siblings.states().size() == 1 && Siblings.states().getFirst().install().equals("dev-x"));

        System.out.println(failures == 0 ? "InstallHomeCheck: all passed" : "InstallHomeCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** A launch that cannot copy goes on with the old folder, so nobody meets an empty Studio. */
    private static void other(Path user, String name) throws Exception {
        Path old = user.resolve("HFStudio-" + name), home = user.resolve("HFStudio/Installs").resolve(name);
        write(old.resolve("Settings/user.properties"), "a=b\n");
        write(old.resolve("States/s.jhv"), "{}");
        write(home.resolve("States"), "in the way");
        List<String> cmd = new java.util.ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Duser.home=" + user, "-Dhfs.home=" + home));
        if (Runtime.version().feature() < 25)
            cmd.add("--enable-preview");
        cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), Home.class.getName()));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor();
        expect("a launch that cannot copy goes on with the sessions where they are, and says so, got " + out.strip(),
                out.contains("home=" + old + java.io.File.separator) && out.contains("tries again"));
        Files.move(old, user.resolve("tried-" + name));
        Files.move(home, user.resolve("tried-home-" + name));
    }

    /** Prints the home a launch gets. */
    public static final class Home {
        public static void main(String[] args) {
            System.out.println("home=" + Directories.HOME.getPath());
            System.out.println("note=" + Directories.migrationNote);
        }
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static Map<String, String> contents(Path dir) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.filter(Files::isRegularFile).toList())
                out.put(dir.relativize(p).toString(), Files.getLastModifiedTime(p) + " " + Files.readString(p, StandardCharsets.ISO_8859_1));
        }
        return out;
    }

    private InstallHomeCheck() {}
}
