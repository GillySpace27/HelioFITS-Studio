package org.helioviewer.jhv.layers.grid;

import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.MapScale;
import org.helioviewer.jhv.display.MapView;
import org.helioviewer.jhv.display.WarpGeometry;
import org.helioviewer.jhv.display.Viewport;
import org.helioviewer.jhv.layers.GridLayer;
import org.helioviewer.jhv.math.FastFormat;
import org.helioviewer.jhv.opengl.BufVertex;
import org.helioviewer.jhv.opengl.GLSLLine;
import org.helioviewer.jhv.opengl.GLText;
import org.helioviewer.jhv.opengl.text.SdfTextRenderer;

// Radius rings and angular spokes in Helioradial's circular output coordinates.
public final class HelioradialGrid {

    private static final int TEXT_SIZE = 12;
    private static final int SUBDIVISIONS = 180;
    private static final int MAX_RINGS = 16;
    private static final double MIN_RING_SPACING = 0.04;
    private static final double[] RING_FACTORS = {1, 2, 5};

    private final GLSLLine line = new GLSLLine(true);
    private final BufVertex vexBuf = new BufVertex();
    private final double[] rings = new double[MAX_RINGS];
    private final String[] ringLabels = new String[MAX_RINGS];

    // Cached VBO key so playback frames with unchanged grid geometry skip rebuilding 3000+ trig
    // vertices and re-uploading the line VBO every frame.
    private boolean cachedValid;
    private boolean cachedWorld;
    private double cachedRMin, cachedRMax, cachedLambda, cachedLimb, cachedSpokeStep;
    private int cachedColorRgba;

    public void init() {
        cachedValid = false;
        line.init();
    }

    public void dispose() {
        cachedValid = false;
        line.dispose();
    }

    private static int packRgba(byte[] c) {
        return ((c[0] & 0xFF) << 24) | ((c[1] & 0xFF) << 16) | ((c[2] & 0xFF) << 8) | (c[3] & 0xFF);
    }

    private boolean matchesCache(boolean world, MapScale scale, double spokeStep, byte[] color) {
        return cachedValid && cachedWorld == world
                && cachedRMin == scale.toMapY(0) && cachedRMax == scale.toMapY(1)
                && cachedLambda == scale.warpLambda() && cachedLimb == scale.warpLimb()
                && cachedSpokeStep == spokeStep && cachedColorRgba == packRgba(color);
    }

    private void recordCache(boolean world, MapScale scale, double spokeStep, byte[] color) {
        cachedValid = true;
        cachedWorld = world;
        cachedRMin = scale.toMapY(0);
        cachedRMax = scale.toMapY(1);
        cachedLambda = scale.warpLambda();
        cachedLimb = scale.warpLimb();
        cachedSpokeStep = spokeStep;
        cachedColorRgba = packRgba(color);
    }

    /**
     * The flat helioradial grid, drawn in normalized screen coordinates.
     *
     * <p>Warped once, not twice. {@code toUnitY} IS the radial mapping: a ring's position already
     * has lambda in it. But GLRenderer enables the vertex-stage warp for every helioradial mode,
     * 2D included, so these vertices went through the Box-Cox transform a second time on the GPU
     * while the imagery beneath them went through it once. At lambda = 0 the two agree and
     * nothing looks wrong; move the slider and the rings slide off the features they label.
     *
     * <p>The colour-table legend hit the same fault for the same reason (see GLRenderer, where
     * the HUD disables the warp before drawing in pixel coordinates). This is that fix, here.
     */
    public void render(MapView mv, Viewport vp, boolean showLabels, double spokeStep, byte[] color, double lineScale, float[] labelColor, double labelSize, double labelAngle) {
        MapScale scale = mv.scale(vp);
        int ringCount = chooseRings(scale);
        if (!matchesCache(false, scale, spokeStep, color)) {
            updateLine(scale, ringCount, spokeStep, color);
            recordCache(false, scale, spokeStep, color);
        }
        line.renderLine(vp, GridMath.LINEWIDTH * lineScale);
        if (showLabels)
            drawLabels(mv, vp, scale, ringCount, labelColor, labelSize, labelAngle);
    }

