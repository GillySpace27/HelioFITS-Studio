package org.helioviewer.jhv.layers.filters;

import java.awt.Component;
import java.awt.FlowLayout;

import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.helioviewer.jhv.image.BlockMean;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.layers.ImageLayer;

/**
 * Pixel sampling (plan D): how a layer with more source pixels than output pixels is drawn.
 *
 * <p>Block mean averages exact f x f blocks of the source grid on the CPU, before the stretch, and
 * draws the result; Nearest sample takes one source pixel per output pixel and skips the rest, as
 * every layer did before. The factor is Auto (the largest of 1, 2, 4, 8, 16 no coarser than an output
 * pixel) or fixed; the label after it says which factor the frame on screen was decoded at.
 * Footprint (plan E) runs what the blocks leave over, and every warp, through DeForest's (2004)
 * Gaussian footprint filter on the GPU.
 */
public final class SamplingPanel implements FilterDetails {

    private static final String AUTO = "Auto";

    private final ImageLayer layer;
    // On a second line: beside the name it widened the column and cut the row below it short
    private final JLabel title = new JLabel("<html><div align=right>Pixels&nbsp;<br><font size=-2>(beta)</font>&nbsp;</div>", JLabel.RIGHT);
    private final JComboBox<ImageProcessingSettings.Sampling> mode = new JComboBox<>(ImageProcessingSettings.Sampling.values());
    private final JComboBox<String> factor = new JComboBox<>();
    private final JLabel now = new JLabel();
    private final JCheckBox footprint = new JCheckBox("Footprint");
    private final JPanel third = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
    private boolean syncing;

    public SamplingPanel(ImageLayer _layer) {
        layer = _layer;
        factor.addItem(AUTO);
        mode.setName("layerPixels"); // the Beta menu points at it
        for (int f : BlockMean.FACTORS)
            factor.addItem(f + " x " + f);
        mode.setToolTipText("<html>Where the layer has more pixels than the screen: <b>Block mean</b> averages whole blocks of its own pixels"
                + " in the data's units before the stretch; <b>Nearest sample</b> shows one pixel of each block and skips the rest.<br>"
                + "Nothing is interpolated either way. JPEG 2000 layers keep the decoder's own resolution levels.");
        factor.setToolTipText("<html>The block size. Auto takes the largest of 1, 2, 4, 8 and 16 that is never coarser than a screen pixel"
                + " (or an output pixel, in an export); what is left over is skipped, which View &gt; Show Pixel Density shows.");
        // api: filterSet.params
        mode.addActionListener(e -> {
            if (!syncing && mode.getSelectedItem() instanceof ImageProcessingSettings.Sampling s)
                layer.getProcessingSettings().setSampling(s);
            refresh();
        });
        footprint.setToolTipText("<html>After the blocks, each screen pixel is a Gaussian-weighted mean of the pixels it covers,"
                + " shaped by how the view maps the layer there (DeForest 2004, as reproject's adaptive resampler).<br>"
                + "It covers what whole blocks cannot (less than 2x, and warped views); where the view magnifies, pixels stay whole.");
        footprint.setOpaque(false);
        // api: filterSet.params
        footprint.addActionListener(e -> {
            if (!syncing)
                layer.getProcessingSettings().setFootprint(footprint.isSelected());
        });
        // api: filterSet.params
        factor.addActionListener(e -> {
            if (syncing)
                return;
            int i = factor.getSelectedIndex();
            layer.getProcessingSettings().setBlockFactor(i <= 0 ? ImageProcessingSettings.AUTO_FACTOR : BlockMean.FACTORS[i - 1]);
        });
        third.setOpaque(false);
        third.add(factor);
        third.add(footprint);
        third.add(now);
        refresh();
    }

    /** Follow the layer: its settings, and the factor its frame on screen was decoded at. */
    public void refresh() {
        syncing = true;
        try {
            ImageProcessingSettings s = layer.getProcessingSettings();
            mode.setSelectedItem(s.sampling());
            int f = s.blockFactor();
            int index = 0;
            for (int i = 0; i < BlockMean.FACTORS.length; i++)
                if (BlockMean.FACTORS[i] == f)
                    index = i + 1;
            factor.setSelectedIndex(index);
            boolean block = s.sampling() == ImageProcessingSettings.Sampling.BlockMean;
            factor.setEnabled(block);
            footprint.setSelected(s.footprint());
            footprint.setEnabled(block);
            int used = layer.getView().blockFactor();
            String text = !block ? "" : !layer.getView().hasFITS() ? "not FITS" : used <= 1 ? "full grid" : "now " + used + " x " + used;
            if (!text.equals(now.getText()))
                now.setText(text);
        } finally {
            syncing = false;
        }
    }

    @Override
    public Component getFirst() {
        return title;
    }

    @Override
    public Component getSecond() {
        return mode;
    }

    @Override
    public Component getThird() {
        return third;
    }
}
