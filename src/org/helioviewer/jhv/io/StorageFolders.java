package org.helioviewer.jhv.io;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

/**
 * Where the big folders live: the exports, the persistent download cache and the JPEG 2000 frames.
 *
 * <p>All default to a folder under {@code ~/HFStudio}, the same for every Studio on this computer
 * ({@link Directories#dataHome}). A person with a small internal disk can point
 * any at another drive; the choice is for every Studio too, and kept in {@code ~/HFStudio/storage.properties}, a file of
 * its own rather than a Settings key because Directories is asked for these paths before Settings has
 * been read (HFStudio.main creates the folders first), and because Settings and the log stay on the
 * internal disk whatever is chosen here.
 *
 * <p>A chosen folder that is missing or not writable (an external drive that is not plugged in) is
 * never fatal: the default folder is used for that session and {@link #note} says so. The choice is
 * kept, so the next launch with the drive connected goes back to it.
 *
 * <p>An install with a home of its own (a debug build) may have chosen a folder for itself, in the
 * {@code storage.properties} of that home, when the choice was not shared yet or because something (extra/dev-run.sh, a test)
 * wrote it there. That one is still followed, for that install alone, until it is changed in Settings.
 */
public final class StorageFolders {

    public static final String EXPORTS = "exports";
    public static final String FILECACHE = "filecache";
    public static final String JPEG2000 = "jpeg2000";

    static final String FILE_NAME = "storage.properties";

    private record State(Properties chosen, String note) {}

    private static final Map<Path, State> STATES = new ConcurrentHashMap<>(); // by file: this install's, and the shared one

    /** The explanation of the last fallback to a default folder, or null. Shown in Settings and logged. */
    @Nullable
    public static String note() {
        for (State s : STATES.values())
            if (!s.note().isEmpty())
                return s.note();
        return null;
    }

    /** The folder for {@code key}: the chosen one when usable, else {@code defaultDir} (with a trailing separator). */
    public static String resolve(String key, String defaultDir) {
        String chosen = chosen(key);
        if (chosen == null)
            return defaultDir;
        File dir = new File(chosen);
        if ((dir.isDirectory() || dir.mkdirs()) && dir.canWrite())
            return withSeparator(chosen);
        remember(key, key + " folder " + chosen + " is not available (is the drive connected?); using " + defaultDir + " for now.");
        return defaultDir;
    }

    /** The folder the person chose for {@code key}, usable or not; null when none. */
    @Nullable
    public static String chosen(String key) {
        String v = state(key).chosen().getProperty(key);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /**
     * Choose {@code dir} for {@code key}, for every Studio on this computer, or go back to the default with null. Takes
     * effect at once. A choice this install had for itself alone goes, and with null only that one does: the default
     * is then what every other Studio uses.
     */
    public static void choose(String key, @Nullable String dir) throws IOException {
        boolean clear = dir == null || dir.isBlank();
        boolean own = !file(key).equals(sharedFile());
        if (!clear)
            write(sharedFile(), key, dir.trim());
        if (own || clear)
            write(file(key), key, null);
    }

    /** Whether {@code key}'s folder is the one every Studio on this computer uses, and is there now. */
    static boolean shared(String key) {
        if (!file(key).equals(sharedFile()))
            return false;
        String chosen = chosen(key);
        return chosen == null || (new File(chosen).isDirectory() && new File(chosen).canWrite());
    }

    /** The folder an install chose for {@code key} in the home given; null when none. */
    @Nullable
    static String chosenIn(Path home, String key) {
        String v = read(home.resolve(FILE_NAME)).getProperty(key);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** Another value every Studio on this computer shares, kept in the same file; null when not set. */
    @Nullable
    static String sharedValue(String key) {
        String v = read(sharedFile()).getProperty(key);
        return v == null || v.isBlank() ? null : v.trim();
    }

    static void setSharedValue(String key, @Nullable String value) throws IOException {
        write(sharedFile(), key, value == null || value.isBlank() ? null : value.trim());
    }

    private static void write(Path file, String key, @Nullable String value) throws IOException {
        Properties p = new Properties();
        p.putAll(read(file)); // as it is now: another Studio may have made a choice since this one read it
        if (value == null)
            p.remove(key);
        else
            p.setProperty(key, value);
        Files.createDirectories(file.getParent());
        Path tmp = OneStore.partial(file);
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "HelioFITS Studio storage folders; missing folders fall back to the defaults");
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        STATES.put(file, new State(p, ""));
    }

    private static State state(String key) {
        return STATES.computeIfAbsent(file(key), file -> new State(read(file), ""));
    }

    private static Properties read(Path file) {
        Properties p = new Properties();
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                p.load(in);
            } catch (IOException | IllegalArgumentException e) {
                p.clear(); // an unreadable file means the defaults, never a failed launch
            }
        }
        return p;
    }

    private static void remember(String key, String note) {
        STATES.put(file(key), new State(state(key).chosen(), note));
    }

    /** The file that holds the choice in use for {@code key}: this install's own when it made one, else the shared one. */
    private static Path file(String key) {
        Path own = Path.of(Directories.HOME.getPath(), FILE_NAME);
        if (!key.equals(JPEG2000) && !own.equals(sharedFile())) { // the frames were shared from the start
            String v = STATES.computeIfAbsent(own, file -> new State(read(file), "")).chosen().getProperty(key);
            if (v != null && !v.isBlank())
                return own;
        }
        return sharedFile();
    }

    private static Path sharedFile() {
        return Path.of(Directories.dataHome(), FILE_NAME);
    }

    /** {@code path} without a trailing separator, to compare a chosen folder with a resolved one. */
    public static String stripSeparator(String path) {
        return path.length() > 1 && path.endsWith(File.separator) ? path.substring(0, path.length() - 1) : path;
    }

    private static String withSeparator(String path) {
        return path.endsWith(File.separator) ? path : path + File.separator;
    }

    /** Forget what was read, so a check can point user.home elsewhere. */
    static void reset() {
        STATES.clear();
    }

    private StorageFolders() {}
}
