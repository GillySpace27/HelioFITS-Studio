package org.helioviewer.jhv.movie;

import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.plugins.tiff.BaselineTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.plugins.tiff.TIFFField;
import javax.imageio.stream.ImageInputStream;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.image.nio.MappedImageFactory;
import org.helioviewer.jhv.io.Directories;
import org.json.JSONObject;

/**
 * The TIFF framestack (HS-18 Task 5, planetarium output): every frame of the raw capture dump
 * comes back out of its TIFF sample for sample, in order, at the depth it was captured at, with
 * the description stamped in. Frames are synthetic, so every expected value is known exactly.
 *
 * <p>Run: java -Djava.awt.headless=true -cp bin:extra/test-classes:... org.helioviewer.jhv.movie.TiffSeriesCheck
 */
public final class TiffSeriesCheck {

    private static int failures;

    public static void main(String[] args) throws Exception {
        // Nothing here should reach Directories, but a check never risks Gilly's ~/HFStudio.
        Path home = Files.createTempDirectory("tiffseries-home");
        System.setProperty("user.home", home.toString());

        checkFormat();
        checkSeries(6, 3, 5, 2); // rgb48le, odd sizes so a row-stride slip shows
        checkSeries(3, 4, 3, 3); // rgb24: the 8-bit fallback capture stays 8-bit, not padded to 16
        checkEmbeddedCopy();
        checkThroughExportWriter();

        System.out.println(failures == 0 ? "TiffSeriesCheck: PASS" : "TiffSeriesCheck: " + failures + " FAILURE(S)");
        if (failures != 0)
            System.exit(1);
    }

    private static void checkFormat() {
        ExportFormat f = ExportFormat.TIFF;
        expect(f.isSeries(), "TIFF is a frame-per-file series");
        expect(f.isLossless(), "TIFF is lossless");
        expect(!f.carriesExtendedRange(), "TIFF clamps at SDR white like PNG; it does not claim the extended range");
        expect(f.supports(ExportFormat.Chroma.RGB, ExportFormat.Depth.SIXTEEN), "TIFF supports RGB 16-bit");
        expect(f.chromas().size() == 1 && f.depths(ExportFormat.Chroma.RGB).size() == 1, "TIFF offers exactly RGB 16-bit");
        expect(f.toString().startsWith("TIFF series  .tif per frame"), "the combo entry names TIFF and its extension: " + f);
        // An appended constant: earlier ones keep their ordinals, so saved settings and presets keep meaning what they did.
        ExportFormat[] all = ExportFormat.values();
        expect(all[all.length - 1] == ExportFormat.TIFF, "TIFF is appended after EXR, not inserted");
    }

