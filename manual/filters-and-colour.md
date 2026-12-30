# Filters, colour and display

## RHEF

The corona gets dramatically fainter with height, so its outer structure tends to vanish into black.
The Radial Histogram Equalizing Filter (RHEF) flattens that falloff: at every radius it spreads that
ring's pixels out by their brightness rank, so faint outer features become visible without blowing out
the bright inner corona, and without a manual stretch. The method is described in Gilly & Cranmer
2025.

Select an image layer, open **Intensity** in its options, and choose **RHEF** in the **Filter** row.
The **Υ** button beside the list (greyed until RHEF is chosen) opens:

- **Shadows (Υ low)** and **Highlights (Υ high)**, which soften RHEF output below and above the median,
  each on its own, with a small curve that draws the shape they give;
- a **Look** menu that sets both at once (the defaults, or Neutral, 1.00 / 1.00, a straight line);
- **Hold to compare**, which shows that one layer without RHEF while you hold it.

:::{important}
RHEF output is a visualization, not a calibrated radiance. Measure on the original data, with the
filter set to None. A movie or PNG made with RHEF on records each RHEF setting it used in its
provenance.
:::

## Chaining filters

A layer can apply up to three filters in series: the one in the **Filter** row, then one or two more,
each applied to the result of the one before. Choose a filter in the **Filter** row, then press
**+ Add another filter in series**. Each added row has:

- the filter to apply (Multi-scale Gaussian normalization, Wavelet-optimized whitening or RHEF);
- a **Weight**, 0 to 100%. The step's result is `(1 - weight) * previous + weight * filtered`, so 0%
  leaves the previous result alone and 100% is the plain nested filter. The change is applied when you
  let go of the slider, because each value is a new pass over the frame;
- **⇅**, which swaps the filter with the one before it. The weight stays with its position, so MGN at
  60% on RHEF becomes RHEF at 60% on MGN;
- **✕**, which removes the step.

A line under the last row reads the chain back in words, for example "RHEF then 60% MGN (40% previous)".
That is `0.4 * RHEF(x) + 0.6 * MGN(RHEF(x))`, where x is the frame after clipping and stretching. Choosing
**No filter** in the first row removes the whole chain. The first filter always runs at full strength.

