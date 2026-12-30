package org.helioviewer.jhv.metadata;

import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.wcs.WcsHeader;
import org.helioviewer.jhv.wcs.WcsProjection;

/**
 * Where each pixel of a FITS image points on the sky, from its header alone: helioprojective
 * longitude and latitude, then elongation from Sun centre, position angle and plane-of-sky height.
 *
 * <p>Read through the same {@link WcsInterpreter} and {@link WcsProjection} the viewer draws with
 * (validated against astropy by {@code ant check-wcs}), in arcseconds rather than the viewer's
 * solar-radius plane, so nothing here depends on the observer distance the scene uses or on any
 * display warp. Only the header is read: no scene, and no SPICE except for a SOHO header that gives no
 * solar radius (LASCO level 0.5).
 *
 * <p>Conventions, stated because a time-height map is only as good as them:
 * <ul>
 * <li>Pixel (col, row) is the array index from 0; row 0 is the first row of the FITS array, so the
 *     FITS pixel is (col + 1, row + 1).</li>
 * <li>Elongation is the angle from Sun centre, acos(cos Tx cos Ty).</li>
 * <li>Position angle is measured from solar north (helioprojective +Ty) counter-clockwise through
 *     east (-Tx), in degrees from 0 to 360.</li>
 * <li>Height is the plane-of-sky distance from Sun centre, in solar radii: the distance in the plane
 *     through Sun centre perpendicular to the observer-Sun line, D tan(elongation), divided by the
 *     solar radius R = D sin(apparent solar radius). It is a projected height, not a 3-D one.</li>
 * </ul>
 */
public final class SkyGeometry {

    /** IAU 2015 Resolution B3 nominal solar radius, in km: used when the header carries no RSUN_REF. */
    public static final double NOMINAL_RSUN_KM = 695700;
    /** Elongations at or past this have no finite plane-of-sky height. */
    private static final double MAX_ELONGATION_RAD = Math.toRadians(89.9);
    private static final double ARCSEC_PER_RAD = 180. * 3600. / Math.PI;

    private final WcsHeader wcs;
    private final double unitPerPixelX, unitPerPixelY, crpix1, crpix2;
    private final double sinRsun;
    /** Apparent solar radius in arcseconds, and which card it came from. */
    public final double rsunArcsec;
    public final String rsunSource;
    /** Physical solar radius in km (RSUN_REF, else the IAU nominal value) for converting heights to km. */
    public final double rsunKm;
    public final int width, height;

    private SkyGeometry(WcsHeader _wcs, double _upx, double _upy, double _crpix1, double _crpix2,
                        double _rsunArcsec, String _rsunSource, double _rsunKm, int _width, int _height) {
        wcs = _wcs;
        unitPerPixelX = _upx;
        unitPerPixelY = _upy;
        crpix1 = _crpix1;
        crpix2 = _crpix2;
        rsunArcsec = _rsunArcsec;
        rsunSource = _rsunSource;
        rsunKm = _rsunKm;
        sinRsun = Math.sin(_rsunArcsec / ARCSEC_PER_RAD);
        width = _width;
        height = _height;
    }

