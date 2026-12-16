package org.helioviewer.jhv.metadata;

import java.net.URI;
import java.util.Set;

import javax.annotation.Nonnull;

import org.helioviewer.jhv.app.DisplaySettings;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.math.Mat2;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.wcs.WcsHeader;
import org.helioviewer.jhv.wcs.WcsProjection;

public final class FitsMetaData extends CommonMetaData {

    private static final Set<String> SECCHIDetectors = Set.of("EUVI", "COR1", "COR2", "HI1", "HI2");

    private String instrument = "";
    private String detector = "";
    private String measurement = "";
    private String observatory = "";
    private String pipelineVersion = ""; // FILEVRSN, for the formats that carry one
    private String unit = ""; // BUNIT as the header states it, for the Compare palette's Difference
    private String waveUnit = ""; // WAVEUNIT as the header states it, for the sun pizza's labels (HS-25)

    private double referenceX = 0;
    private double referenceY = 0;
    // 0 until a real angular WCS sets it: a surface map and a pixel-based product both have none.
    private double arcsecPerPixel;

    // ptmc_compo pipeline: ORIGIN prefix match detected in identifyObservation, but NAXIS/CDELT
    // aren't in scope until retrievePixelParameters -- see the full-sphere span check there, which
    // is what actually decides isIndexedSurfaceMap.
    private String origin = "";
    private boolean originIsPtmcCompo = false;

    // Full-sphere span check tolerance for hand-produced Carrington maps (Finding 3): generous,
    // since these are hand-annotated rather than machine-generated to exact WCS geometry.
    private static final double SPHERE_SPAN_TOLERANCE = 0.05;

    /**
     * What a header says it is and when, and nothing else.
     *
     * <p>The scanner reading a cache of loose FITS files wants exactly this and cannot have the
     * rest: {@link #retrievePosition} asks SPICE where the observer was, which needs the native
     * library and its kernels loaded, so a full FitsMetaData cannot be built outside a running
     * application. Everything here is read before that line and is pure string work.
     */
    /** Ends the display name of a background Studio wrote for a LASCO layer (BackgroundFiles). */
    public static final String BACKGROUND_SUFFIX = " background";

    public record Observation(String displayName, String observatory, String instrument,
                              String detector, String measurement, JHVTime time) {}

    /**
     * Identity and observation time, without the observer's position.
     *
     * <p>Exists so that reading a header outside the application means calling the application's
     * own reader rather than writing a second one. The conventions are not guessable: LASCO alone
     * puts its date in {@code DATE-OBS} with slashes and its time in a separate {@code TIME-OBS},
     * MDI and early EIT need {@code DATE_OBS} instead, and a date-only header means midnight. A
     * scanner that learned those independently would be a second place for them to be wrong.
     */
    @Nonnull
    public static Observation observation(@Nonnull MetaDataContainer m) {
        FitsMetaData meta = new FitsMetaData(m, IDENTITY_ONLY);
        return new Observation(meta.displayName, meta.observatory, meta.instrument,
                meta.detector, meta.measurement, meta.identityTime);
    }

    /**
     * The observation time alone, read as {@link #observation} reads it, without building any
     * metadata: nothing here needs SPICE or the Sun's ephemeris. The header's own time, whatever
     * the display time mode.
     */
    @Nonnull
    public static JHVTime observationTime(@Nonnull MetaDataContainer m) {
        return retrieveTime(m);
    }

    private static final Object IDENTITY_ONLY = new Object();

    private JHVTime identityTime = new JHVTime(0);

    /** Identity and time only. Private, because a half-built MetaData must not escape as one. */
    private FitsMetaData(@Nonnull MetaDataContainer m, Object identityOnly) {
        identifyObservation(m);
        instrument = instrument.trim().intern();
        detector = detector.trim().intern();
        measurement = measurement.trim().intern();
        observatory = observatory.trim().intern();
        displayName = displayName.trim().intern();
        identityTime = retrieveTime(m);
    }