The filters do not commute, and the weighted mix of an RHEF rank with MGN output (which stays near the
input's scale) looks different in each order, so look at both orders on your data before you settle on one.
Where RHEF is in the chain, the display blends the instrument response factor and the Υ curve toward
their RHEF values in proportion to the RHEF fraction of the result (RHEF alone, or on top at 100%,
is exactly the old RHEF display); this blending of display constants is Studio's choice and not part of
the filters. The Υ button is live whenever RHEF takes part.

A chain costs the sum of its filters, plus one cheap mix per added step, and every weight change
re-decodes the layer's frames. Two settings change the arithmetic, and both are written into the export
record so a chain can be redone: `-Djhv.filterChain.maxStages=` (2 to 4 filters in all, default 3) and
`-Djhv.filterChain.rhefInput=` (`half`, the default, hands a later RHEF stage its input rounded to
half floats, as a single RHEF receives it; `float` ranks the full precision values by sorting, which
is slower). Intermediate results are always kept as 32-bit floats; the final picture is a half float
clamped to 0 to 1.

:::{important}
A chain that contains RHEF is a visualization too. The export record lists every stage in order with its
weight, the formula, the settings above and the RHEF stamp. Sessions keep the chain beside the first
filter (`filter` and `filterChain`); a Studio without chains opens such a session with the first filter only.
From a script, `filterSet` takes `chain`, a list of `{filter, strength}`, and `layerList` reports it.
:::

## The Filters palette

**Filters**, on the toolbar or in its More menu, opens a palette for one layer. RHEF comes first and works frame by frame.
Below it, **Whole movie (beta)** has the filters computed over every frame: radial and angular velocity (Fourier), the
noise gate and the temporal statistic. They are a beta feature: turn on {menuselection}`Help --> Show Beta Features` to
see them. A layer that already has one keeps showing it, and sessions and scripts use them either way.

## Colour table legend

Any layer that can choose a colour table can show that table along the bottom of the view. The button
beside the **Color** dropdown in a layer's options toggles it, and each layer has its own, so two can
be shown at once. For a categorical map (such as a hand-drawn synoptic chart) the legend is the key to
the colours, so it appears automatically; it shows one labelled block per feature.

Hovering a swatch tells you what it stands for. On a categorical map you get the raw pixel index and
its label. On an ordinary ramp you get the value that colour represents: for a layer opened directly
from a FITS file it is the number stored in the file (shown without a unit, since the unit is not yet
read from the header). Where that cannot be worked back (streamed Helioviewer movies, which never
carried the original FITS numbers to your computer, and RHEF or difference views) the reading falls
back to a percentage of the display range. The ramp carries no printed numbers on purpose: a printed
scale would freeze one moment's brightness and contrast.

```{figure} ../release/guide_assets/fig_colorbar.png
:width: 80%

The legend for a hand-drawn synoptic chart, its labels taken from the analyst's own colour table.
```

## Pixel sampling

The **Pixels** row is a beta feature: turn on {menuselection}`Help --> Show Beta Features` to see it. Layers are drawn
as described here either way, and a layer that is not at the default keeps showing its row.

When a FITS layer has more pixels than the screen has room for, the **Pixels** row in the layer's
Display section says how they are shown. **Block mean**, the default for a new layer, averages
whole blocks of the layer's own pixels (2 x 2, 4 x 4 and so on up to 16 x 16) in the data's own
units, before clipping and the stretch, and draws the averages. Nothing is interpolated: each
block is an exact square of the file's grid. A missing or masked pixel is left out of its block's
mean, and a block with fewer than half its pixels present is shown as missing. **Nearest sample**
shows one pixel of each block and skips the rest, which is how every layer was drawn before.

The block size is **Auto** or fixed. Auto takes the largest size that is never coarser than a
pixel of the screen, or of the picture being exported, so an export at 4096 pixels averages less
than the window does. The label after the size says which block the frame on screen was made with.

Whole blocks leave something over: the screen may want 3 source pixels per screen pixel, between
the 2 x 2 and 4 x 4 blocks, and a warped view (Helioradial, the latitude maps) wants a different
amount at every point. **Footprint**, on by default under Block mean, takes care of that part. Each
screen pixel becomes a Gaussian-weighted mean of the layer's pixels around it, the Gaussian shaped
by how the view maps the layer at that point: stretched along the direction the view squeezes,
rotated with it. This is the resampling of DeForest (2004, *Solar Physics* 219, 3), as the
`reproject` Python package implements it in its adaptive mode; on the rotated and stretched grids
it was tested on, an export matches `reproject` to within the rounding of the export file. Where the view magnifies the
layer, its pixels are still drawn whole; the footprint fades in as the view goes from 1 to 1.25
layer pixels per screen pixel, so a picture at exactly 1:1 is not softened. The footprint averages
what the layer stores after the stretch, not the data's own units as the blocks do. Turn it off to
see the blocks' leftovers sampled by nearest pixel.

The footprint also covers views that squeeze one direction hard, such as the outer field of
Helioradial, where a screen pixel can span many layer pixels along the radius and only one or two
across it. Up to 512 layer pixels go into each screen pixel; where the footprint holds more, evenly
spaced ones are used. The nearest pixel is drawn at the seam of a wrapped map, where the footprint
would reach more than 512 layer pixels from its centre, and, in the screen pixels that straddle the
solar limb, where it would reach more than 8.

A per-frame filter such as MGN or RHEF runs on the full grid first, and its output is averaged; there
a missing pixel counts as 0, the value the filter's output gives it, rather than being left out.
JPEG 2000 layers keep the server's own resolution levels and are not averaged; neither are
categorical maps; the footprint applies to JPEG 2000 layers too, but never to a categorical map.
A session saved before these choices existed opens with Nearest sample and the footprint off, so it
looks as it did, and every export's processing record names the choice, the block size used and
whether the footprint ran.

## Deep colour and HDR

On macOS the canvas renders into a 10-bit surface, four times the levels per channel of the old 8-bit
canvas, so smooth coronal gradients do not band. It is on by default; to compare against the old
canvas, add `display.deepColorCanvas=false` to `~/HFStudio/Settings/user.properties` and relaunch.

**HDR**, on the toolbar or in its More menu, sets how the whole view is mapped into the extended range of a display that
has one: headroom, mapping, knee, in-range share and clipped pixels.

## Making the interface easier to read

{menuselection}`View --> Display Scaling…` sets the text size and interface scale.

The Visibility section of {menuselection}`Managers --> Theme Manager…` makes the sidebar sections easier to find. It is on by default; untick **Easier to find panels** for the previous look. Under it, each can be turned off on its own: stronger section headers (a stronger band, a thicker rule and more space between sections), an accent stripe on each header, numbers in front of each section title in the order they appear, and a highlight on the header under the pointer, and a soft drop shadow under each header (off until you tick **Drop shadow under each section**). The options are kept in the settings, not in a theme, so they stay when you change or derive a theme.

Themes can also ship with the program: in the Theme Manager, **Copy as built-in** puts the theme you are editing on the clipboard as an entry for `resources/themes/bundled.json`; add it to the `themes` list there and rebuild, and it is listed with the built-in themes and cannot be edited. Its id must not start with `user-`.
