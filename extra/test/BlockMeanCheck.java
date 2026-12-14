package org.helioviewer.jhv.image;

import java.nio.file.Files;
import java.nio.file.Path;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BlockMean against numpy: the block means of a 37 x 29 grid with NaN, infinities, a whole
 * missing block, an exactly-half block and a mostly-missing one, at factors 1, 2, 4 and 16, every
 * size leaving partial edge blocks (extra/test/data/block-mean-numpy.json, written by
 * extra/test/make_block_mean_fixture.py, which states the rules). Each value must equal numpy's to
 * one float ulp (the two sum in a different order), and each missing block must be missing in both.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.image.BlockMeanCheck
 */
public final class BlockMeanCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static float[] floats(JSONArray a) {
        float[] out = new float[a.length()];
        for (int i = 0; i < out.length; i++) {
            Object v = a.get(i);
            out[i] = v == JSONObject.NULL ? Float.NaN
                    : "inf".equals(v) ? Float.POSITIVE_INFINITY
                    : "-inf".equals(v) ? Float.NEGATIVE_INFINITY
                    : Float.parseFloat(v.toString());
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        JSONObject doc = new JSONObject(Files.readString(Path.of("extra/test/data/block-mean-numpy.json")));
        int w = doc.getInt("width"), h = doc.getInt("height");
        float[] input = floats(doc.getJSONArray("input"));
        JSONObject means = doc.getJSONObject("means");
        for (String key : new String[]{"1", "2", "4", "16"}) {
            int f = Integer.parseInt(key);
            JSONObject m = means.getJSONObject(key);
            float[] want = floats(m.getJSONArray("values"));
            float[] got = BlockMean.reduce(input, w, h, f);
            expect("factor " + f + ": " + BlockMean.reducedSize(w, f) + " x " + BlockMean.reducedSize(h, f)
                            + " is numpy's " + m.getInt("width") + " x " + m.getInt("height"),
                    BlockMean.reducedSize(w, f) == m.getInt("width") && BlockMean.reducedSize(h, f) == m.getInt("height")
                            && got.length == want.length);
            int bad = 0, missing = 0;
            String first = "";
            for (int i = 0; i < Math.min(got.length, want.length); i++) {
                // factor 1 hands the input back, infinities included; numpy's grid holds them too
                boolean same = Float.isNaN(want[i]) ? Float.isNaN(got[i])
                        : Float.isInfinite(want[i]) ? got[i] == want[i]
                        : Math.abs(got[i] - want[i]) <= Math.ulp(want[i]);
                if (Float.isNaN(want[i]))
                    missing++;
                if (!same && bad++ == 0)
                    first = " (first at " + i + ": got " + got[i] + ", numpy " + want[i] + ")";
            }
            expect("factor " + f + ": every value within one ulp of numpy, " + missing + " missing in both" + first, bad == 0);
        }

        // The rules spelled out once more by hand, so a wrong fixture cannot hide a wrong rule.
        float n = Float.NaN;
        float[] two = BlockMean.reduce(new float[]{1, 3, n, n, 5, n, n, n, 2, 2, 4, Float.POSITIVE_INFINITY}, 6, 2, 2);
        // rows {1, 3, NaN, NaN, 5, NaN} and {NaN, NaN, 2, 2, 4, inf}: blocks {1, 3}, {2, 2}, {5, 4}
        expect("half its pixels valid is kept, got " + two[0], two[0] == 2);
        expect("a block is the mean of its valid pixels, got " + two[2], two[1] == 2 && two[2] == 4.5f);
        expect("a block with one of four valid is missing", Float.isNaN(BlockMean.reduce(new float[]{1, n, n, n}, 2, 2, 2)[0]));
        expect("an infinity is missing, not a value", BlockMean.reduce(new float[]{4, Float.POSITIVE_INFINITY, 6, 8}, 2, 2, 2)[0] == 6);
        float[] edge = BlockMean.reduce(new float[]{1, 2, 7, 3, 4, 9}, 3, 2, 2);
        expect("an edge block holds only the pixels that exist", edge.length == 2 && edge[1] == 8);
        expect("factor 1 is the input itself", BlockMean.reduce(two, 3, 1, 1) == two);

        expect("Auto at 1.9 texels per pixel is 1", BlockMean.autoFactor(1.9) == 1);
        expect("Auto at 2 is 2", BlockMean.autoFactor(2) == 2);
        expect("Auto at 7.99 is 4", BlockMean.autoFactor(7.99) == 4);
        // a view set to exactly 4 source pixels per output pixel computes 3.9999...: round-off, not a reason to halve the block
        expect("Auto a rounding error under 4 is still 4", BlockMean.autoFactor(4 * (1 - 1e-9)) == 4);
        expect("but well under 4 (3.99) is 2", BlockMean.autoFactor(3.99) == 2);
        expect("Auto at 100 stops at 16", BlockMean.autoFactor(100) == 16);
        expect("Auto below 1 (texels repeated) is 1", BlockMean.autoFactor(0.25) == 1);

        System.out.println(failures == 0 ? "BlockMeanCheck: ok" : "BlockMeanCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