    public FitsMetaData(@Nonnull MetaDataContainer m, @Nonnull URI _sourceUri) {
        m = LascoPointing.fill(m);
        sourceUri = _sourceUri;
        identifyObservation(m);

        instrument = instrument.trim().intern();
        detector = detector.trim().intern();
        measurement = measurement.trim().intern();
        observatory = observatory.trim().intern();
        displayName = displayName.trim().intern();

        viewpoint = retrievePosition(m, retrieveTime(m));
        retrievePixelParameters(m);
        unit = m.getString("BUNIT").map(String::trim).orElse("");
        waveUnit = m.getString("WAVEUNIT").map(String::trim).orElse("");

        retrieveOcculterRadii(m);
        retrieveOcculterLinearCutOff(m);
        retrieveSector(m);
        retrieveResponse();

        if (instrument.equals("Euhforia"))
            calculateDepth = true;
    }

    private void retrieveSector(MetaDataContainer m) {
        double s0 = m.getDouble("HV_SECT0").map(Math::toRadians).orElse(0.);
        double s1 = m.getDouble("HV_SECT1").map(Math::toRadians).orElse(0.);
        sector0 = (float) s0;
        sector1 = (float) s1;
    }

    private void retrieveResponse() {
        if (DisplaySettings.getNormalizeAIA() && instrument.equals("AIA")) {
            responseFactor = (float) AIAResponse.get(viewpoint.time.milli, measurement);
        }
    }

    // magic
    private void retrieveOcculterLinearCutOff(MetaDataContainer m) {
        if (detector.equals("C2")) {
            cutOffValue = (float) -region.ulx;
            // the FOV square sits at CROTA on screen, for pre-rotated JP2s and rotated native FITS alike
            double maskRotation = -m.getDouble("CROTA").or(() -> m.getDouble("CROTA1")).or(() -> m.getDouble("CROTA2"))
                    .map(Math::toRadians).orElse(0.);
            cutOffX = (float) (Math.sin(maskRotation) / 0.9625);
            cutOffY = (float) (Math.cos(maskRotation) / 0.9625);
        }/* else if (instrument.equals("SWAP")) {
            cutOffValue = (float) -region.ulx;
            double maskRotation = -m.getDouble("SOLAR_EP").map(Math::toRadians).orElse(0.);
            cutOffX = (float) Math.sin(maskRotation);
            cutOffY = (float) Math.cos(maskRotation);
        }*/
    }

    // Inner edge (R☉) applied to PUNCH WFI+NFI mosaics, which ship no occulter metadata. Below
    // this radius the mosaic is no-data and would otherwise paint solid black over lower layers.
    private static final double PUNCH_INNER_RSUN = 12;

    private void retrieveOcculterRadii(MetaDataContainer m) {
        double inner = innerRadius;
        double outer = outerRadius;

        inner = m.getDouble("HV_ROCC_INNER").orElse(inner);
        outer = m.getDouble("HV_ROCC_OUTER").orElse(outer);
        inner = m.getDouble("HV_INNER").orElse(inner); // Euhforia
        outer = m.getDouble("HV_OUTER").orElse(outer);
        inner *= Sun.Radius;
        outer *= Sun.Radius;

        if (inner == 0) {
            if (detector.equals("C2")) {
                inner = 2.3 * Sun.Radius;
                outer = 8.0 * Sun.Radius;
            } else if (detector.equals("C3")) {
                inner = 4.4 * Sun.Radius;
                outer = 31.5 * Sun.Radius;
            } else if (observatory.equals("STEREO-A") && detector.equals("COR1")) {
                inner = 1.36 * Sun.Radius;
                outer = 4.5 * Sun.Radius;
            } else if (observatory.equals("STEREO-A") && detector.equals("COR2")) {
                inner = 2.6 * Sun.Radius;
                outer = 15.2 * Sun.Radius;
            } else if (observatory.equals("STEREO-B") && detector.equals("COR1")) {
                inner = 1.5 * Sun.Radius;
                outer = 4.9 * Sun.Radius;
            } else if (observatory.equals("STEREO-B") && detector.equals("COR2")) {
                inner = 3.25 * Sun.Radius;
                outer = 17 * Sun.Radius;
            } else if (detector.equals("PUNCH") || m.getString("OBSRVTRY").orElse("").trim().equals("PUNCH")) {
                // PUNCH carries no HV_ROCC_* occulter keywords (native mosaics not even DETECTOR), so inner stays 0 and the
                // central no-data region renders as an opaque black disk over any layer beneath.
                // Give it an inner radius so the shader discards that region automatically (no
                // hand-set mask needed). Tune PUNCH_INNER_RSUN if a black ring remains / too much
                // inner corona is clipped.
                inner = PUNCH_INNER_RSUN * Sun.Radius;
            }
        }
        // magic
        if (detector.equals("C3"))
            inner *= 1.07;
        if (instrument.equals("MDI") || instrument.equals("HMI") ||
                observatory.equals("Kanzelhoehe") || observatory.equals("ROB-USET") ||
                observatory.equals("NSO-GONG") || observatory.equals("NSO-SOLIS"))
            outer = 1;
        else if (instrument.equals("Metis")) {
            inner = viewpoint.distance * Math.atan(1.49 / 180 * Math.PI); // 1.6 official
            outer = viewpoint.distance * Math.atan(3.49 / 180 * Math.PI); // 3.4 official
        }

        innerRadius = (float) inner;
        outerRadius = (float) outer;
    }