    /**
     * The geometry of an image header. Throws IllegalArgumentException, with the reason, for a
     * header this cannot place on the sky: a surface map, no image size, or no solar radius.
     */
    public static SkyGeometry of(MetaDataContainer m) {
        int w = m.getLong("NAXIS1").orElse(0L).intValue();
        int h = m.getLong("NAXIS2").orElse(0L).intValue();
        if (w <= 0 || h <= 0)
            throw new IllegalArgumentException("the header has no NAXIS1 or NAXIS2");
        WcsInterpreter.Result r = WcsInterpreter.read(m);
        if (r.projection().isSurfaceMap())
            throw new IllegalArgumentException("a surface map (" + r.projection() + "), not an image of the sky");

        double rsun;
        String source;
        double rsunKm = m.getDouble("RSUN_REF").map(v -> v / 1000).orElse(NOMINAL_RSUN_KM);
        if (m.getDouble("RSUN_ARC").isPresent()) {
            rsun = m.getRequiredDouble("RSUN_ARC");
            source = "RSUN_ARC";
        } else if (m.getDouble("RSUN_OBS").isPresent()) {
            rsun = m.getRequiredDouble("RSUN_OBS");
            source = "RSUN_OBS";
        } else if (m.getDouble("RSUN").isPresent()) {
            rsun = m.getRequiredDouble("RSUN");
            source = "RSUN";
        } else if (m.getDouble("DSUN_OBS").isPresent()) {
            rsun = Math.asin(rsunKm * 1000 / m.getRequiredDouble("DSUN_OBS")) * ARCSEC_PER_RAD;
            source = "asin(" + (m.getDouble("RSUN_REF").isPresent() ? "RSUN_REF" : "nominal R") + " / DSUN_OBS)";
        } else if (m.getString("TELESCOP").orElse("").strip().equals("SOHO")) { // LASCO level 0.5 says nothing: place it as the viewer does
            rsun = Math.asin(1 / (Sun.getEarth(FitsMetaData.observationTime(m)).distance * Sun.L1Factor)) * ARCSEC_PER_RAD;
            source = "SOHO taken at " + Sun.L1Factor + " of the Earth's distance";
        } else
            throw new IllegalArgumentException("the header gives no solar radius (RSUN_ARC, RSUN_OBS, RSUN or DSUN_OBS)");
        if (!(rsun > 0) || !Double.isFinite(rsun))
            throw new IllegalArgumentException("the solar radius from " + source + " is " + rsun);

        WcsHeader wcs = new WcsHeader(r.projection(), r.pv2(), r.unitsPerRad(), r.crval(), r.imageToPlane());
        double crpix1 = m.getDouble("CRPIX1").orElse((w + 1) / 2.);
        double crpix2 = m.getDouble("CRPIX2").orElse((h + 1) / 2.);
        return new SkyGeometry(wcs, r.unitPerPixelX(), r.unitPerPixelY(), crpix1, crpix2, rsun, source, rsunKm, w, h);
    }

    /** Helioprojective (Tx, Ty) in radians of pixel (col, row), both array indices from 0. */
    public Vec2 helioprojective(double col, double row) {
        double x = (col + 1 - crpix1) * unitPerPixelX;
        double y = (row + 1 - crpix2) * unitPerPixelY;
        return WcsProjection.planeToHelioprojective(wcs, x, y);
    }

    /** Elongation from Sun centre in radians. */
    public static double elongation(double tx, double ty) {
        return Math.acos(Math.max(-1, Math.min(1, Math.cos(tx) * Math.cos(ty))));
    }

    /** Position angle in degrees, counter-clockwise from solar north through east, in [0, 360). */
    public static double positionAngle(double tx, double ty) {
        double pa = Math.toDegrees(Math.atan2(-Math.sin(tx) * Math.cos(ty), Math.sin(ty)));
        return pa < 0 ? pa + 360 : pa;
    }

    /** Plane-of-sky height in solar radii at an elongation in radians; NaN at 89.9 degrees and beyond. */
    public double heightRsun(double elongation) {
        return elongation < MAX_ELONGATION_RAD ? Math.tan(elongation) / sinRsun : Double.NaN;
    }

    /** The cards that decide the geometry, for knowing when two frames share it. */
    public static String key(MetaDataContainer m) {
        StringBuilder sb = new StringBuilder();
        for (String k : new String[]{"NAXIS1", "NAXIS2", "CTYPE1", "CTYPE2", "CUNIT1", "CUNIT2", "CRPIX1", "CRPIX2", "CRVAL1", "CRVAL2",
                "CDELT1", "CDELT2", "PC1_1", "PC1_2", "PC2_1", "PC2_2", "CD1_1", "CD1_2", "CD2_1", "CD2_2", "CROTA", "CROTA1", "CROTA2",
                "PV2_0", "PV2_1", "PV2_2", "PV2_3", "PV2_4", "PV2_5", "RSUN_ARC", "RSUN_OBS", "RSUN", "DSUN_OBS", "RSUN_REF"})
            sb.append(k).append('=').append(k.startsWith("CTYPE") || k.startsWith("CUNIT")
                    ? m.getString(k).orElse("") : m.getDouble(k).map(String::valueOf).orElse("")).append(';');
        return sb.toString();
    }

}
