package org.helioviewer.jhv.view.j2k.jpip;

import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.zip.CRC32C;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.io.Directories;

/**
 * The JPEG 2000 frames every Studio on this computer has downloaded, one file per frame, in the shared
 * data folder ({@link Directories#JPEG2000}).
 *
 * <p>It replaces a cache each install kept for itself (an Ehcache store, {@link JPIPCacheManager#openOld}),
 * which one running copy locked for itself, and which dropped a frame after a week without use, the
 * oldest frames past 8 GB, and everything when Studio did not quit cleanly. So a record or a session
 * opened in another build, or a week later, downloaded its frames again. Here any number of copies read
 * and write at once, and nothing goes away until someone deletes it (Cache Manager, or Settings).
 *
 * <pre>
 * JPEG2000/v1/frames/&lt;server&gt;/&lt;source id&gt;/&lt;yyyy-MM-dd&gt;/&lt;epoch ms&gt;-L&lt;level&gt;.bins
 * JPEG2000/v1/movies/      what a movie is made of ({@link JPIPMovieHead})
 * JPEG2000/v1/tmp/         files being written
 * </pre>
 *
 * <p>No locks: a file is written under {@code tmp} and moved into place whole, so a reader sees all of it
 * or none, and two copies saving one frame save the same thing. Each file carries a checksum; a damaged
 * one counts as missing and the next download replaces it. A change of format gets a folder of its own
 * beside {@code v1}, so an older Studio never meets a file it cannot read.
 */
public final class JPIPStore {

    private static final String FORMAT = "v1";
    private static final int MAGIC = 0x48464A32; // "HFJ2"
    private static final int HEADER = 4 * Integer.BYTES;
    private static final int MAX_LEVEL = 32; // JPEG 2000 allows no more decompositions
    private static final long KEEP_FREE = 2L << 30;
    private static final long ORPHAN_AGE_MS = 3600_000L; // as NetFileCache: nobody writes one file for an hour

    /** Stands in for the server of a frame that came from an old cache, which did not say. No encoded name has "%i" in it. */
    static final String IMPORTED = "%imported";

    private static final Set<Path> damaged = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean saidFull = new AtomicBoolean();
    private static final AtomicBoolean saidFailed = new AtomicBoolean();

    /** The name of one frame: the same in every build, whatever movie the frame was asked for in. */
    public static String key(String server, int sourceId, long milli) {
        return server + '+' + sourceId + '+' + milli;
    }

