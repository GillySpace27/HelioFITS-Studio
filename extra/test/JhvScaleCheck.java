package org.helioviewer.jhv.display;

/**
 * JHelioviewer scale (Display.isJhvScale): the limb at 1 / R for every field and exponent, whatever
 * the disk scale; the shader told to work the limb out itself (0); a crop still a cut of that
 * mapping; and, switched off, the shipped look to the last bit.
 *
 * <p>The expected values are JHelioviewer 5.15's BoxCoxRadialScale written out below, compared bit
 * for bit rather than within a tolerance: a tolerance would pass a limb that is merely close.
 */
public final class JhvScaleCheck {

    private static int failures;

    private static void expect(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    // JHelioviewer 5.15 (15f516f), display/MapScale.java, BoxCoxRadialScale.
    private static double jhvToMapY(double R, double lambda, double unitY) {
        double limb = 1 / R;
        if (R <= 1 || unitY <= limb)
            return unitY / limb;
        double u = (unitY - limb) / (1 - limb);
        return lambda == 0 ? Math.pow(R, u) : Math.pow(1 + u * (Math.pow(R, lambda) - 1), 1 / lambda);
    }

    private static double jhvToUnitY(double R, double lambda, double mapY) {
        double limb = 1 / R;
        if (R <= 1 || mapY <= 1)
            return mapY * limb;
        double u = lambda == 0 ? Math.log(mapY) / Math.log(R) : (Math.pow(mapY, lambda) - 1) / (Math.pow(R, lambda) - 1);
        return limb + u * (1 - limb);
    }

    public static void main(String[] args) {
        double[] fields = {1, 1.00001, 1.1, 1.28, 2, 6, 32, 45, 227, 474};
        double[] shipped = limbs(fields);
        float[] shippedShader = shaderLimbs(fields);

        Display.applyJhvScale(true);
        int wrong = 0, compared = 0, shader = 0;
        for (double scale : new double[] {Display.DISK_SCALE_MIN, Display.DEFAULT_DISK_SCALE, Display.DISK_SCALE_MAX}) {
            Display.applyDiskScale(scale);
            for (double R : fields)
                for (double lambda = -1; lambda <= 1; lambda += .125) {
                    MapScale s = MapScale.boxCoxRadial(R, lambda);
                    if (s.shaderLimb() != 0)
                        shader++;
                    for (int i = 0; i <= 64; i++) {
                        double unit = i / 64., r = i * R / 64;
                        compared += 2;
                        if (s.toMapY(unit) != jhvToMapY(R, lambda, unit))
                            wrong++;
                        if (s.toUnitY(r) != jhvToUnitY(R, lambda, r))
                            wrong++;
                    }
                }
        }
        expect(wrong == 0, "on: the mapping is JHelioviewer's bit for bit (" + wrong + " of " + compared + " differ)");
        expect(shader == 0, "on: the shader is told to derive the limb itself");
        MapScale field = MapScale.boxCoxRadial(227, 0), cut = MapScale.boxCoxRadialCrop(227, 60, 0);
        expect(Math.abs(cut.toUnitY(10) - field.toUnitY(10) / field.toUnitY(60)) < 1e-12 && cut.shaderLimb() == (float) cut.warpLimb(),
                "on: a crop still cuts the same mapping, with its own limb");
        Display.fieldRadius = () -> .5; // as with nothing loaded: JHelioviewer stops at the limb, not at 1.1
        expect(Display.fullWarpFieldRadius() == 1, "on: the field never falls below the limb");

        Display.fieldRadius = () -> 468; // PUNCH: 0.2% of the radius
        boolean wide = Display.isJhvDiskTiny();
        Display.fieldRadius = () -> 1.83; // AIA: more than half
        expect(wide && !Display.isJhvDiskTiny(), "on: the palette warns of a tiny disk for PUNCH and not for AIA");
        Display.fieldRadius = () -> 468;

        Display.applyJhvScale(false);
        Display.applyDiskScale(Display.DEFAULT_DISK_SCALE);
        expect(!Display.isJhvDiskTiny(), "off: no warning, whatever the field");
        Display.fieldRadius = () -> .5;
        expect(java.util.Arrays.equals(shipped, limbs(fields)) && java.util.Arrays.equals(shippedShader, shaderLimbs(fields)),
                "off: the shipped limb is back to the last bit");
        expect(shipped[8 * 17 + 8] != 1 / 227., "off: the shipped limb is not already the true one (else this proves nothing)");
        expect(Display.fullWarpFieldRadius() == 1.1, "off: the field's floor is still 1.1");

        if (failures > 0)
            throw new AssertionError(failures + " JHelioviewer-scale failure(s)");
        System.out.println("JhvScaleCheck: PASS");
    }

    private static double[] limbs(double[] fields) {
        return java.util.Arrays.stream(fields).flatMap(R -> java.util.stream.IntStream.range(0, 17)
                .mapToDouble(i -> MapScale.boxCoxRadial(R, -1 + .125 * i).warpLimb())).toArray();
    }

    private static float[] shaderLimbs(double[] fields) {
        float[] out = new float[fields.length * 17];
        for (int f = 0; f < fields.length; f++)
            for (int i = 0; i < 17; i++)
                out[f * 17 + i] = MapScale.boxCoxRadial(fields[f], -1 + .125 * i).shaderLimb();
        return out;
    }

    private JhvScaleCheck() {}
}
