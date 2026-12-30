package org.helioviewer.jhv.io;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.thread.ParallelRange;
import org.helioviewer.jhv.time.TimeUtils;

import nom.tam.fits.BasicHDU;
import nom.tam.fits.Fits;
import nom.tam.fits.Header;

/**
 * NRL's monthly minimum backgrounds for STEREO COR1 and COR2, put in the values of a raw (level 0.5)
 * frame so they can be taken off it as they are.
 *
 * <p>The files are {@code m<c1|c2><A|B>_<polarizer>_<yymmdd>.fts}, a folder per month, in DN per
 * second with the bias removed and the onboard scaling undone. Which one a frame takes, and the
 * arithmetic, follow SolarSoft: scc_getbkgimg.pro (selection, repointings, /MATCH),
 * scc_sebip.pro (onboard divisions) and get_biasmean.pro (bias). Solving
 * {@code (raw x ip - bias) / exposure = background} for raw gives what is returned here.
 *
 * <p>Refused with a reason: a calibrated file (BUNIT not DN), a square-rooted one, and a time with
 * no background within 30 days on the same pointing. The 36 s COR2 deep field series (dbDF) is
 * labelled MSB and is not used; those frames take the ordinary double-exposure background, scaled.
 */
public final class StereoBackground {

    // An AtomicReference so a check can point it at a local server; nothing else sets it.
    private static final AtomicReference<String> BASE = new AtomicReference<>("https://secchi.nrl.navy.mil/postflight/");
    private static final Pattern ENTRY = Pattern.compile("m(c[12])[AB]_([A-Za-z0-9]+)_(\\d{6})\\.fts");
    private static final long DAY = 86_400_000L, REACH = 30 * DAY, RETRY_AFTER = 60_000;
    private static final int MAX_CACHED = 16;

    // scc_getbkgimg.pro v1.104: a background from the other side of one of these is of another pointing.
    private static final String[] A_BOTH = {"2006-12-21T13:15:00", "2007-02-03T13:15:00", "2015-05-19T00:00:00"};
    private static final String[] A_COR1 = {"2009-04-18T23:59:59", "2010-01-27T16:49:00", "2010-11-19T16:00:00", "2011-01-12T12:23:00",
            "2011-02-11T04:23:00", "2011-03-08T17:00:00", "2011-12-05T12:03:00", "2012-02-19T02:33:00", "2012-03-16T00:00:00",
            "2014-07-08T00:00:00", "2014-08-23T17:00:00", "2015-11-16T00:00:00", "2016-03-15T00:00:00", "2016-04-13T01:08:00",
            "2016-05-25T05:40:05", "2016-06-01T12:00:00", "2016-06-08T00:00:00", "2016-09-02T16:19:00", "2018-09-27T16:44:00",
            "2019-02-05T21:07:00", "2019-02-17T05:57:00", "2020-01-14T23:52:00", "2021-05-07T23:53:00", "2023-05-15T23:00:00"};
    private static final String[] A_COR2 = {"2014-08-19T00:00:00"};
    private static final String[] B_BOTH = {"2007-02-03T18:20:00", "2007-02-21T20:00:00"};
    private static final String[] B_COR1 = {"2009-01-30T16:20:00", "2009-04-18T23:59:59", "2010-03-24T01:17:00", "2011-03-11T00:00:00"};
    private static final String[] B_COR2 = {"2010-02-23T08:12:00", "2011-01-27T03:47:00", "2011-04-25T18:30:00"};

    /** A background as published: DN per second at its own size, with its onboard binning. */
    private record Loaded(float[] perSecond, int width, int height, double ipsum, boolean biasRemoved) {}