    /**
     * The same rings and spokes, emitted as world-space geometry for the 3D warped scene.
     *
     * <p>Helioradial used to be a flat disk drawn by {@code renderScale}, where this grid laid its
     * rings out in normalized screen coordinates. Now that the projection is real geometry the
     * rings have to be world-space circles at their true heliocentric radii, and the vertex-stage
     * warp compresses them exactly as it compresses the imagery. That is what keeps a ring
     * labelled 10 R_sun sitting on the part of the image that is 10 R_sun out, at any lambda and
     * under rotation.
     *
     * <p>The ring radii themselves are chosen by the same 1-2-5 decade ladder as before, so the
     * warped view keeps the readable radial reference it has always had.
     */
    public void renderWorld(MapView mv, Viewport vp, boolean showLabels, double spokeStep, byte[] color,
                            double lineScale, float[] labelColor, double labelSize, double labelAngle) {
        MapScale scale = mv.scale(vp);
        int ringCount = chooseRings(scale);
        if (!matchesCache(true, scale, spokeStep, color)) {
            updateWorldLine(ringCount, spokeStep, color, scale);
            recordCache(true, scale, spokeStep, color);
        }
        line.renderLine(vp, GridMath.LINEWIDTH * lineScale);
        if (showLabels)
            drawWorldLabels(mv, vp, scale, rings, ringCount, labelColor, labelSize, labelAngle);
    }

    private void updateWorldLine(int ringCount, double spokeStep, byte[] color, MapScale scale) {
        int spokes = (int) Math.round(360 / spokeStep);

        // Physical radii: the shader warps these, so emitting them unwarped is what keeps the
        // grid and the imagery in step.
        for (int i = 0; i < ringCount; i++) {
            float r = (float) rings[i];
            for (int j = 0; j <= SUBDIVISIONS; j++) {
                double a = 2 * Math.PI * j / SUBDIVISIONS;
                float x = (float) (r * Math.cos(a));
                float y = (float) (r * Math.sin(a));
                if (j == 0)
                    vexBuf.startLine(x, y, 0, 1, color);
                else
                    vexBuf.putVertex(x, y, 0, 1, color);
                if (j == SUBDIVISIONS)
                    vexBuf.endLine();
            }
        }

        // Spokes start at the limb rather than the centre: inside it they would converge into an
        // unreadable knot on the disk, which is the part of the scene with real detail in it.
        float inner = 1;
        float outer = (float) scale.toMapY(1);
        for (int s = 0; s < spokes; s++) {
            double a = Math.toRadians(s * spokeStep);
            double sin = Math.sin(a), cos = Math.cos(a);
            vexBuf.startLine((float) (-inner * sin), (float) (inner * cos), 0, 1, color);
            vexBuf.putVertex((float) (-outer * sin), (float) (outer * cos), 0, 1, color);
            vexBuf.endLine();
        }
        line.uploadAndClear(vexBuf);
    }

    private static void drawWorldLabels(MapView mv, Viewport vp, MapScale scale, double[] rings, int ringCount, float[] color,
                                        double labelSize, double labelAngle) {
        // From the scale, not from the renderer: labels must be placed by the same mapping
        // that draws the rings they belong to.
        double outerRadius = scale.warpOuterRadius();
        SdfTextRenderer renderer = GLText.renderer();
        double width = mv.cameraWidth(vp);
        double worldTextHeight = TEXT_SIZE * labelSize / GridLayer.GRID_LABEL_SIZE_REF * Display.pixelScale[1] * Display.captureScale * width / vp.height;
        float textScaleFactor = (float) (worldTextHeight / renderer.getFontSize());
        float labelOffset = (float) (0.1 * worldTextHeight);
        double angle = Math.toRadians(labelAngle);
        double sin = Math.sin(angle), cos = Math.cos(angle);

        renderer.setColor(color);
        renderer.begin3DRendering();
        for (int i = 0; i < ringCount; i++) {
            double r = rings[i];
            // Text goes through the SDF shader, which has no warp stage, so the warped position
            // has to be computed here rather than left to the GPU like the ring geometry.
            double placed = WarpGeometry.warpRadius(scale, r, outerRadius);
            renderer.draw(FastFormat.rounded2(r), (float) (sin * placed + labelOffset), (float) (cos * placed + labelOffset), 0, textScaleFactor);
        }
        renderer.end3DRendering();
    }

