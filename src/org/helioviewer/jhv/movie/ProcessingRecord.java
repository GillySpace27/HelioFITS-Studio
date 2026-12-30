package org.helioviewer.jhv.movie;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import javax.annotation.Nullable;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import org.helioviewer.jhv.app.AppInfo;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.image.FilterChain;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.io.SourceIdentity;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.app.state.SessionArchive;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.view.ClipSet;
import org.helioviewer.jhv.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The processing record (hfrecord 1.0, docs/spec/hfrecord-1.schema.json): a sidecar
 * {@code <export file name>.hfrec} (JSON; the older {@code .hfrec.json} name is still read) beside every export that says, per layer, which source
 * frames it read (by SHA-256, with HelioFITS Core's identity when the library has them), every step from
 * decoded file to pixel in the order Studio runs them with the values it used, and the session
 * itself under {@code native.studio_session}, verbatim, which is what a rebuild loads.
 *
 * <p>The step order was read from the code, not assumed:
 * <ol>
 * <li>decode (FITSImage.readData, FITSData.decode): the plane is read out of the cube first
 * (readFlatPixels), then BZERO/BSCALE and, for a SOHO LASCO header, OFFSET subtraction, EXPTIME
 * division and the NRL monthly background (subtractBackground); then one pass clips to the range
 * (HV_DMIN/HV_DMAX from the header when present, else the layer's fixed range, else the clipping
 * mode's bounds) and stretches (convertPixels with normalizedMapping).
 * <li>cpu: a sequence filter runs on those clipped, stretched, unfiltered frames
 * (URIView.frameImage asks for filter None); the per-frame filter (MGN, WOW, RHEF) runs last, on the
 * sequence output when there is one (ComputedView applies wrapped.getFilter() on top) and on the
 * decoded frame otherwise (ImageBuffer.WriteBuffer.finish).
 * <li>gpu (the projection shader, then imageCommon.frag getColor): the geometric masks discard
 * first (clipPlanarMasks and the slit, before getColor), then levels with the radial gain inside
 * fetch(), the difference, sharpen (on the difference), the RHEF Upsilon curve, the colour table,
 * the channel mask (display.color multiplies the table's colour), and opacity and blend in the
 * framebuffer blend.
 * </ol>
 *
 * <p>Everything here is a pure function of the session block, the {@link #live} block read on the
 * event thread at export start, and the end-of-export scene, so ProcessingRecordCheck can build a
 * record with no window and validate it against the schema.
 */
public final class ProcessingRecord {

    /** What a sidecar's name adds to its export's file name. The content is JSON all the same. */
    public static final String SUFFIX = ".hfrec";
    /** The sidecar name Studio wrote before: never written now, read everywhere a sidecar is. */
    public static final String LEGACY_SUFFIX = ".hfrec.json";
    static final String FORMAT = "1.1"; // 1.1 adds environment, output digests, frame_map and reproducibility (additive)
    static final String FORMAT_FITS = "1.0"; // Send to Python records use none of the 1.1 keys
    static final int READER_COMPAT = 1;

    // Copied from GillySpace27.github.io heliosoftware/spec/attribution.json (version 1); the credit
    // line comes from its credits map, per instrument (InstrumentCredit). rhef_citation is null there.
    static final String SUITE_DISCLAIMER = "RHEF output is a visualization, not a calibrated radiance.";
    static final String SUITE_PRODUCT = "heliofits-studio";

    private static final String STATE = "org.helioviewer.jhv.state";
    private static final long SOURCE_WAIT_MS = 120_000; // per file, for a frame still being hashed when the export ends

    /** What the export wrote: the schema's output object, less what is computed from the file. */
    public record Output(String kind, String mediaType, @Nullable Integer width, @Nullable Integer height,
                         @Nullable Integer frames, @Nullable Integer fps, @Nullable String codec, @Nullable Integer bitDepth,
                         boolean displayReferred) {

        JSONObject toJson() {
            JSONObject jo = new JSONObject().put("kind", kind).put("media_type", mediaType);
            if (width != null)
                jo.put("width", width);
            if (height != null)
                jo.put("height", height);
            if (frames != null)
                jo.put("frames", frames);
            if (fps != null)
                jo.put("fps", fps);
            if (codec != null)
                jo.put("codec", codec);
            if (bitDepth != null)
                jo.put("bit_depth", bitDepth);
            if (displayReferred)
                jo.put("colorspace", "sRGB");
            return jo.put("display_referred", displayReferred);
        }
    }

    /** The encoder a movie went through: ffmpeg's version line, the codec's name and its arguments (no paths). */
    public record Encoder(@Nullable String version, String encoder, List<String> arguments) {}

    /**
     * The pixels as handed to the encoder, before any codec, one hfpix/1 digest per frame (the format
     * pyHelioFITS's reproduce reads): SHA-256 over the ASCII header {@code "hfpix/1 <width> <height> <channels>
     * <bit_depth>\n"} then every sample, row-major, channel-interleaved (R G B), each a big-endian unsigned
     * integer of bit_depth bits. The raw dump Studio hands ffmpeg is little-endian at 16 bits, so it is
     * swapped while hashed. The timeline strip is part of the frame. {@code frames} is in output order; a
     * still's one frame is the picture's digest.
     */
    public record Pixels(List<String> frames, @Nullable Encoder encoder) {

        /** The digest of the first frame: output.pixel_sha256 (a movie: of its first frame). */
        public String sha256() {
            return frames.get(0);
        }

        /** Hash a raw dump of whole rgb24 (bytesPerPixel 3) or rgb48le (6) frames; a partial last frame is ignored. */
        static Pixels of(Path raw, int w, int h, int bytesPerPixel, @Nullable Encoder encoder) throws IOException {
            long frameBytes = (long) bytesPerPixel * w * h;
            boolean wide = bytesPerPixel == 6;
            byte[] header = hfpixHeader(w, h, 3, wide ? 16 : 8);
            List<String> frames = new ArrayList<>();
            byte[] buf = new byte[1 << 20]; // even, so a 16-bit sample is never split across two reads
            try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(raw), 1 << 20)) {
                for (long n = Files.size(raw) / frameBytes; n > 0; n--) {
                    MessageDigest md = digest();
                    md.update(header);
                    for (long left = frameBytes; left > 0; ) {
                        int want = (int) Math.min(buf.length, left);
                        int got = in.readNBytes(buf, 0, want);
                        if (got != want)
                            throw new java.io.EOFException("raw dump shorter than its size");
                        if (wide)
                            for (int k = 0; k < got; k += 2) {
                                byte lo = buf[k];
                                buf[k] = buf[k + 1];
                                buf[k + 1] = lo;
                            }
                        md.update(buf, 0, got);
                        left -= got;
                    }
                    frames.add(HexFormat.of().formatHex(md.digest()));
                }
            }
            if (frames.isEmpty())
                throw new IOException("no whole frame in the raw dump");
            return new Pixels(List.copyOf(frames), encoder);
        }

        private static byte[] hfpixHeader(int w, int h, int channels, int bits) {
            return ("hfpix/1 " + w + " " + h + " " + channels + " " + bits + "\n").getBytes(StandardCharsets.US_ASCII);
        }

        /** The hfpix/1 digest of {@code samples} (big-endian, row-major, channel-interleaved), as one frame. */
        public static String hfpix(int w, int h, int channels, int bits, byte[] samples) {
            MessageDigest md = digest();
            md.update(hfpixHeader(w, h, channels, bits));
            md.update(samples);
            return HexFormat.of().formatHex(md.digest());
        }

        private static MessageDigest digest() {
            try {
                return MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private ProcessingRecord() {}

    // ---- the live half, read on the event thread at export start ---------------------------------

    /**
     * What the scene JSON does not hold, per image layer by id: whether it decodes FITS, the
     * display range the frame on screen was actually clipped to, and which of its frames that is.
     * Also the frame block (projection, viewpoint, camera width). Never throws: a part that cannot
     * be read is left out.
     */
    public static JSONObject live() {
        JSONObject layers = new JSONObject();
        Layers.forEachImageLayer(layer -> {
            try {
                layers.put(layer.getId(), liveLayer(layer));
            } catch (RuntimeException e) {
                Log.warn("Processing record: layer state unreadable for " + layer.getName(), e);
            }
        });
        JSONObject live = new JSONObject().put("layers", layers);
        try {
            live.put("frame", Provenance.frame(0, false));
        } catch (RuntimeException e) { // no window, or no map view yet
            Log.warn("Processing record: no frame block", e);
        }
        try {
            String stars = RecordEnvironment.starCatalogSha256();
            if (stars != null)
                live.put("star_catalog_sha256", stars);
        } catch (RuntimeException e) {
            Log.warn("Processing record: star catalogue not hashed", e);
        }
        try {
            live.put("environment", RecordEnvironment.capture());
        } catch (RuntimeException e) {
            Log.warn("Processing record: no environment block", e);
        }
        return live;
    }

    /**
     * Each layer's block factor and footprint width as drawn now, into a {@link #live()} taken earlier. Called at the
     * first captured frame: the live block is taken at export start, before the scene is decoded
     * at the output's size, and Auto's factor depends on that size.
     */
    public static void takeBlockFactors(JSONObject live) {
        JSONObject layers = live.optJSONObject("layers");
        if (layers == null)
            return;
        Layers.forEachImageLayer(layer -> {
            JSONObject jo = layers.optJSONObject(layer.getId());
            if (jo != null)
                jo.put("block_factor", layer.getView().blockFactor()).put("footprint_width", layer.footprintWidth());
        });
    }

    private static JSONObject liveLayer(ImageLayer layer) {
        View view = layer.getView();
        JSONObject jo = new JSONObject().put("fits", view.hasFITS())
                .put("frame", view.getCurrentFrameNumber()).put("frames", view.getMaximumFrameNumber() + 1)
                .put("block_factor", view.blockFactor())
                .put("footprint_width", layer.footprintWidth());
        String creditKey = InstrumentCredit.key(layer);
        if (creditKey != null)
            jo.put("credit_key", creditKey);
        View.ImageData data = layer.getImageData();
        if (data != null && !data.imageBuffer().isBackgroundSubtracted() && !data.imageBuffer().isProvisional())
            jo.put("background_refused", true); // or none asked for; a failed fetch (provisional) is not a refusal
        ImageBuffer.PhysicalScale scale = data == null ? null : data.imageBuffer().physicalScale();
        if (scale != null)
            jo.put("clip", new JSONArray().put(scale.min()).put(scale.max())).put("clip_from", "decoded frame");
        else if (view.hasFITS()) {
            ClipSet.Range r = layer.getProcessingSettings().fitsParameters().clipRange(view.getClipSet());
            if (r != null)
                jo.put("clip", new JSONArray().put(r.lower()).put(r.upper())).put("clip_from", "clipping mode");
        }
        return jo;
    }

    /**
     * How the layer was sampled where it has more source pixels than output pixels (Pixel sampling,
     * plan D). A record without this key was made before the choice existed, by nearest sample;
     * so is a layer whose saved settings lack "pixelSampling".
     */
    static JSONObject pixelSampling(JSONObject params, @Nullable JSONObject live, boolean fits, boolean filtered) {
        boolean block = "BlockMean".equals(params.optString("pixelSampling", "Nearest"));
        JSONObject jo = new JSONObject().put("mode", block ? "block_mean" : "nearest");
        if (!block) // the footprint runs only under Block mean
            return jo.put("footprint", false).put("caveat", "One source pixel per output pixel, the nearest; the others are skipped.");
        int setting = params.optInt("blockFactor", 0);
        jo.put("factor_setting", setting == 0 ? "auto" : setting);
        jo.put("factor", live == null || !live.has("block_factor") ? JSONObject.NULL : live.getInt("block_factor"));
        jo.put("footprint", footprint(params, live));
        if (!fits)
            return jo.put("caveat", "Not a FITS layer: drawn from the decoder's own resolution levels, not block-averaged.");
        return jo.put("units", filtered ? "display" : "physical")
                .put("caveat", "Exact means over factor x factor blocks of the source grid, aligned at its first pixel; a block with"
                        + " fewer than half its pixels valid is missing. " + (filtered
                        ? "The filter ran on the full grid first and its output was averaged; there a missing pixel counts as 0,"
                        + " the decoder's value for it in display units."
                        : "Averaged in the data's units, before clipping and stretch.")
                        + " factor is the first exported frame's; Auto picks it from the output's size.");
    }

    /**
     * The footprint filter (plan E) under Block mean: false when it was off (or the layer is
     * categorical, whose values are never averaged), else what the shader ran. A record without the
     * key was made before the filter existed, and no footprint ran.
     */
    private static Object footprint(JSONObject params, @Nullable JSONObject live) {
        double width = live != null && live.has("footprint_width") ? live.getDouble("footprint_width")
                : params.optBoolean("pixelFootprint", false) ? org.helioviewer.jhv.image.ImageProcessingSettings.FOOTPRINT_WIDTH : 0;
        if (!(width > 0))
            return false;
        return new JSONObject().put("method", "deforest_2004")
                .put("kernel", "gaussian").put("kernel_width", Math.round(width * 1000) / 1000.)
                .put("sample_region_width", 4).put("boundary", "ignore").put("full_from", 1.25).put("max_radius_texels", 512)
                .put("cut_output_pixels", 2.5).put("max_samples", 512)
                .put("units", "display")
                .put("reference", "DeForest 2004, Sol. Phys. 219, 3-23, doi:10.1023/B:SOLA.0000021743.24248.b0;"
                        + " kernel and region as reproject.adaptive (Gaussian)")
                .put("caveat", "Each output pixel is a Gaussian-weighted mean of the texels around it, the weights set by the local"
                        + " map from output pixels to texels with its singular values padded to at least 1. Applied to the decoded,"
                        + " stretched texture (after any block mean), so averaged in display units. Where the map magnifies"
                        + " the nearest texel is drawn, and the footprint takes over linearly as its largest singular value goes"
                        + " from 1 to full_from. Texels more than cut_output_pixels from the sample point, measured through that"
                        + " map, are left out; where more than max_samples are left inside, evenly spaced ones are used. The"
                        + " nearest texel is also drawn across a wrapped seam, past max_radius_texels, and past 8 texels in the"
                        + " pixels that straddle the solar limb.");
    }

    // ---- the record ------------------------------------------------------------------------------

    /**
     * The record for one export. {@code session} is Provenance.session() at export start,
     * {@code live} is {@link #live()} at the same moment, {@code endScene} the portable scene at
     * the end (null for a still), {@code identify} gives a local file's identity. {@code home} puts
     * the session's "~" back to find the files; nothing written holds it.
     */
    static JSONObject build(JSONObject session, JSONObject live, @Nullable JSONObject endScene, Output output,
                            @Nullable String fileName, @Nullable String sha256, String home,
                            Function<URI, SourceIdentity.Entry> identify, String recordId) {
        return build(session, live, endScene, output, fileName, sha256, home, identify, recordId, null);
    }

    /** As above; {@code frameMap} is RecordFrameMap.toJson() for a movie or series (null for none). */
    static JSONObject build(JSONObject session, JSONObject live, @Nullable JSONObject endScene, Output output,
                            @Nullable String fileName, @Nullable String sha256, String home,
                            Function<URI, SourceIdentity.Entry> identify, String recordId, @Nullable JSONObject frameMap) {
        JSONObject portable = session.optJSONObject("scene");
        JSONObject state = portable == null ? new JSONObject() : portable.optJSONObject(STATE);
        if (state == null)
            state = new JSONObject();
        JSONObject realScene = Provenance.scene(session, home);
        JSONObject realState = realScene == null ? null : realScene.optJSONObject(STATE);
        JSONArray realLayers = realState == null ? null : realState.optJSONArray("imageLayers");
        JSONObject endState = endScene == null ? null : endScene.optJSONObject(STATE);
        boolean movie = !"still".equals(output.kind()) && !"fits_data".equals(output.kind());

        JSONObject out = output.toJson();
        if (fileName != null)
            out.put("file_name", fileName);
        out.put("sha256", sha256 == null ? JSONObject.NULL : sha256);

        JSONObject record = new JSONObject()
                .put("hfrecord", FORMAT)
                .put("reader_compat", READER_COMPAT)
                .put("record_id", recordId)
                .put("created", session.optString("created"))
                .put("producer", producer(session))
                .put("output", out);

        Map<String, List<String>> automation = automationByLayer(state);
        JSONObject compare = state.optJSONObject("compare");
        JSONArray layers = new JSONArray();
        Set<String> caveats = new LinkedHashSet<>();
        boolean anyRhef = false, changed = false;
        List<String> creditKeys = new ArrayList<>();
        JSONArray scenes = state.optJSONArray("imageLayers");
        if (scenes != null)
            for (int i = 0; i < scenes.length(); i++) {
                JSONObject layer = scenes.optJSONObject(i);
                if (layer == null)
                    continue;
                JSONObject real = realLayers == null ? null : realLayers.optJSONObject(i);
                String id = layer.optString("id", "layer-" + i);
                JSONObject liveLayer = live.optJSONObject("layers") == null ? null : live.getJSONObject("layers").optJSONObject(id);
                JSONObject endLayer = endState == null ? null : byId(endState.optJSONArray("imageLayers"), id);
                LayerOut lo = layer(layer, real, liveLayer, endLayer, movie ? automation.getOrDefault(id, List.of()) : List.of(),
                        compare, identify, caveats);
                if (liveLayer != null && liveLayer.has("credit_key") && layer.optBoolean("enabled", true))
                    creditKeys.add(liveLayer.getString("credit_key"));
                anyRhef |= lo.rhef;
                changed |= lo.changed;
                layers.put(lo.json);
            }
        if (endState != null && !java.util.Objects.equals(String.valueOf(state.optJSONObject("compare")), String.valueOf(endState.optJSONObject("compare"))))
            changed = true;
        record.put("layers", layers);
        record.put("scene", scene(state, live, compare, movie, endState));

        if (anyRhef)
            caveats.add(SUITE_DISCLAIMER);
        if (output.displayReferred())
            caveats.add("Display-referred render: pixel values are colours, not measured quantities.");
        if (session.optBoolean("dirty"))
            caveats.add("Made by a build with uncommitted changes: a rebuild is not guaranteed.");
        record.put("caveats", new JSONArray(caveats));
        JSONArray citations = new JSONArray().put(Provenance.JHV_CITATION);
        if (anyRhef)
            citations.put(Provenance.RHEF_CITATION);
        record.put("citations", citations);
        record.put("provenance", suite(session, state, endState, movie, layers, InstrumentCredit.line(creditKeys)));
        record.put("snapshot", new JSONObject().put("taken", "export_start").put("changed_during_export", changed));
        JSONObject env = live.optJSONObject("environment");
        if (env != null)
            record.put("environment", environment(env, output));
        record.put("inputs_external", inputsExternal(state, live, layers));
        List<String> reasons = new ArrayList<>();
        if ("exr_series".equals(output.kind()))
            reasons.add("No pixel digest is taken of an EXR series, so a replay cannot be checked pixel for pixel.");
        Map<String, List<String>> uriLists = new java.util.HashMap<>();
        if (scenes != null && realLayers != null)
            for (int i = 0; i < scenes.length(); i++) {
                JSONObject rl = realLayers.optJSONObject(i), sl = scenes.optJSONObject(i);
                JSONObject rd = rl == null ? null : rl.optJSONObject("data");
                JSONArray ru = rd == null ? null : rd.optJSONArray("uris");
                if (sl != null && ru != null)
                    uriLists.put(sl.optString("id", "layer-" + i), ru.toList().stream().map(String::valueOf).toList());
            }
        JSONObject map = movie ? frameMap(frameMap, layers, uriLists, output, reasons) : null;
        if (map != null)
            record.put("frame_map", map);
        record.put("reproducibility", reproducibility(record, record.optJSONObject("environment"), reasons));
        record.put("native", new JSONObject().put("studio_session", session));
        record.put("summary", summary(record));
        return record;
    }

    /**
     * The record's environment: the captured block, with the display reduced to what decides the picture:
     * whether the shader dithered (the setting, unless a deep canvas or a deeper-than-8-bit capture skips it) and
     * whether the capture was deeper than 8 bits.
     */
    private static JSONObject environment(JSONObject captured, Output output) {
        JSONObject env = new JSONObject(captured.toString());
        JSONObject display = env.optJSONObject("display");
        boolean deepCapture = output.bitDepth() != null && output.bitDepth() > 8;
        boolean dither = display != null && display.optBoolean("dither_enabled", true) && !display.optBoolean("deep_canvas") && !deepCapture;
        env.put("display", new JSONObject().put("dither", dither).put("high_bit_depth_capture", deepCapture));
        return env;
    }

    /**
     * The record's frame_map for a movie or series: for each enabled layer, per output frame, the index into the
     * layer's sources of the file it showed (null when it showed nothing). {@code captured} holds each frame's key, the
     * URI of its file; the index is where that URI sits in the layer's list. Kept only for a layer whose sources are
     * that list one for one (none unidentified), whose every key is found there, and only when the map covers every
     * output frame; otherwise the reason goes to {@code reasons}.
     */
    @Nullable
    private static JSONObject frameMap(@Nullable JSONObject captured, JSONArray layers, Map<String, List<String>> uriLists,
                                       Output output, List<String> reasons) {
        JSONArray times = captured == null ? null : captured.optJSONArray("times");
        JSONObject by = captured == null ? null : captured.optJSONObject("by_layer_key");
        if (times == null || by == null || times.isEmpty() || (output.frames() != null && output.frames() != times.length())) {
            reasons.add("No frame map: which source each output frame showed was not recorded, so only the whole range can be replayed.");
            return null;
        }
        JSONObject kept = new JSONObject();
        for (Object o : layers) {
            if (!(o instanceof JSONObject l) || !l.optBoolean("enabled", true) || !by.has(l.optString("id")))
                continue;
            String id = l.getString("id");
            JSONArray sources = l.optJSONArray("sources");
            List<String> uris = uriLists.get(id);
            JSONArray keys = by.getJSONArray(id);
            JSONArray column = new JSONArray();
            boolean ok = sources != null && uris != null && !l.has("source_count") && sources.length() == uris.size() && keys.length() == times.length();
            for (int k = 0; ok && k < keys.length(); k++) {
                if (keys.isNull(k)) {
                    column.put(JSONObject.NULL);
                    continue;
                }
                int index = uris.indexOf(keys.getString(k));
                ok = index >= 0;
                column.put(index);
            }
            if (!ok) {
                reasons.add("Frame map omits layer \"" + l.optString("name") + "\": its frames could not all be matched to identified source files.");
                continue;
            }
            kept.put(id, column);
        }
        return kept.isEmpty() ? null : new JSONObject().put("times", times).put("by_layer", kept);
    }

    /** Layer kinds that draw the same from the same build and scene; any other overlay is declared, not claimed. */
    private static final Set<String> BUILT_IN_OVERLAYS = Set.of("GridLayer", "FOVLayer", "TimestampLayer", "Colorbar",
            "MiniviewLayer", "ViewpointLayer");

    private static JSONObject external(String kind, String name, @Nullable String version, @Nullable String sha256, boolean pinned, String caveat) {
        JSONObject jo = new JSONObject().put("kind", kind).put("name", name);
        if (version != null)
            jo.put("version", version);
        return jo.put("sha256", sha256 == null ? JSONObject.NULL : sha256).put("source_url", JSONObject.NULL).put("pinned", pinned).put("caveat", caveat);
    }

    /**
     * Inputs besides the layers' source files that shaped the picture (the schema's inputs_external), each pinned by
     * a hash or declared as not pinned. Read from the scene and from {@code live}: the Hipparcos star file is hashed
     * where the export starts ({@code live.star_catalog_sha256}). Nothing is claimed for a layer kind this code does not know.
     */
    private static JSONArray inputsExternal(JSONObject state, JSONObject live, JSONArray layers) {
        JSONArray list = new JSONArray();
        JSONArray others = state.optJSONArray("layers");
        if (others != null)
            for (Object o : others)
                if (o instanceof JSONObject l && l.optBoolean("enabled", true)) {
                    String cls = l.optString("className");
                    String simple = cls.substring(cls.lastIndexOf('.') + 1);
                    String name = l.optString("name");
                    if ("StarLayer".equals(simple)) {
                        String sha = live.optString("star_catalog_sha256", null);
                        list.put(external("star_catalog", "hipparcos", "v9", sha, sha != null,
                                "Downloaded from ESA to this computer, not shipped with Studio; the hash is of the cached file"
                                        + (sha == null ? ", which could not be read when the export started." : ".")));
                    } else if ("ModelLayer".equals(simple))
                        list.put(external("model", name, null, null, false, "The model file is not hashed in this record."));
                    else if (!simple.isEmpty() && !BUILT_IN_OVERLAYS.contains(simple))
                        list.put(external("other", name + " (" + simple + ")", null, null, false, "Not pinned by content: a model file or a live feed can differ between runs."));
                }
        for (Object o : layers)
            if (o instanceof JSONObject l && l.optBoolean("enabled", true) && hasStep(l, "instrument_correction")) {
                JSONArray own = ownBackgroundFiles(l);
                if (own == null)
                    list.put(external("background", l.optString("name") + ": NRL monthly background", null, null, false,
                            "Fetched when the frame was decoded; the array used is not hashed in this record."));
                else
                    for (Object f : own) {
                        JSONObject file = (JSONObject) f;
                        String sha = file.isNull("sha256") ? null : file.getString("sha256");
                        list.put(external("background", l.optString("name") + ": " + file.getString("name"), null, sha, sha != null,
                                sha == null ? "The background file could not be read when the record was made." : "Pinned by SHA-256; the file is not inside this record."));
                    }
            }
        return list;
    }

    /**
     * The background step for a chosen source: a file, a dated pair, a set built from the movie or an archive's monthly
     * image, taken off in the frame's own values (LASCO in DN per second). Each file is pinned by its SHA-256 (a set by the hash of its files' hashes), so a replay can
     * say whether it has the same one; the files are not inside the record. Null when nothing is taken off,
     * and for LASCO's automatic background, which has a step of its own.
     */
    @Nullable
    private static JSONObject backgroundStep(JSONObject p, @Nullable JSONObject fitsRequest) {
        String mode = p.optString("backgroundMode");
        if (!p.optBoolean("subtractBackground"))
            return null;
        boolean lasco = fitsRequest != null && "LASCO".equals(fitsRequest.optString("archive"));
        if ("ARCHIVE".equals(mode) && !lasco)
            return step("instrument_correction", "decode", new JSONObject().put("mode", mode)
                    .put("background", "NRL STEREO monthly minimum background, scaled to the frame's exposure, binning and bias"))
                    .put("automatic", false).put("implementation", "hfstudio-java")
                    .put("caveat", "Raw COR1 and COR2 frames only, blended by date between the two monthly images around the frame; a frame whose"
                            + " background could not be fetched is shown uncorrected.");
        if (!List.of("LOCAL_FILE", "LOCAL_PAIR", "MOVIE_SERIES").contains(mode) || p.optString("backgroundFileA").isEmpty())
            return null;
        JSONArray files = new JSONArray();
        JSONObject params = new JSONObject().put("background", lasco ? "taken off in DN per second" : "taken off in the frame's own values").put("mode", mode).put("files", files);
        if ("MOVIE_SERIES".equals(mode)) {
            File manifest = new File(p.getString("backgroundFileA"));
            List<String> hashes = new ArrayList<>();
            try {
                JSONObject json = new JSONObject(Files.readString(manifest.toPath(), StandardCharsets.UTF_8));
                params.put("recipe", json.optJSONObject("recipe") == null ? JSONObject.NULL : json.getJSONObject("recipe"));
                hashes.add(fileSha256(manifest));
                for (Object e : json.getJSONArray("entries"))
                    hashes.add(fileSha256(new File(manifest.getParentFile(), ((JSONObject) e).getString("file"))));
                files.put(new JSONObject().put("name", manifest.getName()).put("sha256", setHash(hashes)));
            } catch (IOException | RuntimeException e) {
                files.put(new JSONObject().put("name", manifest.getName()).put("sha256", JSONObject.NULL));
            }
        } else {
            for (String key : new String[]{"backgroundFileA", "backgroundFileB"}) {
                String path = p.optString(key);
                if (path.isEmpty())
                    continue;
                String sha = null;
                try {
                    sha = fileSha256(new File(path));
                } catch (IOException | RuntimeException ignored) {
                    // moved or unreadable: recorded as not pinned
                }
                files.put(new JSONObject().put("name", new File(path).getName()).put("sha256", sha == null ? JSONObject.NULL : sha));
            }
        }
        return step("instrument_correction", "decode", params).put("automatic", false).put("implementation", "hfstudio-java")
                .put("caveat", (lasco ? "Subtracted from (BZERO + raw x BSCALE - OFFSET) / EXPTIME;" : "Subtracted from BZERO + raw x BSCALE in the frame's own units, with no exposure normalization;")
                        + " a pair is blended by"
                        + " date and a set by the two centres around the frame's time (principal components: the mean plus components, weighted at the frame's time). The background files are pinned by hash and are not inside this record.");
    }

    private static String fileSha256(File file) throws IOException {
        try (java.io.InputStream in = Files.newInputStream(file.toPath())) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; )
                md.update(buf, 0, n);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The files of a layer's own-background step, or null when its correction is NRL's. */
    @Nullable
    private static JSONArray ownBackgroundFiles(JSONObject layer) {
        for (Object s : layer.optJSONArray("steps") == null ? new JSONArray() : layer.getJSONArray("steps"))
            if (s instanceof JSONObject so && "instrument_correction".equals(so.optString("op")) && so.optJSONObject("params") != null
                    && so.getJSONObject("params").optJSONArray("files") != null)
                return so.getJSONObject("params").getJSONArray("files");
        return null;
    }

    private static boolean hasStep(JSONObject layer, String op) {
        for (Object s : layer.optJSONArray("steps") == null ? new JSONArray() : layer.getJSONArray("steps"))
            if (s instanceof JSONObject so && op.equals(so.optString("op")))
                return true;
        return false;
    }

    /**
     * The record's own verdict on a replay (hfrecord 1.1 "reproducibility"): exact_replay_possible is true only
     * when nothing in {@code reasons} stands in the way. It is a statement about the record's inputs, never a
     * promise about another machine's pixels.
     */
    private static JSONObject reproducibility(JSONObject record, JSONObject env, List<String> reasons) {
        List<String> all = new ArrayList<>(reasons);
        JSONObject producer = record.getJSONObject("producer");
        if (producer.optBoolean("dirty"))
            all.add("Made by a build with uncommitted changes: the build cannot be recovered from its commit.");
        if (record.getJSONObject("snapshot").optBoolean("changed_during_export"))
            all.add("The scene changed during the export; the record holds the scene at export start.");
        if (env == null)
            all.add("No environment block: the GPU, the operating system and the display settings are not recorded.");
        else if (env.getJSONObject("display").optBoolean("dither"))
            all.add("The shader dithered this render (a hash of the pixel coordinate): it repeats exactly only at the same output size on the same GPU.");
        int pending = 0;
        for (Object o : record.getJSONArray("layers")) {
            if (!(o instanceof JSONObject l) || !l.optBoolean("enabled", true))
                continue;
            String name = l.optString("name");
            String kind = l.getJSONObject("source_spec").optString("kind");
            if ("helioviewer_api".equals(kind))
                all.add("Layer \"" + name + "\" is a Helioviewer image: the server reprocesses it and there is no source file.");
            if (l.has("source_count")) {
                pending += Math.max(0, l.getInt("source_count") - l.getJSONArray("sources").length());
                all.add("Layer \"" + name + "\": some source frames were not identified when the export ended.");
            } else if (l.getJSONArray("sources").isEmpty() && !"helioviewer_api".equals(kind))
                all.add("Layer \"" + name + "\" has no identified source files.");
            else
                for (Object s : l.getJSONArray("sources"))
                    if (s instanceof JSONObject so && !so.has("sha256")) {
                        all.add("Layer \"" + name + "\" is read from a URL and is not pinned by a hash.");
                        break;
                    }
        }
        for (Object o : record.getJSONArray("inputs_external"))
            if (o instanceof JSONObject in && !in.optBoolean("pinned"))
                all.add("Input \"" + in.optString("name") + "\" (" + in.optString("kind") + ") is not pinned: " + in.optString("caveat"));
        return new JSONObject().put("exact_replay_possible", all.isEmpty()).put("reasons", new JSONArray(all)).put("frames_pending", pending);
    }

    /** The content hash of a PNG keeping only its signature and the IHDR, PLTE, tRNS, IDAT and IEND chunks, in file order. */
    @Nullable
    static String pngContentSha256(Path png) throws IOException {
        byte[] b = Files.readAllBytes(png);
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        if (b.length < 8 || !java.util.Arrays.equals(java.util.Arrays.copyOf(b, 8), sig))
            return null;
        MessageDigest md = Pixels.digest();
        md.update(b, 0, 8);
        for (int p = 8; p + 12 <= b.length; ) {
            long len = (b[p] & 0xFFL) << 24 | (b[p + 1] & 0xFFL) << 16 | (b[p + 2] & 0xFFL) << 8 | (b[p + 3] & 0xFFL);
            if (len < 0 || p + 12 + len > b.length)
                return null; // truncated
            String type = new String(b, p + 4, 4, StandardCharsets.ISO_8859_1);
            if (Set.of("IHDR", "PLTE", "tRNS", "IDAT", "IEND").contains(type))
                md.update(b, p, (int) (12 + len));
            p += (int) (12 + len);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /**
     * Put the digests into a sidecar's output (a record from build()/prepare(); never an embedded copy, which
     * cannot hold its own picture's hash): pixel_sha256 (the first frame's hfpix/1 digest), frame_digests for a
     * movie or series, content_sha256 (a PNG still; null for a movie), and the encoder for a movie. With no pixels
     * the record says so and gives up the claim of an exact replay.
     */
    static void addPixels(JSONObject record, @Nullable Pixels pixels, @Nullable Path export) {
        JSONObject out = record.getJSONObject("output");
        JSONObject repro = record.optJSONObject("reproducibility");
        String kind = out.optString("kind");
        if (pixels == null) {
            if (repro != null && !"fits_data".equals(kind) && !"exr_series".equals(kind)) {
                repro.getJSONArray("reasons").put("No pixel digest could be taken for this output, so a replay cannot be checked pixel for pixel.");
                repro.put("exact_replay_possible", false);
            }
            return;
        }
        out.put("pixel_sha256", pixels.sha256());
        if ("movie".equals(kind) || "frame_series".equals(kind)) {
            out.put("frame_digests", new JSONArray(pixels.frames()));
            if ("movie".equals(kind))
                out.put("content_sha256", JSONObject.NULL);
        }
        try {
            if ("still".equals(kind) && export != null && Files.isRegularFile(export)
                    && export.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png")) {
                String content = pngContentSha256(export);
                if (content != null)
                    out.put("content_sha256", content);
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record: content hash not made for " + export, e);
        }
        Encoder enc = pixels.encoder();
        if (enc != null && record.optJSONObject("environment") != null) {
            JSONObject ff = new JSONObject().put("encoder", enc.encoder()).put("arguments", new JSONArray(enc.arguments()));
            if (enc.version() != null)
                ff.put("version", enc.version());
            record.getJSONObject("environment").put("ffmpeg", ff);
        }
    }

    private record LayerOut(JSONObject json, boolean rhef, boolean changed) {}

    private static LayerOut layer(JSONObject layer, @Nullable JSONObject real, @Nullable JSONObject live, @Nullable JSONObject end,
                                  List<String> tracks, @Nullable JSONObject compare,
                                  Function<URI, SourceIdentity.Entry> identify, Set<String> caveats) {
        JSONObject data = layer.optJSONObject("data");
        if (data == null)
            data = new JSONObject();
        JSONObject p = data.optJSONObject("imageParams");
        if (p == null)
            p = new JSONObject();
        String id = layer.optString("id");
        JSONObject jo = new JSONObject().put("id", id).put("name", layer.optString("name")).put("enabled", layer.optBoolean("enabled", true));

        // -- sources, from the real (home restored) URIs; only identities are written
        JSONArray sources = new JSONArray();
        List<String> hashes = new ArrayList<>();
        JSONObject dataset = null;
        int pending = 0;
        JSONArray uris = real == null || real.optJSONObject("data") == null ? null : real.getJSONObject("data").optJSONArray("uris");
        if (uris != null)
            for (Object o : uris) {
                if (!(o instanceof String u))
                    continue;
                if (!u.startsWith("file:")) {
                    sources.put(new JSONObject().put("source_url", u));
                    continue;
                }
                SourceIdentity.Entry e = null;
                try {
                    e = identify.apply(new URI(u));
                } catch (URISyntaxException ignored) {
                    // not a URI after all: counted as not identified below
                }
                if (e == null) {
                    pending++;
                    continue;
                }
                JSONObject s = new JSONObject().put("sha256", e.sha256()).put("size", e.size()).put("source_url", JSONObject.NULL)
                        .put("in_library", e.library() != null);
                if (e.library() != null) {
                    if (e.library().obsKey() != null)
                        s.put("heliad_obs_key", e.library().obsKey());
                    s.put("file_version", e.library().fileVersion() == null ? JSONObject.NULL : e.library().fileVersion());
                    if (e.library().dateObs() != null)
                        s.put("date_obs", e.library().dateObs());
                    if (dataset == null) {
                        dataset = new JSONObject().put("dataset_key", e.library().datasetKey());
                        if (e.library().label() != null)
                            dataset.put("label", e.library().label());
                        if (e.library().datasetUid() != null)
                            dataset.put("dataset_uid", e.library().datasetUid());
                    }
                }
                sources.put(s);
                hashes.add(e.sha256());
            }
        if (pending > 0) {
            jo.put("source_count", sources.length() + pending);
            caveats.add("Some local source frames could not be identified when the export ended (unreadable or moved); see source_count.");
        }
        jo.put("sources", sources);
        if (!hashes.isEmpty() && hashes.size() == sources.length() && pending == 0)
            jo.put("source_set_sha256", setHash(hashes));
        if (dataset != null)
            jo.put("dataset", dataset);
        JSONObject spec;
        if (data.optJSONObject("APIRequest") != null) {
            spec = new JSONObject().put("kind", "helioviewer_api").put("request", data.getJSONObject("APIRequest"));
            caveats.add("A Helioviewer layer has no source file: a rebuild cannot promise the same pixels.");
        } else if (data.optJSONObject("fitsRequest") != null)
            spec = new JSONObject().put("kind", "fits_request").put("request", data.getJSONObject("fitsRequest"));
        else if (dataset != null)
            spec = new JSONObject().put("kind", "heliad_library");
        else if (!hashes.isEmpty())
            spec = new JSONObject().put("kind", "local_files");
        else
            spec = new JSONObject().put("kind", "uri_list");
        jo.put("source_spec", spec);

        // -- steps, in the order the code runs them (see the class comment)
        boolean fits = live == null || live.optBoolean("fits", true);
        String filter = data.optString("filter", "None");
        jo.put("pixel_sampling", pixelSampling(p, live, fits, !"None".equals(filter)));
        FilterChain chain = "None".equals(filter) ? FilterChain.EMPTY : FilterChain.fromJson(data.optJSONArray("filterChain"));
        boolean rhef = "RHEF".equals(filter) || chain.stages().stream().anyMatch(s -> s.type() == ImageFilter.Type.RHEF && s.strength() > 0);
        JSONArray steps = new JSONArray();
        if (fits) {
            JSONObject selectPlane = step("select_plane", "decode", params(p, "plane", "planes", "derived"));
            if ("opB".equals(p.optString("derived")))
                selectPlane.put("caveat", "opB = sqrt(Polar_pB^2 + Polar_pBp^2), planes found by OBSLAYR name");
            steps.put(selectPlane);
            JSONObject fr = data.optJSONObject("fitsRequest");
            JSONObject own = backgroundStep(p, fr);
            if (own == null && fr != null && "LASCO".equals(fr.optString("archive")))
                steps.put(step("instrument_correction", "decode", new JSONObject().put("OFFSET", "subtracted").put("EXPTIME", "divided")
                        .put("background", "NRL monthly background subtracted"))
                        .put("automatic", true).put("implementation", "hfstudio-java")
                        .put("caveat", "Applied by the decoder to frames whose header is SOHO LASCO (FITSImage.subtractBackground); a frame whose"
                                + " background could not be fetched is shown uncorrected. Result in DN per second."));
            if (own != null && (live == null || !live.optBoolean("background_refused"))) // refused: the frames are as served
                steps.put(own);
            if (data.has("lascoPointing"))
                steps.put(step("pointing", "decode", new JSONObject().put("lascoPointing", "lent from a header probe")
                        .put("lascoPointingComplete", data.opt("lascoPointingComplete") == null ? JSONObject.NULL : data.opt("lascoPointingComplete")))
                        .put("automatic", true));
            JSONObject clip = step("clip", "decode", params(p, "clippingMode", "clippingMin", "clippingMax"));
            JSONObject resolved = new JSONObject();
            JSONArray used = live == null ? null : live.optJSONArray("clip");
            JSONArray fixed = data.optJSONArray("fixedRange");
            if (used != null && used.length() == 2) {
                resolved.put("low", used.getDouble(0)).put("high", used.getDouble(1));
                resolved.put("from", live.optString("clip_from"));
            } else {
                resolved.put("low", JSONObject.NULL).put("high", JSONObject.NULL);
            }
            if (fixed != null)
                resolved.put("fixedRange", fixed);
            clip.put("resolved", resolved);
            String mode = p.optString("clippingMode", "Percentile05");
            clip.put("caveat", (fixed != null ? "A fixed range shared by every frame overrides the clipping mode. "
                    : "Range".equals(mode) ? "" : mode + " ignores clippingMin/Max; the bounds come from the data. ")
                    + "A header with HV_DMIN/HV_DMAX overrides both. resolved holds the bounds of the frame on screen at export start.");
            steps.put(clip);
            String scaling = p.optString("scalingMode", "Gamma");
            String key = switch (scaling) {
                case "Beta" -> "beta";
                case "Alpha" -> "alpha";
                default -> "gamma";
            };
            steps.put(step("stretch", "decode", params(p, "scalingMode", key)).put("algorithm", scaling).put("implementation", "hfstudio-java"));
        }
        if (data.optJSONObject("sequence") != null)
            steps.put(step("sequence_filter", "cpu", new JSONObject().put("sequence", data.getJSONObject("sequence")))
                    .put("implementation", "hfstudio-java")
                    .put("caveat", "Computed over every frame of the layer from the clipped, stretched, unfiltered frames."));
        if (!"None".equals(filter)) {
            JSONObject f = step("image_filter", "cpu", new JSONObject().put("filter", filter)).put("algorithm", filter).put("implementation", "hfstudio-java");
            if ("RHEF".equals(filter)) {
                f.put("citation", Provenance.RHEF_CITATION).put("caveat", Provenance.RHEF_CAVEAT)
                        .put("stamp", Provenance.rhefStampLine(p));
            }
            if (!chain.isEmpty()) {
                // Everything needed to run the chain again: the order is the step order, each strength is in its
                // params, and the settings that change the arithmetic are named here on the first stage.
                f.put("chain", new JSONObject()
                        .put("blend", "y_i = (1 - w_i) * y_(i-1) + w_i * F_i(y_(i-1)); stage 1 is F_1(x) at full strength, x the clipped and stretched frame")
                        .put("stages", chain.size() + 1)
                        .put("max_stages", FilterChain.maxStages())
                        .put("intermediates", "float32")
                        .put("rhef_input", "float".equalsIgnoreCase(System.getProperty(ImageFilter.RHEF_INPUT_PROPERTY, "half")) ? "float32 (sort path)" : "float16 (histogram path)")
                        .put("final_buffer", "float16, clamped to [0, 1]"));
            }
            steps.put(f);
            for (int i = 0; i < chain.size(); i++) {
                FilterChain.Stage st = chain.stages().get(i);
                String name = st.type().name();
                JSONObject cs = step("image_filter", "cpu", new JSONObject().put("filter", name).put("strength", FilterChain.exact(st.strength()))
                        .put("chain_index", i + 1)).put("algorithm", name).put("implementation", "hfstudio-java");
                cs.put("formula", "y = (1 - " + st.strength() + ") * y_prev + " + st.strength() + " * " + name + "(y_prev)");
                if (st.type() == ImageFilter.Type.RHEF && st.strength() > 0) {
                    cs.put("citation", Provenance.RHEF_CITATION).put("caveat", Provenance.RHEF_CAVEAT)
                            .put("stamp", Provenance.rhefStampLine(p));
                }
                steps.put(cs);
            }
        }
        steps.put(step("geometric_mask", "gpu", params(p, "innerMask", "outerMask", "slitLeft", "slitRight", "sectorCenter", "sectorWidth")));
        steps.put(step("levels", "gpu", params(p, "brightOffset", "brightScale")));
        steps.put(step("radial_gain", "gpu", params(p, "enhanced")));
        JSONObject diff = step("difference", "gpu", params(p, "differenceMode", "differenceDelay"));
        String dm = p.optString("differenceMode", "None");
        if ("Running".equals(dm))
            diff.put("reference", new JSONObject().put("kind", "running").put("source_index", JSONObject.NULL).put("layer_id", JSONObject.NULL));
        if ("Running".equals(dm) && p.optInt("differenceDelay", 1) > 1)
            diff.put("caveat", "Running reads the frame " + p.optInt("differenceDelay", 1)
                    + " back in playback order; display values, not physical.");
        else if ("Base".equals(dm))
            diff.put("reference", new JSONObject().put("kind", "base").put("source_index", 0).put("layer_id", JSONObject.NULL))
                    .put("caveat", "Base is the layer's first frame (ImageLayer: the frame at the view's first time).");
        if (compare != null && "Difference".equals(compare.optString("mode")) && id.equals(compare.optString("a")))
            diff.put("reference", new JSONObject().put("kind", "compare").put("source_index", JSONObject.NULL)
                    .put("layer_id", compare.optString("b", null) == null ? JSONObject.NULL : compare.getString("b")))
                    .put("caveat", "Compare Difference: this layer minus layer_id in physical units, each stretch undone (CompareDifference).");
        steps.put(diff);
        steps.put(step("sharpen", "gpu", params(p, "sharpen")));
        double ul = p.optDouble("upsilonLow", 1), uh = p.optDouble("upsilonHigh", 1);
        if (ul != 1 || uh != 1)
            steps.put(step("rhef_upsilon", "gpu", params(p, "upsilonLow", "upsilonHigh")).put("algorithm", "RHEF").put("implementation", "hfstudio-glsl")
                    .put("citation", "Gilly & Cranmer (2025), Eq. 2 (as cited in imageCommon.frag)"));
        steps.put(step("colormap", "gpu", params(p, "lut", "invert")));
        steps.put(step("channel_mask", "gpu", params(p, "color")));
        steps.put(step("opacity_blend", "gpu", params(p, "opacity", "blend")));

        // -- what moved during the export: automation tracks, and settings changed while recording
        boolean changed = false;
        Map<String, List<String>> byStep = new LinkedHashMap<>();
        for (String t : tracks)
            byStep.computeIfAbsent(opOf(t.substring(t.lastIndexOf('/') + 1)), k -> new ArrayList<>()).add(t);
        Set<String> userChanged = new LinkedHashSet<>();
        if (end != null) {
            JSONObject ed = end.optJSONObject("data");
            JSONObject ep = ed == null ? null : ed.optJSONObject("imageParams");
            Set<String> automated = new java.util.HashSet<>();
            for (String t : tracks)
                automated.add(t.substring(t.lastIndexOf('/') + 1));
            if (ep != null)
                for (String k : p.keySet())
                    if (!automated.contains(k) && !String.valueOf(p.opt(k)).equals(String.valueOf(ep.opt(k))))
                        userChanged.add(k);
            boolean filterMoved = ed != null && (!data.optString("filter").equals(ed.optString("filter"))
                    || !FilterChain.fromJson(data.optJSONArray("filterChain")).equals(FilterChain.fromJson(ed.optJSONArray("filterChain"))));
            if (ed != null && (filterMoved
                    || !String.valueOf(data.optJSONObject("sequence")).equals(String.valueOf(ed.optJSONObject("sequence")))))
                userChanged.add(filterMoved ? "filter" : "sequence");
            changed = !userChanged.isEmpty();
        }
        for (int i = 0; i < steps.length(); i++) {
            JSONObject s = steps.getJSONObject(i);
            String op = s.getString("op");
            List<String> stepTracks = byStep.getOrDefault(op, List.of());
            List<String> changedHere = new ArrayList<>();
            for (String k : userChanged)
                if (op.equals(opOf(k)))
                    changedHere.add(k);
            if (stepTracks.isEmpty() && changedHere.isEmpty())
                continue;
            JSONArray names = new JSONArray();
            for (String t : stepTracks)
                names.put(t.substring(t.lastIndexOf('/') + 1));
            for (String k : changedHere)
                names.put(k);
            s.put("varies", new JSONObject().put("params", names).put("automation", new JSONArray(stepTracks))
                    .put("changed_by_user", !changedHere.isEmpty()));
        }
        jo.put("steps", steps);
        jo.put("native", layer);
        String ack = InstrumentCredit.acknowledgement(live == null ? null : live.optString("credit_key", null));
        jo.put("acknowledgement", ack == null ? JSONObject.NULL : ack);
        if (live != null && live.has("frame"))
            jo.put("shown_frame", new JSONObject().put("frame", live.optInt("frame")).put("frames", live.optInt("frames")));
        return new LayerOut(jo, rhef, changed);
    }

    /** The step a parameter belongs to, for automation tracks and changed settings. */
    static String opOf(String param) {
        return switch (param) {
            case "opacity", "blend" -> "opacity_blend";
            case "sharpen" -> "sharpen";
            case "enhanced" -> "radial_gain";
            case "upsilonLow", "upsilonHigh" -> "rhef_upsilon";
            case "brightOffset", "brightScale" -> "levels";
            case "differenceMode", "differenceDelay" -> "difference";
            case "lut", "invert" -> "colormap";
            case "color" -> "channel_mask";
            case "innerMask", "outerMask", "slitLeft", "slitRight", "sectorCenter", "sectorWidth" -> "geometric_mask";
            case "clippingMode", "clippingMin", "clippingMax" -> "clip";
            case "scalingMode", "gamma", "beta", "alpha" -> "stretch";
            case "plane", "planes", "derived" -> "select_plane";
            case "filter", "filterChain" -> "image_filter";
            case "sequence" -> "sequence_filter";
            default -> "";
        };
    }

    private static JSONObject step(String op, String stage, JSONObject params) {
        return new JSONObject().put("op", op).put("stage", stage).put("params", params);
    }

    private static JSONObject params(JSONObject from, String... keys) {
        JSONObject jo = new JSONObject();
        for (String k : keys)
            if (from.has(k))
                jo.put(k, from.get(k));
        return jo;
    }

    @Nullable
    private static JSONObject byId(@Nullable JSONArray layers, String id) {
        if (layers != null)
            for (Object o : layers)
                if (o instanceof JSONObject l && id.equals(l.optString("id")))
                    return l;
        return null;
    }

    /** Enabled automation tracks on image layers, by layer id: "layer:<id>/<param>" as the session writes them. */
    private static Map<String, List<String>> automationByLayer(JSONObject state) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        JSONObject a = state.optJSONObject("automation");
        JSONArray tracks = a == null ? null : a.optJSONArray("tracks");
        if (tracks != null)
            for (Object o : tracks) {
                if (!(o instanceof JSONObject t) || !t.optBoolean("enabled", true))
                    continue;
                String key = t.optString("key");
                JSONArray keys = t.optJSONArray("keys");
                if (!key.startsWith("layer:") || key.indexOf('/') < 0 || keys == null || keys.isEmpty())
                    continue;
                out.computeIfAbsent(key.substring("layer:".length(), key.indexOf('/')), k -> new ArrayList<>()).add(key);
            }
        return out;
    }

    private static JSONObject scene(JSONObject state, JSONObject live, @Nullable JSONObject compare, boolean movie,
                                    @Nullable JSONObject endState) {
        JSONObject scene = new JSONObject();
        if (state.has("time"))
            scene.put("time", isoZ(String.valueOf(state.get("time"))));
        if (movie && state.has("masterStartTime") && state.has("masterEndTime"))
            scene.put("time_range", new JSONArray().put(isoZ(state.getString("masterStartTime"))).put(isoZ(state.getString("masterEndTime"))));
        JSONObject frame = live.optJSONObject("frame");
        if (frame != null) {
            scene.put("projection", frame.optString("projection"));
            if (frame.optJSONObject("viewpoint") != null)
                scene.put("viewpoint", frame.getJSONObject("viewpoint"));
            scene.put("camera_width", frame.opt("cameraWidth") == null ? JSONObject.NULL : frame.opt("cameraWidth"));
            if (frame.has("warpLambda"))
                scene.put("radial_transform", new JSONObject().put("warpLambda", frame.get("warpLambda"))
                        .put("warpOuterRadiusRsun", frame.opt("warpOuterRadiusRsun")).put("warpFieldRadiusRsun", frame.opt("warpFieldRadiusRsun")));
        }
        JSONArray others = state.optJSONArray("layers");
        JSONArray overlays = new JSONArray();
        if (others != null)
            for (Object o : others)
                if (o instanceof JSONObject l && l.optBoolean("enabled", true))
                    overlays.put(l.optString("name"));
        scene.put("overlays", overlays);
        scene.put("compare", compare == null ? JSONObject.NULL : new JSONObject(compare.toString())
                .put("description", "Studio Compare (HS-11): a and b are layer ids; mode Blink, Swipe (split is the divider's"
                        + " position, 0 to 1, aLeft says which side a keeps) or Difference (a minus b)."));
        JSONObject pizza = state.optJSONObject("pizza");
        scene.put("pizza", pizza == null ? JSONObject.NULL : new JSONObject(pizza.toString())
                .put("description", "Studio sun pizza (HS-25): every included image layer is cut to its own wedges or tiles"
                        + " at draw time, nothing resampled; shape Wedges (solar position angle from north, counterclockwise),"
                        + " Squares or Tiles (polar); excluded and ringOf are layer ids; turn is in degrees."));
        JSONObject a = state.optJSONObject("automation");
        JSONArray sceneTracks = new JSONArray();
        if (movie && a != null && a.optJSONArray("tracks") != null)
            for (Object o : a.getJSONArray("tracks"))
                if (o instanceof JSONObject t && t.optBoolean("enabled", true) && !t.optString("key").startsWith("layer:")
                        && t.optJSONArray("keys") != null && !t.getJSONArray("keys").isEmpty())
                    sceneTracks.put(t.optString("key"));
        if (!sceneTracks.isEmpty())
            scene.put("varies", new JSONObject().put("automation", sceneTracks));
        return scene;
    }

    private static JSONObject producer(JSONObject session) {
        return new JSONObject().put("program", AppInfo.programName).put("version", AppInfo.version)
                .put("build_id", session.optString("buildId")).put("commit", session.optString("commit"))
                .put("dirty", session.optBoolean("dirty")).put("stamp", session.optString("writer"));
    }

    /** The suite provenance object (heliosoftware/spec/provenance.md, version 1): seven fields, each a string or null. */
    private static JSONObject suite(JSONObject session, JSONObject state, @Nullable JSONObject endState, boolean movie, JSONArray layers,
                                    String credit) {
        List<String> names = new ArrayList<>();
        for (Object o : layers)
            if (o instanceof JSONObject l && l.optBoolean("enabled", true)) {
                JSONObject d = l.optJSONObject("dataset");
                names.add(d != null && d.has("label") ? d.getString("label") : l.optString("name"));
            }
        JSONObject timeFrom = movie && endState != null ? endState : state;
        Object time = timeFrom.opt("time");
        return new JSONObject()
                .put("product", SUITE_PRODUCT)
                .put("version", AppInfo.version)
                .put("instrument", names.isEmpty() ? "unknown" : String.join(" + ", names))
                .put("observed", time == null ? JSONObject.NULL : secondsZ(String.valueOf(time)))
                .put("credit", credit)
                .put("rhef", session.has("rhef_stamp") ? session.getString("rhef_stamp") : JSONObject.NULL)
                .put("citation", JSONObject.NULL);
    }

    /** A Studio time ("2025-09-21T20:32:00" or with milliseconds) as UTC with a Z. */
    static String isoZ(String time) {
        return time.endsWith("Z") ? time : time + "Z";
    }

    /** YYYY-MM-DDTHH:MM:SSZ, as the suite provenance format wants observed. */
    static String secondsZ(String time) {
        String t = time.endsWith("Z") ? time.substring(0, time.length() - 1) : time;
        return (t.length() > 19 ? t.substring(0, 19) : t) + "Z";
    }

    /** SHA-256 of the sorted hashes joined by newline (the schema's source_set_sha256). */
    static String setHash(List<String> hashes) {
        List<String> sorted = new ArrayList<>(hashes);
        java.util.Collections.sort(sorted);
        return sha256(String.join("\n", sorted).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The plain text a person reads first: program, time, one line per layer, citations. */
    static String summary(JSONObject record) {
        StringBuilder sb = new StringBuilder();
        JSONObject out = record.getJSONObject("output");
        JSONObject scene = record.optJSONObject("scene");
        sb.append(AppInfo.programName).append(' ').append(record.getJSONObject("producer").optString("build_id"))
                .append(", ").append(out.getString("kind").replace('_', ' '));
        if (scene != null && scene.optJSONArray("time_range") != null)
            sb.append(" from ").append(scene.getJSONArray("time_range").getString(0)).append(" to ").append(scene.getJSONArray("time_range").getString(1));
        else if (scene != null && scene.has("time"))
            sb.append(" at ").append(scene.getString("time"));
        sb.append(".\n");
        JSONArray layers = record.getJSONArray("layers");
        for (int i = 0; i < layers.length(); i++) {
            JSONObject l = layers.getJSONObject(i);
            JSONObject d = l.optJSONObject("dataset");
            String filter = "no filter", lut = "", caveat = "";
            List<String> moving = new ArrayList<>();
            for (Object o : l.getJSONArray("steps")) {
                JSONObject s = (JSONObject) o;
                if ("image_filter".equals(s.optString("op")))
                    filter = s.optJSONObject("params") != null && s.getJSONObject("params").has("chain_index")
                            ? filter + " then " + Math.round(s.getJSONObject("params").optDouble("strength", 1) * 100) + "% " + s.optString("algorithm")
                            : s.optString("algorithm");
                if ("sequence_filter".equals(s.optString("op")))
                    filter = ("no filter".equals(filter) ? "" : filter + ", ") + "sequence filter";
                if ("colormap".equals(s.optString("op")))
                    lut = s.getJSONObject("params").optString("lut");
                if ("image_filter".equals(s.optString("op")) && "RHEF".equals(s.optString("algorithm")) && s.optString("caveat").length() > 0)
                    caveat = " (RHEF output is a visualization, not a calibrated radiance)";
                if (s.optJSONObject("varies") != null)
                    for (Object n : s.getJSONObject("varies").getJSONArray("params"))
                        moving.add(String.valueOf(n));
            }
            int n = l.has("source_count") ? l.getInt("source_count") : l.getJSONArray("sources").length();
            sb.append(i + 1).append(". ").append(d != null && d.has("label") ? d.getString("label") : l.optString("name"))
                    .append(l.optBoolean("enabled", true) ? "" : " (hidden)").append(": ")
                    .append(n).append(n == 1 ? " source frame" : " source frames").append(", ").append(filter);
            if (!lut.isEmpty())
                sb.append(", LUT ").append(lut);
            if (!moving.isEmpty())
                sb.append(", varies: ").append(String.join(", ", moving));
            sb.append(caveat).append('\n');
        }
        JSONObject compare = scene == null ? null : scene.optJSONObject("compare");
        if (compare != null)
            sb.append("Compare: ").append(compare.optString("mode")).append('\n');
        sb.append("Cite: ");
        JSONArray citations = record.optJSONArray("citations");
        List<String> c = new ArrayList<>();
        if (citations != null)
            for (Object o : citations)
                c.add(String.valueOf(o));
        sb.append(String.join("; ", c)).append('.');
        return sb.toString();
    }

    // ---- Send to Python ----------------------------------------------------------------------------

    /**
     * The record of one Send to Python file (io/FitsExport): physical values, not a picture, so
     * the only steps are the decode ones FitsExport applied, and display steps are listed as none
     * rather than as done. {@code entry} is the file's manifest.json entry; its own step texts are
     * kept verbatim under the layer's native.
     */
    static JSONObject buildFitsData(JSONObject session, String layerId, String layerName, @Nullable String creditKey,
                                    @Nullable SourceIdentity.Entry source, JSONObject entry, String fileName, @Nullable String sha256,
                                    String recordId) {
        JSONArray steps = new JSONArray();
        JSONArray texts = entry.optJSONArray("steps");
        if (texts != null)
            for (Object o : texts)
                if (String.valueOf(o).startsWith("subtracted OFFSET="))
                    steps.put(step("instrument_correction", "decode", new JSONObject().put("OFFSET", "subtracted"))
                            .put("automatic", true).put("implementation", "hfstudio-java").put("caveat", String.valueOf(o)
                                    + ". EXPTIME division and the NRL monthly background, which the viewer applies, are not."));
        JSONArray sources = new JSONArray();
        JSONObject layer = new JSONObject().put("id", layerId).put("name", layerName).put("enabled", true);
        String ack = InstrumentCredit.acknowledgement(creditKey);
        if (source != null) {
            JSONObject s = new JSONObject().put("sha256", source.sha256()).put("size", source.size()).put("in_library", source.library() != null);
            if (source.library() != null) {
                if (source.library().obsKey() != null)
                    s.put("heliad_obs_key", source.library().obsKey());
                JSONObject d = new JSONObject().put("dataset_key", source.library().datasetKey());
                if (source.library().label() != null)
                    d.put("label", source.library().label());
                if (source.library().datasetUid() != null)
                    d.put("dataset_uid", source.library().datasetUid());
                layer.put("dataset", d);
            }
            sources.put(s);
            layer.put("source_set_sha256", setHash(List.of(source.sha256())));
        }
        layer.put("source_spec", new JSONObject().put("kind", source != null && source.library() != null ? "heliad_library" : "local_files"))
                .put("sources", sources).put("steps", steps).put("native", new JSONObject().put("manifest", entry))
                .put("acknowledgement", ack == null ? JSONObject.NULL : ack);
        JSONObject record = new JSONObject()
                .put("hfrecord", FORMAT_FITS)
                .put("reader_compat", READER_COMPAT)
                .put("record_id", recordId)
                .put("created", session.optString("created"))
                .put("producer", producer(session))
                .put("output", new Output("fits_data", "application/fits", null, null, null, null, null, 64, false).toJson()
                        .put("file_name", fileName).put("sha256", sha256 == null ? JSONObject.NULL : sha256))
                .put("layers", new JSONArray().put(layer))
                .put("caveats", new JSONArray().put("Physical values only (BZERO and BSCALE applied): no colour table, filter, clipping or RHEF."))
                .put("citations", new JSONArray().put(Provenance.JHV_CITATION))
                .put("snapshot", new JSONObject().put("taken", "export_start").put("changed_during_export", false))
                .put("native", new JSONObject().put("studio_session", session));
        JSONObject state = session.optJSONObject("scene") == null ? new JSONObject() : session.getJSONObject("scene").optJSONObject(STATE);
        record.put("provenance", suite(session, state == null ? new JSONObject() : state, null, false, record.getJSONArray("layers"),
                        InstrumentCredit.line(creditKey == null ? List.of() : List.of(creditKey)))
                .put("rhef", JSONObject.NULL)); // nothing display-side, RHEF included, is in this file
        record.put("summary", summary(record));
        return record;
    }

    /** The sidecar of one Send to Python file, beside it; logged and skipped on failure. Off the event thread. */
    public static void writeFitsData(Path written, File source, JSONObject session, String layerId, String layerName,
                                     @Nullable String creditKey, JSONObject entry) {
        try {
            JSONObject record = buildFitsData(session, layerId, layerName, creditKey, SourceIdentity.lookup(source.toURI(), SOURCE_WAIT_MS),
                    entry, written.getFileName().toString(), fileHash(written), UUID.randomUUID().toString());
            writeJson(sidecar(written), record);
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record not written for " + written.getFileName(), e);
        }
    }

    // ---- Send to Python: the copy inside each FITS file, its sidecar, and hfrecord.json -----------

    /** EXTNAME of the extension that holds a Send to Python file's record (HelioFITS Core's record.py reads this name). */
    public static final String FITS_EXTNAME = "HFRECORD";
    /** The record of a whole Send to Python export, written beside its manifest.json. */
    public static final String FOLDER_RECORD = "hfrecord.json";
    /** How each HISTORY card of a FITS file's record block starts. */
    public static final String FITS_HISTORY_PREFIX = "HFREC " + FORMAT_FITS + " ";

    /** The live identity lookup the export uses: waits for a source frame still being hashed. */
    public static Function<URI, SourceIdentity.Entry> identities() {
        return uri -> SourceIdentity.lookup(uri, SOURCE_WAIT_MS);
    }

    /**
     * The record of one Send to Python file as it goes inside that file, built before the file is
     * written: output.sha256 is null, as the schema says an embedded copy's is. {@code entry} is
     * the file's manifest entry; a copy of it is kept, so later keys added to the entry do not
     * change the record.
     */
    public static JSONObject fitsDataEmbedded(JSONObject session, String layerId, String layerName, @Nullable String creditKey,
                                              File source, JSONObject entry,
                                              String fileName, String recordId, Function<URI, SourceIdentity.Entry> identify) {
        return buildFitsData(session, layerId, layerName, creditKey, identify.apply(source.toURI()), new JSONObject(entry.toString()),
                fileName, null, recordId);
    }

    /**
     * The sidecar of a written Send to Python file: its embedded record with the hash of the file
     * as written. Returns the sidecar's record, or null when it could not be written (logged).
     */
    @Nullable
    public static JSONObject writeFitsDataSidecar(Path written, JSONObject embedded) {
        try {
            JSONObject record = new JSONObject(embedded.toString());
            record.getJSONObject("output").put("sha256", fileHash(written));
            writeJson(sidecar(written), record);
            return record;
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record not written for " + written.getFileName(), e);
            return null;
        }
    }

    /** The SHA-256 of a Send to Python record's source file, or null when the source could not be identified. */
    @Nullable
    public static String fitsSourceSha256(JSONObject record) {
        JSONArray sources = record.getJSONArray("layers").getJSONObject(0).getJSONArray("sources");
        return sources.isEmpty() ? null : sources.getJSONObject(0).optString("sha256", null);
    }

    /** The FITS ORIGIN value the suite provenance format asks for: product and version. */
    public static String suiteOrigin() {
        return SUITE_PRODUCT + " " + AppInfo.version;
    }

    /** The credit line of one layer's instrument (InstrumentCredit), for the HISTORY cards of a Send to Python file. */
    public static String suiteCredit(@Nullable String creditKey) {
        return InstrumentCredit.line(creditKey == null ? List.of() : List.of(creditKey));
    }

    /**
     * hfrecord.json: one record for a whole Send to Python export, from the sidecar records of its
     * files (in export order). Layers are grouped by id in first-seen order; each holds every
     * source of its files, and each decode op once, with the files it was applied to under
     * resolved.applied_to (the values per file are in that file's own record).
     * output.frame_files lists every file with its hash and record_id.
     */
    static JSONObject buildFitsFolder(JSONObject session, List<JSONObject> records, String recordId) {
        Map<String, JSONObject> layers = new LinkedHashMap<>();
        Map<String, List<String>> hashes = new LinkedHashMap<>();
        Map<String, Map<String, JSONObject>> steps = new LinkedHashMap<>();
        JSONArray files = new JSONArray();
        for (JSONObject r : records) {
            JSONObject out = r.getJSONObject("output");
            String file = out.getString("file_name");
            files.put(new JSONObject().put("file_name", file).put("sha256", out.opt("sha256"))
                    .put("record_id", r.getString("record_id")).put("sidecar", file + SUFFIX));
            JSONObject l = r.getJSONArray("layers").getJSONObject(0);
            String id = l.getString("id");
            JSONObject layer = layers.computeIfAbsent(id, k -> new JSONObject().put("id", id).put("name", l.getString("name"))
                    .put("enabled", true).put("source_spec", new JSONObject().put("kind", "heliad_library"))
                    .put("sources", new JSONArray()).put("native", new JSONObject().put("records", new JSONArray()))
                    .put("acknowledgement", JSONObject.NULL));
            if (!layer.has("dataset") && l.has("dataset"))
                layer.put("dataset", l.getJSONObject("dataset"));
            if (!"heliad_library".equals(l.getJSONObject("source_spec").getString("kind")))
                layer.getJSONObject("source_spec").put("kind", "local_files");
            for (Object o : l.getJSONArray("sources")) {
                JSONObject s = (JSONObject) o;
                layer.getJSONArray("sources").put(s);
                if (s.has("sha256"))
                    hashes.computeIfAbsent(id, k -> new ArrayList<>()).add(s.getString("sha256"));
            }
            layer.getJSONObject("native").getJSONArray("records").put(r.getString("record_id"));
            Map<String, JSONObject> ops = steps.computeIfAbsent(id, k -> new LinkedHashMap<>());
            for (Object o : l.getJSONArray("steps")) {
                JSONObject s = (JSONObject) o;
                JSONObject merged = ops.computeIfAbsent(s.getString("op"), k -> {
                    JSONObject m = new JSONObject(s.toString()).put("resolved", new JSONObject().put("applied_to", new JSONArray()));
                    if (m.has("caveat"))
                        m.put("caveat", "Values differ per file; each file's own record has them. " + m.getString("caveat"));
                    return m;
                });
                merged.getJSONObject("resolved").getJSONArray("applied_to").put(file);
            }
        }
        JSONArray layerArray = new JSONArray();
        for (Map.Entry<String, JSONObject> e : layers.entrySet()) {
            JSONObject layer = e.getValue();
            List<String> h = hashes.get(e.getKey());
            if (h != null)
                layer.put("source_set_sha256", setHash(h));
            layer.put("steps", new JSONArray(steps.get(e.getKey()).values()));
            layerArray.put(layer);
        }
        JSONObject first = records.isEmpty() ? null : records.get(0);
        JSONObject record = new JSONObject()
                .put("hfrecord", FORMAT_FITS)
                .put("reader_compat", READER_COMPAT)
                .put("record_id", recordId)
                .put("created", session.optString("created"))
                .put("producer", producer(session))
                .put("output", new Output("fits_data", "application/fits", null, null, records.size(), null, null, 64, false).toJson()
                        .put("frame_files", files))
                .put("layers", layerArray)
                .put("caveats", first == null ? new JSONArray() : first.getJSONArray("caveats"))
                .put("citations", new JSONArray().put(Provenance.JHV_CITATION))
                .put("snapshot", new JSONObject().put("taken", "export_start").put("changed_during_export", false))
                .put("native", new JSONObject().put("studio_session", session));
        if (first != null && first.has("provenance"))
            record.put("provenance", first.getJSONObject("provenance"));
        record.put("summary", summary(record));
        return record;
    }

    /** Writes hfrecord.json into {@code outDir}; returns its file name, or null when it could not be written (logged). */
    @Nullable
    public static String writeFitsFolder(Path outDir, JSONObject session, List<JSONObject> records) {
        try {
            writeJson(outDir.resolve(FOLDER_RECORD), buildFitsFolder(session, records, UUID.randomUUID().toString()));
            return FOLDER_RECORD;
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record not written for the Send to Python folder " + outDir.getFileName(), e);
            return null;
        }
    }

    // ---- writing ---------------------------------------------------------------------------------

    /** Where the sidecar of {@code export} goes: its full file name plus .hfrec, beside it. */
    public static Path sidecar(Path export) {
        return export.resolveSibling(export.getFileName() + SUFFIX);
    }

    /** The sidecar beside {@code export} to read: .hfrec, else the older .hfrec.json, else null. */
    @Nullable
    public static Path existingSidecar(Path export) {
        Path side = sidecar(export);
        if (Files.isRegularFile(side))
            return side;
        Path old = export.resolveSibling(export.getFileName() + LEGACY_SUFFIX);
        return Files.isRegularFile(old) ? old : null;
    }

    /** Settings key of "Rename old .hfrec.json sidecars when opened" (default on, in Settings' defaults). */
    public static final String RENAME_KEY = "export.renameOldSidecars";

    /** The setting {@link #RENAME_KEY}: upgrade an older sidecar when it is read (rename it, add a preview). */
    public static boolean upgradeOnRead() {
        return Boolean.parseBoolean(org.helioviewer.jhv.app.Settings.getProperty(RENAME_KEY));
    }

    /**
     * Called after an older .hfrec.json sidecar was read and parsed: when the setting
     * {@link #RENAME_KEY} is on, {@link #renameLegacy}, and when it was renamed, {@link #addPreview}.
     * Returns where the sidecar is now.
     */
    public static Path migrateLegacy(Path side) {
        if (!upgradeOnRead())
            return side;
        Path now = renameLegacy(side);
        if (!now.equals(side))
            addPreview(now);
        return now;
    }

    /**
     * Renames an older .hfrec.json sidecar to .hfrec, content untouched. Only when no .hfrec is
     * there already (never overwrites; both stay, and .hfrec is the one read) and the folder is
     * writable. Any failure is silent and the old name stays. Returns where the sidecar is now;
     * any other name comes back unchanged.
     */
    public static Path renameLegacy(Path side) {
        String name = side.getFileName().toString();
        if (!name.endsWith(LEGACY_SUFFIX))
            return side;
        Path to = side.resolveSibling(exportName(name) + SUFFIX);
        Path dir = side.toAbsolutePath().getParent();
        if (dir == null || Files.exists(to) || !Files.isWritable(dir))
            return side;
        try {
            Files.move(side, to); // no REPLACE_EXISTING: a .hfrec that appeared meanwhile is kept
            Log.info("Processing record renamed to the current name: " + name + " -> " + to.getFileName());
            return to;
        } catch (IOException | RuntimeException e) {
            return side;
        }
    }

    /**
     * Upgrade Sidecars in Folder. The rename is the rule of HelioFITS Core's {@code hfcore record
     * migrate}: every *.hfrec.json under {@code root} (recursively, in name order) that parses as a
     * record (a JSON object with a string "hfrecord") is renamed to .hfrec when {@code apply}, never
     * over an existing .hfrec. Then every record now named .hfrec (renamed, or already so) that has no
     * preview gains one when {@code apply} ({@link #addPreview}). Each row is {from, to, status,
     * preview}: status one of renamed, would_rename, current (already .hfrec), exists, not_a_record or
     * "error: ..."; preview one of has, missing (not applied), added, none (no export to make one
     * from), or "" (not looked at). Off the event thread.
     */
    public static List<String[]> migrateFolder(Path root, boolean apply) throws IOException {
        List<Path> todo;
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            todo = walk.filter(p -> isSidecarName(p.getFileName().toString()) && Files.isRegularFile(p)).sorted().toList();
        }
        List<String[]> out = new ArrayList<>();
        for (Path side : todo) {
            boolean legacy = side.getFileName().toString().endsWith(LEGACY_SUFFIX);
            Path to = side.resolveSibling(exportName(side.getFileName().toString()) + SUFFIX);
            String status, preview = "";
            try {
                JSONObject record = record(Files.readString(side, StandardCharsets.UTF_8));
                if (record == null)
                    status = "not_a_record";
                else if (!legacy)
                    status = "current";
                else if (Files.exists(to))
                    status = "exists";
                else if (apply) {
                    Files.move(side, to);
                    status = "renamed";
                } else
                    status = "would_rename";
                if (record != null && !"exists".equals(status))
                    preview = record.has("preview") ? "has" : !apply ? "missing" : addPreview(to) ? "added" : "none";
            } catch (IOException | RuntimeException e) {
                status = "error: " + e.getMessage();
            }
            out.add(new String[]{side.toString(), to.toString(), status, preview});
        }
        if (apply)
            Log.info("Upgrade sidecars in " + root + ": " + out.stream().filter(r -> "renamed".equals(r[2])).count() + " renamed, "
                    + out.stream().filter(r -> "added".equals(r[3])).count() + " previews added, of " + out.size());
        return out;
    }

    /** The record in {@code text}, or null when it is not one (not a JSON object with a string "hfrecord"). */
    @Nullable
    private static JSONObject record(String text) {
        try {
            JSONObject jo = new JSONObject(text);
            return jo.opt("hfrecord") instanceof String ? jo : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** True for a sidecar's file name, either extension. */
    public static boolean isSidecarName(String name) {
        return name.endsWith(SUFFIX) || name.endsWith(LEGACY_SUFFIX);
    }

    /** The export's file name from its sidecar's, either extension; other names unchanged. */
    public static String exportName(String sidecarName) {
        for (String s : new String[]{LEGACY_SUFFIX, SUFFIX})
            if (sidecarName.endsWith(s))
                return sidecarName.substring(0, sidecarName.length() - s.length());
        return sidecarName;
    }

    /** SHA-256 of a written file. */
    static String fileHash(Path file) throws IOException {
        return SourceIdentity.sha256(file);
    }

    /**
     * Build and write the sidecar for {@code export}; returns its path, or null when it could not
     * be written (logged; an export never fails for want of its record). Runs off the event thread:
     * it hashes the output and may wait for source frames still being identified.
     */
    @Nullable
    public static Path write(Path export, JSONObject session, JSONObject live, @Nullable JSONObject endScene, Output output) {
        return write(export, session, live, endScene, output, null);
    }

    /** As above, with the sidecar's {@link #preview} (null for none). */
    @Nullable
    public static Path write(Path export, JSONObject session, JSONObject live, @Nullable JSONObject endScene, Output output,
                             @Nullable JSONObject preview) {
        return write(export, session, live, endScene, output, preview, null, null, UUID.randomUUID().toString());
    }

    /** As above, with the frame map (RecordFrameMap.toJson()), the pixel digests and the record id of the export (null digests: none taken). */
    @Nullable
    public static Path write(Path export, JSONObject session, JSONObject live, @Nullable JSONObject endScene, Output output,
                             @Nullable JSONObject preview, @Nullable JSONObject frameMap, @Nullable Pixels pixels, String recordId) {
        try {
            String hash = Files.isRegularFile(export) ? fileHash(export) : null;
            JSONObject record = build(session, live, endScene, output, export.getFileName().toString(), hash,
                    System.getProperty("user.home", ""), uri -> SourceIdentity.lookup(uri, SOURCE_WAIT_MS), recordId, frameMap);
            addPixels(record, pixels, export);
            if (Files.isDirectory(export))
                record.getJSONObject("output").put("frame_files", frameFiles(export));
            if (preview != null)
                record.put("preview", preview);
            Path side = sidecar(export);
            writeJson(side, record);
            return side;
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record not written for " + export.getFileName(), e);
            return null;
        }
    }

    /** A frame series' files by name and hash, in name order: the series has no single file to hash. */
    private static JSONArray frameFiles(Path dir) throws IOException {
        JSONArray out = new JSONArray();
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(Files::isRegularFile).filter(f -> !isSidecarName(f.getFileName().toString())).sorted().toList())
                out.put(new JSONObject().put("file_name", f.getFileName().toString()).put("sha256", fileHash(f)));
        }
        return out;
    }

    /**
     * The data archive an export has beside it (companions.data_archive), copied beside {@code to} under the name its
     * export gives it, and the record pointed at the copy. Nothing when the record names none or the file is gone.
     */
    private static void copyDataArchive(JSONObject record, Path from, Path to) throws IOException {
        JSONObject companions = record.optJSONObject("companions");
        JSONObject archive = companions == null ? null : companions.optJSONObject("data_archive");
        String name = archive == null ? null : archive.optString("file_name", null);
        if (name == null)
            return;
        Path source = from.resolveSibling(name);
        Path target = to.resolveSibling(to.getFileName() + SessionArchive.SUFFIX);
        if (Files.isRegularFile(source)) {
            if (!source.equals(target))
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            archive.put("file_name", target.getFileName().toString());
        } else {
            companions.remove("data_archive"); // the record must not name a file that is not there
        }
    }

    /** The record of {@code from} for a copy at {@code to} (the command line's -out): same pixels, its own name. */
    public static void copySidecar(Path from, Path to) {
        Path side = existingSidecar(from);
        if (side == null)
            return;
        try {
            JSONObject record = new JSONObject(Files.readString(side, StandardCharsets.UTF_8));
            migrateLegacy(side);
            record.getJSONObject("output").put("file_name", to.getFileName().toString())
                    .put("sha256", fileHash(to));
            copyDataArchive(record, from, to);
            writeJson(sidecar(to), record);
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record not copied beside " + to.getFileName(), e);
        }
    }

    static void writeJson(Path to, JSONObject record) throws IOException {
        Path tmp = to.resolveSibling(to.getFileName() + ".tmp");
        Files.writeString(tmp, sidecarText(record), StandardCharsets.UTF_8);
        Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * The sidecar's text: hfrecord first, then report (ExportReport, one line per element) so a
     * person opening the file reads it before the data, then the rest, then preview last, so its
     * long base64 string never pushes the report down. The report is made from this very text
     * (less the preview, which it does not read), so a reader that regenerates it from the file
     * gets the same lines.
     */
    static String sidecarText(JSONObject record) {
        JSONObject rest = new JSONObject(record.toString());
        Object format = rest.remove("hfrecord");
        rest.remove("report");
        Object preview = rest.remove("preview");
        String body = rest.toString(2); // "{\n  ...\n}"
        String head = format == null ? "{\n" : "{\n  \"hfrecord\": " + JSONObject.valueToString(format) + (rest.isEmpty() ? "\n" : ",\n");
        String tail = rest.isEmpty() ? "}" : body.substring(2);
        StringBuilder report = new StringBuilder("  \"report\": [");
        String sep = "\n    ";
        for (String line : ExportReport.block(ExportReport.parse(head + tail))) {
            report.append(sep).append(JSONObject.quote(line));
            sep = ",\n    ";
        }
        report.append("\n  ]").append(rest.isEmpty() ? "\n" : ",\n");
        String text = head + report + tail; // ends "\n}"
        if (preview instanceof JSONObject p)
            text = text.substring(0, text.length() - 2) + ",\n  \"preview\": " + previewText(p) + "\n}";
        return text + "\n";
    }

    /** The preview object, indented as the rest of the sidecar is, with data (the long one) last. */
    private static String previewText(JSONObject preview) {
        List<String> keys = new ArrayList<>(List.of("media_type", "width", "height", "frame"));
        keys.retainAll(preview.keySet());
        preview.keySet().stream().filter(k -> !keys.contains(k) && !"data".equals(k)).sorted().forEach(keys::add);
        if (preview.has("data"))
            keys.add("data");
        StringBuilder sb = new StringBuilder("{");
        String sep = "\n    ";
        for (String k : keys) {
            sb.append(sep).append(JSONObject.quote(k)).append(": ").append(JSONObject.valueToString(preview.get(k)));
            sep = ",\n    ";
        }
        return sb.append(keys.isEmpty() ? "}" : "\n  }").toString();
    }

    // ---- the preview (schema: preview), in the sidecar only -----------------------------------------

    /** The schema's limits on a preview: the long side in pixels, and the image's bytes before base64. */
    public static final int PREVIEW_SIDE = 320;
    static final int PREVIEW_BYTES = 64 * 1024;
    private static final float[] JPEG_QUALITY = {0.85f, 0.7f, 0.5f};

    /**
     * The sidecar's preview of {@code image} (the pixels written): downscaled to at most 320 px on
     * the long side, as PNG, or as JPEG when the PNG is over 64 KB, at lower quality and then a
     * smaller size until it fits. Null when nothing fits or it cannot be encoded (logged): a
     * sidecar without a preview is still whole. {@code frame} is the index of the frame shown (0
     * first) for a movie or series; null leaves it out. It is embedded because HelioFITS Peek's
     * sandboxed Quick Look and thumbnail extensions cannot read the export beside the sidecar.
     */
    @Nullable
    public static JSONObject preview(BufferedImage image, @Nullable Integer frame) {
        try {
            for (int side = PREVIEW_SIDE; side >= 40; side = side * 3 / 4) {
                BufferedImage small = downscale(image, side);
                byte[] png = encode(small, "png", 0);
                if (png.length <= PREVIEW_BYTES)
                    return previewJson("image/png", small, png, frame);
                for (float q : JPEG_QUALITY) {
                    byte[] jpeg = encode(small, "jpeg", q);
                    if (jpeg.length <= PREVIEW_BYTES)
                        return previewJson("image/jpeg", small, jpeg, frame);
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record preview not made", e);
        }
        return null;
    }

    private static JSONObject previewJson(String mediaType, BufferedImage image, byte[] bytes, @Nullable Integer frame) {
        JSONObject jo = new JSONObject().put("media_type", mediaType).put("width", image.getWidth()).put("height", image.getHeight());
        if (frame != null)
            jo.put("frame", frame.intValue());
        return jo.put("data", Base64.getEncoder().encodeToString(bytes));
    }

    /** {@code src} as opaque RGB at most {@code side} px on the long side, halved bilinearly step by step so it does not alias. */
    static BufferedImage downscale(BufferedImage src, int side) {
        double s = Math.min(1, side / (double) Math.max(src.getWidth(), src.getHeight()));
        int tw = Math.max(1, (int) Math.round(src.getWidth() * s)), th = Math.max(1, (int) Math.round(src.getHeight() * s));
        BufferedImage cur = src;
        do {
            int w = Math.max(tw, cur.getWidth() / 2), h = Math.max(th, cur.getHeight() / 2);
            BufferedImage next = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = next.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(cur, 0, 0, w, h, null);
            g.dispose();
            cur = next;
        } while (cur.getWidth() != tw || cur.getHeight() != th);
        return cur;
    }

    private static byte[] encode(BufferedImage image, String format, float quality) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if ("png".equals(format)) {
            if (!ImageIO.write(image, format, bytes))
                throw new IOException("no PNG writer");
            return bytes.toByteArray();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName(format).next();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    /**
     * The picture to show beside a record read from {@code sidecar}: its embedded preview, else
     * the export beside it named in output.file_name when that is a PNG or JPEG (downscaled to
     * 320 px), else null (FITS, EXR, a movie, a series, a missing file). Never throws.
     */
    @Nullable
    public static BufferedImage previewImage(Map<String, Object> record, Path sidecar) {
        try {
            if (record.get("preview") instanceof Map<?, ?> p && p.get("data") instanceof String data) {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(Base64.getMimeDecoder().decode(data)));
                if (img != null)
                    return img;
            }
            if (record.get("output") instanceof Map<?, ?> out && out.get("file_name") instanceof String name) {
                String lower = name.toLowerCase(Locale.ROOT);
                Path file = sidecar.resolveSibling(Path.of(name).getFileName());
                if ((lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")) && Files.isRegularFile(file)) {
                    BufferedImage img = ImageIO.read(file.toFile());
                    if (img != null)
                        return downscale(img, PREVIEW_SIDE);
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.warn("No preview for " + sidecar.getFileName(), e);
        }
        return null;
    }

    // ---- adding a preview to a sidecar written before there was one -------------------------------

    /** The ffmpeg Studio unpacks at startup and exports with (AppInit, ExportWriter), or null when it is not there. */
    @Nullable
    static Path ffmpeg() {
        String dir = org.helioviewer.jhv.io.Directories.libCacheDir;
        Path f = dir == null ? null : Path.of(dir, "ffmpeg");
        return f != null && Files.isExecutable(f) ? f : null;
    }

    /** {@link #addPreview(Path, Path)} with Studio's own ffmpeg. */
    public static boolean addPreview(Path side) {
        return addPreview(side, ffmpeg());
    }

    /**
     * Gives a sidecar written before Studio embedded a preview one, made from the export beside it
     * named in output.file_name, by the same {@link #preview} an export uses: a PNG or JPEG still
     * itself, the middle file of a PNG frame series, the middle frame of a movie through
     * {@code ffmpeg} (output.frames and output.fps place it; with no ffmpeg, a movie gets none).
     * EXR, FITS, anything missing or unreadable: none. The file is rewritten only when a preview was
     * made, and then only gains {@code ,\n  "preview": {...}} before its closing brace, so every
     * other byte stays as it was. Only a writable record without a preview, in a writable folder.
     * Returns true when it wrote. Never throws.
     */
    static boolean addPreview(Path side, @Nullable Path ffmpeg) {
        try {
            Path dir = side.toAbsolutePath().getParent();
            if (dir == null || !Files.isRegularFile(side) || !Files.isWritable(side) || !Files.isWritable(dir))
                return false;
            String text = Files.readString(side, StandardCharsets.UTF_8);
            JSONObject record = record(text);
            if (record == null || record.has("preview"))
                return false;
            JSONObject preview = exportPreview(record, side, ffmpeg);
            String out = preview == null ? null : withPreview(text, preview);
            if (out == null)
                return false;
            Path tmp = side.resolveSibling(side.getFileName() + ".tmp");
            Files.writeString(tmp, out, StandardCharsets.UTF_8);
            Files.move(tmp, side, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            Log.info("Processing record preview added: " + side.getFileName());
            return true;
        } catch (IOException | RuntimeException e) {
            Log.info("No preview added to " + side.getFileName() + ": " + e); // skipped quietly: the sidecar is whole without one
            return false;
        }
    }

    /** {@code text} (a JSON object) with "preview" added as its last member, the rest byte for byte; null when it is not an object with members. */
    @Nullable
    static String withPreview(String text, JSONObject preview) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1)))
            end--;
        if (end == 0 || text.charAt(end - 1) != '}')
            return null;
        int last = end - 1;
        while (last > 0 && Character.isWhitespace(text.charAt(last - 1)))
            last--;
        if (last <= 1 || text.charAt(last - 1) == '{')
            return null;
        return text.substring(0, last) + ",\n  \"preview\": " + previewText(preview) + text.substring(last);
    }

    private static boolean isPicture(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
    }

    /** The preview of the export {@code record} describes, beside {@code side}; null when there is none to make. */
    @Nullable
    private static JSONObject exportPreview(JSONObject record, Path side, @Nullable Path ffmpeg) throws IOException {
        JSONObject out = record.optJSONObject("output");
        String name = out == null ? "" : out.optString("file_name");
        Path base = name.isEmpty() ? null : Path.of(name).getFileName();
        if (base == null)
            return null;
        Path file = side.resolveSibling(base);
        switch (out.optString("kind")) {
            case "still":
                return isPicture(name) && Files.isRegularFile(file) ? stillPreview(file, null) : null;
            case "frame_series":
                if (!Files.isDirectory(file))
                    return null;
                List<Path> frames;
                try (java.util.stream.Stream<Path> list = Files.list(file)) {
                    frames = list.filter(f -> isPicture(f.getFileName().toString()) && Files.isRegularFile(f)).sorted().toList();
                }
                if (frames.isEmpty())
                    return null;
                int mid = frames.size() / 2;
                return stillPreview(frames.get(mid), frames.size() > 1 ? Integer.valueOf(mid) : null);
            case "movie":
                return ffmpeg != null && Files.isRegularFile(file) ? moviePreview(ffmpeg, file, out.optInt("frames"), out.optDouble("fps", 0)) : null;
            default: // exr_series, fits_data
                return null;
        }
    }

    @Nullable
    private static JSONObject stillPreview(Path file, @Nullable Integer frame) throws IOException {
        BufferedImage image = ImageIO.read(file.toFile());
        return image == null ? null : preview(image, frame);
    }

    /** Frame frames/2 of {@code movie} (as ExportWriter picks it), decoded by ffmpeg to one PNG; the first frame when frames or fps is unknown. */
    @Nullable
    private static JSONObject moviePreview(Path ffmpeg, Path movie, int frames, double fps) throws IOException {
        List<String> command = new ArrayList<>(List.of(ffmpeg.toString(), "-nostdin", "-v", "error"));
        Integer frame = null;
        if (frames > 1 && fps > 0) {
            frame = frames / 2;
            // half a frame early: the first frame at or after it is the one asked for, whatever the rounding
            command.addAll(List.of("-ss", String.format(Locale.ROOT, "%.6f", (frame - 0.5) / fps)));
        }
        command.addAll(List.of("-i", movie.toString(), "-frames:v", "1", "-pix_fmt", "rgb24", "-c:v", "png", "-f", "image2pipe", "pipe:1"));
        Process p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        byte[] png;
        try (java.io.InputStream in = p.getInputStream()) {
            png = in.readAllBytes();
        } finally {
            try {
                if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS))
                    p.destroyForcibly();
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
        BufferedImage image = png.length == 0 ? null : ImageIO.read(new ByteArrayInputStream(png));
        return image == null ? null : preview(image, frame);
    }

    // ---- the embedded copy (heliosoftware/spec/processing-record.md, "Where each format keeps it") ---

    /** The PNG tEXt keyword, the EXR attribute and the movie metadata tag that hold the embedded copy. */
    public static final String EMBED_KEY = "hfrecord";
    /** The suite provenance object's PNG keyword (heliosoftware/spec/provenance.md). */
    public static final String SUITE_PNG_KEYWORD = "HelioSoftware-Provenance";
    static final String NATIVE_REF_PNG = "png:tEXt:" + Provenance.PNG_KEYWORD;
    static final String NATIVE_REF_EXR = "exr:attr:" + Provenance.PNG_KEYWORD;
    static final String NATIVE_REF_MOVIE = "mp4:comment";

    /**
     * The record for a file that is not written yet, so a copy of it can go inside the file: as
     * write() builds it, with no file name and no hash. writePrepared() adds both once the file is
     * complete. {@code waitForSources} false never blocks: a frame still being hashed is counted in
     * source_count instead (for the EXR copy, built when the recording starts).
     */
    public static JSONObject prepare(JSONObject session, JSONObject live, @Nullable JSONObject endScene, Output output,
                                     String recordId, boolean waitForSources) {
        return prepare(session, live, endScene, output, recordId, waitForSources, null);
    }

    /** As above, with the frame map of a movie or series (RecordFrameMap.toJson()). */
    public static JSONObject prepare(JSONObject session, JSONObject live, @Nullable JSONObject endScene, Output output,
                                     String recordId, boolean waitForSources, @Nullable JSONObject frameMap) {
        long wait = waitForSources ? SOURCE_WAIT_MS : 0;
        return build(session, live, endScene, output, null, null, System.getProperty("user.home", ""),
                uri -> SourceIdentity.lookup(uri, wait), recordId, frameMap);
    }

    /**
     * The copy that goes inside the file it describes: output.sha256 null (a file cannot hold its
     * own hash), no output.file_name, frame_files or preview (sidecars only), and, when {@code nativeRef} is
     * given, native_ref in place of native because the same file already carries the session under
     * that name. Everything else is the record unchanged, record_id included. The input is not changed.
     */
    public static JSONObject embedded(JSONObject record, @Nullable String nativeRef) {
        JSONObject copy = new JSONObject(record.toString());
        JSONObject out = copy.getJSONObject("output");
        out.put("sha256", JSONObject.NULL);
        out.remove("file_name");
        out.remove("frame_files");
        copy.remove("preview"); // sidecars only
        copy.remove("companions"); // sidecars only: the files beside an export are written after it
        copy.remove("frame_map"); // sidecars only
        out.remove("pixel_sha256"); // a file cannot hold the digest of its own picture
        out.remove("frame_digests");
        out.remove("content_sha256");
        if (nativeRef != null) {
            copy.remove("native");
            copy.put("native_ref", nativeRef);
        }
        return copy;
    }

    /**
     * The shortened copy a movie carries: each layer's sources emptied, with source_count and
     * source_set_sha256 left to match it to the full sidecar, and no frame_map. The schema requires
     * sources, so it stays as an empty list. The input is not changed.
     */
    public static JSONObject shortened(JSONObject embedded) {
        JSONObject copy = new JSONObject(embedded.toString());
        JSONArray layers = copy.optJSONArray("layers");
        if (layers != null)
            for (Object o : layers)
                if (o instanceof JSONObject l) {
                    JSONArray sources = l.optJSONArray("sources");
                    if (!l.has("source_count"))
                        l.put("source_count", sources == null ? 0 : sources.length());
                    l.put("sources", new JSONArray());
                }
        JSONObject scene = copy.optJSONObject("scene");
        if (scene != null)
            scene.remove("frame_map");
        return copy;
    }

    /** The embedded copy for a PNG: native by reference to the hfstudio chunk, ASCII-escaped like it. */
    public static String pngText(JSONObject record) {
        return Provenance.asciiJson(embedded(record, NATIVE_REF_PNG).toString());
    }

    /**
     * The embedded copy for a TIFF frame's ImageDescription. A TIFF frame carries no session chunk
     * to refer to, so native (the session) stays inside; ASCII-escaped, as TIFF ASCII is 7-bit.
     */
    public static String tiffText(JSONObject record) {
        return Provenance.asciiJson(embedded(record, null).toString());
    }

    /** The embedded copy for an EXR frame: native by reference to the hfstudio attribute. */
    public static String exrText(JSONObject record) {
        return embedded(record, NATIVE_REF_EXR).toString();
    }

    /**
     * The shortened copy for a movie's hfrecord tag. native is replaced by a reference to the
     * comment only when the comment holds the scene ({@code commentHasScene}); a comment cut down
     * to fit its cap does not, and then the session stays in the copy.
     */
    public static String movieText(JSONObject record, boolean commentHasScene) {
        return shortened(embedded(record, commentHasScene ? NATIVE_REF_MOVIE : null)).toString();
    }

    /** The suite provenance object of a record, as the PNG HelioSoftware-Provenance chunk holds it. */
    public static String suiteText(JSONObject record) {
        JSONObject p = record.optJSONObject("provenance");
        return Provenance.asciiJson((p == null ? new JSONObject() : p).toString());
    }

    /**
     * The sidecar for a record from prepare(), written once {@code export} is complete: its file
     * name and hash (a series directory gets its frame files instead). Returns the sidecar, or
     * null when it could not be written (logged, as write() does).
     */
    @Nullable
    public static Path writePrepared(Path export, JSONObject record) {
        return writePrepared(export, record, null);
    }

    /** A copy of {@code record} with {@code companions} (files written beside the export, with their hashes) added. */
    public static JSONObject withCompanions(JSONObject record, JSONObject companions) {
        return new JSONObject(record.toString()).put("companions", companions);
    }

    /** As above, with the sidecar's {@link #preview} (null for none). */
    @Nullable
    public static Path writePrepared(Path export, JSONObject record, @Nullable JSONObject preview) {
        return writePrepared(export, record, preview, null);
    }

    /** As above, with the pixel digests of what the export handed to the encoder (null: none taken). */
    @Nullable
    public static Path writePrepared(Path export, JSONObject record, @Nullable JSONObject preview, @Nullable Pixels pixels) {
        try {
            JSONObject full = new JSONObject(record.toString());
            addPixels(full, pixels, export);
            JSONObject out = full.getJSONObject("output");
            out.put("file_name", export.getFileName().toString());
            out.put("sha256", Files.isRegularFile(export) ? fileHash(export) : JSONObject.NULL);
            if (Files.isDirectory(export))
                out.put("frame_files", frameFiles(export));
            if (preview != null)
                full.put("preview", preview);
            Path side = sidecar(export);
            writeJson(side, full);
            return side;
        } catch (IOException | RuntimeException e) {
            Log.warn("Processing record not written for " + export.getFileName(), e);
            return null;
        }
    }

}