    // Folder ("a/202509") to camera and polarizer ("c1_p000") to date to file name.
    private static final Map<String, Map<String, NavigableMap<Long, String>>> folders = new LinkedHashMap<>();
    private static final Map<String, Loaded> images = new LinkedHashMap<>(8, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Loaded> eldest) {
            return size() > MAX_CACHED;
        }
    };
    private static long failedAt;

    /** Whether NRL publishes backgrounds for this layer, by the name Studio gives it. */
    public static boolean publishedFor(String layerName) {
        return layerName.matches("STEREO-[AB] COR[12].*");
    }

    /** The background for a frame, in the frame's own raw values, rows in FITS order. */
    static LascoBackground.Result resolve(Header h, int width, int height) {
        String spacecraft = text(h, "OBSRVTRY"), detector = text(h, "DETECTOR").toUpperCase(Locale.US);
        if (!spacecraft.matches("STEREO_[AB]") || !detector.matches("COR[12]"))
            throw new LascoBackground.Refused("No archive publishes a background for this instrument; build one from the movie");
        if (!"DN".equalsIgnoreCase(text(h, "BUNIT")))
            throw new LascoBackground.Refused("NRL's STEREO backgrounds fit raw frames in DN; this one is in " + text(h, "BUNIT"));
        double exposure = Math.abs(h.getDoubleValue("EXPTIME", 0));
        long milli = date(h);
        if (!(exposure > 0) || milli == 0)
            throw new LascoBackground.Refused("The frame's header has no exposure time or no date");
        double onboard = onboardFactor(text(h, "IP_00_19"), h.getBooleanValue("DIV2CORR", false), h.getDoubleValue("IPSUM", 1));

        char craft = spacecraft.charAt(7);
        String camera = "c" + detector.charAt(3);
        double polar = h.getDoubleValue("POLAR", 1001);
        boolean twice = "DOUBLE".equals(text(h, "SEB_PROG"));
        String[] kinds = twice && polar > 361 ? new String[]{"dbTB", "pTBr"}
                : !twice && polar >= 0 && polar < 361 ? new String[]{String.format("p%03d", Math.round(polar))} : new String[]{"pTBr"};
        Loaded before = null, after = null;
        Map.Entry<Long, String> first = null, second = null;
        try {
            for (String kind : kinds) {
                NavigableMap<Long, String> dates = around(craft, camera, kind, milli);
                first = dates.floorEntry(milli);
                second = dates.higherEntry(milli);
                if (first != null || second != null)
                    break;
            }
            if (first == null && second == null)
                throw new LascoBackground.Refused("NRL lists no background within 30 days of this frame");
            if (first == null)
                first = second;
            if (second == null)
                second = first;
            before = image(first.getValue());
            after = image(second.getValue());
        } catch (LascoBackground.Refused | LascoBackground.Unavailable e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            Log.warn("STEREO background unavailable for " + detector + " " + TimeUtils.format(milli), e);
            synchronized (images) {
                failedAt = System.currentTimeMillis();
            }
            throw new LascoBackground.Unavailable("STEREO background unavailable", e);
        }
        float[] a = raw(before, h, exposure, onboard, width, height);
        if (first.getKey().equals(second.getKey()))
            return new LascoBackground.Result(a, null);
        return new LascoBackground.Result(LascoBackground.mix(a, raw(after, h, exposure, onboard, width, height),
                LascoBackground.weight(first.getKey(), second.getKey(), milli)), null);
    }

    private static float[] raw(Loaded b, Header h, double exposure, double onboard, int width, int height) {
        double bias = b.biasRemoved() ? bias(h) : 0;
        double scale = exposure * Math.pow(4, h.getDoubleValue("IPSUM", 1) - b.ipsum());
        float[] sized = resize(b.perSecond(), b.width(), b.height(), width, height);
        float[] out = new float[sized.length];
        for (int i = 0; i < out.length; i++)
            out[i] = (float) ((sized[i] * scale + bias) / onboard);
        return out;
    }

    /** What the raw values are multiplied by to undo the divisions made on board (scc_sebip.pro). */
    static double onboardFactor(String ip, boolean div2Corrected, double ipsum) {
        double factor = 1;
        int halved = 0;
        for (int code : codes(ip))
            switch (code) {
                case 1 -> halved++;
                case 2 -> throw new LascoBackground.Refused("This frame was square-rooted on board, so a background cannot be scaled to it");
                case 50 -> factor *= 4;
                case 53 -> factor *= ipsum > 1 ? 4 : 1;
                case 82, 83, 84, 85, 86, 87, 88 -> factor *= 1 << (code - 81);
                case 118 -> factor *= 3;
                default -> {}
            }
        return factor * Math.pow(2, Math.max(0, halved - (div2Corrected ? 1 : 0)));
    }

    /** The bias in the frame, in the units its onboard factor restores (get_biasmean.pro); 0 when already off. */
    static double bias(Header h) {
        for (int code : codes(text(h, "IP_00_19")))
            if (code == 103)
                return 0;
        return h.getDoubleValue("OFFSETCR", 0) > 0 ? 0 : h.getDoubleValue("BIASMEAN", 0) * Math.pow(4, Math.max(1, h.getDoubleValue("IPSUM", 1)) - 1);
    }

    /** IP_00_19: twenty codes, three characters each, the leading spaces often lost; anything before code 117 is not an image step. */
    private static int[] codes(String ip) {
        String padded = " ".repeat(Math.max(0, (3 - ip.length() % 3) % 3)) + ip;
        int[] out = new int[padded.length() / 3];
        int from = 0;
        for (int i = 0; i < out.length; i++) {
            String field = padded.substring(3 * i, 3 * i + 3).trim();
            out[i] = field.matches("\\d+") ? Integer.parseInt(field) : 0;
            if (out[i] == 117)
                from = i;
        }
        return java.util.Arrays.copyOfRange(out, from, out.length);
    }

    /** Averages down by a whole factor, otherwise interpolates between pixel centres. */
    static float[] resize(float[] in, int w, int h, int width, int height) {
        if (w == width && h == height)
            return in;
        float[] out = new float[width * height];
        if (w % width == 0 && h % height == 0) {
            int fx = w / width, fy = h / height;
            ParallelRange.run(out.length, (lo, hi) -> {
                for (int i = lo; i < hi; i++) {
                    double sum = 0;
                    for (int y = 0; y < fy; y++)
                        for (int x = 0; x < fx; x++)
                            sum += in[(i / width * fy + y) * w + i % width * fx + x];
                    out[i] = (float) (sum / (fx * fy));
                }
            });
            return out;
        }
        ParallelRange.run(out.length, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                double x = Math.clamp((i % width + 0.5) * w / width - 0.5, 0, w - 1), y = Math.clamp((i / width + 0.5) * h / height - 0.5, 0, h - 1);
                int x0 = (int) x, y0 = (int) y, x1 = Math.min(x0 + 1, w - 1), y1 = Math.min(y0 + 1, h - 1);
                double fx = x - x0, fy = y - y0;
                out[i] = (float) ((in[y0 * w + x0] * (1 - fx) + in[y0 * w + x1] * fx) * (1 - fy) + (in[y1 * w + x0] * (1 - fx) + in[y1 * w + x1] * fx) * fy);
            }
        });
        return out;
    }

    /** The published files of one camera and polarizer within reach of t and on its pointing, by date. */
    private static NavigableMap<Long, String> around(char craft, String camera, String kind, long t) throws IOException {
        long from = t - REACH, to = t + REACH;
        boolean cor1 = camera.equals("c1");
        for (String[] list : craft == 'A' ? new String[][]{A_BOTH, cor1 ? A_COR1 : A_COR2} : new String[][]{B_BOTH, cor1 ? B_COR1 : B_COR2})
            for (String s : list) {
                long moved = TimeUtils.parse(s);
                if (moved <= t)
                    from = Math.max(from, moved);
                else
                    to = Math.min(to, moved - 1);
            }
        NavigableMap<Long, String> out = new TreeMap<>();
        String last = "";
        for (long d = from; ; d = Math.min(d + DAY, to)) {
            String month = TimeUtils.format(d).substring(0, 7).replace("-", "");
            if (!month.equals(last))
                out.putAll(folder(Character.toLowerCase(craft) + "/monthly_min/" + month + "/").getOrDefault(camera + '_' + kind, new TreeMap<>())
                        .subMap(from, true, to, true));
            last = month;
            if (d >= to)
                return out;
        }
    }

    private static Map<String, NavigableMap<Long, String>> folder(String path) throws IOException {
        synchronized (folders) { // held across the fetch, so a movie's decoders make one request
            Map<String, NavigableMap<Long, String>> cached = folders.get(path);
            if (cached != null)
                return cached;
            requireNetwork();
            String html;
            try (NetClient nc = NetClient.of(URI.create(BASE.get() + "backgrounds_" + path), true)) {
                html = nc.getSource().readUtf8();
                if (!nc.isSuccessful() && !html.contains("404")) // a month with no folder is an answer; an unwell server is not
                    throw new IOException("STEREO background listing not available: " + path);
            }
            Map<String, NavigableMap<Long, String>> found = new LinkedHashMap<>();
            Matcher m = ENTRY.matcher(html);
            while (m.find()) {
                String day = m.group(3); // the middle day of the month the file covers
                long milli = TimeUtils.parse("20" + day.substring(0, 2) + '-' + day.substring(2, 4) + '-' + day.substring(4) + "T12:00:00");
                found.computeIfAbsent(m.group(1) + '_' + m.group(2), k -> new TreeMap<>()).put(milli, path + m.group());
            }
            folders.put(path, found);
            return found;
        }
    }

    private static Loaded image(String path) throws IOException {
        synchronized (images) { // as in folder
            Loaded cached = images.get(path);
            if (cached != null)
                return cached;
            requireNetwork();
            try (NetClient nc = NetClient.of(URI.create(BASE.get() + "backgrounds_" + path)); Fits fits = new Fits(nc.getStream())) {
                BasicHDU<?> hdu = fits.getHDU(0);
                if (hdu == null)
                    throw new IOException(path + " holds no image");
                Header h = hdu.getHeader();
                int width = h.getIntValue("NAXIS1", 0), height = h.getIntValue("NAXIS2", 0);
                String unit = text(h, "BUNIT");
                double exposure = h.getDoubleValue("EXPTIME", 0);
                float[] data = !(exposure > 0) || !unit.isEmpty() && !unit.toUpperCase(Locale.US).startsWith("DN") ? null
                        : LascoBackground.flatten(hdu.getKernel(), width * height, h.getDoubleValue("BZERO", 0), h.getDoubleValue("BSCALE", 1), 0, exposure);
                if (data == null)
                    throw new LascoBackground.Refused(path.substring(path.lastIndexOf('/') + 1) + " is not in DN per second");
                Loaded loaded = new Loaded(data, width, height, h.getDoubleValue("IPSUM", 1), h.getDoubleValue("OFFSETCR", 0) > 0);
                images.put(path, loaded);
                Log.info("STEREO background " + path + " loaded");
                return loaded;
            }
        }
    }

    private static void requireNetwork() {
        synchronized (images) {
            if (System.currentTimeMillis() - failedAt < RETRY_AFTER)
                throw new LascoBackground.Unavailable("STEREO background fetch is waiting after a failure", null);
        }
    }

    /** DATE-AVG, which the backgrounds are matched by, else the start of the exposure. */
    private static long date(Header h) {
        String middle = text(h, "DATE-AVG");
        try {
            return middle.isEmpty() ? LocalBackground.date(h) : TimeUtils.parse(middle);
        } catch (RuntimeException e) {
            return LocalBackground.date(h);
        }
    }

    private static String text(Header h, String key) {
        String v = h.getStringValue(key);
        return v == null ? "" : v.trim();
    }

    /** For checks: forget everything fetched and any failure, and fetch from a server of their own (null: the real one). */
    static void resetForCheck(@Nullable String baseUrl) {
        synchronized (folders) {
            folders.clear();
        }
        synchronized (images) {
            images.clear();
            failedAt = 0;
        }
        BASE.set(baseUrl == null ? "https://secchi.nrl.navy.mil/postflight/" : baseUrl);
    }

    private StereoBackground() {}
}
