package org.helioviewer.jhv.opengl;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.MemoryBudget;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageBufferCache;

/**
 * Bounded GL-thread LRU cache of uploaded 2D image textures keyed by {@link ImageBuffer#id}.
 *
 * <p>Looping movies used to re-upload every frame from CPU RAM through a PBO on every tick
 * (32 MiB per 4K half-float frame), and Running/Base Difference uploaded the previous frame a
 * second time right after showing it. Caching textures by monotonic buffer id keeps zero strong
 * references to {@link ImageBuffer} (so CPU eviction and explicit free stay unaffected), avoids
 * pointer-reuse aliasing, shares textures between main and difference units, and recycles evicted
 * textures of matching geometry in place.
 */
final class GLTextureCache {

    private static final class Entry {
        final int texId;
        final int width;
        final int height;
        final GLTexture.Format format;
        final int filter;
        final long byteSize;

        Entry(int _texId, int _width, int _height, GLTexture.Format _format, int _filter, long _byteSize) {
            texId = _texId;
            width = _width;
            height = _height;
            format = _format;
            filter = _filter;
            byteSize = _byteSize;
        }
    }

    private static final GLTextureCache INSTANCE = new GLTextureCache();

    // Access-order LRU; GL thread only.
    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>(64, 0.75f, true);
    private final java.util.HashSet<Integer> frameProtected = new java.util.HashSet<>();
    @Nullable
    private BufferObject pbo;
    private long heldBytes;
    private long seenClearGeneration = -1;

    private GLTextureCache() {}

    static GLTextureCache instance() {
        return INSTANCE;
    }

    /** Marks the start of a render pass; textures used in this pass cannot be evicted until the next pass. */
    static void beginFrame() {
        INSTANCE.frameProtected.clear();
    }

    /** Ensure {@code image} is resident on the GPU and return its GL texture id, or -1 if invalid. */
    int ensureUploaded(ImageBuffer image, int filter, int protectTexId) {
        int width = image.width;
        int height = image.height;
        if (GLTexture.invalid2DSize(width, height))
            return -1;

        long clearGen = ImageBufferCache.clearGeneration();
        if (seenClearGeneration != clearGen) {
            if (seenClearGeneration >= 0)
                clearTextures();
            seenClearGeneration = clearGen;
        }

        long budget = MemoryBudget.gpuTextureBytes();
        Entry hit = entries.get(image.id);
        if (hit != null && hit.filter == filter && hit.width == width && hit.height == height) {
            frameProtected.add(hit.texId);
            return hit.texId;
        }

        GLTexture.Format format = textureFormat(image.format);
        long bytes = image.byteSize();

        int before = entries.size();
        Entry recycled = evictFor(bytes, budget, width, height, format, filter, protectTexId);
        int texId;
        if (recycled != null) {
            texId = recycled.texId;
            GL.glActiveTexture(GL.TEXTURE0);
            GL.glBindTexture(GL.TEXTURE_2D, texId);
        } else {
            texId = allocateTexture(format, width, height, filter);
        }

        uploadIntoBound(image, format, width, height);
        org.helioviewer.jhv.activity.Activity.gpuBytes(bytes, entries.size() < before); // the health timelines' Graphics row
        Entry created = new Entry(texId, width, height, format, filter, bytes);
        Entry prev = entries.put(image.id, created);
        if (prev != null) {
            heldBytes -= prev.byteSize;
            if (prev.texId != texId)
                GL.glDeleteTexture(prev.texId);
        }
        heldBytes += bytes;
        frameProtected.add(texId);
        return texId;
    }

    static void bind(GLTexture.Unit unit, int texId) {
        if (texId < 0)
            return;
        GL.glActiveTexture(GL.TEXTURE0 + unit.ordinal());
        GL.glBindTexture(GL.TEXTURE_2D, texId);
    }

    static void disposeAll() {
        INSTANCE.dispose();
    }

    private void dispose() {
        clearTextures();
        if (pbo != null) {
            pbo.delete();
            pbo = null;
        }
        seenClearGeneration = -1;
    }

