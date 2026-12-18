package org.helioviewer.jhv.layers;

import java.util.List;

import org.helioviewer.jhv.image.FilterChain;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;

/**
 * Verifies the live single-frame preview state machine in {@link ImageProcessingSettings} and
 * {@link FilterPreview}: previewMode suppresses cache invalidation while allowing single-frame
 * re-renders, snapshot/restore reverts filter, chain, and FITS stretch settings cleanly, and
 * persisted helpers never expose unconfirmed preview state.
 */
public final class FilterPreviewCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        checkSnapshotAndRestore();
        checkPreviewModeFlagAndSerialize();

        System.out.println(failures == 0 ? "FilterPreviewCheck: PASS" : "FilterPreviewCheck: " + failures + " FAIL");
        if (failures != 0)
            System.exit(1);
    }

    private static void checkSnapshotAndRestore() {
        int[] changeCount = {0};
        ImageProcessingSettings ps = new ImageProcessingSettings(() -> changeCount[0]++);
        FilterChain initialChain = FilterChain.EMPTY.add(new FilterChain.Stage(ImageFilter.Type.RHEF, 1f));
        ps.setFilter(ImageFilter.Type.MGN, initialChain);
        ps.setScalingMode(ImageProcessingSettings.ScalingMode.Gamma);
        ps.setGamma(0.5);
        int changesBefore = changeCount[0];

        ImageProcessingSettings.PreviewSnapshot snap = ps.snapshot();
        ps.setPreviewMode(true);
        expect("previewMode becomes true", ps.isPreviewMode());

        // Simulate live slider drags on chain weight and FITS gamma/scaling
        ps.setFilter(ImageFilter.Type.MGN, FilterChain.EMPTY.add(new FilterChain.Stage(ImageFilter.Type.RHEF, 0.35f)));
        ps.setScalingMode(ImageProcessingSettings.ScalingMode.Beta);
        ps.setBeta(1. / 128);
        expect("live preview mutated settings and triggered single-frame refresh callbacks",
                changeCount[0] > changesBefore && ps.getFilterChain().stages().getFirst().strength() == 0.35f
                        && ps.fitsParameters().scalingMode() == ImageProcessingSettings.ScalingMode.Beta);

        // Revert back to snapshot while still in previewMode
        boolean restored = ps.restore(snap);
        ps.setPreviewMode(false);
        expect("restore returns true when settings differed", restored);
        expect("restore puts back exact original filter, chain, and FITS parameters",
                ps.getFilter() == ImageFilter.Type.MGN
                        && ps.getFilterChain().equals(initialChain)
                        && ps.fitsParameters().scalingMode() == ImageProcessingSettings.ScalingMode.Gamma
                        && ps.fitsParameters().gamma() == 0.5);
        expect("second restore with identical state is a no-op", !ps.restore(snap));
    }

    private static void checkPreviewModeFlagAndSerialize() {
        ImageProcessingSettings ps = new ImageProcessingSettings(() -> {});
        ps.setScalingMode(ImageProcessingSettings.ScalingMode.Gamma);
        ps.setGamma(0.5);
        ImageProcessingSettings.FITSParameters committed = ps.fitsParameters();

        ps.setPreviewMode(true);
        ps.setScalingMode(ImageProcessingSettings.ScalingMode.Alpha);
        ps.setAlpha(10_000);

        org.json.JSONObject saved = new org.json.JSONObject();
        ps.serialize(saved, committed);
        expect("serialize with overrideFits writes committed scalingMode, not unconfirmed preview",
                "Gamma".equals(saved.getString("scalingMode")) && saved.getDouble("gamma") == 0.5);

        expect("hasMultiFrame is false for empty list", !FilterPreview.hasMultiFrame(List.of()));
        expect("shouldPreview is false in headless checks or empty targets", !FilterPreview.shouldPreview(List.of()));
    }
}
