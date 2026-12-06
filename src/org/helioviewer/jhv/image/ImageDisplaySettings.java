package org.helioviewer.jhv.image;

import javax.annotation.Nullable;

import org.helioviewer.jhv.image.lut.LUT;

import org.json.JSONObject;

public final class ImageDisplaySettings {

    public enum DifferenceMode {
        None, Running, Base
    }

    public static final int MAX_DIFFERENCE_DELAY = 64;
    public static final int MIN_DCROTA = -15;
    public static final int MAX_DCROTA = 15;
    public static final int MIN_DCRVAL = -180;
    public static final int MAX_DCRVAL = 180;

    private float red = 1;
    private float green = 1;
    private float blue = 1;

    private double deltaCROTA;
    private int deltaCRVAL1;
    private int deltaCRVAL2;

    private double innerMask;
    private double outerMask = Double.POSITIVE_INFINITY;
    private double slitLeft;
    private double slitRight = 1;
    private double sectorCenter;
    private double sectorWidth;
    private double brightOffset;
    private double brightScale = 1;
    private double opacity = 1;
    // Full over, not the half-ghost upstream defaults to. Alpha is opacity * blend against
    // GL_ONE / GL_ONE_MINUS_SRC_ALPHA, so at 1 the topmost layer owns its footprint outright and
    // a stack reads as a ladder of instruments rather than as everything averaged together. What
    // each layer contributes is then the Mask row's business, which is where it belongs: a
    // masked fragment is discarded and occludes nothing.
    private double blend = 1;
    private double sharpen;
    private double enhanced;
    // RHEF two-sided midtone control (Upsilon), AIA 171 defaults (Gilly & Cranmer 2025, §3.2,
    // https://arxiv.org/html/2511.02798v1). The curve below the median (shadows, upsilonLow) and
    // above it (highlights, upsilonHigh) are shaped independently, so the two handles are
    // asymmetric by design. sunkit-image's rhef exposes the same split light/dark upsilon:
    // https://docs.sunpy.org/projects/sunkit-image/en/stable/api/sunkit_image.radial.rhef.html
    private double upsilonLow = .6;
    private double upsilonHigh = .4;
    private DifferenceMode differenceMode = DifferenceMode.None;
    private int differenceDelay = 1; // Running only: the frame this many back in playback order is subtracted

    private LUT lut = LUT.gray();
    private boolean invertLUT;
    private boolean lutRestored; // a table named by a session, which the next view's default must not replace
    @Nullable
    private String viewDefaultLUT; // the name of the last default a view brought, so its repeat is not a new default
    private boolean showColorbar;
    private boolean colorbarChosen; // the user toggled it, or a saved session specified it

    public void setDeltaCROTA(double delta) {
        deltaCROTA = Math.clamp(delta, MIN_DCROTA, MAX_DCROTA);
    }

    public void setDeltaCRVAL1(int delta) {
        deltaCRVAL1 = Math.clamp(delta, MIN_DCRVAL, MAX_DCRVAL);
    }

    public void setDeltaCRVAL2(int delta) {
        deltaCRVAL2 = Math.clamp(delta, MIN_DCRVAL, MAX_DCRVAL);
    }

    // No upper bound. There was one, 32 solar radii, sized for LASCO C3, and it quietly clamped
    // everything the mask slider sent for a wider field: on a PUNCH mosaic, which reaches past 460,
    // the inner handle stopped doing anything 7% of the way along and the outer handle, one step
    // below "no mask", jumped to 32 and masked the whole image. GLSLImage already limits the outer
    // mask to the radius the file declares, which is the ceiling that actually means something.
    public void setMask(double inner, double outer) {
        innerMask = Math.max(inner, 0);
        outerMask = Double.isFinite(outer) ? Math.max(outer, innerMask) : Double.POSITIVE_INFINITY;
    }

    public void setSlit(double left, double right) {
        slitLeft = Math.clamp(left, 0, 1);
        slitRight = Math.clamp(right, slitLeft, 1);
    }

