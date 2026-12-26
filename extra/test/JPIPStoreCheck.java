package org.helioviewer.jhv.view.j2k.jpip;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.helioviewer.jhv.io.Directories;

/**
 * The store of JPEG 2000 frames that every Studio on a computer shares (JPIPStore): a frame saved by one
 * install is there for another with a home of its own, while both run; a finer frame serves a coarser
 * request and replaces the coarser file; a damaged file is a miss and is replaced; a server's frames are
 * not another's; HFS_DATA keeps a test run away from the real folder. Every home here is a temp folder.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.view.j2k.jpip.JPIPStoreCheck
 */
public final class JPIPStoreCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    static JPIPStream stream(int seed, int size) {
        JPIPStream s = new JPIPStream();
        byte[] data = new byte[size];
        new java.util.Random(seed).nextBytes(data);
        s.databins.add(new JPIPStream.Databin(Constants.Bin.MAIN_HEADER_DATABIN, 0, true, data));
        s.databins.add(new JPIPStream.Databin(Constants.Bin.PRECINCT_DATABIN, seed, false, new byte[]{1, 2, 3}));
        return s;
    }

    static boolean same(JPIPCacheManager.Entry entry, int level, int seed, int size) {
        if (entry == null || entry.level() != level || entry.stream().databins.size() != 2)
            return false;
        JPIPStream want = stream(seed, size);
        for (int i = 0; i < 2; i++) {
            JPIPStream.Databin a = entry.stream().databins.get(i), b = want.databins.get(i);
            if (a.klassID() != b.klassID() || a.binID() != b.binID() || a.complete() != b.complete() || !java.util.Arrays.equals(a.data(), b.data()))
                return false;
        }
        return true;
    }

    private static Process other(Path userHome, Path hfsHome, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream().filter(a -> a.startsWith("--enable")).forEach(cmd::add);
        cmd.addAll(List.of("-Djava.awt.headless=true", "-Duser.home=" + userHome, "-Dhfs.home=" + hfsHome,
                "-cp", System.getProperty("java.class.path"), JPIPStoreCheck.class.getName()));
        cmd.addAll(List.of(args));
        return new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    private static final int MANY = 200;

    /** Another install: reads what the first one saved, saves frames of its own, and says so while it stays open. */
    private static void otherInstall() throws Exception {
        boolean own = !Directories.HOME.getPath().startsWith(Directories.dataHome());
        System.out.println(own && same(JPIPStore.get(JPIPStore.key("GSFC", 10, 1000), 3), 0, 1, 5000) ? "READ" : "MISSED");
        for (int i = 0; i < MANY; i++) // the first install saves the same frames now
            JPIPStore.store(JPIPStore.key("GSFC", 11, i), 0, () -> stream(7, 3000));
        System.out.println("SAVED");
        System.in.read(); // stays open until the first one is done
    }

    private static long files(Path dir) throws Exception {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).count();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            otherInstall();
            return;
        }
        Path home = Files.createTempDirectory("hfs-j2kstore").toRealPath();
        System.setProperty("user.home", home.toString());
        if (System.getenv("HFS_HOME") != null || System.getenv("HFS_DATA") != null) {
            System.out.println("  FAIL HFS_HOME or HFS_DATA is set: this check would leave its temporary home");
            System.exit(1);
        }
        Path store = home.resolve("HFStudio/JPEG2000/v1");
        expect("the store is in ~/HFStudio", JPIPStore.root().equals(store));

        String key = JPIPStore.key("GSFC", 10, 1000);
        expect("an empty store has nothing", JPIPStore.get(key, 8) == null);
        expect("a coarse frame is saved", JPIPStore.store(key, 3, () -> stream(3, 500)));
        expect("and comes back as it was", same(JPIPStore.get(key, 3), 3, 3, 500));
        expect("it does not serve a finer request", JPIPStore.get(key, 2) == null);
        expect("the full frame is saved over it", JPIPStore.store(key, 0, () -> stream(1, 5000)));
        expect("and serves every request", same(JPIPStore.get(key, 0), 0, 1, 5000) && same(JPIPStore.get(key, 3), 0, 1, 5000));
        expect("the coarse file is gone", files(store.resolve("frames")) == 1);
        expect("a coarser frame is not saved beside it", JPIPStore.store(key, 5, () -> {
            throw new AssertionError("asked for a frame it did not need");
        }) && files(store.resolve("frames")) == 1);

        expect("another server's frame of that number and time is another frame", JPIPStore.get(JPIPStore.key("ROB", 10, 1000), 3) == null);
        String odd = JPIPStore.key("../my + server*", 10, 1000);
        expect("a server named by the user stays inside the store", JPIPStore.store(odd, 0, () -> stream(9, 10)) && same(JPIPStore.get(odd, 0), 0, 9, 10)
                && files(home) == files(store));
        expect("and is listed under its own name", JPIPStore.datasets().stream().anyMatch(d -> "../my + server*".equals(d.server()) && d.frames() == 1));

        // Damage: half a file, and a changed byte.
        Path file;
        try (Stream<Path> s = Files.walk(store.resolve("frames/GSFC"))) {
            file = s.filter(Files::isRegularFile).findFirst().orElseThrow();
        }
        byte[] whole = Files.readAllBytes(file);
        byte[] changed = whole.clone();
        changed[whole.length / 2] ^= 1;
        for (byte[] bad : List.of(java.util.Arrays.copyOf(whole, whole.length / 2), changed, new byte[0])) {
            Files.write(file, bad);
            expect("a damaged file (" + bad.length + " bytes) is a miss", JPIPStore.get(key, 0) == null);
            expect("and the next download replaces it", JPIPStore.store(key, 0, () -> stream(1, 5000)) && same(JPIPStore.get(key, 0), 0, 1, 5000));
        }

        // A second install, running at the same time.
        Process second = other(home, home.resolve("HFStudio-debug"), "other");
        try (BufferedReader out = new BufferedReader(new InputStreamReader(second.getInputStream()))) {
            expect("another install reads the frame from the same store", "READ".equals(out.readLine()));
            for (int i = 0; i < MANY; i++)
                if (!JPIPStore.store(JPIPStore.key("GSFC", 11, i), 0, () -> stream(7, 3000)) || !same(JPIPStore.get(JPIPStore.key("GSFC", 11, i), 0), 0, 7, 3000))
                    failures++;
            expect("both save the same frames at once", "SAVED".equals(out.readLine()) && failures == 0);
            int good = 0;
            for (int i = 0; i < MANY; i++)
                good += same(JPIPStore.get(JPIPStore.key("GSFC", 11, i), 0), 0, 7, 3000) ? 1 : 0;
            expect("and all " + MANY + " are whole while both are open: " + good, second.isAlive() && good == MANY);
        } finally {
            second.getOutputStream().close();
            if (!second.waitFor(20, TimeUnit.SECONDS))
                second.destroyForcibly();
        }
        expect("nothing half-written is left", files(store.resolve("tmp")) == 0);
        expect("the other install's own home has no frames", !Files.exists(home.resolve("HFStudio-debug/JPEG2000")));

        // Cache Manager: per source, and only what was asked for.
        JPIPStore.Dataset eleven = JPIPStore.datasets().stream().filter(d -> d.sourceId() == 11).findFirst().orElseThrow();
        expect("a dataset has its frames, span and size", eleven.frames() == MANY && eleven.start() == 0 && eleven.end() == MANY - 1 && eleven.bytes() > MANY * 3000L);
        expect("deleting it leaves the others", JPIPStore.delete(eleven) == 0 && JPIPStore.get(JPIPStore.key("GSFC", 11, 5), 0) == null && JPIPStore.get(key, 0) != null);

        // A run that must not touch the real folder.
        Path elsewhere = Files.createTempDirectory("hfs-elsewhere");
        System.setProperty("hfs.data", elsewhere.toString());
        expect("HFS_DATA names another store", JPIPStore.root().startsWith(elsewhere) && JPIPStore.get(key, 0) == null);
        System.clearProperty("hfs.data");

        // The folder cannot be used (a drive that is not connected): the default one, and no exception.
        Path blocker = Files.writeString(Files.createTempDirectory("hfs-blocker").resolve("file"), "x");
        Files.writeString(home.resolve("HFStudio/storage.properties"), "jpeg2000=" + blocker.resolve("gone").toString().replace("\\", "\\\\") + "\n");
        Process third = other(home, home.resolve("HFStudio-debug"), "other");
        try (BufferedReader out = new BufferedReader(new InputStreamReader(third.getInputStream()))) {
            expect("a chosen folder on a missing drive falls back to the default one, in another install too", "READ".equals(out.readLine()));
        } finally {
            third.getOutputStream().close();
            third.waitFor(20, TimeUnit.SECONDS);
        }

        JPIPStore.clear();
        expect("clear empties the store", JPIPStore.get(key, 0) == null && JPIPStore.datasets().isEmpty());

        System.out.println(failures == 0 ? "JPIPStoreCheck: PASS" : "JPIPStoreCheck: " + failures + " FAILURE(S)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private JPIPStoreCheck() {}
}
