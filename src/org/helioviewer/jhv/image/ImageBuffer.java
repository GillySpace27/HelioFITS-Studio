package org.helioviewer.jhv.image;

import java.lang.ref.Cleaner;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;

import javax.annotation.Nullable;

import org.helioviewer.jhv.io.LascoBackground;
import org.helioviewer.jhv.thread.ParallelRange;

import org.lwjgl.system.MemoryUtil;

public final class ImageBuffer {

    // Set only by the direct-FITS decode path (FITSImage), which is the one place that still has
    // the physical (BZERO/BSCALE-corrected) pixel value before it gets stretched and squashed into
    // the [0,1] texture. Server-backed layers (JPX/JPIP movies) never carry this: the server bakes
    // in its own stretch before the client ever sees a pixel, so there is nothing to invert.
    /**
     * stretch is the forward map in words, for a file header: Y = f(t), t = (physical - min) / (max - min);
     * forwardStretch is that map as code, so a sequence filter can put a physical value back the way
     * the decoder stored it (identity when a caller does not have it).
     */
    public record PhysicalScale(float min, float max, DoubleUnaryOperator inverseStretch, String stretch, DoubleUnaryOperator forwardStretch) {
        public PhysicalScale(float min, float max, DoubleUnaryOperator inverseStretch, String stretch) {
            this(min, max, inverseStretch, stretch, x -> x);
        }

        // displayFraction: the normalized [0,1] value that was fed into the LUT lookup, i.e. after
        // this buffer's own stretch but before any layer-level Levels/response adjustment -- the
        // caller is responsible for undoing those first.
        public double toPhysical(double displayFraction) {
            // Above 1 the decoder stored the physical ratio itself (FITSImage.OVER_RANGE_CEILING),
            // so the readout keeps counting past the top of the range instead of pinning to it.
            if (displayFraction > 1)
                return min + displayFraction * (max - min);
            return min + inverseStretch.applyAsDouble(Math.clamp(displayFraction, 0, 1)) * (max - min);
        }

        /** The inverse of toPhysical: a physical value to the display fraction the decoder would have stored. */
        public double toDisplay(double physical) {
            double t = (physical - min) / (max - min);
            return forwardStretch.applyAsDouble(Math.clamp(t, 0, 1));
        }
    }

    @Nullable
    private PhysicalScale physicalScale;

    public void setPhysicalScale(@Nullable PhysicalScale scale) {
        physicalScale = scale;
    }

    @Nullable
    public PhysicalScale physicalScale() {
        return physicalScale;
    }

    private static final Cleaner cleaner = Cleaner.create();
    private static final java.util.concurrent.atomic.AtomicLong NEXT_ID = new java.util.concurrent.atomic.AtomicLong();
    private static final NativePool NATIVE_POOL = new NativePool();

    /**
     * Small size-bucketed slab pool for native ImageBuffer allocations. Reusing recently freed
     * buffers avoids macOS MALLOC_LARGE mmap/munmap page-fault storms (~1.2 ms per 32 MiB frame)
     * during streaming playback and filter changes, while staying under a tight byte cap and
     * draining completely on {@link ImageBufferCache#clear()}.
     */
    private static final class NativePool {
        private static final int MAX_PER_SIZE = 4;
        private static final long MAX_BYTES = maxBytes();
        private final java.util.HashMap<Integer, long[]> buckets = new java.util.HashMap<>();
        private final java.util.HashMap<Integer, Integer> counts = new java.util.HashMap<>();
        private long pooledBytes;

        private static long maxBytes() {
            String prop = System.getProperty("jhv.nativePoolMB");
            if (prop != null && !prop.isBlank()) {
                try {
                    long mb = Long.parseLong(prop.trim());
                    return mb <= 0 ? 0L : mb << 20;
                } catch (RuntimeException ignored) {
                }
            }
            return 128L << 20; // 128 MiB cap: holds 4 x 4K Gray16F frames without inflating RSS
        }

        synchronized long borrow(int byteSize) {
            if (MAX_BYTES <= 0 || byteSize <= 0)
                return 0L;
            Integer count = counts.get(byteSize);
            if (count == null || count <= 0)
                return 0L;
            int next = count - 1;
            long[] stack = buckets.get(byteSize);
            long addr = stack[next];
            stack[next] = 0L;
            counts.put(byteSize, next);
            pooledBytes -= byteSize;
            return addr;
        }