    private void identifyObservation(MetaDataContainer m) {
        observatory = m.getString("TELESCOP").orElse("");
        instrument = m.getString("INSTRUME").orElse("");
        int instrumentSuffix = instrument.indexOf('_');
        if (instrumentSuffix != -1)
            instrument = instrument.substring(0, instrumentSuffix);
        detector = m.getString("DETECTOR").orElse("");
        measurement = m.getString("WAVELNTH").orElse("");

        // ORIGIN detection for the ptmc_compo indexed-surface-map pipeline: trimmed and case-folded
        // (Finding 6) so a leading space or different case doesn't silently disable the feature.
        // This only records that the pipeline claims to be an indexed surface map; the geometry
        // check that actually gates isIndexedSurfaceMap/detector="CHPOL" (Finding 3) runs in
        // retrievePixelParameters, once NAXIS/CDELT are available.
        origin = m.getString("ORIGIN").orElse("");
        originIsPtmcCompo = origin.trim().toLowerCase().startsWith("ptmc_compo");

        if (measurement.endsWith("."))
            measurement = measurement.substring(0, measurement.length() - 1);
        else if (measurement.endsWith(".0"))
            measurement = measurement.substring(0, measurement.length() - 2);
        else if (measurement.endsWith(".00"))
            measurement = measurement.substring(0, measurement.length() - 3);

        if (instrument.contains("VSM")) {
            displayName = "NSO-SOLIS " + measurement;
        } else if (instrument.contains("HMI")) {
            measurement = m.getString("CONTENT").orElse("");
            String[] str = measurement.split(" ", 2);
            displayName = "HMI " + str[0].toLowerCase();
        } else if (detector.equals("C2") || detector.equals("C3")) {
            measurement = m.getString("FILTER").orElse("") + ' ' + m.getString("POLAR").orElse("");
            displayName = "LASCO " + detector;
            if (m.getString(org.helioviewer.jhv.io.BackgroundFiles.MARK).map(v -> v.trim().equalsIgnoreCase("T")).orElse(false))
                displayName += BACKGROUND_SUFFIX; // the Background section's Show as layer
        } else if (instrument.equals("MDI")) {
            measurement = m.getString("DPC_OBSR").orElse("");
            displayName = "MDI " + measurement.substring(measurement.indexOf('_') + 1).toLowerCase();
        } else if (SECCHIDetectors.contains(detector)) {
            observatory = m.getString("OBSRVTRY").orElse("").replace('_', '-');
            displayName = observatory + ' ' + detector;
            if (detector.equals("EUVI"))
                displayName += ' ' + measurement;
        } else if (instrument.equals("TRACE")) {
            measurement = m.getString("WAVE_LEN").orElse("");
            displayName = instrument + ' ' + measurement;
        } else if (instrument.equals("XRT")) {
            measurement = m.getString("EC_FW1_").orElse("") + ' ' + m.getString("EC_FW2_").orElse("");
            displayName = instrument + ' ' + measurement;
        } else if (instrument.startsWith("GOES-R Series Solar Ultraviolet Imager")) {
            instrument = "SUVI";
            displayName = instrument + ' ' + measurement;
        } else if (instrument.equals("COSMO K-Coronagraph")) {
            displayName = "COSMO KCor";
        } else if (instrument.equals("SJI")) {
            measurement = m.getDouble("TWAVE1").map(w -> String.valueOf(w.longValue())).orElse("");
            displayName = observatory + ' ' + instrument + ' ' + measurement;
        } else if (instrument.equals("EUI")) {
            displayName = instrument + ' ' + detector.replace('_', '-') + ' ' + measurement;
            String imageType = m.getString("IMGTYPE").orElse("");
            if (imageType.equals("occulted image"))
                detectorMask = DetectorMask.EUI_OCCULTED;
            else if (imageType.equals("solar image, short"))
                displayName += " Short";
        } else if (instrument.equals("PHI")) {
            String level = m.getString("LEVEL").orElse("");
            displayName = instrument + ' ' + detector + (level.isEmpty() ? "" : ' ' + level);
            if (detector.equals("HRT")) {
                measurement = m.getString("BTYPE").orElse("");
                displayName += " " + measurement;
            }
        } else if (instrument.equals("Metis")) {
            measurement = m.getString("BTYPE").orElse("");
            displayName = instrument + ' ' + measurement; // TBD
        } else if (instrument.equals("SPICE")) {
            measurement = m.getString("CMPNAM").orElse("");
            displayName = instrument + ' ' + measurement;
        } else if (m.getString("OBSRVTRY").orElse("").trim().equals("PUNCH")) {
            // "PUNCH CAM v0l", from the file's own cards: TYPECODE "CA" and OBSCODE "M" make the product code
            // the archive and the PUNCH dialog use, and FILEVRSN "0l" is the pipeline version. The generic
            // branch below called it "WFI+NFI Mosaic 530", which is the same for the clear and polarized
            // mosaics and says nothing of the version, and versions are released every couple of months.
            String product = m.getString("TYPECODE").orElse("").trim() + m.getString("OBSCODE").orElse("").trim();
            pipelineVersion = m.getString("FILEVRSN").orElse("").trim();
            displayName = "PUNCH " + (product.isEmpty() ? instrument : product)
                    + (pipelineVersion.isEmpty() ? "" : " v" + pipelineVersion);
        } else if (detector.equals("demregpy")) {
            displayName = "DEM " + instrument;
        } else if (originIsPtmcCompo) {
            // Provisional name; retrievePixelParameters overrides it once the full-sphere span
            // check (Finding 3) confirms this is actually a valid indexed surface map.
            displayName = "CH/Polarity Legend " + origin;
        } else {
            displayName = instrument + ' ' + measurement;
        }
    }

