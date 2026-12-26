package org.helioviewer.jhv.display;

public interface MapScale {

    double toMapX(double unitX);

    double toMapY(double unitY);

    double toUnitX(double mapX);

    double toUnitY(double mapY);

    default double warpLambda() {
        return 1;
    }

    // Fraction of the radial extent occupied by the linear disk; only the Box-Cox scale
    // (and the warp shaders, via ScreenBlock) use a non-trivial value.
    default double warpLimb() {
        return 0;
    }

    /**
     * {@link #warpLimb} as the warp shaders take it. 0 has them work out 1 / outerRadius
     * themselves, in single precision, which is what JHelioviewer's shader does: the double
     * rounded to a float can differ from that in its last bit.
     */
    default float shaderLimb() {
        return (float) warpLimb();
    }

    /**
     * The radial extent this scale normalizes over, in solar radii.
     *
     * <p>Everything that warps must agree on this number: the imagery mesh takes it from the
     * scale, and so must the overlays, or the grid and the point clouds sit at a different
     * radius from the picture they annotate. It used to be passed to GLSLWarp separately, which
     * is exactly how the two came apart when the crop control stopped feeding the warp.
     * Reading it off the scale makes them impossible to desync.
     */
    default double warpOuterRadius() {
        return 1;
    }

    MapScale ortho = new LinearMapScale(0, 0, 0, 0);
    MapScale lati = new LinearMapScale(-180, 180, -90, 90);

    static MapScale hpc(double halfWidth, double halfHeight) {
        return new LinearMapScale(-halfWidth, halfWidth, -halfHeight, halfHeight);
    }

    /**
     * The observer-sky page, in the WCS native radial coordinate in degrees.
     *
     * <p>Linear like the HPC scale, and for the same reason: the projection's own radial law has
     * already been applied by the time a coordinate reaches here, so what is left is a plain
     * window onto the projection plane. For the azimuthal equidistant default that plane is
     * calibrated in degrees of arc, so halfHeight IS the field radius the user asked for.
     */
    static MapScale sky(double halfWidth, double halfHeight) {
        return new LinearMapScale(-halfWidth, halfWidth, -halfHeight, halfHeight);
    }

    // The current exponent, for callers that have no reason to hold one of their own.
    static MapScale boxCoxRadial(double radialSize) {
        return boxCoxRadial(radialSize, Display.getWarpLambda());
    }

    static MapScale boxCoxRadial(double radialSize, double lambda) {
        return new BoxCoxRadialScale(Math.max(radialSize, 1), lambda);
    }

    /**
     * The warp over the whole loaded field {@code full}, cut to a circle at {@code crop} and
     * scaled so that circle is the rim. 0 or less for {@code crop} is no cut.
     *
     * <p>Handing the crop to {@link #boxCoxRadial} as if it were the field, which is what the
     * Crop used to do, renormalizes the warp: the limb anchor is recomputed from the crop, so
     * tightening it moves structure around inside a rim that stays put, and the result reads as
     * a second zoom rather than a cut. At lambda = 1 the two agree exactly (the anchor is 1/R
     * either way), which is why the Crop only looked right with the warp off.
     *
     * <p>Cutting the full-field mapping needs no new shader parameter. The cut is the full
     * mapping divided by its value at the crop, u(r) / u(crop), and for r past the limb that is
     * itself a Box-Cox scale with outer radius {@code crop}, the same lambda, and the limb at
     * limb / u(crop). So everything downstream (shaders, grid, labels, the CME tracker) reads it
     * as an ordinary scale and gets the cut for free.
     */
    static MapScale boxCoxRadialCrop(double full, double crop, double lambda) {
        BoxCoxRadialScale field = new BoxCoxRadialScale(Math.max(full, 1), lambda);
        if (crop <= 0)
            return field;
        return new BoxCoxRadialScale(Math.max(crop, 1), lambda, field.warpLimb() / field.toUnitY(crop));
    }

    final class LinearMapScale implements MapScale {

        private final double xStart;
        private final double yStart;

        private final double xRange;
        private final double yRange;
        private final double invXRange;
        private final double invYRange;

        LinearMapScale(double _xStart, double _xStop, double _yStart, double _yStop) {
            xStart = _xStart;
            double effectiveXStop = _xStart == _xStop ? Math.nextUp(_xStart) : _xStop;

            yStart = _yStart;
            double effectiveYStop = _yStart == _yStop ? Math.nextUp(_yStart) : _yStop;

            xRange = effectiveXStop - xStart;
            yRange = effectiveYStop - yStart;
            invXRange = 1.0 / xRange;
            invYRange = 1.0 / yRange;
        }