        synchronized boolean release(long addr, int byteSize) {
            if (addr == 0L || byteSize <= 0 || MAX_BYTES <= 0 || byteSize > MAX_BYTES)
                return false;
            if (pooledBytes + byteSize > MAX_BYTES)
                return false;
            int count = counts.getOrDefault(byteSize, 0);
            if (count >= MAX_PER_SIZE)
                return false;
            long[] stack = buckets.computeIfAbsent(byteSize, k -> new long[MAX_PER_SIZE]);
            stack[count] = addr;
            counts.put(byteSize, count + 1);
            pooledBytes += byteSize;
            return true;
        }

        synchronized void drain() {
            for (var entry : buckets.entrySet()) {
                int count = counts.getOrDefault(entry.getKey(), 0);
                long[] stack = entry.getValue();
                for (int i = 0; i < count; i++) {
                    if (stack[i] != 0L) {
                        MemoryUtil.nmemFree(stack[i]);
                        stack[i] = 0L;
                    }
                }
            }
            buckets.clear();
            counts.clear();
            pooledBytes = 0;
        }
    }

    static void drainNativePool() {
        NATIVE_POOL.drain();
    }

    public enum Format {
        Gray8(1), Gray16F(2), RGBA32(4);

        public final int bytes;

        Format(int _bytes) {
            bytes = _bytes;
        }
    }

    public final long id = NEXT_ID.incrementAndGet();
    public final int width;
    public final int height;
    public final Format format;
    public final Buffer buffer;

    private final Cleaner.Cleanable cleanable;
    private volatile boolean explicitFreeProtected;
    private volatile int measuredLevels = -1; // lazily counted once, then reused; volatile so a decode thread can fill it for the EDT

    // Every 8th pixel of a 1024 square, which is far more than enough: the question is whether the
    // values sit on a 256-step lattice, and a sample cannot invent levels the data does not have.
    private static final int MAX_SAMPLES = 1 << 17;
    // The sample walks the image by this prime rather than by a constant stride. A stride divides
    // into the row width and then visits the same few columns in every row: a synthetic 4096-wide
    // ramp of 65536 distinct values reported 256 of them, indistinguishable from an 8-bit source.
    // A step coprime with the pixel count cannot lock onto row structure.
    private static final int SAMPLE_STEP = 104729;

    /**
     * The stored display fraction at one pixel, or NaN where there is nothing to read.
     *
     * <p>The fraction is what the decoder wrote: after its own stretch, before any layer-level
     * Levels or response adjustment. Feed it to PhysicalScale.toPhysical to get a number in the
     * data's own units.
     */
    public double sampleAt(int x, int y) {
        if (x < 0 || y < 0 || x >= width || y >= height)
            return Double.NaN;
        int i = y * width + x;
        switch (format) {
            case Gray16F -> {
                ShortBuffer shorts = (ShortBuffer) buffer;
                return i < shorts.limit() ? Float.float16ToFloat(shorts.get(i)) : Double.NaN;
            }
            case Gray8 -> {
                ByteBuffer bytes = (ByteBuffer) buffer;
                return i < bytes.limit() ? (bytes.get(i) & 0xFF) / 255. : Double.NaN;
            }
            default -> {
                return Double.NaN; // a colour buffer has no one value to report
            }
        }
    }

    /**
     * How many distinct sample values this frame actually holds.
     *
     * <p>The container's depth cannot answer that. A JP2 browse product byte-scaled at ingest and
     * the calibrated FITS of the same instrument both arrive here as Gray16F, and only one of them
     * carries more than 256 levels. Counting the values present is the one statement about
     * quantization that does not take a header's word for it.
     *
     * <p>Sampled rather than exhaustive, so it is cheap enough to run on every displayed frame. A
     * sample can only ever undercount, which is the safe direction: a frame reported as having
     * more than 256 levels certainly has them.
     */
    public boolean levelsMeasured() {
        return measuredLevels >= 0;
    }

    /** Record an already-known level count (e.g. from a StreamStore header), avoiding a disk page-fault scan. */
    public void setMeasuredLevels(int levels) {
        if (levels >= 0)
            measuredLevels = levels;
    }

