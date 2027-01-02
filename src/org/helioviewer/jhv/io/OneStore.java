package org.helioviewer.jhv.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;

/**
 * One data folder per computer (issue 451): exports, downloads, 3D models and catalogues are kept in
 * {@link Directories#dataHome} by every Studio, whatever its version or its own home. This class brings over what
 * an install with a home of its own (a debug or development build) had before that.
 *
 * <p>Everything here copies. The files in the old folders are never changed, moved or deleted, so an older build
 * finds them as it left them. A copy is written under another name, compared with its original byte for byte, and
 * only then given its name; nothing that is already there is replaced.
 *
 * <ul>
 * <li>Downloads and catalogues come one at a time, when Studio asks for one it does not have yet ({@link #cached},
 * {@link #catalog}), so a cache nobody uses again costs no space.</li>
 * <li>Exports come once, in the background at launch ({@link #bringExportsInBackground}), into a folder named after the
 * install ({@code Exports/From HFStudio-debug}), each beside its {@code .hfrec}. What was brought is written down in
 * the install's own home, so the work goes on where it stopped, and an export deleted from the shared folder
 * stays deleted.</li>
 * </ul>
 */
public final class OneStore {

    /** Starts the name of a copy that is not finished; what a killed Studio left is cleaned up by the next one. */
    private static final String PARTIAL = "hfs-copy-";
    /** In the install's own home: the shared folder its exports went to, then a line for each file. */
    static final String BROUGHT = "exports-brought.tsv";
    /** Left free on the drive of the shared exports. */
    private static final long KEEP_FREE = 5L << 30;
    /** Left free on the drive of the shared downloads, as JPIPStore does for the frames. */
    private static final long KEEP_FREE_CACHE = 2L << 30;

    private static final AtomicReference<String> NOTE = new AtomicReference<>();

    /** What happened to this install's older exports, for Settings > Storage; null when there were none. */
    @Nullable
    public static String note() {
        return NOTE.get();
    }

    /** This install's folder of that name from before it was shared; null when that is the shared folder itself. */
    @Nullable
    static Path own(Directories shared) {
        Path former = Directories.formerHome();
        Path own = (former != null ? former : Path.of(Directories.HOME.getPath())).resolve(Path.of(shared.defaultPath()).getFileName().toString());
        return same(own, Path.of(shared.getPath())) ? null : own;
    }

    private static boolean same(Path a, Path b) {
        return Siblings.real(a).equals(Siblings.real(b));
    }

    // ---- downloads ----

    /** The older download caches on this computer: this install's own, then the other installs'. The shared one is not listed. */
    static List<Path> caches() {
        Path shared = Siblings.real(Path.of(Directories.FILECACHE.getPath()));
        Set<Path> out = new LinkedHashSet<>();
        Path own = own(Directories.FILECACHE);
        if (own != null)
            out.add(Siblings.real(own));
        for (Path home : Siblings.homes()) {
            out.add(Siblings.real(home.resolve("FileCache")));
            String chosen = StorageFolders.chosenIn(home, StorageFolders.FILECACHE);
            if (chosen != null)
                out.add(Siblings.real(Path.of(chosen)));
        }
        out.remove(shared);
        return List.copyOf(out);
    }

    /** A download that one of the older caches still has under any of these names, where it is; null when none does. */
    @Nullable
    static Path cached(List<String> names) {
        for (Path dir : caches())
            for (String name : names) {
                Path file = dir.resolve(name);
                try {
                    if (Files.isRegularFile(file) && Files.size(file) > 0)
                        return file;
                } catch (IOException e) {
                    // a drive that went away: as if it were not there
                }
            }
        return null;
    }

    /** Whether there is room for a copy of an older download in the shared cache. Without, it is read where it is. */
    static boolean roomFor(Path old) {
        try {
            return Files.getFileStore(Path.of(Directories.FILECACHE.getPath())).getUsableSpace() - Files.size(old) >= KEEP_FREE_CACHE;
        } catch (IOException e) {
            return false;
        }
    }

    // ---- catalogues ----

    /** A catalogue file in the shared folder, brought over from this install's own folder when only that has it. */
    public static Path catalog(String name) {
        Path file = Path.of(Directories.CATALOGS.getPath()).resolve(name);
        Path dir = own(Directories.CATALOGS);
        if (dir != null && !Files.exists(file) && Files.isRegularFile(dir.resolve(name)))
            tryCopy(dir.resolve(name), file);
        return file;
    }

