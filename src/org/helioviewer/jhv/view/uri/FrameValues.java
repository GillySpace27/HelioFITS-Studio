package org.helioviewer.jhv.view.uri;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.annotation.Nullable;

import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.movie.TimeHeight;

import nom.tam.fits.Header;

/**
 * One FITS frame's values as the layer decodes them, before any colour table, clip or stretch, with
 * the unit they are in and what was done to them. The decoder is {@link FITSImage#readData} itself
 * (as in {@link DecodeDump}), so the plane, the derived channel and the background are the layer's.
 *
 * <p>{@code perSecond} turns raw counts into a count rate: values / EXPTIME, only where the header
 * says the values are counts ({@link TimeHeight.ValueNotes#rawCounts}) and gives an exposure time. A
 * LASCO frame's OFFSET (the CCD bias, in DN) comes off first, as Send to Python does and as
 * Studio's background subtraction does. Anything already per second, or in physical units such as
 * mean solar brightness, is left as it is, and the steps say so.
 *
 * @param data row-major, row 0 the first row of the FITS array, NaN where there is no value
 * @param withBackground why the background the layer has taken off is still in these values, or null
 */
public record FrameValues(Header header, float[] data, int width, int height, String unit, List<String> steps,
                          @Nullable String withBackground) {

    /** Below this a PUNCH brightness, in its own unit (mean solar brightness), is the 0 it writes for no data. */
    private static final float PUNCH_ZERO = 1e-20f;

    public static FrameValues read(File file, ImageProcessingSettings.FITSParameters p, boolean perSecond) throws IOException {
        FITSData d = FITSImage.readData(file, p.plane(), p.subtractBackground(), p.background(), p.derived());
        Header h = d.header();
        float[] values = DecodeDump.physical(d);
        List<String> steps = new ArrayList<>();
        String unit = unit(h);
        boolean lasco = card(h, "INSTRUME").toUpperCase(Locale.ROOT).contains("LASCO");
        if (unit.isEmpty() && lasco)
            unit = "DN"; // the level 0.5 files name no unit (instruments/LASCO.md in the research vault: DN)
        if (!p.derived().isEmpty())
            steps.add("channel " + p.derived());
        else if (h.getIntValue("NAXIS", 2) > 2)
            steps.add("plane " + p.plane() + " of the file");

        double exposure = h.getDoubleValue("EXPTIME", 0);
        String withBackground = null;
        if (p.subtractBackground() && !d.background().subtracted() && (d.background().request() != null || d.provisional() || d.background().note() != null)) {
            withBackground = d.background().note() != null ? d.background().note() : d.provisional() ? "it could not be fetched" : "it does not fit this frame";
            steps.add("background not removed: " + withBackground);
        }
        if (d.background().subtracted()) {
            if (d.background().request() != null) {
                unit = "DN/s";
                steps.add("OFFSET subtracted, divided by EXPTIME " + exposure + " s, background subtracted, as shown");
            } else
                steps.add("background subtracted, as shown");
        } else if (lasco && h.containsKey("OFFSET")) {
            float offset = (float) h.getDoubleValue("OFFSET", 0);
            for (int i = 0; i < values.length; i++)
                values[i] -= offset;
            steps.add("OFFSET " + offset + " DN subtracted");
        }

        if (d.pixels() instanceof byte[])
            steps.add("8-bit picture: raw bytes, not physical values");
        else if (perSecond && TimeHeight.ValueNotes.rawCounts(unit)) {
            if (exposure > 0) {
                for (int i = 0; i < values.length; i++)
                    values[i] = (float) (values[i] / exposure);
                unit = unit.contains("/") ? unit + " s-1" : unit + "/s";
                steps.add("divided by EXPTIME " + exposure + " s");
            } else
                steps.add("still raw counts: the header has no exposure time");
        } else if (perSecond && unit.isEmpty())
            steps.add("not divided by the exposure time: the header names no unit");

        // PUNCH mosaics hold 0 where they have no data: inside the occulter and outside the field. In a
        // compressed file those zeros can come back as a rounding residue, about 1e-24 in the L3 sample in
        // extra/test/data, where the faintest real signal is around 1e-14.
        if (card(h, "OBSRVTRY").equals("PUNCH")) {
            int zeros = 0;
            for (int i = 0; i < values.length; i++)
                if (Math.abs(values[i]) < PUNCH_ZERO) {
                    values[i] = Float.NaN;
                    zeros++;
                }
            if (zeros > 0)
                steps.add(zeros + " pixels of 0 (PUNCH's no data) set to NaN");
        }
        return new FrameValues(h, values, d.width(), d.height(), unit, steps, withBackground);
    }

    private static String unit(Header h) {
        String unit = card(h, "BUNIT");
        return unit.isEmpty() ? card(h, "PIXLUNIT") : unit; // AIA level 1 files name theirs in PIXLUNIT
    }

    private static String card(Header h, String key) {
        String v = h.getStringValue(key);
        return v == null ? "" : v.trim();
    }
}
