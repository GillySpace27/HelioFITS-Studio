package org.helioviewer.jhv.view.j2k.jpip;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.annotation.Nullable;

import org.helioviewer.jhv.io.APIRequest;

/**
 * What a movie from a Helioviewer server is made of, kept beside its frames ({@link JPIPStore}) so that
 * the same request opens again when the server cannot be reached: the address the server gave for it,
 * and the first bins of its session, which hold every frame's FITS header and the first frame's size.
 *
 * <p>Only a fallback. While the server answers, it is asked, because a request that reaches up to now
 * has more frames later.
 */
public record JPIPMovieHead(URI uri, JPIPStream stream) {

    private static Path file(APIRequest req) {
        String name = req.server() + '|' + req.sourceId() + '|' + req.startTime() + '|' + req.endTime() + '|' + req.cadence();
        return JPIPStore.root().resolve("movies").resolve(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)) + ".head");
    }

    /** Keep the head of a session that has just been opened, before any frame is asked for. */
    public static void save(APIRequest req, URI uri, JPIPCache cache) {
        JPIPStream head = cache.scanHead();
        byte[] address = uri.toString().getBytes(StandardCharsets.UTF_8);
        long size = Integer.BYTES + address.length + head.encodedSize();
        if (size > Integer.MAX_VALUE / 2)
            return;
        ByteBuffer payload = ByteBuffer.allocate((int) size);
        payload.putInt(address.length).put(address);
        head.write(payload);
        ByteArrayOutputStream packed = new ByteArrayOutputStream(); // headers are text and repeat from frame to frame
        try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) {
            gzip.write(payload.array());
        } catch (IOException e) {
            throw new UncheckedIOException(e); // writes to memory only
        }
        JPIPStore.writeFile(file(req), ByteBuffer.wrap(packed.toByteArray()));
    }

    /** The head of this very request, or null when no Studio on this computer has opened it. */
    @Nullable
    public static JPIPMovieHead find(APIRequest req) {
        ByteBuffer packed = JPIPStore.readFile(file(req));
        if (packed == null)
            return null;
        byte[] bytes = new byte[packed.remaining()];
        packed.get(bytes);
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            ByteBuffer payload = ByteBuffer.wrap(gzip.readAllBytes());
            byte[] address = new byte[Math.clamp(payload.getInt(), 0, payload.remaining())];
            payload.get(address);
            return new JPIPMovieHead(URI.create(new String(address, StandardCharsets.UTF_8)), JPIPStream.read(payload));
        } catch (IOException | BufferUnderflowException | IllegalArgumentException e) {
            return null;
        }
    }
}
