package org.helioviewer.jhv.layers;

import org.helioviewer.jhv.base.Colors;
import org.helioviewer.jhv.display.PixelDensity;
import org.helioviewer.jhv.display.Viewport;
import org.helioviewer.jhv.opengl.BufVertex;
import org.helioviewer.jhv.opengl.GL;
import org.helioviewer.jhv.opengl.GLSLShape;
import org.helioviewer.jhv.opengl.GLText;
import org.helioviewer.jhv.opengl.Transform;
import org.helioviewer.jhv.opengl.text.SdfTextRenderer;

/**
 * The legend of the pixel-density overlay ({@link PixelDensity}), along the bottom of the viewport
 * in the colour-table legend's place (an image layer drops its own legend while the overlay is on,
 * because its colours are not what is drawn). One bar for every layer: the scale is the same.
 *
 * <p>The bar is a quad per stop interval with the stops' colours at its corners, so the shape
 * shader's interpolation draws the same sRGB-linear ramp the image shader computes.
 */
final class PixelDensityLegend {

    // Fractions of viewport height, as Colorbar's.
    private static final double BAR_HEIGHT = 0.022;
    private static final double LABEL_HEIGHT = 0.017;
    private static final double MARGIN = 0.010;
    private static final double PANEL_PAD = 4;
    private static final byte[] PANEL_BG = Colors.bytes(18, 18, 20, 235);
    private static final String TITLE = "log2 texels per pixel: red skipped, blue repeated";
    private static final String SHORT_TITLE = "log2 texels per pixel";

    private final GLSLShape quads = new GLSLShape(true);
    private final BufVertex vex = new BufVertex(256);

    private boolean ready; // GL objects exist; made at the first draw, so a context that never shows the overlay makes none

    void dispose() {
        if (ready)
            quads.dispose();
        ready = false;
    }

    void render(Viewport vp) {
        if (!ready) {
            quads.init();
            ready = true;
        }
        double barH = vp.height * BAR_HEIGHT, labelH = vp.height * LABEL_HEIGHT, margin = vp.height * MARGIN;
        double yBar = margin + labelH, yTop = yBar + barH;
        if (yTop > vp.height)
            return;
        double rimW = barH * 2; // the rim swatch at the right end, apart from the scale
        double x0 = margin, x1 = vp.width - margin - rimW - margin;
        if (x1 - x0 < 8 * barH)
            return; // too narrow to read

        GL.glDisable(GL.DEPTH_TEST); // a screen overlay; see Colorbar.render
        vex.clear();
        quad(0, Math.max(0, margin - PANEL_PAD), vp.width, yTop + PANEL_PAD, PANEL_BG, PANEL_BG);
        double[] stops = PixelDensity.STOPS;
        double span = stops[stops.length - 1] - stops[0];
        for (int i = 1; i < stops.length; i++)
            quad(x(stops[i - 1], x0, x1, span), yBar, x(stops[i], x0, x1, span), yTop,
                    rgb(PixelDensity.COLOURS[i - 1]), rgb(PixelDensity.COLOURS[i]));
        quad(x1 + margin, yBar, x1 + margin + rimW, yTop, rgb(PixelDensity.RIM), rgb(PixelDensity.RIM));
        Transform.pushProjection();
        Transform.setOrtho2DProjection(0, vp.width, 0, vp.height);
        Transform.pushView();
        Transform.setIdentityView();
        quads.upload(vex);
        quads.renderShape(GL.TRIANGLES);
        Transform.popView();
        Transform.popProjection();
        GL.glEnable(GL.DEPTH_TEST);

        SdfTextRenderer renderer = GLText.renderer();
        float scale = (float) (labelH * 0.85) / renderer.getFontSize();
        double y = yBar - labelH;
        renderer.beginRendering(vp.width, vp.height);
        for (double s : stops) {
            String label = s > 0 ? "+" + (int) s : String.valueOf((int) s);
            double w = renderer.measureWidth(label) * scale;
            double cx = Math.clamp(x(s, x0, x1, span) - w / 2, x0, x1 - w);
            text(renderer, label, cx, y, scale);
        }
        // The title in the label row, in the gap between the first two stop labels when it fits there.
        double gap = labelH * 0.6;
        double from = x0 + renderer.measureWidth("-6") * scale + gap, to = x(stops[1], x0, x1, span) - renderer.measureWidth("-3") * scale / 2 - gap;
        for (String title : new String[]{TITLE, SHORT_TITLE}) {
            double titleW = renderer.measureWidth(title) * scale;
            if (titleW <= to - from) {
                text(renderer, title, from + (to - from - titleW) / 2, y, scale);
                break;
            }
        }
        double rimLabelW = renderer.measureWidth("rim") * scale;
        text(renderer, "rim", x1 + margin + (rimW - rimLabelW) / 2, y, scale);
        renderer.endRendering();
    }

    private static double x(double stop, double x0, double x1, double span) {
        return x0 + (stop - PixelDensity.STOPS[0]) / span * (x1 - x0);
    }

    private static byte[] rgb(int c) {
        return Colors.bytes((c >> 16) & 0xff, (c >> 8) & 0xff, c & 0xff);
    }

    private static void text(SdfTextRenderer renderer, String s, double x, double y, float scale) {
        renderer.setColor(GLText.SHADOW_COLOR);
        renderer.draw(s, (int) x + GLText.SHADOW_OFFSET_X, (int) y + GLText.SHADOW_OFFSET_Y, 0, scale);
        renderer.setColor(Colors.LightGrayFloat);
        renderer.draw(s, (int) x, (int) y, 0, scale);
    }

    /** Counter-clockwise, as Colorbar.quad: the shape pass culls back faces. Left edge in {@code a}, right in {@code b}. */
    private void quad(double ax, double ay, double bx, double by, byte[] a, byte[] b) {
        vex.putVertex((float) ax, (float) ay, 0, 1, a);
        vex.putVertex((float) bx, (float) ay, 0, 1, b);
        vex.putVertex((float) bx, (float) by, 0, 1, b);

        vex.putVertex((float) ax, (float) ay, 0, 1, a);
        vex.putVertex((float) bx, (float) by, 0, 1, b);
        vex.putVertex((float) ax, (float) by, 0, 1, a);
    }
}
