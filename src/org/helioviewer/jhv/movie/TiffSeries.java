package org.helioviewer.jhv.movie;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.WritableRaster;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;

import javax.annotation.Nullable;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.plugins.tiff.BaselineTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.plugins.tiff.TIFFField;
import javax.imageio.plugins.tiff.TIFFTag;
import javax.imageio.stream.ImageOutputStream;

/**
 * Writes the TIFF framestack (ExportFormat.TIFF) from the raw capture dump that ExportWriter
 * otherwise hands to ffmpeg: rgb48le (6 bytes per pixel) or rgb24 (3), top row first, frames
 * back to back. One baseline RGB TIFF per frame, frame0001.tif upward as ffmpeg numbers a PNG
 * series, at the capture's own depth: 16 bits stay 16, and an 8-bit fallback capture stays 8
 * rather than being padded to look deeper than it is. Deflate (lossless) compression.
 *
 * <p>The JDK's own TIFF plugin, so no new dependency and nothing to sign. ImageDescription (tag
 * 270) carries the embedded processing record when there is one, as a PNG frame's tEXt does,
 * with anything outside printable ASCII escaped (see ascii).
 * Verified by extra/test/TiffSeriesCheck.java, sample for sample.
 */
final class TiffSeries {

    private TiffSeries() {
    }

    /** Writes every whole frame of {@code raw} into {@code dir}; returns how many. */
    static int write(Path raw, int w, int h, int bytesPerPixel, File dir, @Nullable String description) throws IOException {
        if (bytesPerPixel != 3 && bytesPerPixel != 6)
            throw new IllegalArgumentException("bytes per pixel must be 3 or 6, not " + bytesPerPixel);
        boolean deep = bytesPerPixel == 6;
        long frameBytes = (long) bytesPerPixel * w * h;
        if (frameBytes == 0 || frameBytes > Integer.MAX_VALUE)
            throw new IllegalArgumentException("frame of " + w + "x" + h + " cannot be written as one TIFF here");

        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("tiff");
        if (!writers.hasNext())
            throw new IOException("This Java runtime has no TIFF writer");
        ImageWriter writer = writers.next();
        try (FileChannel channel = FileChannel.open(raw, StandardOpenOption.READ)) {
            long frames = channel.size() / frameBytes;
            ComponentColorModel model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB), false, false,
                    Transparency.OPAQUE, deep ? DataBuffer.TYPE_USHORT : DataBuffer.TYPE_BYTE);
            WritableRaster raster = model.createCompatibleWritableRaster(w, h);
            BufferedImage image = new BufferedImage(model, raster, false, null);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionType("Deflate");
            IIOMetadata meta = metadata(writer, image, param, description);

            ByteBuffer buf = ByteBuffer.allocate((int) frameBytes).order(ByteOrder.LITTLE_ENDIAN);
            int[] row = new int[3 * w];
            for (long k = 0; k < frames; k++) {
                buf.clear();
                while (buf.hasRemaining())
                    if (channel.read(buf, k * frameBytes + buf.position()) < 0)
                        throw new EOFException("raw frame " + k + " is short");
                buf.flip();
                for (int y = 0; y < h; y++) {
                    for (int i = 0; i < row.length; i++)
                        row[i] = deep ? buf.getShort() & 0xFFFF : buf.get() & 0xFF;
                    raster.setPixels(0, y, w, 1, row);
                }
                File out = new File(dir, String.format("frame%04d.tif", k + 1));
                try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
                    if (stream == null)
                        throw new IOException("Could not open " + out + " for writing");
                    writer.setOutput(stream);
                    writer.write(null, new IIOImage(image, null, meta), param);
                }
            }
            return (int) frames;
        } finally {
            writer.dispose();
        }
    }

    private static IIOMetadata metadata(ImageWriter writer, BufferedImage image, ImageWriteParam param,
                                        @Nullable String description) throws IOException {
        IIOMetadata base = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), param);
        if (description == null || description.isEmpty())
            return base;
        TIFFDirectory dir = TIFFDirectory.createFromMetadata(base);
        TIFFTag tag = BaselineTIFFTagSet.getInstance().getTag(BaselineTIFFTagSet.TAG_IMAGE_DESCRIPTION);
        dir.addTIFFField(new TIFFField(tag, TIFFTag.TIFF_ASCII, 1, new String[]{ascii(description)}));
        return dir.getAsMetadata();
    }

    /**
     * TIFF ASCII is 7-bit, and a session name can be anything. Every other character becomes a
     * JSON backslash-u escape (four hex digits), so a JSON record reads back as the same JSON value.
     */
    static String ascii(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c < 0x7F || c == '\n' || c == '\t')
                sb.append(c);
            else
                sb.append(String.format("\\u%04x", (int) c));
        }
        return sb.toString();
    }
}
