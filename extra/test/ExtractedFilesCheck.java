package org.helioviewer.jhv.io;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

// A bundled file is unpacked once, linked into each launch's folder, and never trusted unverified.
public class ExtractedFilesCheck {

    private static int failed;

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("extracted");
        System.setProperty("user.home", tmp.toString());
        if (System.getProperty("os.name").startsWith("Windows")) {
            System.out.println("SKIP: nothing is kept on Windows");
            return;
        }
        Path store = tmp.resolve("store");
        URL one = jar(tmp.resolve("one.jar"), "first contents");

        Path a = launch(tmp, "a");
        ExtractedFiles.extract(one, store, a);
        Path kept = only(store);
        check(read(a).equals("first contents"), "the file is unpacked");
        check(kept != null && Files.isSameFile(a, kept), "the launch folder holds a link to the kept copy");

        Object inode = kept == null ? null : Files.getAttribute(kept, "unix:ino");
        Path b = launch(tmp, "b");
        ExtractedFiles.extract(one, store, b);
        check(kept != null && inode.equals(Files.getAttribute(b, "unix:ino")), "the next launch reuses it without writing it again");

        ExtractedFiles.extract(jar(tmp.resolve("two.jar"), "other contents"), store, b); // same length: a rebuild
        check(read(b).equals("other contents"), "a rebuilt file of the same size is not served the old copy");
        check(read(a).equals("first contents"), "an earlier launch keeps the file it was given");

        if (kept != null) {
            Files.writeString(kept, "first");
            Path c = launch(tmp, "c");
            ExtractedFiles.extract(one, store, c);
            check(read(c).equals("first contents"), "a truncated copy is replaced");
            Files.writeString(kept, "FIRST CONTENTS");
            ExtractedFiles.extract(one, store, c);
            check(read(c).equals("first contents"), "a copy altered at the same size is replaced");
        } else {
            check(false, "a truncated copy is replaced (nothing was kept)");
        }

        Path locked = Files.createDirectory(tmp.resolve("locked"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("r-xr-xr-x")));
        Path d = launch(tmp, "d");
        ExtractedFiles.extract(one, locked.resolve("store"), d);
        check(read(d).equals("first contents"), "an unwritable store falls back to a plain copy");

        try (Stream<Path> files = Files.walk(store)) {
            check(files.filter(Files::isRegularFile).allMatch(p -> p.getFileName().toString().equals("lib.bin")), "no partial files are left");
        }
        System.exit(failed == 0 ? 0 : 1);
    }

    private static URL jar(Path path, String contents) throws IOException {
        try (OutputStream out = Files.newOutputStream(path); JarOutputStream jar = new JarOutputStream(out)) {
            jar.putNextEntry(new JarEntry("lib.bin"));
            jar.write(contents.getBytes(StandardCharsets.UTF_8));
        }
        return URI.create("jar:" + path.toUri() + "!/lib.bin").toURL();
    }

    private static Path launch(Path tmp, String name) throws IOException {
        return Files.createDirectory(tmp.resolve(name)).resolve("lib.bin");
    }

    private static Path only(Path store) throws IOException {
        if (!Files.isDirectory(store))
            return null;
        try (Stream<Path> files = Files.walk(store)) {
            return files.filter(Files::isRegularFile).findFirst().orElse(null);
        }
    }

    private static String read(Path path) throws IOException {
        return Files.readString(path);
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failed++;
    }

}
