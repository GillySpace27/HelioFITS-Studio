package org.helioviewer.jhv.display;

import java.util.concurrent.atomic.AtomicBoolean;

import org.helioviewer.jhv.app.Settings;

/**
 * The pixel-density overlay: each image layer drawn as log2 of how many of its texels fall in one
 * output pixel, in place of its colours. Above 0 texels are skipped (the layer is decimated: the
 * shader takes one nearest sample per output pixel); below 0 they are repeated.
 *
 * <p>The number is |det J| of the map from output pixels to texels, J from the screen derivatives
 * of the WCS plane coordinate (imageCommon.frag, densityLog2). It is unreliable where a 2x2 pixel
 * quad straddles something the derivative cannot see across: a masked or missing neighbour, the
 * edge of the image, the limb where the mapping changes formula, a wrapped longitude seam. That
 * rim is drawn in {@link #RIM} and written as NaN, never as a number.
 *
 * <p>"Texels" are the texture the shader samples: the decoded image as uploaded, which for a JPEG
 * 2000 layer is the resolution level the decoder chose for this zoom, not the full source grid.
 */
public final class PixelDensity {

    private static final String KEY = "display.showPixelDensity";

    /** log2 texels per output pixel at each colour stop; imageCommon.frag's DENSITY_STOPS. */
    public static final double[] STOPS = {-6, -3, 0, 3, 6};
    /** sRGB at each stop, ColorBrewer RdBu; imageCommon.frag's DENSITY_COLOURS. */
    public static final int[] COLOURS = {0x053061, 0x4393c3, 0xf7f7f7, 0xd6604d, 0x67001f};
    /** The rim where the number is unreliable; imageCommon.frag's DENSITY_RIM. */
    public static final int RIM = 0x808080;

    private static final AtomicBoolean SHOWN = new AtomicBoolean("true".equals(Settings.getProperty(KEY)));

    private PixelDensity() {}

    public static boolean shown() {
        return SHOWN.get();
    }

    public static void setShown(boolean show) {
        SHOWN.set(show);
        Settings.setProperty(KEY, Boolean.toString(show));
    }

    /** A study row's switch: the view's value for one picture, not written to the settings. */
    static void setShownForView(boolean show) {
        SHOWN.set(show);
    }

    /** Back to the setting's own value, after a study row's switch. */
    static void resetToSetting() {
        SHOWN.set("true".equals(Settings.getProperty(KEY)));
    }

    /** The overlay's colour for log2 density {@code d}, as 0xRRGGBB: linear between stops in sRGB, flat past the ends. */
    public static int colour(double d) {
        if (d <= STOPS[0])
            return COLOURS[0];
        for (int i = 1; i < STOPS.length; i++)
            if (d <= STOPS[i])
                return mix(COLOURS[i - 1], COLOURS[i], (d - STOPS[i - 1]) / (STOPS[i] - STOPS[i - 1]));
        return COLOURS[COLOURS.length - 1];
    }

    private static int mix(int a, int b, double t) {
        int rgb = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            double ca = (a >> shift) & 0xff, cb = (b >> shift) & 0xff;
            rgb |= (int) Math.round(ca + (cb - ca) * t) << shift;
        }
        return rgb;
    }
}