    private int chooseRings(MapScale scale) {
        double rMin = scale.toMapY(0);
        double rMax = scale.toMapY(1);
        int count = 0;
        double lastT = -1;
        double decade = Math.pow(10, Math.floor(Math.log10(Math.max(rMin, 1e-3 * rMax))));
        while (decade <= rMax && count < MAX_RINGS) {
            for (double factor : RING_FACTORS) {
                double r = factor * decade;
                if (r < rMin || r > rMax || count == MAX_RINGS)
                    continue;
                double t = scale.toUnitY(r);
                if (t - lastT < MIN_RING_SPACING)
                    continue;
                if (ringLabels[count] == null || rings[count] != r) {
                    rings[count] = r;
                    ringLabels[count] = FastFormat.rounded2(r);
                }
                count++;
                lastT = t;
            }
            decade *= 10;
        }
        return count;
    }

    private static float ringRho(MapScale scale, double r) {
        return (float) (.5 * scale.toUnitY(r));
    }

    private void updateLine(MapScale scale, int ringCount, double spokeStep, byte[] color) {
        int spokes = (int) Math.round(360 / spokeStep);

        for (int i = 0; i < ringCount; i++) {
            double r = rings[i];
            float rho = ringRho(scale, r);
            for (int j = 0; j <= SUBDIVISIONS; j++) {
                double a = 2 * Math.PI * j / SUBDIVISIONS;
                float x = (float) (rho * Math.cos(a));
                float y = (float) (rho * Math.sin(a));
                if (j == 0)
                    vexBuf.startLine(x, y, 0, 1, color);
                else
                    vexBuf.putVertex(x, y, 0, 1, color);
                if (j == SUBDIVISIONS)
                    vexBuf.endLine();
            }
        }

        for (int s = 0; s < spokes; s++) {
            double a = Math.toRadians(s * spokeStep);
            float x = (float) (.5 * -Math.sin(a));
            float y = (float) (.5 * Math.cos(a));
            vexBuf.startLine(0, 0, 0, 1, color);
            vexBuf.putVertex(x, y, 0, 1, color);
            vexBuf.endLine();
        }
        line.uploadAndClear(vexBuf);
    }

    private void drawLabels(MapView mv, Viewport vp, MapScale scale, int ringCount, float[] color, double labelSize, double labelAngle) {
        SdfTextRenderer renderer = GLText.renderer();
        double width = mv.cameraWidth(vp);
        double worldTextHeight = TEXT_SIZE * labelSize / GridLayer.GRID_LABEL_SIZE_REF * Display.pixelScale[1] * Display.captureScale * Math.min(width, 1) / vp.height;
        float textScaleFactor = (float) (worldTextHeight / renderer.getFontSize());
        float labelOffset = (float) (0.1 * worldTextHeight);
        double angle = Math.toRadians(labelAngle);
        double sin = Math.sin(angle);
        double cos = Math.cos(angle);

        renderer.setColor(color);
        renderer.begin3DRendering();
        for (int i = 0; i < ringCount; i++) {
            double r = rings[i];
            double rho = ringRho(scale, r);
            renderer.draw(ringLabels[i], (float) (sin * rho + labelOffset), (float) (cos * rho + labelOffset), 0, textScaleFactor);
        }
        renderer.end3DRendering();
    }

}