    public void setSector(double center, double width) {
        sectorCenter = Math.clamp(center, -180, 180);
        sectorWidth = Math.clamp(width, 0, 360);
    }

    public void setBrightness(double offset, double scale) {
        brightOffset = Math.clamp(offset, -1, 2);
        brightScale = Math.clamp(scale, 0, 2 - brightOffset);
    }

    public double getDeltaCROTA() {
        return deltaCROTA;
    }

    public int getDeltaCRVAL1() {
        return deltaCRVAL1;
    }

    public int getDeltaCRVAL2() {
        return deltaCRVAL2;
    }

    public double getInnerMask() {
        return innerMask;
    }

    public double getOuterMask() {
        return outerMask;
    }

    public double getSlitLeft() {
        return slitLeft;
    }

    public double getSlitRight() {
        return slitRight;
    }

    public double getSectorCenter() {
        return sectorCenter;
    }

    public double getSectorWidth() {
        return sectorWidth;
    }

    public double getBrightOffset() {
        return brightOffset;
    }

    public double getBrightScale() {
        return brightScale;
    }

    public void setColor(float _red, float _green, float _blue) {
        red = _red;
        green = _green;
        blue = _blue;
    }

    public void setOpacity(double _opacity) {
        opacity = Math.clamp(_opacity, 0, 1);
    }

    public void setBlend(double _blend) {
        blend = Math.clamp(_blend, 0, 1);
    }

    public void setSharpen(double _sharpen) {
        sharpen = Math.clamp(_sharpen, -1, 1);
    }

    public void setLUT(LUT newLUT, boolean invert) {
        lut = newLUT == null ? LUT.gray() : newLUT;
        invertLUT = invert;
    }

    public void setEnhanced(double _enhanced) {
        enhanced = Math.clamp(_enhanced, 0, 3);
    }

    public void setUpsilon(double low, double high) {
        upsilonLow = Math.clamp(low, 0.05, 1);
        upsilonHigh = Math.clamp(high, 0.05, 1);
    }

    public double getUpsilonLow() {
        return upsilonLow;
    }

    public double getUpsilonHigh() {
        return upsilonHigh;
    }

    public void setDifferenceMode(DifferenceMode _mode) {
        differenceMode = _mode;
    }

    public DifferenceMode getDifferenceMode() {
        return differenceMode;
    }

    /** Frames back that Running subtracts; 1 is the previous frame. */
    public int getDifferenceDelay() {
        return differenceDelay;
    }

    public void setDifferenceDelay(int delay) {
        differenceDelay = Math.clamp(delay, 1, MAX_DIFFERENCE_DELAY);
    }

    public double getSharpen() {
        return sharpen;
    }

    public double getEnhanced() {
        return enhanced;
    }

    public double getOpacity() {
        return opacity;
    }

    public double getBlend() {
        return blend;
    }

    public boolean getRed() {
        return red != 0;
    }

    public boolean getGreen() {
        return green != 0;
    }

    public boolean getBlue() {
        return blue != 0;
    }

    public float getRedScale() {
        return red;
    }

    public float getGreenScale() {
        return green;
    }

    public float getBlueScale() {
        return blue;
    }

    public LUT getLUT() {
        return lut;
    }

    public boolean getInvertLUT() {
        return invertLUT;
    }

    /**
     * The table a newly loaded view brings with it. Taken unless a session restored a chosen table
     * for this layer, which wins once: the user's choice used to be lost on every reload, because
     * the view's default was applied after the session's table.
     *
     * <p>A streamed movie activates twice, on its first frame and again when the last one lands, and
     * both bring the same default. Only a default that differs from the last one is new: taking the
     * repeat put back the instrument's table over one picked while the movie was arriving (or over a
     * session's table, whose one-time pass the first frame had already spent), and scene undo then
     * saw a colour-table change nobody made.
     *
     * <p>A view that names no table (a FITS file no colour rule matches) passes null, which is read
     * through grey, as {@link #setLUT} does.
     */
    public void setDefaultLUT(@Nullable LUT def, boolean invert) {
        if (def == null)
            def = LUT.gray();
        if (def.name().equals(viewDefaultLUT))
            return;
        viewDefaultLUT = def.name();
        if (lutRestored) {
            lutRestored = false;
            return;
        }
        setLUT(def, invert);
    }