    /** As {@link #catalog}, for a folder of them. */
    public static Path catalogFolder(String name) {
        Path folder = Path.of(Directories.CATALOGS.getPath()).resolve(name);
        Path dir = own(Directories.CATALOGS);
        if (dir != null && Files.isDirectory(dir.resolve(name)))
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir.resolve(name), Files::isRegularFile)) {
                for (Path from : files) {
                    String n = from.getFileName().toString();
                    if (!n.endsWith(".part") && !Files.exists(folder.resolve(n)))
                        tryCopy(from, folder.resolve(n));
                }
            } catch (IOException e) {
                Log.warn("Could not read " + dir.resolve(name), e);
            }
        return folder;
    }

    private static void tryCopy(Path from, Path to) {
        try {
            copy(from, to, PARTIAL, true);
        } catch (IOException e) {
            Log.warn("Could not copy " + from + " to " + to + "; it is downloaded again when needed", e);
        }
    }

    /** The name to write a shared file under until it is whole: this process's own, as another Studio may be writing the same one. */
    public static Path partial(Path file) {
        return file.resolveSibling(file.getFileName() + "." + ProcessHandle.current().pid() + ".part");
    }

    // ---- one verified copy ----

    /**
     * Copy a file, compare the copy with the original, then give it its name. A file already there is left as it is,
     * and so is the original, always.
     *
     * @return whether {@code to} is this copy; false when a file was there first
     */
    static boolean copy(Path from, Path to, String partial, boolean keepTime) throws IOException {
        Files.createDirectories(to.getParent());
        Path tmp = Files.createTempFile(to.getParent(), partial, ".tmp");
        try {
            Files.copy(from, tmp, StandardCopyOption.REPLACE_EXISTING);
            if (Files.mismatch(from, tmp) != -1)
                throw new IOException("the copy of " + from + " is not the same as the original");
            if (keepTime)
                Files.setLastModifiedTime(tmp, Files.getLastModifiedTime(from));
            if (Files.exists(to))
                return false;
            Files.move(tmp, to); // a rename, in one folder; refuses to replace
            return true;
        } catch (FileAlreadyExistsException e) {
            return false;
        } finally {
            Files.deleteIfExists(tmp); // only the unfinished copy this call made
        }
    }

    // ---- exports ----

    /** What {@link #bringExports} did. */
    record Brought(int copied, int left, int failed, String folder) {}

    /** At launch: bring this install's own older exports to the shared folder, off every thread that matters. */
    public static void bringExportsInBackground() {
        if (Directories.homeIsShared())
            return; // the regular install: its exports are the shared ones, and a move to another drive is asked for in Settings
        Path from = own(Directories.EXPORTS);
        if (from == null || !Files.isDirectory(from) || !StorageFolders.shared(StorageFolders.EXPORTS))
            return;
        Thread t = new Thread(() -> {
            try {
                Brought b = bringExports(from, Directories.HOME.getFile().toPath(), Path.of(Directories.EXPORTS.getPath()), KEEP_FREE);
                if (b != null && b.folder != null && (b.copied > 0 || b.left > 0 || b.failed > 0))
                    NOTE.set("This install's older exports are in " + b.folder + (b.failed + b.left > 0 ? ", except " + (b.failed + b.left)
                            + " that could not be copied (see the log)" : "") + ". The originals are still in " + from + '.');
            } catch (IOException e) {
                NOTE.set("This install's older exports are still in " + from + ": " + e.getMessage());
                Log.warn("Older exports were not brought to the shared folder; trying again at the next launch", e);
            }
        }, "HFS-exports");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /**
     * Copy what {@code from} holds into a folder of its own under {@code exports}. May be killed at any point and called
     * again: a file counts as brought only when its copy is whole and written down.
     *
     * @param home     the install's own home, where the list of what was brought is kept
     * @param keepFree bytes to leave free; with less than that after the copy, nothing is copied
     * @return null when another copy of this install is at it, or when a folder is inside the other
     * @throws IOException when the shared folder is not there, or has no room
     */
    @Nullable
    static Brought bringExports(Path from, Path home, Path exports, long keepFree) throws IOException {
        Path source = from.toRealPath();
        if (StorageMove.inside(source, exports) || StorageMove.inside(exports, source))
            return null;
        if (!Files.isDirectory(exports))
            throw new IOException(exports + " is not there");
        try (FileChannel list = FileChannel.open(home.resolve(BROUGHT), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock lock = tryLock(list)) {
            if (lock == null)
                return null;
            String text = readAll(list);
            if (!text.isEmpty() && !text.endsWith("\n"))
                append(list, "\n"); // a line cut off by a kill: that file is looked at again
            String name = null;
            Set<String> brought = new HashSet<>();
            for (String line : text.split("\n")) {
                String[] parts = line.split("\t", 2);
                if (parts.length == 2 && parts[0].equals("folder") && name == null)
                    name = parts[1];
                else if (parts.length == 2 && parts[0].equals("file"))
                    brought.add(parts[1]);
            }

            List<Path> todo = new ArrayList<>();
            long[] bytes = new long[1];
            Path before = name == null ? null : exports.resolve(name);
            Files.walkFileTree(source, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String n = file.getFileName().toString();
                    if (attrs.isRegularFile() && !n.endsWith(".tmp") && !n.equals(".DS_Store") && !brought.contains(key(source, file))) {
                        todo.add(file);
                        if (before == null || !Files.exists(before.resolve(source.relativize(file).toString())))
                            bytes[0] += attrs.size(); // one copied just before a kill, and not written down, takes no more room
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    Log.warn("Older exports: cannot read " + file, e);
                    return FileVisitResult.CONTINUE;
                }
            });
            if (todo.isEmpty())
                return new Brought(0, 0, 0, name == null ? null : exports.resolve(name).toString());
            if (bytes[0] > 0 && Files.getFileStore(exports).getUsableSpace() - bytes[0] < keepFree)
                throw new IOException("copying them takes " + (bytes[0] >> 20) + " MB, and there is not enough room for that at " + exports);

            if (name == null) {
                name = folderName(source.getParent(), exports);
                append(list, "folder\t" + name + "\n");
            }
            Path target = exports.resolve(name);
            int copied = 0, left = 0, failed = 0;
            Set<Path> swept = new HashSet<>();
            for (Path file : todo) {
                Path to = target.resolve(source.relativize(file).toString());
                try {
                    if (swept.add(to.getParent()))
                        sweep(to.getParent());
                    if (copy(file, to, PARTIAL, true))
                        copied++;
                    else if (Files.mismatch(file, to) != -1) { // another file has the name: it stays, and so does this one
                        left++;
                        Log.warn("Older exports: " + to + " is another file, so " + file + " stays where it is");
                        continue;
                    }
                    append(list, "file\t" + key(source, file) + "\n");
                } catch (IOException e) {
                    if (!Files.isDirectory(exports))
                        throw new IOException(exports + " went away; the rest is copied at another launch", e);
                    failed++;
                    Log.warn("Older exports: could not copy " + file, e);
                }
            }
            Log.info("Older exports: copied " + copied + " file(s) from " + from + " to " + target
                    + (left + failed > 0 ? "; " + (left + failed) + " stay only there" : ""));
            return new Brought(copied, left, failed, target.toString());
        }
    }

    @Nullable
    private static FileLock tryLock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock();
        } catch (OverlappingFileLockException e) {
            return null; // this very process is at it
        }
    }

    /** The unfinished copies of a Studio that was killed: only files with this class's own prefix. */
    private static void sweep(Path dir) throws IOException {
        if (!Files.isDirectory(dir))
            return;
        try (DirectoryStream<Path> old = Files.newDirectoryStream(dir, PARTIAL + "*.tmp")) {
            for (Path p : old)
                Files.deleteIfExists(p);
        }
    }

    /** "From HFStudio-debug"; for a home called HFStudio in some other folder, that folder's name; with a number when taken. */
    private static String folderName(Path home, Path exports) {
        Path dir = Siblings.real(home);
        Path parent = dir.getParent();
        String install = dir.getFileName().toString().equals("HFStudio") && parent != null && parent.getFileName() != null
                ? parent.getFileName().toString() : dir.getFileName().toString();
        String name = "From " + install;
        for (int i = 2; Files.exists(exports.resolve(name)); i++)
            name = "From " + install + " (" + i + ")";
        return name;
    }

    /** A file's line in the list; a name with a tab or a line break in it would not survive as it is. */
    private static String key(Path source, Path file) {
        return source.relativize(file).toString().replace('\\', '/').replaceAll("[\\t\\r\\n]", "?");
    }

    private static String readAll(FileChannel channel) throws IOException {
        ByteBuffer all = ByteBuffer.allocate(Math.toIntExact(channel.size()));
        while (all.hasRemaining() && channel.read(all, all.position()) >= 0) {
            // until it is all there
        }
        return new String(all.array(), 0, all.position(), StandardCharsets.UTF_8);
    }

    private static void append(FileChannel channel, String text) throws IOException {
        ByteBuffer out = StandardCharsets.UTF_8.encode(text);
        long at = channel.size();
        while (out.hasRemaining())
            at += channel.write(out, at);
    }

    private OneStore() {}
}