    private record Frame(String server, int sourceId, long milli) {
        @Nullable
        static Frame of(String key) {
            int b = key.lastIndexOf('+'), a = b < 0 ? -1 : key.lastIndexOf('+', b - 1);
            if (a < 0)
                return null;
            try {
                return new Frame(encode(key.substring(0, a)), Integer.parseInt(key.substring(a + 1, b)), Long.parseLong(key.substring(b + 1)));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        Frame imported() {
            return new Frame(IMPORTED, sourceId, milli);
        }

        Path file(int level) {
            String day = Instant.ofEpochMilli(milli).atOffset(ZoneOffset.UTC).toLocalDate().toString();
            return frames().resolve(server).resolve(String.valueOf(sourceId)).resolve(day).resolve(milli + "-L" + level + ".bins");
        }
    }

    static Path root() {
        return Path.of(Directories.JPEG2000.getPath(), FORMAT);
    }

    private static Path frames() {
        return root().resolve("frames");
    }

    /** A user's own server can have any name (Settings/sources.json); as a folder it is this. */
    private static String encode(String server) {
        return URLEncoder.encode(server, java.nio.charset.StandardCharsets.UTF_8).replace(".", "%2E").replace("*", "%2A");
    }

    /** The frame at this level or a finer one (0 is full size), or null when it is not here. */
    @Nullable
    static JPIPCacheManager.Entry get(String key, int level) {
        Frame frame = Frame.of(key);
        if (frame == null)
            return null;
        JPIPCacheManager.Entry entry = read(frame, level);
        return entry == null ? read(frame.imported(), level) : entry;
    }

    @Nullable
    private static JPIPCacheManager.Entry read(Frame frame, int level) {
        // Coarse to fine: when another copy swaps a coarse file for a finer one meanwhile, the finer one is found next.
        for (int l = Math.min(level, MAX_LEVEL); l >= 0; l--) {
            JPIPStream stream = readStream(frame.file(l));
            if (stream != null)
                return new JPIPCacheManager.Entry(l, stream);
        }
        return null;
    }

    @Nullable
    private static JPIPStream readStream(Path file) {
        ByteBuffer payload = readFile(file);
        try {
            return payload == null ? null : JPIPStream.read(payload);
        } catch (BufferUnderflowException | IllegalArgumentException e) {
            damaged(file);
            return null;
        }
    }

    /** What {@link #writeFile} was given, or null when the file is missing, unreadable or damaged. */
    @Nullable
    static ByteBuffer readFile(Path file) {
        ByteBuffer all;
        try {
            all = ByteBuffer.wrap(Files.readAllBytes(file));
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) { // a drive that went away, or a load that was cancelled: missing for now, not damaged
            return null;
        }
        if (all.remaining() >= HEADER && all.getInt() == MAGIC && all.getInt() == 1) {
            int length = all.getInt(), crc = all.getInt();
            ByteBuffer payload = all.slice();
            if (length == payload.remaining() && crc == crc(payload))
                return payload;
        }
        damaged(file);
        return null;
    }

    private static void damaged(Path file) {
        if (damaged.add(file))
            Log.warn("Saved JPEG 2000 data is damaged and will be downloaded again: " + file);
    }

    private static int crc(ByteBuffer payload) {
        CRC32C crc = new CRC32C();
        crc.update(payload.duplicate());
        return (int) crc.getValue();
    }

    /** @return whether the store now holds this frame at this level or a finer one */
    static boolean store(String key, int level, Supplier<JPIPStream> stream) {
        Frame frame = Frame.of(key);
        return frame != null && level <= MAX_LEVEL && (holds(frame, level) || holds(frame.imported(), level) || write(frame, level, stream.get()));
    }

    /** Save a frame out of an old cache, unless the store has it. */
    static boolean storeImported(int sourceId, long milli, JPIPCacheManager.Entry entry) {
        Frame frame = new Frame(IMPORTED, sourceId, milli);
        return holds(frame, entry.level()) || write(frame, entry.level(), entry.stream());
    }

    private static boolean holds(Frame frame, int level) {
        for (int l = level; l >= 0; l--) {
            Path file = frame.file(l);
            if (Files.isRegularFile(file) && !damaged.contains(file))
                return true;
        }
        return false;
    }

    private static boolean write(Frame frame, int level, JPIPStream stream) {
        long size = stream.encodedSize();
        if (size > Integer.MAX_VALUE - HEADER)
            return false;
        ByteBuffer payload = ByteBuffer.allocate((int) size);
        stream.write(payload);
        if (!writeFile(frame.file(level), payload.flip()))
            return false;
        for (int l = level + 1; l <= MAX_LEVEL; l++) // the finer frame holds all that a coarser one did
            deleteQuietly(frame.file(l));
        return true;
    }

    static boolean writeFile(Path file, ByteBuffer payload) {
        Path tmp = null;
        try {
            Path dir = Files.createDirectories(root().resolve("tmp"));
            if (Files.getFileStore(dir).getUsableSpace() - payload.remaining() < KEEP_FREE) {
                if (!saidFull.getAndSet(true))
                    Log.warn("Less than 2 GB is free where " + root() + " is, so JPEG 2000 frames are not being saved");
                return false;
            }
            ByteBuffer all = ByteBuffer.allocate(HEADER + payload.remaining());
            all.putInt(MAGIC).putInt(1).putInt(payload.remaining()).putInt(crc(payload)).put(payload.duplicate());
            Files.createDirectories(file.getParent());
            tmp = Files.createTempFile(dir, "part", null);
            Files.write(tmp, all.array());
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
            damaged.remove(file);
            return true;
        } catch (IOException e) {
            if (tmp != null && Files.isRegularFile(file) && !damaged.contains(file))
                return true; // Windows refuses to replace a file another copy is reading; it is the same frame
            if (!Thread.currentThread().isInterrupted() && !saidFailed.getAndSet(true))
                Log.warn("Could not save JPEG 2000 data in " + root(), e);
            return false;
        } finally {
            if (tmp != null)
                deleteQuietly(tmp);
        }
    }

    private static boolean deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
            return true;
        } catch (IOException e) {
            return false; // in use elsewhere
        }
    }