    public boolean getShowColorbar() {
        return showColorbar;
    }

    public void setShowColorbar(boolean show) {
        showColorbar = show;
        colorbarChosen = true;
    }

    /**
     * Default the legend on for a layer type that is unreadable without one (an indexed
     * categorical map), without overriding a choice the user or a saved session already made.
     */
    public void setShowColorbarDefault(boolean show) {
        if (!colorbarChosen)
            showColorbar = show;
    }

    public void fromJson(JSONObject jo) {
        setSharpen(jo.optDouble("sharpen", sharpen));
        setOpacity(jo.optDouble("opacity", opacity));
        setBlend(jo.optDouble("blend", blend));
        setSlit(jo.optDouble("slitLeft", slitLeft), jo.optDouble("slitRight", slitRight));
        setSector(jo.optDouble("sectorCenter", 0), jo.optDouble("sectorWidth", 0));
        setMask(jo.optDouble("innerMask", innerMask), jo.optDouble("outerMask", Double.POSITIVE_INFINITY));
        setBrightness(jo.optDouble("brightOffset", brightOffset), jo.optDouble("brightScale", brightScale));
        setEnhanced(jo.optDouble("enhanced", enhanced));
        setUpsilon(jo.optDouble("upsilonLow", upsilonLow), jo.optDouble("upsilonHigh", upsilonHigh));
        String mode = jo.optString("differenceMode", differenceMode.toString());
        try {
            differenceMode = DifferenceMode.valueOf(mode);
        } catch (Exception ignore) {}
        setDifferenceDelay(jo.optInt("differenceDelay", 1));
        JSONObject colorObject = jo.optJSONObject("color");
        if (colorObject != null) {
            red = colorObject.optBoolean("red", getRed()) ? 1 : 0;
            green = colorObject.optBoolean("green", getGreen()) ? 1 : 0;
            blue = colorObject.optBoolean("blue", getBlue()) ? 1 : 0;
        }
        invertLUT = jo.optBoolean("invert", invertLUT);
        LUT named = LUT.get(jo.optString("lut", ""));
        if (named != null) {
            setLUT(named, invertLUT);
            lutRestored = true;
        }
        if (jo.has("colorbar")) {
            showColorbar = jo.optBoolean("colorbar", showColorbar);
            colorbarChosen = true;
        }
    }

    public JSONObject toJson() {
        JSONObject jo = new JSONObject();
        jo.put("sharpen", sharpen);
        jo.put("opacity", opacity);
        jo.put("blend", blend);
        jo.put("slitLeft", slitLeft);
        jo.put("slitRight", slitRight);
        jo.put("sectorCenter", sectorCenter);
        jo.put("sectorWidth", sectorWidth);
        jo.put("innerMask", innerMask);
        jo.put("outerMask", Double.isFinite(outerMask) ? outerMask : JSONObject.NULL);
        jo.put("brightOffset", brightOffset);
        jo.put("brightScale", brightScale);
        jo.put("enhanced", enhanced);
        jo.put("upsilonLow", upsilonLow);
        jo.put("upsilonHigh", upsilonHigh);
        jo.put("differenceMode", differenceMode);
        if (differenceDelay > 1)
            jo.put("differenceDelay", differenceDelay); // absent at 1, so an unchanged session is what it was

        JSONObject colorObject = new JSONObject();
        colorObject.put("red", getRed());
        colorObject.put("green", getGreen());
        colorObject.put("blue", getBlue());
        jo.put("color", colorObject);
        jo.put("invert", invertLUT);
        jo.put("lut", lut.name());
        jo.put("colorbar", showColorbar);

        return jo;
    }
}