    private static JHVTime retrieveTime(MetaDataContainer m) {
        String observedDate = m.getString("DATE-AVG").
                or(() -> m.getString("DATE_AVG")).
                or(() -> m.getString("DATE_OBS")). // try first, DATE-OBS unusable for MDI and early EIT
                        orElseGet(() -> m.getRequiredString("DATE-OBS"));
        observedDate = observedDate.replace('/', '-');
        if (observedDate.endsWith("Z")) // MDI & EIT
            observedDate = observedDate.substring(0, observedDate.length() - 1);
        if (observedDate.length() == 10)
            observedDate += 'T' + m.getString("TIME_OBS").
                    or(() -> m.getString("TIME-OBS")).orElse("00:00:00");

        return new JHVTime(observedDate);
    }

    private static JHVTime adjustTime(JHVTime dateObs, double distObs, double distEarth) {
        return switch (DisplaySettings.getTimeMode()) {
            case Observer -> dateObs;
            case Sun -> new JHVTime((long) (dateObs.milli - distObs * Sun.RadiusMilli + .5));
            case Earth ->
                    new JHVTime((long) (dateObs.milli - (distObs - distEarth) * Sun.RadiusMilli + .5)); // shortcut, avoids inconsistent results for Earth based observers
        };
    }

    private static Position earthPosition(JHVTime dateObs, Position earth) {
        JHVTime time = adjustTime(dateObs, earth.distance, earth.distance);
        return new Position(time, earth.distance, earth.lon, earth.lat);
    }

