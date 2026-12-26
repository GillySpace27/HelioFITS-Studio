package org.helioviewer.jhv.view.j2k.jpip;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.logging.Level;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.io.FileUtils;

import org.ehcache.PersistentCacheManager;
import org.ehcache.config.builders.CacheConfigurationBuilder;
import org.ehcache.config.builders.CacheManagerBuilder;
import org.ehcache.config.builders.ExpiryPolicyBuilder;
import org.ehcache.config.builders.ResourcePoolsBuilder;
import org.ehcache.config.units.MemoryUnit;
import org.ehcache.impl.internal.TimeSourceConfiguration;
import org.ehcache.spi.serialization.Serializer;
import org.ehcache.spi.serialization.SerializerException;

public class JPIPCacheManager {

    static {
        Log.setLoggerLevel("org.ehcache", Level.WARNING); // shut-up Ehcache info logs
    }

    public record Entry(int level, JPIPStream stream) {}

    static final class EntrySerializer implements Serializer<Entry> {
        @Override
        public ByteBuffer serialize(Entry entry) {
            long size = Integer.BYTES + entry.stream().encodedSize();
            if (size > Integer.MAX_VALUE)
                throw new SerializerException("JPIP cache entry is too large");
            ByteBuffer buffer = ByteBuffer.allocate((int) size);
            buffer.putInt(entry.level());
            entry.stream().write(buffer);
            return buffer.flip();
        }

        @Override
        public Entry read(ByteBuffer binary) {
            ByteBuffer buffer = binary.slice();
            try {
                int level = buffer.getInt();
                return new Entry(level, JPIPStream.read(buffer));
            } catch (BufferUnderflowException | IllegalArgumentException e) {
                throw new SerializerException("Invalid JPIP cache entry", e);
            }
        }

        @Override
        public boolean equals(Entry entry, ByteBuffer binary) {
            return serialize(entry).equals(binary);
        }
    }

    /**
     * An install's own cache as releases up to 0.9.4 kept it, for {@link JPIPImport} to read a copy of.
     *
     * @param now the time the cache believes it is; before any of its frames expired, all of them are there
     */
    static PersistentCacheManager openOld(Path dir, long now) {
        return CacheManagerBuilder.newCacheManagerBuilder()
                .using(new TimeSourceConfiguration(() -> now))
                .with(CacheManagerBuilder.persistence(dir.toString()))
                .withCache("JPIPStream", CacheConfigurationBuilder
                        .newCacheConfigurationBuilder(String.class, Entry.class,
                                ResourcePoolsBuilder.newResourcePoolsBuilder()
                                        .disk(8, MemoryUnit.GB, true))
                        .withExpiry(ExpiryPolicyBuilder.timeToIdleExpiration(Duration.ofDays(7)))
                        .withValueSerializer(new EntrySerializer()))
                .build(true);
    }

    /** Bring in what the caches of before the shared store hold; reading and saving frames needs no setting up. */
    public static void init() {
        JPIPImport.inBackground();
    }

    @Nullable
    public static Entry get(@Nonnull String key, int level) {
        return JPIPStore.get(key, level);
    }

    /** @return whether the disk now holds this frame at this level or better, so it can be dropped from memory */
    public static boolean store(@Nonnull String key, int level, @Nonnull JPIPCache source, int frame) {
        return JPIPStore.store(key, level, () -> source.scan(frame));
    }

    public static void clear() {
        JPIPStore.clear();
    }

    public static long getSize() {
        Path root = JPIPStore.root();
        try {
            return Files.isDirectory(root) ? FileUtils.diskUsage(root) : 0;
        } catch (IOException e) {
            Log.error(e);
            return 0;
        }
    }

}
