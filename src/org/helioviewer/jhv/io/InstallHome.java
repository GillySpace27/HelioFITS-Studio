package org.helioviewer.jhv.io;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;

/**
 * Where an install that is not the regular one (a debug or development build) keeps what is its own: settings, sessions,
 * autosaves, templates, logs. It has a folder for itself, as another version may not read those, and that folder is inside
 * the one data folder: {@code ~/HFStudio/Installs/<name>} (Gilly, 2026-12-30; issue 451), not anywhere on the disk.
 *
 * <p>{@code HFS_HOME} names the install. A folder that is inside the data folder is taken as it is, and any folder is when
 * {@code HFS_DATA} is given too, for a run that keeps wholly to itself (a test). Any other one, such as the
 * {@code ~/HFStudio-debug} of earlier builds, only gives its name: the install lives in {@code Installs/debug}, and
 * at the first launch {@link #bring} copies the settings, sessions and templates it had there.
 */
final class InstallHome {

    static final String INSTALLS = "Installs";
    /** In an install's folder: the older one its files were copied from. Written last, so a copy that was cut off is done again. */
    static final String BROUGHT_FROM = "brought-from.txt";
    private static final String PREFIX = "HFStudio-";
    /** What an install's own files are, relative to its folder. The big folders are shared ({@link OneStore}); logs and caches stay behind. */
    private static final List<String> OWN = List.of("States", "Templates", "Studies", "Timelines", "kernels", "Outbox", "Models/imported.json",
            StorageFolders.FILE_NAME, OneStore.BROUGHT, "Settings");

    /** The folder for the install that {@code HFS_HOME} names. */
    static Path folder(Path named, Path data, Path userHome, boolean ownData) {
        Path p = named.toAbsolutePath().normalize(), d = data.toAbsolutePath().normalize();
        return ownData || p.startsWith(d) ? p : d.resolve(INSTALLS).resolve(name(p, userHome.toAbsolutePath().normalize()));
    }

    /** "debug" for ~/HFStudio-debug; for a folder anywhere else its name and a few digits of its path, so two never share one. */
    private static String name(Path p, Path userHome) {
        String n = p.getFileName() == null ? "" : p.getFileName().toString();
        if (n.startsWith(PREFIX) && n.length() > PREFIX.length() && userHome.equals(p.getParent()))
            return n.substring(PREFIX.length());
        if (n.equals("HFStudio") && p.getParent() != null && p.getParent().getFileName() != null)
            n = p.getParent().getFileName().toString();
        return n.replaceAll("^\\.+", "") + String.format("-%06x", p.toString().hashCode() & 0xffffff);
    }

    /** The folder an install used before it had one in the data folder; null when it has always been here. */
    @Nullable
    static Path former(@Nullable Path named, Path home, Path data, Path userHome) {
        Path h = home.toAbsolutePath().normalize();
        if (!data.toAbsolutePath().normalize().resolve(INSTALLS).equals(h.getParent()))
            return null;
        if (named != null && !named.toAbsolutePath().normalize().equals(h))
            return named.toAbsolutePath().normalize();
        Path old = userHome.resolve(PREFIX + h.getFileName());
        return Files.isDirectory(old) ? old : null;
    }

    /**
     * Copy an install's own files from its former folder, once. The former folder stays as it is, for an older build; a file
     * already in the new one stays too. Paths in the settings that point to a copied file (the open session, the
     * recent ones, the sessions folder) point to the copy.
     *
     * @return what was done, for the log; null when there was nothing to do
     * @throws IOException when a file could not be copied; what was copied stays, and the next call does the rest
     */
    @Nullable
    static String bring(Path from, Path home) throws IOException {
        if (!Files.isDirectory(from.resolve("Settings")) || Files.exists(home.resolve(BROUGHT_FROM)) || Siblings.real(from).equals(Siblings.real(home)))
            return null;
        List<Path> files = new ArrayList<>();
        for (String name : OWN)
            if (Files.exists(from.resolve(name)))
                Files.walkFileTree(from.resolve(name), new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        String n = file.getFileName().toString();
                        // running.json says which copies run now, not what this install has
                        if (attrs.isRegularFile() && !n.endsWith(".tmp") && !n.endsWith(".part") && !n.equals(".DS_Store") && !n.startsWith("running.json"))
                            files.add(file);
                        return FileVisitResult.CONTINUE;
                    }
                });
        for (Path file : files) {
            Path to = home.resolve(from.relativize(file).toString());
            if (from.relativize(file).equals(Path.of("Settings", "user.properties")))
                settings(file, to, from, home);
            else
                OneStore.copy(file, to, "hfs-copy-", true);
        }
        Files.createDirectories(home);
        Path mark = home.resolve(BROUGHT_FROM), tmp = OneStore.partial(mark); // whole or not there: a cut-off path would hide the old folder
        Files.writeString(tmp, from + "\n", StandardCharsets.UTF_8);
        Files.move(tmp, mark, StandardCopyOption.REPLACE_EXISTING);
        return "Copied this install's settings, sessions and templates (" + files.size() + " files) from " + from + " to " + home + "; the originals are left as they were";
    }

    private static void settings(Path file, Path to, Path from, Path home) throws IOException {
        if (Files.exists(to))
            return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IllegalArgumentException e) {
            throw new IOException("cannot read " + file, e);
        }
        for (String key : p.stringPropertyNames()) {
            String v = p.getProperty(key);
            String now = Stream.of(v.split("\n", -1)).map(line -> moved(line, from, home)).reduce((a, b) -> a + "\n" + b).orElse(v);
            if (!now.equals(v))
                p.setProperty(key, now);
        }
        Files.createDirectories(to.getParent());
        Path tmp = OneStore.partial(to);
        try {
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                p.store(w, null);
            }
            Files.move(tmp, to);
        } catch (FileAlreadyExistsException e) {
            // another copy of this install, started at the same moment, did it first
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String moved(String path, Path from, Path home) {
        String sep = from.getFileSystem().getSeparator();
        for (String name : OWN) {
            String old = from + sep + name.replace("/", sep);
            if (path.equals(old) || path.startsWith(old + sep))
                return home + path.substring(from.toString().length());
        }
        return path;
    }

    /** The former folder an install's files were copied from; null when there is none. */
    @Nullable
    static Path broughtFrom(Path home) {
        Path mark = home.resolve(BROUGHT_FROM);
        if (!Files.isRegularFile(mark))
            return null;
        try {
            return Path.of(Files.readString(mark, StandardCharsets.UTF_8).strip());
        } catch (IOException e) {
            Log.warn("Could not read " + mark, e);
            return null;
        }
    }

    private InstallHome() {}
}
