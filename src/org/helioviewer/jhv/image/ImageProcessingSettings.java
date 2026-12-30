package org.helioviewer.jhv.image;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import org.helioviewer.jhv.io.LascoBackground;
import org.helioviewer.jhv.view.ClipSet;

import org.json.JSONObject;

public final class ImageProcessingSettings {

    public interface FITSListener {
        void fitsParametersChanged();
    }

    public enum ClippingMode {
        Percentile001("Percentile 0.001%", 0.00001),
        Percentile05("Percentile 0.5%", 0.005),
        Range("Range", 0);

        private final String label;
        private final double percentile;

        ClippingMode(String _label, double _percentile) {
            label = _label;
            percentile = _percentile;
        }

        public double percentile() {
            return percentile;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public enum ScalingMode {
        Gamma, Beta, Alpha
    }

    public static final double CLIP_LIMIT = 1e20;
    public static final double GAMMA_MIN = 0.25;
    public static final double GAMMA_MAX = 1;
    public static final double BETA_MIN = 1. / 4096;
    public static final double BETA_MAX = 0.5;
    public static final double ALPHA_MIN = 10;
    public static final double ALPHA_MAX = 100000;

    public record FITSParameters(
            ClippingMode clippingMode,
            double clippingMin,
            double clippingMax,
            ScalingMode scalingMode,
            double gamma,
            double beta,
            double alpha,
            int plane,
            boolean subtractBackground,
            LascoBackground.Choice background,
            String derived) { // "" or "opB": a channel built from the cube's planes instead of one plane

        public FITSParameters(ClippingMode clippingMode, double clippingMin, double clippingMax, ScalingMode scalingMode,
                              double gamma, double beta, double alpha, int plane, boolean subtractBackground,
                              LascoBackground.Choice background) {
            this(clippingMode, clippingMin, clippingMax, scalingMode, gamma, beta, alpha, plane, subtractBackground, background, "");
        }

        @Nullable
        public ClipSet.Range clipRange(@Nullable ClipSet clipSet) {
            return switch (clippingMode) {
                case Percentile001 -> clipSet == null ? null : clipSet.percentile001();
                case Percentile05 -> clipSet == null ? null : clipSet.percentile05();
                case Range -> new ClipSet.Range((float) clippingMin, (float) clippingMax);
            };
        }

    }

    /**
     * How a layer with more source pixels than output pixels is drawn (plan D): Block mean averages
     * exact f x f blocks of the source grid before the stretch (BlockMean); Nearest takes one sample
     * per output pixel, as every layer did before. A layer saved without the key predates the choice
     * and reads as Nearest, so an old session or processing record draws as it was made.
     */
    public enum Sampling {
        BlockMean("Block mean"), Nearest("Nearest sample");

        private final String label;

        Sampling(String _label) {
            label = _label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public static final int AUTO_FACTOR = 0;
    /**
     * The footprint filter's Gaussian width in output pixels (plan E): reproject's kernel_width
     * default for its adaptive (DeForest 2004) resampler, which the shader follows.
     */
    public static final float FOOTPRINT_WIDTH = 1.3f;

    private volatile Sampling sampling = Sampling.BlockMean;
    private volatile int blockFactor = AUTO_FACTOR; // AUTO_FACTOR or one of BlockMean.FACTORS
    // With Block mean: what the blocks leave over, and every warp, goes through the footprint filter (plan E)
    private volatile boolean footprint = true;
    // Not saved: whether the layer's colour table is categorical now, so its values are indices that
    // are never averaged. ImageLayer keeps it current; the decoder reads it (URIView.resolveBlockFactor).
    private volatile boolean categorical;
    // Not saved: true while the user is live-previewing a filter or FITS stretch change on the
    // current frame before confirming or reverting it for the whole movie.
    private volatile boolean previewMode;

    private ImageFilter.Type filter = ImageFilter.Type.None;
    private volatile FilterChain chain = FilterChain.EMPTY;

    private double clippingMin = -500;
    private double clippingMax = 500;
    /*
     * 0.5%, as asked for on 2026-09-22, and the trade is worth writing down because it is not
     * free. Measured that day, as where the median sits in the display range and how much clips
     * at the bright end:
     *
     *     STEREO COR2 frame      0.001%: median 43.8%, 0.001% clipped high, low bound 256
     *                            0.5%:   median 23.1%, 0.353% clipped high, low bound 4134
     *     PUNCH Polar_pB         0.001%: zero sits at 84.8% of the range (sky renders near white)
     *                            0.5%:   zero sits at 59.5%
     *
     * PUNCH's polarized planes need the narrow range: their 0.001% bounds are set by a long tail
     * of negative noise, and the wide range leaves the sky near white with everything above it
     * clipped. A coronagraph frame in DN pays for that with a low bound an order of magnitude
     * higher and three hundred times as many saturated pixels.
     *
     * Choosing the percentile from the data's own shape would serve both and is the real fix.
     */
    private ClippingMode clippingMode = ClippingMode.Percentile05;

    private int plane; // which image of a datacube this layer shows; 0 unless the file is one
    // Take a LASCO frame's NRL monthly background off before anything else; ignored for every
    // other product. In the parameters, so a frame decoded either way is cached under its own key.
    private String derived = ""; // see FITSParameters
    private boolean subtractBackground = LascoBackground.subtractByDefault();
    private LascoBackground.Choice background = LascoBackground.Choice.DEFAULT; // which background, when it is on
    private List<String> planes = List.of(); // that cube's layer names, empty unless the file is one
    private ScalingMode scalingMode = ScalingMode.Gamma;
    private double gamma = 1. / 2.2;
    private double beta = 1. / (1 << 6);
    private double alpha = Math.pow(10, 3);
    private final ArrayList<FITSListener> listeners = new ArrayList<>();
    private volatile FITSParameters fitsParameters = createFITSParameters();
    private final Runnable onChange;

    public boolean isPreviewMode() {
        return previewMode;
    }

    public void setPreviewMode(boolean preview) {
        previewMode = preview;
    }

    /** Committed per-frame processing state captured before a live single-frame preview starts. */
    public record PreviewSnapshot(ImageFilter.Type filter, FilterChain chain, FITSParameters fits) {}

    public PreviewSnapshot snapshot() {
        return new PreviewSnapshot(filter, chain, fitsParameters);
    }

    /**
     * Restore filter, chain, and FITS clipping/scaling fields from a {@link PreviewSnapshot}.
     * Returns true if any setting differed from the current state.
     */
    public boolean restore(PreviewSnapshot snap) {
        FITSParameters s = snap.fits();
        boolean filterChanged = filter != snap.filter() || !chain.equals(snap.chain());
        boolean fitsChanged = clippingMode != s.clippingMode()
                || clippingMin != s.clippingMin()
                || clippingMax != s.clippingMax()
                || scalingMode != s.scalingMode()
                || gamma != s.gamma()
                || beta != s.beta()
                || alpha != s.alpha();
        if (!filterChanged && !fitsChanged)
            return false;
        filter = snap.filter();
        chain = snap.chain();
        if (fitsChanged) {
            clippingMode = s.clippingMode();
            clippingMin = s.clippingMin();
            clippingMax = s.clippingMax();
            scalingMode = s.scalingMode();
            gamma = s.gamma();
            beta = s.beta();
            alpha = s.alpha();
            notifyFITSListeners();
        }
        onChange.run();
        return true;
    }

    public ImageFilter.Type getFilter() {
        return filter;
    }

    public void setFilter(ImageFilter.Type type) {
        setFilter(type, type == ImageFilter.Type.None ? FilterChain.EMPTY : chain);
    }

    /** The filters after the first, each with a strength. Empty unless the layer chains filters. */
    public FilterChain getFilterChain() {
        return chain;
    }

    /** Both at once, so one change reaches the decoders. None as the first filter drops the chain. */
    public void setFilter(ImageFilter.Type type, FilterChain _chain) {
        FilterChain next = type == ImageFilter.Type.None ? FilterChain.EMPTY : _chain;
        if (filter == type && chain.equals(next))
            return;
        filter = type;
        chain = next;
        onChange.run();
    }

    public void setFilterChain(FilterChain _chain) {
        setFilter(filter, _chain);
    }

    /** How much of what is shown is RHEF rank, 0 to 1; see FilterChain.rankFraction. */
    public double rankFraction() {
        return chain.rankFraction(filter);
    }

    public boolean usesRhef() {
        return rankFraction() > 0;
    }

    public FITSParameters fitsParameters() {
        return fitsParameters;
    }

    private FITSParameters createFITSParameters() {
        return new FITSParameters(clippingMode, clippingMin, clippingMax, scalingMode, gamma, beta, alpha, plane, subtractBackground, background, derived);
    }

    public Sampling sampling() {
        return sampling;
    }

    /** AUTO_FACTOR, or the fixed factor the layer asks for. */
    public int blockFactor() {
        return blockFactor;
    }

    /** Whether the footprint filter is asked for; it acts only under Block mean (footprintWidth). */
    public boolean footprint() {
        return footprint;
    }

    public void setFootprint(boolean value) {
        if (footprint == value)
            return;
        footprint = value;
        onChange.run();
    }

    /**
     * The kernel width the shader is given: FOOTPRINT_WIDTH when Block mean and the footprint are
     * both on, 0 (the nearest texel) otherwise. A categorical layer is never averaged; the caller
     * knows that, not these settings.
     */
    public float footprintWidth() {
        return sampling == Sampling.BlockMean && footprint ? FOOTPRINT_WIDTH : 0;
    }

    public boolean categorical() {
        return categorical;
    }

    /** True when it changed: the layer then decodes again, at the factor this allows. */
    public boolean setCategorical(boolean value) {
        boolean was = categorical;
        categorical = value;
        return was != value;
    }

    public void setSampling(Sampling value) {
        if (sampling == value)
            return;
        sampling = value;
        onChange.run();
    }

    public void setBlockFactor(int value) {
        int f = java.util.Arrays.stream(BlockMean.FACTORS).anyMatch(x -> x == value) ? value : AUTO_FACTOR;
        if (blockFactor == f)
            return;
        blockFactor = f;
        onChange.run();
    }

    public void serialize(JSONObject jo) {
        serialize(jo, null);
    }

    public void serialize(JSONObject jo, @Nullable FITSParameters overrideFits) {
        jo.put("pixelSampling", sampling.name());
        jo.put("blockFactor", blockFactor);
        jo.put("pixelFootprint", footprint);
        FITSParameters current = overrideFits != null ? overrideFits : fitsParameters();
        jo.put("clippingMode", current.clippingMode().name());
        jo.put("clippingMin", current.clippingMin());
        jo.put("clippingMax", current.clippingMax());
        jo.put("scalingMode", current.scalingMode().name());
        jo.put("gamma", current.gamma());
        jo.put("beta", current.beta());
        jo.put("alpha", current.alpha());
        jo.put("plane", current.plane());
        if (!current.derived().isEmpty())
            jo.put("derived", current.derived());
        jo.put("subtractBackground", current.subtractBackground());
        jo.put("backgroundMode", current.background().mode().name());
        if (!current.background().fileA().isEmpty())
            jo.put("backgroundFileA", current.background().fileA());
        if (!current.background().fileB().isEmpty())
            jo.put("backgroundFileB", current.background().fileB());
        // Saved so a restored session does not ask again for a choice it already holds; the
        // loader takes an unchanged list to mean it is looking at the same product.
        if (!planes.isEmpty())
            jo.put("planes", new org.json.JSONArray(planes));
    }

    public void fromJson(JSONObject jo) {
        if (jo == null)
            return;

        FITSParameters old = fitsParameters();
        Sampling oldSampling = sampling;
        int oldFactor = blockFactor;
        boolean oldFootprint = footprint;
        // absent keeps the current choice, so a partial set (filterSet params) leaves it alone; fromSaved reads absent as Nearest
        sampling = readEnum(Sampling.class, jo.optString("pixelSampling", sampling.name()), sampling);
        int f = jo.optInt("blockFactor", blockFactor);
        blockFactor = java.util.Arrays.stream(BlockMean.FACTORS).anyMatch(x -> x == f) ? f : AUTO_FACTOR;
        footprint = jo.optBoolean("pixelFootprint", footprint);
        clippingMin = Math.clamp(jo.optDouble("clippingMin", clippingMin), -CLIP_LIMIT, CLIP_LIMIT);
        clippingMax = Math.clamp(jo.optDouble("clippingMax", clippingMax), -CLIP_LIMIT, CLIP_LIMIT);
        clippingMode = readEnum(ClippingMode.class, jo.optString("clippingMode", clippingMode.name()), clippingMode);
        scalingMode = readEnum(ScalingMode.class, jo.optString("scalingMode", scalingMode.name()), scalingMode);
        gamma = Math.clamp(jo.optDouble("gamma", gamma), GAMMA_MIN, GAMMA_MAX);
        beta = Math.clamp(jo.optDouble("beta", beta), BETA_MIN, BETA_MAX);
        alpha = Math.clamp(jo.optDouble("alpha", alpha), ALPHA_MIN, ALPHA_MAX);
        plane = Math.max(0, jo.optInt("plane", plane));
        String readDerived = jo.optString("derived", "");
        derived = readDerived.equals(org.helioviewer.jhv.image.ImageProcessingSettings.OPB) ? readDerived : "";
        subtractBackground = jo.optBoolean("subtractBackground", subtractBackground);
        background = new LascoBackground.Choice(
                readEnum(LascoBackground.Mode.class, jo.optString("backgroundMode", background.mode().name()), background.mode()),
                jo.optString("backgroundFileA", background.fileA()), jo.optString("backgroundFileB", background.fileB()));
        org.json.JSONArray storedPlanes = jo.optJSONArray("planes");
        if (storedPlanes != null) {
            List<String> read = new ArrayList<>(storedPlanes.length());
            for (int i = 0; i < storedPlanes.length(); i++)
                read.add(storedPlanes.optString(i, "Plane " + (i + 1)));
            planes = List.copyOf(read);
        }

        if (!old.equals(createFITSParameters())) {
            notifyFITSListeners();
            onChange.run();
        } else if (oldSampling != sampling || oldFactor != blockFactor || oldFootprint != footprint)
            onChange.run();
    }

    /**
     * A whole saved layer (a session, a snapshot, the scene in a processing record): as fromJson,
     * except that one saved before Pixel sampling existed has no key and reads as Nearest, which is
     * how it was drawn, so an old session or record looks as it was made. Likewise one saved before
     * the footprint filter (plan E) has no "pixelFootprint" and reads as off.
     */
    public void fromSaved(@Nullable JSONObject jo) {
        if (jo == null)
            return;
        if (!jo.has("pixelSampling") && sampling != Sampling.Nearest) {
            sampling = Sampling.Nearest;
            onChange.run();
        }
        if (!jo.has("pixelFootprint") && footprint) {
            footprint = false;
            onChange.run();
        }
        fromJson(jo);
    }

    public void setClippingMin(double value) {
        double newClippingMin = Math.clamp(value, -CLIP_LIMIT, CLIP_LIMIT);
        if (updateClippingMin(newClippingMin) && clippingMode == ClippingMode.Range)
            onChange.run();
    }

    public void setClippingMax(double value) {
        double newClippingMax = Math.clamp(value, -CLIP_LIMIT, CLIP_LIMIT);
        if (updateClippingMax(newClippingMax) && clippingMode == ClippingMode.Range)
            onChange.run();
    }

    public void setClippingMode(ClippingMode newClippingMode) {
        if (clippingMode == newClippingMode)
            return;
        clippingMode = newClippingMode;
        notifyFITSListeners();
        onChange.run();
    }

    public void setScalingMode(ScalingMode newScalingMode) {
        if (scalingMode == newScalingMode)
            return;
        scalingMode = newScalingMode;
        notifyFITSListeners();
        onChange.run();
    }

    public void setGamma(double value) {
        double newGamma = Math.clamp(value, GAMMA_MIN, GAMMA_MAX);
        if (updateGamma(newGamma) && scalingMode == ScalingMode.Gamma)
            onChange.run();
    }

    public void setBeta(double value) {
        double newBeta = Math.clamp(value, BETA_MIN, BETA_MAX);
        if (updateBeta(newBeta) && scalingMode == ScalingMode.Beta)
            onChange.run();
    }

    public void setAlpha(double value) {
        double newAlpha = Math.clamp(value, ALPHA_MIN, ALPHA_MAX);
        if (updateAlpha(newAlpha) && scalingMode == ScalingMode.Alpha)
            onChange.run();
    }

    /** The names of the images a datacube holds, empty when the file is a single image. */
    public List<String> planes() {
        return planes;
    }

    /**
     * Record what the file turned out to hold, and pull a stale plane back into range.
     *
     * <p>Only the names; the plane itself is chosen elsewhere. Notifying is what puts the chooser
     * in the layer's options panel, so this belongs on the EDT like the other setters.
     */
    public void setPlanes(List<String> newPlanes) {
        planes = List.copyOf(newPlanes);
        plane = planes.size() < 2 ? 0 : Math.clamp(plane, 0, planes.size() - 1);
        notifyFITSListeners();
    }

    public static final String OPB = "opB";

    /** A derived channel in place of one plane: "" or {@link #OPB}, which is sqrt(pB^2 + pB'^2) of a PUNCH polarized cube. */
    public void setDerived(String value) {
        String v = OPB.equals(value) ? OPB : "";
        if (derived.equals(v))
            return;
        derived = v;
        notifyFITSListeners();
        onChange.run();
    }

    /** Which image of a datacube to show. A value past the file's last plane decodes plane 0. */
    public void setPlane(int newPlane) {
        if (plane == newPlane)
            return;
        plane = Math.max(0, newPlane);
        notifyFITSListeners();
        onChange.run();
    }

    /**
     * Take a LASCO frame's monthly background off, or show the frame as the archive serves it.
     *
     * <p>The clip set is sampled off the subtracted pixels when a frame's view is built, so the
     * caller re-reads the files after this, as a plane change does.
     */
    public void setSubtractBackground(boolean value) {
        if (subtractBackground == value)
            return;
        subtractBackground = value;
        notifyFITSListeners();
        onChange.run();
    }

    /** Where the background comes from; as for the switch, the caller re-reads the files after this. */
    public void setBackground(LascoBackground.Choice value) {
        if (background.equals(value))
            return;
        background = value;
        notifyFITSListeners();
        onChange.run();
    }

    public void addFITSListener(FITSListener listener) {
        listeners.add(listener);
    }

    private void notifyFITSListeners() {
        fitsParameters = createFITSParameters();
        listeners.forEach(FITSListener::fitsParametersChanged);
    }

    private boolean updateClippingMin(double newClippingMin) {
        if (clippingMin == newClippingMin)
            return false;
        clippingMin = newClippingMin;
        notifyFITSListeners();
        return true;
    }

    private boolean updateClippingMax(double newClippingMax) {
        if (clippingMax == newClippingMax)
            return false;
        clippingMax = newClippingMax;
        notifyFITSListeners();
        return true;
    }

    private boolean updateGamma(double newGamma) {
        if (gamma == newGamma)
            return false;
        gamma = newGamma;
        notifyFITSListeners();
        return true;
    }

    private boolean updateBeta(double newBeta) {
        if (beta == newBeta)
            return false;
        beta = newBeta;
        notifyFITSListeners();
        return true;
    }

    private boolean updateAlpha(double newAlpha) {
        if (alpha == newAlpha)
            return false;
        alpha = newAlpha;
        notifyFITSListeners();
        return true;
    }

    private static <E extends Enum<E>> E readEnum(Class<E> type, String name, E fallback) {
        try {
            return Enum.valueOf(type, name);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** Whether the clip and the scaling are the ones every FITS layer starts with. */
    public boolean isUsualFITSRange() {
        FITSParameters now = fitsParameters, usual = USUAL;
        return now.clippingMode() == usual.clippingMode() && now.scalingMode() == usual.scalingMode()
                && now.gamma() == usual.gamma() && now.beta() == usual.beta() && now.alpha() == usual.alpha();
    }

    private static final FITSParameters USUAL = new ImageProcessingSettings(() -> {}).fitsParameters();

    public ImageProcessingSettings(Runnable _onChange) {
        onChange = _onChange;
    }
}