    public int measuredLevels() {
        if (measuredLevels < 0)
            measuredLevels = countLevels();
        return measuredLevels;
    }

    private static final int SAMPLE_BLOCK = 16; // 32 bytes for Gray16F: half a cache line, cuts random TLB/cache misses 16x

    private int countLevels() {
        switch (format) {
            case Gray16F -> {
                ShortBuffer shorts = (ShortBuffer) buffer;
                int limit = Math.min(width * height, shorts.limit());
                if (limit <= 0)
                    return 0;
                long[] seen = new long[1 << 10]; // 8 KiB L1-resident bitset over all 65536 half-float bit patterns
                int distinct = 0;
                if (limit <= MAX_SAMPLES) {
                    for (int i = 0; i < limit; i++) {
                        int bits = shorts.get(i) & 0xFFFF;
                        int word = bits >>> 6;
                        long mask = 1L << bits;
                        if ((seen[word] & mask) == 0L) {
                            seen[word] |= mask;
                            distinct++;
                        }
                    }
                    return distinct;
                }
                int blocks = MAX_SAMPLES / SAMPLE_BLOCK;
                int step = limit % SAMPLE_STEP == 0 ? SAMPLE_BLOCK : SAMPLE_STEP % limit;
                for (int b = 0, at = 0; b < blocks; b++) {
                    int end = Math.min(at + SAMPLE_BLOCK, limit);
                    for (int idx = at; idx < end; idx++) {
                        int bits = shorts.get(idx) & 0xFFFF;
                        int word = bits >>> 6;
                        long mask = 1L << bits;
                        if ((seen[word] & mask) == 0L) {
                            seen[word] |= mask;
                            distinct++;
                        }
                    }
                    at += step;
                    if (at >= limit)
                        at -= limit;
                }
                return distinct;
            }
            case Gray8 -> {
                ByteBuffer bytes = (ByteBuffer) buffer;
                int limit = Math.min(width * height, bytes.limit());
                if (limit <= 0)
                    return 0;
                long[] seen = new long[4]; // 256 bits
                int distinct = 0;
                if (limit <= MAX_SAMPLES) {
                    for (int i = 0; i < limit; i++) {
                        int v = bytes.get(i) & 0xFF;
                        int word = v >>> 6;
                        long mask = 1L << v;
                        if ((seen[word] & mask) == 0L) {
                            seen[word] |= mask;
                            distinct++;
                        }
                    }
                    return distinct;
                }
                int blocks = MAX_SAMPLES / SAMPLE_BLOCK;
                int step = limit % SAMPLE_STEP == 0 ? SAMPLE_BLOCK : SAMPLE_STEP % limit;
                for (int b = 0, at = 0; b < blocks; b++) {
                    int end = Math.min(at + SAMPLE_BLOCK, limit);
                    for (int idx = at; idx < end; idx++) {
                        int v = bytes.get(idx) & 0xFF;
                        int word = v >>> 6;
                        long mask = 1L << v;
                        if ((seen[word] & mask) == 0L) {
                            seen[word] |= mask;
                            distinct++;
                        }
                    }
                    at += step;
                    if (at >= limit)
                        at -= limit;
                }
                return distinct;
            }
            // Colour is three interleaved channels of its own depth; one number would not mean anything.
            default -> {
                return 0;
            }
        }
    }

    public static ImageBuffer fromBytes(int width, int height, Format format, byte[] data) {
        return fromBytes(width, height, format, data, ImageFilter.NONE);
    }

    public static ImageBuffer fromBytes(int width, int height, Format format, byte[] data, ImageFilter filter) {
        if (format == Format.Gray16F)
            throw new IllegalArgumentException("Gray16F image buffers must be created from half-float data");
        if (canUseDirectBuffer(format, filter))
            return new ImageBuffer(width, height, format, allocateFrom(data));
        return fromFloats(width, height, filter.apply(data, width, height));
    }

