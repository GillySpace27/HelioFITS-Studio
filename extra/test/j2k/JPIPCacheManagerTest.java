package org.helioviewer.jhv.view.j2k.jpip;

import java.nio.file.Files;
import java.nio.file.Path;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.FileUtils;

import org.ehcache.PersistentCacheManager;

/** Frames are saved and read while something else holds the cache of an older release, which one copy locked for itself. */
public final class JPIPCacheManagerTest {

    public static void main(String[] arguments) throws Exception {
        Path testHome = Files.createTempDirectory("jhv-jpip-cache-test-");
        System.setProperty("user.home", testHome.toString());
        Platform.init();
        Directories.createCacheDirs();

        Path oldCache = Path.of(Directories.CACHE.getPath(), "JPIPStream-7");
        try (PersistentCacheManager lockHolder = JPIPCacheManager.openOld(oldCache, 0)) {
            JPIPCache source = new JPIPCache();
            source.bins().put(Constants.Bin.PRECINCT_DATABIN, 4, 7, 0, new byte[]{1, 2, 3}, true);
            source.bins().put(Constants.Bin.META_DATABIN, 4, 0, 0, new byte[]{9}, true);

            String key = JPIPStore.key("ROB", 10, 1234567890123L);
            check(JPIPCacheManager.get(key, 1) == null, "empty store returned data");
            check(JPIPCacheManager.store(key, 1, source, 4), "frame not saved while an old cache is locked");
            JPIPCacheManager.Entry entry = JPIPCacheManager.get(key, 1);
            check(entry != null && entry.level() == 1 && entry.stream().databins.size() == 1, "frame did not come back, or with the metadata bin");
            check(JPIPCacheManager.get(key, 0) == null, "coarse data satisfies a full-resolution request");
            check(JPIPCacheManager.getSize() > 0, "size of the store");
            JPIPCacheManager.clear();
            check(JPIPCacheManager.get(key, 1) == null, "clear kept the frame");
            System.out.println("PASS: frames are saved, read and cleared with an old cache locked");
        } finally {
            FileUtils.deleteDir(testHome);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition)
            throw new AssertionError(message);
    }

    private JPIPCacheManagerTest() {}
}
