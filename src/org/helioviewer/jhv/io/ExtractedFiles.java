package org.helioviewer.jhv.io;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.jar.JarEntry;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Platform;

/**
 * Bundled native libraries, ffmpeg and SPICE kernels, unpacked once and hard-linked into each
 * launch's folder. macOS validates a library file the first time it is loaded, so a fresh copy per
 * launch paid that every time; a link to the same file does not.
 *
 * <p>The kept copy lives at {@code <home>/Extracted/<crc>-<size>/<name>}, both numbers read from the
 * jar's own directory, so a rebuilt file gets a new place whatever the version says. The copy is
 * read back and compared before every use. Anything that goes wrong ends in the plain copy this
 * replaced. Nothing here deletes a kept copy: one more accumulates per file per changed content.
 *
 * <p>Not on Windows, which may refuse to delete any link to a loaded DLL, and the old launch
 * folders are deleted through their links.
 */
public final class ExtractedFiles {

    public static void extract(String resource, Path target) throws IOException {
        URL url = FileUtils.class.getResource(resource);
        if (url == null)
            throw new IOException("Resource " + resource + " not found");
        extract(url, Platform.isWindows() ? null : Path.of(Directories.HOME.getPath(), "Extracted"), target);
    }

    // Point FlatLaf at our copy of its library, instead of one it unpacks afresh into the system temp folder
    public static void useForFlatLaf() {
        String property = "flatlaf.nativeLibraryPath";
        if (Platform.isWindows() || System.getProperty(property) != null)
            return;
        String name = System.mapLibraryName("flatlaf-" + (Platform.isMacOS() ? "macos-" : "linux-")
                + ("aarch64".equals(System.getProperty("os.arch")) ? "arm64" : "x86_64"));
        try {
            extract("/com/formdev/flatlaf/natives/" + name, Path.of(Directories.libCacheDir, name));
            System.setProperty(property, Directories.libCacheDir);
        } catch (IOException e) {
            Log.warn("FlatLaf will unpack its own library", e);
        }
    }

    static void extract(URL url, Path store, Path target) throws IOException {
        Files.deleteIfExists(target);
        if (store != null) {
            try {
                URLConnection connection = url.openConnection();
                if (connection instanceof JarURLConnection jar) {
                    JarEntry entry = jar.getJarEntry();
                    Path kept = store.resolve(String.format("%08x-%d", entry.getCrc(), entry.getSize())).resolve(target.getFileName());
                    if (!same(kept, entry))
                        keep(url, kept, entry);
                    Files.createLink(target, kept);
                    return;
                }
            } catch (IOException | UnsupportedOperationException e) {
                Log.warn("Could not reuse an unpacked " + target.getFileName() + ", copying it instead", e);
            }
        }
        try (InputStream in = url.openStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // Written beside its final name and moved there whole, so a second instance never sees half a file
    private static void keep(URL url, Path kept, JarEntry entry) throws IOException {
        Files.createDirectories(kept.getParent());
        Path part = Files.createTempFile(kept.getParent(), "part", null);
        try {
            try (InputStream in = url.openStream()) {
                Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!same(part, entry))
                throw new IOException("Unpacked file does not match the bundled one: " + kept);
            Files.move(part, kept, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static boolean same(Path file, JarEntry entry) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) != entry.getSize())
            return false;
        CRC32 crc = new CRC32();
        try (CheckedInputStream in = new CheckedInputStream(Files.newInputStream(file), crc)) {
            byte[] buffer = new byte[1 << 16];
            while (in.read(buffer) >= 0) {
            }
        }
        return crc.getValue() == entry.getCrc();
    }

    private ExtractedFiles() {}
}