    private Position retrievePosition(MetaDataContainer m, JHVTime dateObs) {
        Position earth = Sun.getEarth(dateObs);
        if (observatory.equals("SDO")) // SDO has slightly wrong position metadata, place it at Earth
            return earthPosition(dateObs, earth);

        double distObs = m.getDouble("DSUN_OBS").map(d -> d / Sun.RadiusMeter)
                .orElseGet(() -> observatory.equals("SOHO") ? earth.distance * Sun.L1Factor : earth.distance);

        if (distObs < 1) { // failure in metadata pipeline like SUVI L1b, place it at Earth
            Log.warn(String.join(" ", getDisplayName(), dateObs.toString(), "Unreliable DSUN_OBS:", String.valueOf(distObs)));
            return earthPosition(dateObs, earth);
        }

        double lon = m.getDouble("HGLN_OBS").map(v -> earth.lon - Math.toRadians(v))
                .orElseGet(() -> m.getDouble("CRLN_OBS").map(v -> -Math.toRadians(v)).orElseGet(() -> earth.lon));
        double lat = m.getDouble("HGLT_OBS").map(Math::toRadians)
                .orElseGet(() -> m.getDouble("CRLT_OBS").map(Math::toRadians).orElseGet(() -> earth.lat));

        JHVTime time = adjustTime(dateObs, distObs, earth.distance);
        return new Position(time, distObs, lon, lat);
    }

    private void retrievePixelParameters(MetaDataContainer m) {
        int pixelW, pixelH;
        if (m.getLong("ZNAXIS").isPresent()) {
            pixelW = (int) m.getRequiredLong("ZNAXIS1");
            pixelH = (int) m.getRequiredLong("ZNAXIS2");
        } else {
            pixelW = (int) m.getRequiredLong("NAXIS1");
            pixelH = (int) m.getRequiredLong("NAXIS2");
        }

        // ptmc_compo span check (Finding 3, paired with the ORIGIN detection in identifyObservation):
        // the ORIGIN prefix alone doesn't prove this is a full-sphere Carrington map -- the same IDL
        // pipeline also emits helioprojective diagnostic images under the same ORIGIN prefix. Only
        // trust the indexed-surface-map treatment (forced CAR projection, nearest-neighbor sampling,
        // categorical LUT) when the pixel grid actually spans a full sphere in degrees.
        if (originIsPtmcCompo) {
            double cdelt1 = m.getDouble("CDELT1").orElse(0.);
            double cdelt2 = m.getDouble("CDELT2").orElse(0.);
            double spanLon = pixelW * Math.abs(cdelt1);
            double spanLat = pixelH * Math.abs(cdelt2);
            boolean spansFullSphere = withinTolerance(spanLon, 360.) && withinTolerance(spanLat, 180.);
            if (spansFullSphere) {
                isIndexedSurfaceMap = true;
                detector = "CHPOL";
                displayName = ("CH/Polarity Legend " + origin).trim().intern();
            } else {
                Log.warn(String.join(" ", "ORIGIN", origin, "matches ptmc_compo but geometry does not span a full sphere",
                        "(NAXIS1*|CDELT1|=" + spanLon + ", expected ~360;",
                        "NAXIS2*|CDELT2|=" + spanLat + ", expected ~180); not treating as an indexed surface map"));
            }
        }

        if (instrument.equals("CALLISTO")) { // pixel based
            region = new Region(0, 0, pixelW, pixelH);
        } else {
            WcsInterpreter.Result wcs = WcsInterpreter.read(m, isIndexedSurfaceMap ? WcsHeader.Projection.CAR : null);
            WcsHeader.Projection projection = wcs.projection();
            boolean isSurfaceMap = projection.isSurfaceMap();
            double planeScale;

            if (isSurfaceMap) {
                unitPerArcsec = Math.PI / (180. * 3600.);
                planeScale = 1;
            } else {
                double radiusSunInArcsec = Math.toDegrees(Math.atan2(Sun.Radius * getSolarRadiusFactor(), viewpoint.distance)) * 3600;
                unitPerArcsec = Sun.Radius / radiusSunInArcsec;
                planeScale = unitPerArcsec;
                // Kept as the header's own number. Everything else here is converted into solar
                // radii, and converting back to report it would be a round trip through the
                // observer distance for a quantity the file stated directly.
                arcsecPerPixel = wcs.unitPerPixelY();
            }
            unitPerPixelX = wcs.unitPerPixelX() * planeScale;
            unitPerPixelY = wcs.unitPerPixelY() * planeScale;

            // Pixel center: FITS = integer from 1, OpenGL = half-integer from 0
            double crpix1 = m.getDouble("CRPIX1").orElseGet(() -> (pixelW + 1) / 2.) - .5;
            double crpix2 = m.getDouble("CRPIX2").orElseGet(() -> (pixelH + 1) / 2.) - .5;
            referenceX = unitPerPixelX * crpix1;
            referenceY = unitPerPixelY * (pixelH - crpix2);

            region = new Region(-crpix1 * unitPerPixelX, -crpix2 * unitPerPixelY, pixelW * unitPerPixelX, pixelH * unitPerPixelY);

            Vec2 crval = new Vec2(wcs.crval().x * planeScale, wcs.crval().y * planeScale);
            // Helioviewer's LASCO JP2s are already rotated by CROTA; native LASCO FITS are not
            boolean lascoPreRotated = instrument.equals("LASCO") && m.getString("HV_SOURCE_PROGRAM").isPresent();
            Mat2 imageToPlane = lascoPreRotated ? Mat2.IDENTITY : wcs.imageToPlane();
            wcsHeader = new WcsHeader(projection, wcs.pv2(), wcs.unitsPerRad() * planeScale, crval, imageToPlane);

            // Sun center in region coordinates for radius-aware image filters; region Y is image-row oriented, opposite to WCS plane Y.
            if (!isSurfaceMap && (crval.x != 0 || crval.y != 0)) {
                Vec2 sun = WcsProjection.helioprojectiveToPlane(wcsHeader, 0, 0);
                if (sun != null) {
                    sunShiftX = sun.x;
                    sunShiftY = -sun.y;
                }
            }
        }
    }