    public static ImageBuffer fromShorts(int width, int height, Format format, short[] data, ImageFilter filter) {
        if (format != Format.Gray16F)
            throw new IllegalArgumentException("Only Gray16F image buffers can be created from half-float data");
        if (canUseDirectBuffer(format, filter))
            return new ImageBuffer(width, height, format, allocateFrom(data));
        if (filter.supportsDirectHalf()) {
            ImageBuffer direct = allocate(width, height, Format.Gray16F);
            filter.applyDirectHalf(data, width, height, (ShortBuffer) direct.buffer);
            return direct;
        }
        return fromFloats(width, height, filter.apply(data, width, height));
    }

    private static ImageBuffer fromFloats(int width, int height, float[] data) {
        ImageBuffer image = allocate(width, height, Format.Gray16F);
        ShortBuffer buffer = (ShortBuffer) image.buffer;
        ParallelRange.run(height, (from, to) -> {
            for (int y = from; y < to; y++) {
                int rowBase = y * width;
                int rowEnd = rowBase + width;
                for (int idx = rowBase; idx < rowEnd; idx++) {
                    buffer.put(idx, Float.floatToFloat16(Math.clamp(data[idx], 0f, 1f)));
                }
            }
        });
        return image;
    }

    /**
     * A buffer over memory that is not ours to free: a file mapped by the computed-frame cache.
     * The OS pages it, and unmaps it when the mapping is collected; free() has nothing to do.
     */
    public static ImageBuffer mapped(int width, int height, Format format, ByteBuffer mapped) {
        if (mapped.capacity() < byteSize(width, height, format))
            throw new IllegalArgumentException("mapped file too small for " + width + 'x' + height);
        Buffer view = format == Format.Gray16F ? mapped.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer() : mapped;
        return new ImageBuffer(width, height, format, view, 0);
    }

    public static WriteBuffer createWriteBuffer(int width, int height, Format format, ImageFilter filter) {
        return new WriteBuffer(width, height, format, filter);
    }

    private ImageBuffer(int _width, int _height, Format _format, ByteBuffer _buffer) {
        this(_width, _height, _format, _buffer, MemoryUtil.memAddress(_buffer));
    }

    private ImageBuffer(int _width, int _height, Format _format, ShortBuffer _buffer) {
        this(_width, _height, _format, _buffer, MemoryUtil.memAddress(_buffer));
    }

    private ImageBuffer(int _width, int _height, Format _format, Buffer _buffer, long address) {
        width = _width;
        height = _height;
        format = _format;
        buffer = _buffer;
        int bytes = address == 0L ? 0 : byteSize(_width, _height, _format);
        cleanable = cleaner.register(buffer, new BufferState(address, bytes));
    }

    public int byteSize() {
        return byteSize(width, height, format);
    }

    private volatile boolean provisional;

    /**
     * Decoded without a correction it should have had (a LASCO frame whose background could not be
     * fetched), so it is fit to show but not to keep: the next request for this frame must decode
     * it again rather than find this one in the cache.
     */
    public void markProvisional() {
        provisional = true;
    }

    public boolean isProvisional() {
        return provisional;
    }

    private volatile boolean backgroundSubtracted;
    private volatile boolean backgroundLocal;
    @Nullable
    private volatile String backgroundNote;
    @Nullable
    private volatile LascoBackground.Request background;

    /**
     * The LASCO background this frame has, or would have had if the layer subtracted it.
     *
     * @param request    null when no background is published for the frame
     * @param subtracted whether it was taken off the pixels
     * @param local      whether it came from the user's own file rather than NRL
     * @param note       a refusal or a mismatch the Background section should say, or null
     */
    public void setBackground(@Nullable LascoBackground.Request request, boolean subtracted, boolean local, @Nullable String note) {
        background = request;
        backgroundSubtracted = subtracted;
        backgroundLocal = local;
        backgroundNote = note;
    }

    /** True when the background taken off was the user's own file. */
    public boolean isBackgroundLocal() {
        return backgroundLocal;
    }

    @Nullable
    public String backgroundNote() {
        return backgroundNote;
    }

    /** True when a monthly background was taken off these pixels. */
    public boolean isBackgroundSubtracted() {
        return backgroundSubtracted;
    }

    @Nullable
    public LascoBackground.Request background() {
        return background;
    }

    public void protectFromExplicitFree() {
        explicitFreeProtected = true;
    }

    public void allowExplicitFree() {
        explicitFreeProtected = false;
    }

