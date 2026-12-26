package org.helioviewer.jhv.view.j2k.jpip;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.ehcache.Cache;
import org.ehcache.PersistentCacheManager;

/**
 * The JPEG 2000 caches that releases up to 0.9.4 kept per install come into the shared store
 * (JPIPImport) with nothing about them changed: every frame, a month-old one too; not while a Studio has
 * the cache open; again after a release used it; and a second time over what an interrupted import left.
 * The caches here are real ones, made the way those releases made them, in temp folders.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:$(find lib -name '*.jar' | tr '\n' ':')" org.helioviewer.jhv.view.j2k.jpip.JPIPImportCheck
 */
public final class JPIPImportCheck {

    private static final long DAY = 24 * 3600_000L;

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    /** Every file of a folder with its content and time. */
    private static Map<String, String> snapshot(Path dir) throws Exception {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.filter(Files::isRegularFile).toList())
                out.put(dir.relativize(p).toString(), java.util.Arrays.hashCode(Files.readAllBytes(p)) + " " + Files.getLastModifiedTime(p));
        }
        return out;
    }

    private static void put(PersistentCacheManager manager, int source, long milli, int level, int seed) {
        Cache<String, JPIPCacheManager.Entry> cache = manager.getCache("JPIPStream", String.class, JPIPCacheManager.Entry.class);
        cache.put(source + "+" + milli, new JPIPCacheManager.Entry(level, JPIPStoreCheck.stream(seed, 2000)));
    }

    private static boolean here(String server, int source, long milli, int level, int seed) {
        return JPIPStoreCheck.same(JPIPStore.get(JPIPStore.key(server, source, milli), level), level, seed, 2000);
    }

    public static void main(String[] args) throws Exception {
        Path home = Files.createTempDirectory("hfs-j2kimport").toRealPath();
        System.setProperty("user.home", home.toString());
        if (System.getenv("HFS_HOME") != null || System.getenv("HFS_DATA") != null) {
            System.out.println("  FAIL HFS_HOME or HFS_DATA is set: this check would leave its temporary home");
            System.exit(1);
        }
        long now = System.currentTimeMillis();
        Path old = home.resolve("HFStudio/Cache/JPIPStream-7"), debug = home.resolve("HFStudio-debug/Cache/JPIPStream-7");
        Files.createDirectories(home.resolve("HFStudio-debug/Settings"));
        Files.writeString(home.resolve("HFStudio-debug/Settings/user.properties"), "");
        try (PersistentCacheManager m = JPIPCacheManager.openOld(old, now - 30 * DAY)) {
            put(m, 10, 1000, 0, 1); // last used a month ago: the old release would drop it
        }
        try (PersistentCacheManager m = JPIPCacheManager.openOld(old, now - 5 * DAY)) {
            for (int i = 0; i < 50; i++)
                put(m, 13, 5000 + i, 2, 100 + i);
        }
        try (PersistentCacheManager m = JPIPCacheManager.openOld(debug, now)) {
            put(m, 14, 9000, 0, 7);
        }

        expect("the caches of both installs are found", JPIPImport.oldCaches().containsAll(Set.of(old, debug)));
        Map<String, String> before = snapshot(old), beforeDebug = snapshot(debug);
        int n = JPIPImport.run(JPIPImport.oldCaches(), now);
        boolean all = true;
        for (int i = 0; i < 50; i++)
            all &= here("GSFC", 13, 5000 + i, 2, 100 + i);
        expect("every frame came in (" + n + " of 52)", n == 52 && all && here("GSFC", 14, 9000, 0, 7));
        expect("the one not used for a month too", here("GSFC", 10, 1000, 0, 1));
        expect("for whichever server is asked, as before", here("ROB", 10, 1000, 0, 1));
        expect("neither old cache changed in any way", before.equals(snapshot(old)) && beforeDebug.equals(snapshot(debug)));
        try (Stream<Path> s = Files.list(JPIPStore.root())) {
            expect("no copy of a cache is left behind", s.noneMatch(p -> p.getFileName().toString().startsWith("import-")));
        }
        expect("it is not done twice", JPIPImport.run(JPIPImport.oldCaches(), now + 2 * DAY) == 0);

        // The old release is used again; Studio still open.
        PersistentCacheManager open = JPIPCacheManager.openOld(old, now);
        put(open, 15, 1, 0, 3);
        expect("a cache that is open is left alone", JPIPImport.run(Set.of(old), now + 2 * DAY) == 0 && JPIPStore.get(JPIPStore.key("GSFC", 15, 1), 0) == null);
        open.close();
        expect("a changed cache waits a day", JPIPImport.run(Set.of(old), now + 1000) == 0);
        expect("then its new frame comes in", JPIPImport.run(Set.of(old), now + 2 * DAY) > 0 && here("GSFC", 15, 1, 0, 3));

        // An import cut short: some frames saved, its copy still there, nothing noted down.
        Files.delete(JPIPStore.root().resolve("imported.properties"));
        Files.createDirectories(JPIPStore.root().resolve("import-123/file"));
        JPIPStore.delete(JPIPStore.datasets().stream().filter(d -> d.sourceId() == 13).findFirst().orElseThrow());
        expect("an interrupted import carries on at the next launch", JPIPImport.run(JPIPImport.oldCaches(), now) >= 52 && here("GSFC", 13, 5049, 2, 149)
                && !Files.exists(JPIPStore.root().resolve("import-123")));

        Files.createDirectories(JPIPStore.root().resolve("import-456/file"));
        JPIPImport.run(Set.of(), now);
        expect("what it left goes even when the old caches are gone", !Files.exists(JPIPStore.root().resolve("import-456")));

        System.out.println(failures == 0 ? "JPIPImportCheck: PASS" : "JPIPImportCheck: " + failures + " FAILURE(S)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private JPIPImportCheck() {}
}
