package org.helioviewer.jhv.io;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nullable;

import nom.tam.fits.BasicHDU;
import nom.tam.fits.Fits;
import nom.tam.fits.FitsException;
import nom.tam.fits.Header;
import nom.tam.fits.ImageHDU;
import nom.tam.image.compression.hdu.CompressedImageHDU;

/**
 * A background file for a frame that is not LASCO: one FITS file, or two dated ones blended in time,
 * taken off in the frame's own physical values (BZERO + raw x BSCALE), with no exposure
 * normalization. {@link LocalBackground} stays LASCO's, in DN per second.
 *
 * <p>Refused with a reason: unreadable, no image, a size other than the frame's, a pair without
 * dates. Said, not refused: a BUNIT that differs or is missing on one side.
 */
public final class FrameBackground {

    record Loaded(float[] values, int width, int height, long milli, String bunit) {}

    private static final int MAX_CACHED = 8;
    private static final Map<String, Loaded> cache = new LinkedHashMap<>(8, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Loaded> eldest) {
            return size() > MAX_CACHED;
        }
    };

    /**
     * The background for a frame, as the Choice names it.
     *
     * @param frame the frame's header, for its date and BUNIT
     * @return the values in FITS row order and a note (or null) for the Background section
     * @throws LascoBackground.Refused with a reason when the file cannot be used
     */
    public static LascoBackground.Result resolve(Header frame, int width, int height, LascoBackground.Choice choice) {
        String bunit = text(frame, "BUNIT");
        if (choice.mode() == LascoBackground.Mode.MOVIE_SERIES)
            return series(frame, width, height, choice.fileA(), bunit);
        if (choice.mode() == LascoBackground.Mode.LOCAL_FILE) {
            Loaded a = load(choice.fileA(), width, height);
            return new LascoBackground.Result(a.values(), unitNote(bunit, a));
        }
        if (choice.fileA().isEmpty() != choice.fileB().isEmpty())
            throw new LascoBackground.Refused("Choose the pair's other file");
        Loaded a = load(choice.fileA(), width, height), b = load(choice.fileB(), width, height);
        if (a.milli() == 0 || b.milli() == 0)
            throw new LascoBackground.Refused("A local pair needs a date in each file (DATE-OBS)");
        if (a.milli() == b.milli())
            throw new LascoBackground.Refused("Both files of the pair have the same date");
        Loaded first = a.milli() < b.milli() ? a : b, second = first == a ? b : a;
        long t = LocalBackground.date(frame);
        double w = LascoBackground.weight(first.milli(), second.milli(), t);
        String outside = t < first.milli() || t > second.milli() ? "Outside the pair's dates; the nearer file is used" : null;
        String unit = unitNote(bunit, first);
        String note = outside == null ? unit : unit == null ? outside : outside + ". " + unit;
        return new LascoBackground.Result(LascoBackground.mix(first.values(), second.values(), w), note);
    }

    private static LascoBackground.Result series(Header frame, int width, int height, String manifest, String bunit) {
        MovieBackground.Series s = MovieBackground.readManifest(manifest);
        long t = LocalBackground.date(frame);
        int after = 0;
        while (after < s.milli().length && s.milli()[after] < t)
            after++;
        int before = Math.max(0, after - 1);
        after = Math.min(after, s.milli().length - 1);
        Loaded a = load(s.file(before).getPath(), width, height), b = load(s.file(after).getPath(), width, height);
        double w = before == after ? 0 : LascoBackground.weight(s.milli()[before], s.milli()[after], t);
        String unit = unitNote(bunit, a);
        return new LascoBackground.Result(before == after ? a.values() : LascoBackground.mix(a.values(), b.values(), w), unit);
    }

    /** "name", or "earlier and later" for a pair, for the status row. */
    public static String describe(LascoBackground.Choice choice) {
        if (choice.mode() != LascoBackground.Mode.LOCAL_PAIR)
            return new File(choice.fileA()).getName();
        return new File(choice.fileA()).getName() + " and " + new File(choice.fileB()).getName();
    }

    @Nullable
    private static String unitNote(String frameUnit, Loaded file) {
        if (frameUnit.equalsIgnoreCase(file.bunit()))
            return null;
        return String.format(Locale.US, "BUNIT differs: background %s, frame %s", file.bunit().isEmpty() ? "none" : file.bunit(),
                frameUnit.isEmpty() ? "none" : frameUnit);
    }

    private static Loaded load(String path, int width, int height) {
        if (path.isEmpty())
            throw new LascoBackground.Refused("No file chosen");
        File file = new File(path);
        if (!file.isFile())
            throw new LascoBackground.Refused("File not found: " + file.getName());
        String key = path + '@' + file.lastModified();
        Loaded loaded;
        synchronized (cache) {
            loaded = cache.get(key);
        }
        if (loaded == null) {
            loaded = read(file);
            synchronized (cache) {
                cache.put(key, loaded);
            }
        }
        if (loaded.width() != width || loaded.height() != height)
            throw new LascoBackground.Refused(String.format(Locale.US, "%s is %d x %d, the frame %d x %d",
                    file.getName(), loaded.width(), loaded.height(), width, height));
        return loaded;
    }

    static Loaded read(File file) {
        try (Fits fits = new Fits(file)) {
            for (BasicHDU<?> hdu : fits.read()) {
                ImageHDU image = hdu instanceof CompressedImageHDU c ? c.asImageHDU()
                        : hdu instanceof ImageHDU i && i.getAxes() != null ? i : null;
                if (image == null)
                    continue;
                Header h = image.getHeader();
                int[] axes = image.getAxes();
                if (axes.length != 2)
                    throw new LascoBackground.Refused(file.getName() + " is not a single 2-D image");
                int width = axes[1], height = axes[0];
                float[] data = LascoBackground.flatten(image.getKernel(), width * height,
                        h.getDoubleValue("BZERO", 0), h.getDoubleValue("BSCALE", 1), 0, 1);
                if (data == null)
                    throw new LascoBackground.Refused(file.getName() + " has a pixel type that cannot be read");
                return new Loaded(data, width, height, LocalBackground.date(h), text(h, "BUNIT"));
            }
            throw new LascoBackground.Refused(file.getName() + " holds no image");
        } catch (IOException | FitsException e) {
            throw new LascoBackground.Refused(file.getName() + " could not be read: " + e.getMessage());
        }
    }

    private static String text(Header h, String key) {
        String v = h.getStringValue(key);
        return v == null ? "" : v.trim();
    }

    private FrameBackground() {}
}
