package org.helioviewer.jhv.display;

import org.helioviewer.jhv.image.BlockMean;
import org.helioviewer.jhv.layers.ImageLayers;

/**
 * Verifies that flat 2D projections convert their normalized camera width (1.0 or 1.1) into
 * physical solar radii when computing the decoder pixel factor, so 2D Helioradial matches 3D
 * Helioradial in resolution level, FITS block factor, and RAM/VRAM cache key.
 *
 * <p>Run: java -cp bin:extra/test-classes:lib/* org.helioviewer.jhv.display.Flat2DPixFactorParityCheck
 */
public final class Flat2DPixFactorParityCheck {

    private static int failures;

    public static void main(String[] args) {
        Viewport vp = new Viewport(0, 0, 0, 1920, 1200, 1200);
        Display.fieldRadius = () -> 172.5;
        Camera cam = Display.getCamera();

        // 1. 2D Helioradial vs 3D Helioradial exact pixFactor parity across lambdas, zooms, and crops.
        double[] lambdas = {-0.5, 0.0, 0.5, 0.755, 1.0};
        double[] crops = {0.0, 30.0, 80.0};
        double[] zooms = {1.0, 0.5, 0.25, 2.0};
        for (double lambda : lambdas) {
            Display.setWarpLambda(lambda);
            for (double crop : crops) {
                Display.setWarpOuterRadius(crop);
                for (double zoom : zooms) {
                    vp.zoom = zoom;
                    double pf3D = pixFactor(cam, vp, MapMode.Helioradial, true);
                    double pf2D = pixFactor(cam, vp, MapMode.Helioradial, false);
                    near(pf2D, pf3D, 1e-12,
                            String.format("2D/3D Helioradial parity (lambda=%.3f, crop=%.1f, zoom=%.2f)", lambda, crop, zoom));
                }
            }
        }

        // 2. Concrete PUNCH CAM 4096x4096 (345 Rsun) on 1920x1200 viewport: both 2D and 3D pick blockFactor=2.
        Display.setWarpLambda(0.755);
        Display.setWarpOuterRadius(0.0);
        vp.zoom = 1.0;
        double pf2D = pixFactor(cam, vp, MapMode.Helioradial, false);
        double pf3D = pixFactor(cam, vp, MapMode.Helioradial, true);
        int bf2D = BlockMean.autoFactor(4096.0 / (345.0 * pf2D));
        int bf3D = BlockMean.autoFactor(4096.0 / (345.0 * pf3D));
        expect(bf2D == 2 && bf3D == 2, "PUNCH 4K at default zoom picks blockFactor=2 in both 2D and 3D (got 2D=" + bf2D + ", 3D=" + bf3D + ")");

        // Zooming in 4x increases pixFactor 4x and cleanly upgrades 2D to full-res blockFactor=1.
        vp.zoom = 0.25;
        double pf2DZoomed = pixFactor(cam, vp, MapMode.Helioradial, false);
        near(pf2DZoomed, 4 * pf2D, 1e-12, "2D Helioradial zoom scales pixFactor linearly");
        expect(BlockMean.autoFactor(4096.0 / (345.0 * pf2DZoomed)) == 1, "2D Helioradial 4x zoom upgrades to blockFactor=1");

        // 3. Other flat 2D projections also convert out of normalized unit coordinates.
        vp.zoom = 1.0;
        Display.mode = MapMode.HelioradialUnrolled;
        near(ImageLayers.physicalUnitsPerCameraUnit(vp), Display.warpedCropRadius(), 1e-12, "HelioradialUnrolled physical scale");
        Display.mode = MapMode.ObserverSky;
        Display.setSkyFieldDegrees(45);
        expect(ImageLayers.physicalUnitsPerCameraUnit(vp) > 100, "ObserverSky physical scale in solar radii");
        Display.mode = MapMode.Latitudinal;
        near(ImageLayers.physicalUnitsPerCameraUnit(vp), Math.PI, 1e-12, "Latitudinal physical scale");
        Display.mode = MapMode.Orthographic;
        near(ImageLayers.physicalUnitsPerCameraUnit(vp), 1.0, 1e-12, "Orthographic physical scale is 1");

        // Restore defaults.
        Display.setHelioradial3D(false);
        Display.setWarpOuterRadius(0);
        Display.setWarpLambda(0);

        System.out.println(failures == 0 ? "Flat2DPixFactorParityCheck: PASS" : "Flat2DPixFactorParityCheck: " + failures + " FAILURE(S)");
        if (failures != 0)
            System.exit(1);
    }

    private static double pixFactor(Camera cam, Viewport vp, MapMode mode, boolean helioradial3D) {
        // Set helioradial3D while in Orthographic so setHelioradial3D does not reach GLRenderer headlessly.
        Display.mode = MapMode.Orthographic;
        Display.setHelioradial3D(helioradial3D);
        Display.mode = mode;
        return ViewportMath.getImagePixelFactor(cam, vp) / ImageLayers.physicalUnitsPerCameraUnit(vp);
    }

    private static void expect(boolean ok, String what) {
        if (!ok) {
            System.out.println("FAIL: " + what);
            failures++;
        }
    }

    private static void near(double got, double want, double tol, String what) {
        if (Double.isNaN(got) || Math.abs(got - want) > tol * Math.max(1, Math.abs(want))) {
            System.out.printf("FAIL: %s -- got %.12f, want %.12f%n", what, got, want);
            failures++;
        }
    }

    private Flat2DPixFactorParityCheck() {}
}