    /** Release a transient buffer that was never published to a layer or cache (e.g. replaced by a mapped copy). */
    public void releaseTransient() {
        free();
    }

    boolean free() {
        if (explicitFreeProtected)
            return false;
        cleanable.clean();
        return true;
    }

    public static final class WriteBuffer {
        private final int width;
        private final int height;
        private final Format inputFormat;
        private final ImageFilter filter;
        private final ImageBuffer directBuffer;
        private final Buffer writeBuffer;

        private WriteBuffer(int _width, int _height, Format _format, ImageFilter _filter) {
            width = _width;
            height = _height;
            inputFormat = _format;
            filter = _filter;

            if (ImageBuffer.canUseDirectBuffer(inputFormat, filter)) {
                directBuffer = allocate(width, height, inputFormat);
                writeBuffer = directBuffer.buffer;
            } else if (inputFormat == Format.Gray16F) {
                directBuffer = null;
                writeBuffer = ShortBuffer.allocate(Math.multiplyExact(width, height));
            } else {
                directBuffer = null;
                writeBuffer = ByteBuffer.allocate(byteSize(width, height, inputFormat));
            }
        }

        public ByteBuffer byteBuffer() {
            return (ByteBuffer) writeBuffer;
        }

        public ShortBuffer shortBuffer() {
            return (ShortBuffer) writeBuffer;
        }

        public WriteBuffer clearPixels() {
            if (directBuffer != null)
                MemoryUtil.memSet(MemoryUtil.memAddress(writeBuffer), 0, directBuffer.byteSize());
            else if (writeBuffer instanceof ByteBuffer bytes)
                Arrays.fill(bytes.array(), (byte) 0);
            else
                Arrays.fill(shortBuffer().array(), (short) 0);
            return this;
        }

        public ImageBuffer finish() {
            if (directBuffer != null)
                return directBuffer;
            return writeBuffer instanceof ShortBuffer shorts
                    ? fromShorts(width, height, inputFormat, shorts.array(), filter)
                    : fromBytes(width, height, inputFormat, byteBuffer().array(), filter);
        }

    }

    private static boolean canUseDirectBuffer(Format format, ImageFilter filter) {
        return format == Format.RGBA32 || filter.isNone();
    }

    private static final class BufferState implements Runnable {
        private final java.util.concurrent.atomic.AtomicLong address;
        private final int byteSize;

        private BufferState(long _address, int _byteSize) {
            address = new java.util.concurrent.atomic.AtomicLong(_address);
            byteSize = _byteSize;
        }

        @Override
        public void run() {
            long addr = address.getAndSet(0L);
            if (addr == 0L)
                return;
            if (!NATIVE_POOL.release(addr, byteSize))
                MemoryUtil.nmemFree(addr);
        }
    }

    private static ByteBuffer allocBytes(int byteSize) {
        long addr = NATIVE_POOL.borrow(byteSize);
        return addr != 0L ? MemoryUtil.memByteBuffer(addr, byteSize) : MemoryUtil.memAlloc(byteSize);
    }

    private static ShortBuffer allocShorts(int shortCount) {
        int byteSize = Math.multiplyExact(shortCount, Short.BYTES);
        long addr = NATIVE_POOL.borrow(byteSize);
        return addr != 0L ? MemoryUtil.memShortBuffer(addr, shortCount) : MemoryUtil.memAllocShort(shortCount);
    }

    private static ImageBuffer allocate(int width, int height, Format format) {
        int byteSize = byteSize(width, height, format);
        return switch (format) {
            case Gray8, RGBA32 -> new ImageBuffer(width, height, format, allocBytes(byteSize));
            case Gray16F -> new ImageBuffer(width, height, format, allocShorts(byteSize / Short.BYTES));
        };
    }

    private static ByteBuffer allocateFrom(byte[] data) {
        ByteBuffer buffer = allocBytes(data.length);
        buffer.put(data);
        return buffer.flip();
    }

    private static ShortBuffer allocateFrom(short[] data) {
        ShortBuffer buffer = allocShorts(data.length);
        buffer.put(data);
        return buffer.flip();
    }

    private static int byteSize(int width, int height, Format format) {
        return Math.multiplyExact(Math.multiplyExact(width, height), format.bytes);
    }

}
