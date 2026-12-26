package org.helioviewer.jhv.movie;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.json.JSONObject;

/**
 * Pixel sampling (plan D) outside the arithmetic, which BlockMeanCheck holds to numpy: a new layer
 * uses Block mean at Auto; a layer saved before the choice existed reads as Nearest, as it was
 * drawn, while a partial settings call leaves the choice alone; the processing record says which
 * was used, and a record without the key means Nearest; Sharpen's blur taps whole pixels with
 * weights that sum to one. The footprint filter (plan E) the same way: on for a new layer, off for
 * one saved before it, recorded as what the shader ran, with the shader's constants the record names
 * (footprint_e2e.py holds the filter itself to reproject).
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.movie.PixelSamplingCheck
 */
public final class PixelSamplingCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-pixel-sampling").toString());
        settings();
        record();
        String frag = Files.readString(Path.of(args.length > 0 ? args[0] : "resources/glsl/imageCommon.frag"));
        sharpen(frag);
        footprint(frag);
        System.out.println(failures == 0 ? "PixelSamplingCheck: ok" : "PixelSamplingCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void settings() {
        int[] changes = {0};
        ImageProcessingSettings s = new ImageProcessingSettings(() -> changes[0]++);
        expect("a new layer uses Block mean", s.sampling() == ImageProcessingSettings.Sampling.BlockMean);
        expect("at Auto", s.blockFactor() == ImageProcessingSettings.AUTO_FACTOR);

        s.fromJson(new JSONObject().put("gamma", 0.5));
        expect("a partial set without the key leaves Block mean alone", s.sampling() == ImageProcessingSettings.Sampling.BlockMean);

        JSONObject saved = new JSONObject();
        s.setBlockFactor(4);
        s.serialize(saved);
        expect("the layer saves its choice, got " + saved.opt("pixelSampling") + " " + saved.opt("blockFactor"),
                "BlockMean".equals(saved.optString("pixelSampling")) && saved.optInt("blockFactor") == 4);

        ImageProcessingSettings again = new ImageProcessingSettings(() -> {});
        again.fromSaved(saved);
        expect("and reads it back", again.sampling() == ImageProcessingSettings.Sampling.BlockMean && again.blockFactor() == 4);

        JSONObject old = new JSONObject(saved.toString());
        old.remove("pixelSampling");
        old.remove("blockFactor");
        ImageProcessingSettings before = new ImageProcessingSettings(() -> {});
        before.fromSaved(old);
        expect("a layer saved before the choice existed reads as Nearest", before.sampling() == ImageProcessingSettings.Sampling.Nearest);

        int n = changes[0];
        s.setBlockFactor(3);
        expect("a factor that is not 1, 2, 4, 8 or 16 means Auto", s.blockFactor() == ImageProcessingSettings.AUTO_FACTOR);
        expect("and a change redraws the layer", changes[0] > n);
    }

    private static void record() {
        JSONObject none = ProcessingRecord.pixelSampling(new JSONObject(), null, true, false);
        expect("settings without the key are recorded as nearest", "nearest".equals(none.optString("mode")));
        expect("with the footprint recorded as not run", Boolean.FALSE.equals(none.opt("footprint")));

        JSONObject params = new JSONObject().put("pixelSampling", "BlockMean").put("blockFactor", 0);
        JSONObject live = new JSONObject().put("block_factor", 4);
        JSONObject block = ProcessingRecord.pixelSampling(params, live, true, false);
        expect("Block mean at Auto records the factor used, got " + block,
                "block_mean".equals(block.optString("mode")) && "auto".equals(block.opt("factor_setting"))
                        && block.optInt("factor") == 4 && "physical".equals(block.optString("units")));
        expect("with a filter on, the filter's output was averaged",
                "display".equals(ProcessingRecord.pixelSampling(params, live, true, true).optString("units")));
        JSONObject j2k = ProcessingRecord.pixelSampling(params, new JSONObject().put("block_factor", 1), false, false);
        expect("a layer that is not FITS says it was not block-averaged", !j2k.has("units") && j2k.optString("caveat").contains("not block-averaged"));
        expect("a fixed factor is recorded as the number",
                ProcessingRecord.pixelSampling(params.put("blockFactor", 8), live, true, false).opt("factor_setting").equals(8));
    }

    private static double constant(String frag, String name) {
        Matcher m = Pattern.compile("const float " + name + " = ([0-9.]+);").matcher(frag);
        return m.find() ? Double.parseDouble(m.group(1)) : Double.NaN;
    }

    private static void footprint(String frag) {
        int[] changes = {0};
        ImageProcessingSettings s = new ImageProcessingSettings(() -> changes[0]++);
        expect("a new layer has the footprint on, width " + s.footprintWidth(), s.footprint() && s.footprintWidth() == 1.3f);
        s.setSampling(ImageProcessingSettings.Sampling.Nearest);
        expect("Nearest sample gives the shader no footprint", s.footprintWidth() == 0);
        s.setSampling(ImageProcessingSettings.Sampling.BlockMean);
        s.fromJson(new JSONObject().put("gamma", 0.5));
        expect("a partial set without the key leaves the footprint on", s.footprint());
        int n = changes[0];
        s.setFootprint(false);
        expect("turning it off redraws the layer", changes[0] > n && s.footprintWidth() == 0);
        s.setFootprint(true);

        JSONObject saved = new JSONObject();
        s.serialize(saved);
        expect("the layer saves it, got " + saved.opt("pixelFootprint"), saved.optBoolean("pixelFootprint", false));
        JSONObject old = new JSONObject(saved.toString());
        old.remove("pixelFootprint");
        ImageProcessingSettings before = new ImageProcessingSettings(() -> {});
        before.fromSaved(old);
        expect("a layer saved before the footprint existed reads with it off",
                !before.footprint() && before.sampling() == ImageProcessingSettings.Sampling.BlockMean);

        JSONObject params = new JSONObject().put("pixelSampling", "BlockMean").put("blockFactor", 0).put("pixelFootprint", true);
        JSONObject on = ProcessingRecord.pixelSampling(params, new JSONObject().put("block_factor", 2).put("footprint_width", 1.3f), true, false)
                .optJSONObject("footprint");
        expect("the record names the filter the shader ran, got " + on, on != null && "deforest_2004".equals(on.optString("method"))
                && on.optDouble("kernel_width") == 1.3 && "gaussian".equals(on.optString("kernel")));
        expect("a categorical layer (the shader got width 0) is recorded with the footprint off",
                Boolean.FALSE.equals(ProcessingRecord.pixelSampling(params, new JSONObject().put("footprint_width", 0), true, false).opt("footprint")));
        expect("settings without the key, and no live state, are recorded with it off",
                Boolean.FALSE.equals(ProcessingRecord.pixelSampling(params.put("pixelFootprint", false), null, true, false).opt("footprint")));
        expect("the record's region, onset and cap are the shader's: " + constant(frag, "FOOTPRINT_REGION") + " "
                        + constant(frag, "FOOTPRINT_FULL") + " " + constant(frag, "FOOTPRINT_MAX_RADIUS"),
                on != null && on.optDouble("sample_region_width") == constant(frag, "FOOTPRINT_REGION")
                        && on.optDouble("full_from") == constant(frag, "FOOTPRINT_FULL")
                        && on.optDouble("max_radius_texels") == constant(frag, "FOOTPRINT_MAX_RADIUS"));
        expect("so are its cut and the most texels it visits: " + constant(frag, "FOOTPRINT_CUT") + " " + constant(frag, "FOOTPRINT_MAX_SAMPLES"),
                on != null && on.optDouble("cut_output_pixels") == constant(frag, "FOOTPRINT_CUT")
                        && on.optDouble("max_samples") == constant(frag, "FOOTPRINT_MAX_SAMPLES"));
        expect("the image block's padding slot carries the width, so its layout is unchanged",
                frag.contains("float footprint;") && !frag.contains("float padding;"));
    }

    private static void sharpen(String frag) {
        Matcher m = Pattern.compile("const float\\[\\] bc = float\\[\\]\\(([^)]*)\\);").matcher(frag);
        List<Double> bc = new ArrayList<>();
        if (m.find())
            for (String v : m.group(1).split(","))
                bc.add(Double.parseDouble(v.trim()));
        double sum = bc.stream().mapToDouble(Double::doubleValue).sum();
        expect("Sharpen's blur has five weights a side summing to one, got " + bc, bc.size() == 5 && Math.abs(sum - 1) < 1e-4);
        expect("and is symmetric", bc.size() == 5 && bc.get(0).equals(bc.get(4)) && bc.get(1).equals(bc.get(3)));
        expect("its taps are whole pixels (integer offsets, no fractional tap table)",
                frag.contains("return vec2(float(i % 5 - 2), float(i / 5 - 2));") && !frag.contains("1.2004377"));
    }
}
