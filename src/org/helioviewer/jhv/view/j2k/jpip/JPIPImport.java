package org.helioviewer.jhv.view.j2k.jpip;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.FileUtils;
import org.helioviewer.jhv.io.Siblings;

import org.ehcache.Cache;
import org.ehcache.PersistentCacheManager;

/**
 * Brings the frames in the JPEG 2000 caches that each install kept for itself into {@link JPIPStore}.
 *
 * <p>An old cache is never changed: it belongs to a release that may still be used, which goes on
 * finding it where it left it. It is copied to a folder of ours, the copy is opened, and what is in it
 * is saved frame by frame. An interrupted import is started again at the next launch and passes over
 * the frames it already saved. A cache is left for another day while a copy of Studio has it open.
 */
final class JPIPImport {

    private static final String OLD = "JPIPStream-7";
    private static final String CLEAN = ".clean"; // Ehcache's own mark: closed properly, and nobody has it open since
    private static final String DONE = "imported.properties";
    private static final int DELETE_TRIES = 10;
    private static final long AGAIN_MS = 24 * 3600_000L; // a release in daily use changes its cache at every launch

    /** The old caches of this install, of the regular one and of the others on this computer. */
    static Set<Path> oldCaches() {
        Set<Path> out = new LinkedHashSet<>();
        out.add(Path.of(Directories.CACHE.getPath(), OLD));
        out.add(Path.of(Directories.dataHome(), "Cache", OLD));
        for (Path home : Siblings.homes())
            out.add(home.resolve("Cache").resolve(OLD));
        out.removeIf(dir -> !Files.isDirectory(dir));
        return out;
    }

    static void inBackground() {
        Thread t = new Thread(() -> {
            JPIPStore.sweep();
            run(oldCaches(), System.currentTimeMillis());
        }, "HFS-JPIPImport");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** @return how many frames were saved or already here */
    static int run(Set<Path> caches, long now) {
        if (caches.isEmpty() && !Files.isDirectory(JPIPStore.root()))
            return 0; // nothing to bring in, and nothing an earlier import can have left
        int frames = 0;
        try {
            Path root = Files.createDirectories(JPIPStore.root());
            try (FileChannel channel = FileChannel.open(root.resolve("import.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock lock = channel.tryLock()) {
                if (lock == null)
                    return 0; // another copy of Studio is doing it
                try (DirectoryStream<Path> stale = Files.newDirectoryStream(root, "import-*")) { // an import that was cut short; the lock says it is not running
                    for (Path dir : stale)
                        deleteCopy(dir);
                }
                for (Path cache : caches)
                    frames += importOne(root, cache, now);
            }
        } catch (OverlappingFileLockException e) {
            return 0; // this copy is already doing it
        } catch (IOException e) {
            Log.warn("Could not bring the old JPEG 2000 caches in; trying again at the next launch", e);
        }
        return frames;
    }

    private static int importOne(Path root, Path cache, long now) throws IOException {
        Properties done = new Properties();
        Path record = root.resolve(DONE);
        if (Files.isRegularFile(record))
            try (InputStream in = Files.newInputStream(record)) {
                done.load(in);
            }
        String key = cache.toRealPath().toString();
        String mark = done.getProperty(key + ".state"), when = done.getProperty(key + ".when", "");
        State state = state(cache);
        if (state.toString().equals(mark) || when.matches("\\d{1,18}") && now - Long.parseLong(when) < AGAIN_MS)
            return 0;
        if (!Files.exists(cache.resolve(CLEAN))) {
            Log.info("Not importing " + cache + " now: a running Studio has it open, or it was not closed properly");
            return 0;
        }
        if (Files.getFileStore(root).getUsableSpace() < 2 * state.bytes() + (4L << 30)) {
            Log.info("Not importing " + cache + ": there is not enough free space for a second copy of it");
            return 0;
        }

        Path copy = Files.createTempDirectory(root, "import-");
        try {
            copyTree(cache, copy);
            if (!Files.exists(cache.resolve(CLEAN)) || !state.equals(state(cache))) {
                Log.info("Not importing " + cache + " now: it was opened while it was being copied");
                return 0;
            }
            int[] frames = save(copy);
            Log.info("Brought " + frames[0] + " JPEG 2000 frames in from " + cache + (frames[1] == 0 ? "" : ", " + frames[1] + " could not be saved") + "; the old cache is unchanged");
            if (frames[1] == 0)
                done.setProperty(key + ".state", state.toString()); // all of it: not again until it changes
            done.setProperty(key + ".when", String.valueOf(now));
            Path tmp = root.resolve(DONE + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                done.store(out, "Old JPEG 2000 caches already brought in: the size and time of each, and when");
            }
            Files.move(tmp, record, StandardCopyOption.REPLACE_EXISTING);
            return frames[0];
        } finally {
            deleteCopy(copy);
        }
    }

    /**
     * Ehcache leaves its files mapped into memory when it closes, until the next garbage collection, and
     * Windows does not delete a mapped file. The copy can be 8 GB, so it does not wait for the next launch.
     */
    private static void deleteCopy(Path copy) {
        for (int i = 0; ; i++) {
            try {
                FileUtils.deleteDir(copy);
                return;
            } catch (IOException e) {
                if (i == DELETE_TRIES) {
                    Log.warn("Not all of " + copy + " could be deleted; the next launch tries again", e);
                    return;
                }
            }
            System.gc();
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Every frame of a copied cache into the store. @return saved, not saved */
    private static int[] save(Path copy) throws IOException {
        int[] n = new int[2];
        try (PersistentCacheManager manager = JPIPCacheManager.openOld(copy, 0)) { // at time 0 nothing in it is a week old
            for (Cache.Entry<String, JPIPCacheManager.Entry> e : manager.getCache("JPIPStream", String.class, JPIPCacheManager.Entry.class)) {
                String[] name = e.getKey().split("\\+"); // source id + time, as the old releases wrote it
                boolean ok = false;
                try {
                    ok = name.length == 2 && JPIPStore.storeImported(Integer.parseInt(name[0]), Long.parseLong(name[1]), e.getValue());
                } catch (NumberFormatException ignore) {
                    // not a frame; counted
                }
                n[ok ? 0 : 1]++;
            }
        } catch (RuntimeException e) { // Ehcache's own exceptions are all unchecked
            throw new IOException("Could not read the copy of an old JPEG 2000 cache", e);
        }
        return n;
    }

    /** Total size and newest time of a cache's files, which change whenever it is used. */
    private record State(long bytes, long newest) {}

    private static State state(Path dir) throws IOException {
        long[] s = new long[2];
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                s[0] += attrs.size();
                s[1] = Math.max(s[1], attrs.lastModifiedTime().toMillis());
                return FileVisitResult.CONTINUE;
            }
        });
        return new State(s[0], s[1]);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, to.resolve(from.relativize(file).toString()), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private JPIPImport() {}
}