    private static void checkSeries(int bpp, int w, int h, int frames) throws Exception {
        String tag = (bpp == 6 ? "16-bit" : "8-bit") + " " + w + "x" + h + "x" + frames;
        int[] samples = new int[frames * h * w * 3];
        int max = bpp == 6 ? 65535 : 255;
        for (int i = 0; i < samples.length; i++) // 0, full scale, and values whose two bytes differ, so a swapped byte order shows
            samples[i] = i == 0 ? 0 : i == 1 ? max : (int) ((i * 40503L + 7) % (max + 1));

        Path raw = Files.createTempFile("tiffseries", ".raw");
        ByteBuffer buf = ByteBuffer.allocate(samples.length * (bpp / 3)).order(ByteOrder.LITTLE_ENDIAN);
        for (int s : samples)
            if (bpp == 6)
                buf.putShort((short) s);
            else
                buf.put((byte) s);
        Files.write(raw, buf.array());

        File dir = Files.createTempDirectory("tiffseries-out").toFile();
        String description = "{\"hfrecord\":\"1.0\",\"note\":\"" + tag + " Å\"}";
        int written = TiffSeries.write(raw, w, h, bpp, dir, description);
        expect(written == frames, tag + ": wrote " + written + " frames, expected " + frames);

        String[] names = dir.list();
        Arrays.sort(names == null ? new String[0] : names);
        String[] want = new String[frames];
        for (int k = 0; k < frames; k++)
            want[k] = String.format("frame%04d.tif", k + 1);
        expect(Arrays.equals(names, want), tag + ": files " + Arrays.toString(names) + ", expected " + Arrays.toString(want));

        for (int k = 0; k < frames; k++) {
            File file = new File(dir, want[k]);
            if (!file.isFile()) {
                expect(false, tag + ": " + file.getName() + " missing");
                continue;
            }
            try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
                if (!readers.hasNext()) {
                    expect(false, tag + ": no ImageIO reader takes " + file.getName());
                    continue;
                }
                ImageReader reader = readers.next();
                reader.setInput(in);
                expect("tif".equalsIgnoreCase(reader.getFormatName()), tag + ": " + file.getName() + " reads as " + reader.getFormatName());
                Raster r = reader.read(0).getRaster();
                expect(r.getWidth() == w && r.getHeight() == h && r.getNumBands() == 3,
                        tag + ": frame " + (k + 1) + " is " + r.getWidth() + "x" + r.getHeight() + "x" + r.getNumBands());
                int bits = r.getSampleModel().getSampleSize(0);
                expect(bits == 8 * bpp / 3, tag + ": frame " + (k + 1) + " has " + bits + "-bit samples");
                int bad = 0, firstBad = -1, expected = 0, decoded = 0;
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++)
                        for (int b = 0; b < 3; b++) {
                            int e = samples[((k * h + y) * w + x) * 3 + b], d = r.getSample(x, y, b);
                            if (e != d && bad++ == 0) {
                                firstBad = (y * w + x) * 3 + b;
                                expected = e;
                                decoded = d;
                            }
                        }
                expect(bad == 0, tag + ": frame " + (k + 1) + " has " + bad + " samples off; first at index " + firstBad
                        + ": expected " + expected + ", decoded " + decoded);

                IIOMetadata meta = reader.getImageMetadata(0);
                TIFFField field = TIFFDirectory.createFromMetadata(meta).getTIFFField(BaselineTIFFTagSet.TAG_IMAGE_DESCRIPTION);
                String got = field == null ? null : field.getAsString(0);
                // TIFF ASCII is 7-bit: the A-ring comes back as its JSON escape, the same JSON value.
                String want7 = description.replace("\u00c5", "\\u00c5");
                expect(want7.equals(got), tag + ": frame " + (k + 1) + " ImageDescription: expected " + want7 + ", decoded " + got);
                reader.dispose();
            }
        }
    }

    // A TIFF frame has no session chunk to point at, so its copy keeps native and stays 7-bit.
    private static void checkEmbeddedCopy() {
        JSONObject record = new JSONObject().put("hfrecord", "1.1")
                .put("output", new JSONObject().put("kind", "frame_series").put("file_name", "x").put("pixel_sha256", "ab"))
                .put("native", new JSONObject().put("session", "M\u00e5ne"));
        String text = ProcessingRecord.tiffText(record);
        JSONObject copy = new JSONObject(text);
        expect(copy.has("native") && !copy.has("native_ref"), "tiffText keeps native inline (no native_ref to a chunk TIFF lacks)");
        expect("M\u00e5ne".equals(copy.getJSONObject("native").getString("session")), "tiffText round-trips the non-ASCII session name as JSON");
        expect(text.chars().allMatch(c -> c >= 0x20 && c < 0x7F), "tiffText is printable ASCII");
        expect(!copy.getJSONObject("output").has("file_name") && !copy.getJSONObject("output").has("pixel_sha256"),
                "tiffText drops the sidecar-only output fields");
    }

    // The real path: ExportWriter.encode flips the GL rows into the raw dump, close() writes the TIFFs.
    private static void checkThroughExportWriter() throws Exception {
        Platform.init();
        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        int w = 5, h = 4;
        ExportWriter writer = new ExportWriter(ExportFormat.TIFF, ExportFormat.Chroma.RGB, ExportFormat.Depth.SIXTEEN, w, h, 24, true, null);
        int[][] frames = new int[2][];
        for (int k = 0; k < 2; k++) {
            BufferedImage frame = MappedImageFactory.createRGBImage(2 * w, h); // 6 bytes per pixel, as ExportMovie sizes a deep grab
            try {
                ByteBuffer data = MappedImageFactory.getByteBuffer(frame).clear().order(ByteOrder.LITTLE_ENDIAN);
                frames[k] = new int[w * h * 3];
                for (int i = 0; i < frames[k].length; i++) { // GL order: bottom row first
                    frames[k][i] = (int) ((k * 7919L + i * 40503L + 1) % 65536);
                    data.putShort(i * 2, (short) frames[k][i]);
                }
                writer.encode(frame, null, -1, 6);
            } finally {
                MappedImageFactory.free(frame);
            }
        }
        String out = writer.close(null);
        expect(out != null && out.endsWith("frame%04d.tif"), "close() names the series as frame%04d.tif: " + out);
        if (out == null)
            return;
        File dir = new File(out).getParentFile();
        for (int k = 0; k < 2; k++) {
            File f = new File(dir, String.format("frame%04d.tif", k + 1));
            BufferedImage img = f.isFile() ? ImageIO.read(f) : null;
            if (img == null) {
                expect(false, "ExportWriter: " + f + " not readable");
                continue;
            }
            Raster r = img.getRaster();
            int bad = 0;
            String first = "";
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    for (int b = 0; b < 3; b++) {
                        int e = frames[k][((h - 1 - y) * w + x) * 3 + b], d = r.getSample(x, y, b);
                        if (e != d && bad++ == 0)
                            first = " first at (" + x + "," + y + "," + b + "): expected " + e + ", decoded " + d;
                    }
            expect(r.getSampleModel().getSampleSize(0) == 16 && bad == 0,
                    "ExportWriter frame " + (k + 1) + ": 16-bit, top row first, " + bad + " samples off" + first);
        }
        expect(writer.pixels() != null && writer.preview() != null, "the record still gets its pixel digests and preview");
    }

    private static void expect(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }
}