    private void clearTextures() {
        for (Entry e : entries.values())
            GL.glDeleteTexture(e.texId);
        entries.clear();
        frameProtected.clear();
        heldBytes = 0;
    }

    @Nullable
    private Entry evictFor(long incomingBytes, long budget, int width, int height, GLTexture.Format format, int filter, int protectTexId) {
        long limit = Math.max(0L, budget);
        Entry recycled = null;
        Iterator<Map.Entry<Long, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext() && (heldBytes + incomingBytes > limit || (limit == 0 && !entries.isEmpty()))) {
            Entry candidate = it.next().getValue();
            if (candidate.texId == protectTexId || frameProtected.contains(candidate.texId))
                continue;
            it.remove();
            heldBytes -= candidate.byteSize;
            if (recycled == null && candidate.width == width && candidate.height == height
                    && candidate.format == format && candidate.filter == filter) {
                recycled = candidate;
            } else {
                GL.glDeleteTexture(candidate.texId);
            }
        }
        return recycled;
    }

    private int allocateTexture(GLTexture.Format format, int width, int height, int filter) {
        int texId = GL.glGenTexture();
        GL.glActiveTexture(GL.TEXTURE0);
        GL.glBindTexture(GL.TEXTURE_2D, texId);
        GL.glBindBuffer(GL.PIXEL_UNPACK_BUFFER, 0);
        GL.glPixelStorei(GL.UNPACK_ALIGNMENT, format.alignment);
        GL.glPixelStorei(GL.UNPACK_ROW_LENGTH, width);
        GL.glTexParameteri(GL.TEXTURE_2D, GL.TEXTURE_BASE_LEVEL, 0);
        GL.glTexParameteri(GL.TEXTURE_2D, GL.TEXTURE_MAX_LEVEL, 0);
        GL.glTexImage2D(GL.TEXTURE_2D, 0, format.internalFormat, width, height, 0,
                format.inputFormat, format.inputType, (ByteBuffer) null);
        GL.glTexParameteri(GL.TEXTURE_2D, GL.TEXTURE_MIN_FILTER, filter);
        GL.glTexParameteri(GL.TEXTURE_2D, GL.TEXTURE_MAG_FILTER, filter);
        GL.glTexParameteri(GL.TEXTURE_2D, GL.TEXTURE_WRAP_S, GL.CLAMP_TO_EDGE);
        GL.glTexParameteri(GL.TEXTURE_2D, GL.TEXTURE_WRAP_T, GL.CLAMP_TO_EDGE);
        return texId;
    }

    private void uploadIntoBound(ImageBuffer image, GLTexture.Format format, int width, int height) {
        if (pbo == null)
            pbo = new BufferObject(GL.PIXEL_UNPACK_BUFFER, GL.STREAM_DRAW);
        GL.glPixelStorei(GL.UNPACK_ALIGNMENT, format.alignment);
        GL.glPixelStorei(GL.UNPACK_ROW_LENGTH, width);
        switch (image.format) {
            case Gray8, RGBA32 -> pbo.setBufferData((ByteBuffer) image.buffer);
            case Gray16F -> pbo.setBufferData((ShortBuffer) image.buffer);
        }
        GL.glTexSubImage2D(GL.TEXTURE_2D, 0, 0, 0, width, height, format.inputFormat, format.inputType, 0L);
        GL.glBindBuffer(GL.PIXEL_UNPACK_BUFFER, 0);
    }

    private static GLTexture.Format textureFormat(ImageBuffer.Format format) {
        return switch (format) {
            case Gray8 -> GLTexture.Format.R8;
            case Gray16F -> GLTexture.Format.R16F;
            case RGBA32 -> GLTexture.Format.RGBA8;
        };
    }

    /** Bytes of GPU textures currently cached, for checks and diagnostics. */
    static long heldBytes() {
        return INSTANCE.heldBytes;
    }

    /** Number of GPU textures currently cached, for checks and diagnostics. */
    static int cachedCount() {
        return INSTANCE.entries.size();
    }
}