        @Override
        public double toMapX(double unitX) {
            return xStart + unitX * xRange;
        }

        @Override
        public double toMapY(double unitY) {
            return yStart + unitY * yRange;
        }

        @Override
        public double toUnitX(double mapX) {
            return (mapX - xStart) * invXRange;
        }

        @Override
        public double toUnitY(double mapY) {
            return (mapY - yStart) * invYRange;
        }

    }

    // Box-Cox radial scale outside radius 1, anchored so the limb has the
    // same normalized position as the linear scale for every lambda.
    final class BoxCoxRadialScale implements MapScale {

        private final double radialSize;
        private final double limb;
        // Captured at construction, not read per call: one scale is one mapping, and a scale
        // that consulted the live exponent could answer two different things within a frame.
        private final double lambda;
        private final boolean trueLimb; // the limb is 1 / radialSize by choice (Display.isJhvScale)

        BoxCoxRadialScale(double _radialSize, double _lambda) {
            this(_radialSize, _lambda, autoLimb(_radialSize, _lambda), Display.isJhvScale());
        }

        // An explicit limb: a cropped view keeps the limb of the field it was cut from.
        BoxCoxRadialScale(double _radialSize, double _lambda, double _limb) {
            this(_radialSize, _lambda, _limb, false);
        }

        private BoxCoxRadialScale(double _radialSize, double _lambda, double _limb, boolean _trueLimb) {
            radialSize = _radialSize;
            lambda = _lambda;
            limb = _limb;
            trueLimb = _trueLimb;
        }

        private static double autoLimb(double _radialSize, double _lambda) {
            if (Display.isJhvScale())
                return 1 / _radialSize; // JHelioviewer's anchor, whatever the exponent
            // The limb's screen position. This restores the original origin-anchored warp: the
            // full radial axis is normalized by warp(R), so the limb sits at
            // warp(1)/warp(R) = 1/(1 + boxcox(R, lambda)) and the disk's share GROWS as lambda
            // compresses the corona (~18% at lambda=0 with a 100 Rsun FOV, ~50% at -1, 1/R at
            // +1 = linear). The corona formula is unchanged; only this anchor differs from
            // upstream's fixed 1/R, which rendered the disk invisible under a wide FOV.
            double bc = _radialSize <= 1 ? 0
                    : (_lambda == 0 ? Math.log(_radialSize) : (Math.pow(_radialSize, _lambda) - 1) / _lambda);
            // Scaled rather than replaced, so lambda stops silently deciding the photosphere's
            // share while the anchor it is scaling still follows the warp. A scale of 1 returns
            // the nominal value untouched, which is what makes the control reversible.
            //
            // Still floored at 1/R: below the true limb the disk would be drawn smaller than the
            // Sun actually subtends at this field, which is a misstatement rather than a taste.
            double auto = Math.max(1 / _radialSize, 1 / (1 + bc));
            // The floor is where the limb actually is at this field; the ceiling leaves some
            // corona to look at. They can cross: with a field barely wider than the Sun (1.1 is
            // fullWarpFieldRadius's own floor, so this is the no-layers-loaded case) the true limb
            // is 0.909, above the 0.9 ceiling, and Math.clamp throws on min > max rather than
            // picking one. The true size wins there, because it is a fact and the ceiling is a
            // preference.
            double trueLimb = 1 / _radialSize;
            return Math.clamp(auto * Display.getDiskScale(), trueLimb, Math.max(0.9, trueLimb));
        }

        @Override
        public double warpLimb() {
            return limb;
        }

        @Override
        public float shaderLimb() {
            return trueLimb ? 0 : (float) limb;
        }

        @Override
        public double warpOuterRadius() {
            return radialSize;
        }

        @Override
        public double toMapX(double unitX) {
            return 360 * unitX;
        }

        @Override
        public double toUnitX(double mapX) {
            return mapX / 360;
        }

        @Override
        public double warpLambda() {
            return lambda;
        }

        @Override
        public double toMapY(double unitY) {
            if (radialSize <= 1 || unitY <= limb)
                return unitY / limb;

            double u = (unitY - limb) / (1 - limb);
            return lambda == 0
                    ? Math.pow(radialSize, u)
                    : Math.pow(1 + u * (Math.pow(radialSize, lambda) - 1), 1 / lambda);
        }

        @Override
        public double toUnitY(double mapY) {
            if (radialSize <= 1 || mapY <= 1)
                return mapY * limb;

            double u = lambda == 0
                    ? Math.log(mapY) / Math.log(radialSize)
                    : (Math.pow(mapY, lambda) - 1) / (Math.pow(radialSize, lambda) - 1);
            return limb + u * (1 - limb);
        }

    }

}