    /** Remove what a copy that died while writing left behind. Only old files: another copy may be writing now. */
    static void sweep() {
        long cutoff = System.currentTimeMillis() - ORPHAN_AGE_MS;
        try (DirectoryStream<Path> parts = Files.newDirectoryStream(root().resolve("tmp"), "part*")) {
            for (Path part : parts)
                if (Files.getLastModifiedTime(part).toMillis() < cutoff)
                    deleteQuietly(part);
        } catch (IOException e) {
            // no such folder yet
        }
    }

    /** One server's frames of one source. {@code server} is null for frames out of an old cache. */
    public record Dataset(@Nullable String server, int sourceId, long frames, long bytes, long start, long end, Path folder) {}

    /** What is here, for the Cache Manager. Walks the store: call it off the event thread. */
    public static List<Dataset> datasets() throws IOException {
        List<Dataset> out = new ArrayList<>();
        for (Path server : folders(frames()))
            for (Path source : folders(server)) {
                String name = server.getFileName().toString();
                try {
                    int sourceId = Integer.parseInt(source.getFileName().toString());
                    Tally t = new Tally();
                    Files.walkFileTree(source, t);
                    if (t.frames.isEmpty())
                        continue;
                    out.add(new Dataset(name.equals(IMPORTED) ? null : URLDecoder.decode(name, java.nio.charset.StandardCharsets.UTF_8),
                            sourceId, t.frames.size(), t.bytes, t.start, t.end, source));
                } catch (IllegalArgumentException e) {
                    // not a folder of ours
                }
            }
        return out;
    }

    private static final class Tally extends SimpleFileVisitor<Path> {
        final Set<Long> frames = new java.util.HashSet<>();
        long bytes, start = Long.MAX_VALUE, end = Long.MIN_VALUE;

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            String name = file.getFileName().toString();
            int cut = name.lastIndexOf("-L");
            if (cut > 0 && name.endsWith(".bins"))
                try {
                    long milli = Long.parseLong(name.substring(0, cut));
                    frames.add(milli);
                    bytes += attrs.size();
                    start = Math.min(start, milli);
                    end = Math.max(end, milli);
                } catch (NumberFormatException e) {
                    // not a frame
                }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException e) {
            return FileVisitResult.CONTINUE; // deleted by another copy meanwhile
        }
    }

    private static List<Path> folders(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        if (Files.isDirectory(dir))
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, Files::isDirectory)) {
                stream.forEach(out::add);
            }
        return out;
    }

    /** Delete one dataset's frames. @return how many files could not be deleted */
    public static int delete(Dataset set) {
        return set.folder().startsWith(frames()) ? deleteTree(set.folder()) : 0;
    }

    /** Delete every frame and movie list, for every Studio on this computer. @return how many files could not be deleted */
    static int clear() {
        return deleteTree(frames()) + deleteTree(root().resolve("movies"));
    }

    private static int deleteTree(Path dir) {
        if (!Files.isDirectory(dir))
            return 0;
        int[] failed = {0};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!deleteQuietly(file))
                        failed[0]++;
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException e) {
                    deleteQuietly(d); // stays when something is still in it
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            Log.warn("Could not delete all of " + dir, e);
            failed[0]++;
        }
        return failed[0];
    }

    private JPIPStore() {}
}