    private static boolean withinTolerance(double value, double target) {
        return Math.abs(value - target) <= target * SPHERE_SPAN_TOLERANCE;
    }

    @Override
    public double getArcsecPerPixel() {
        return arcsecPerPixel;
    }

    private double getSolarRadiusFactor() {
        if (!DisplaySettings.getNormalizeRadius())
            return 1;

        if (measurement.toLowerCase().contains("continuum"))
            return Sun.RadiusFactor_6173;

        int wv;
        try {
            wv = Integer.parseInt(measurement);
        } catch (Exception e) {
            return 1;
        }

        if (wv == 0)
            return 1;
        if (wv < 304)
            return Sun.RadiusFactor_171;
        if (wv < 1600)
            return Sun.RadiusFactor_304;
        if (wv < 1700)
            return Sun.RadiusFactor_1600;
        if (wv < 4500)
            return Sun.RadiusFactor_1700;
        if (wv < 6173)
            return 1;
        if (wv < 6562)
            return Sun.RadiusFactor_6173;
        return Sun.RadiusFactor_6562;
    }

    @Nonnull
    @Override
    public Region roiToRegion(int roiX, int roiY, int roiWidth, int roiHeight, double factorX, double factorY) {
        return new Region(roiX * factorX * unitPerPixelX - referenceX, roiY * factorY * unitPerPixelY - referenceY,
                roiWidth * factorX * unitPerPixelX, roiHeight * factorY * unitPerPixelY);
    }

    @Nonnull
    public String getDetector() {
        return detector;
    }

    @Nonnull
    public String getInstrument() {
        return instrument;
    }

    @Nonnull
    public String getMeasurement() {
        return measurement;
    }

    @Nonnull
    @Override
    public String getPipelineVersion() {
        return pipelineVersion;
    }

    /** The header's BUNIT, trimmed, or empty when it states none. */
    @Nonnull
    public String getUnit() {
        return unit;
    }

    /** The header's WAVEUNIT, trimmed, or empty when it states none: the unit of a numeric {@link #getMeasurement}. */
    @Nonnull
    public String getWaveUnit() {
        return waveUnit;
    }

    @Nonnull
    public String getObservatory() {
        return observatory;
    }

}
