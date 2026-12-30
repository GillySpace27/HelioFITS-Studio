# Background subtraction for PUNCH and other FITS layers

How Studio carries the running-background recipe used for PUNCH movies (a per-pixel low
percentile over a long window, taken off each frame; optionally a running 2-of-7 temporal
filter first). Everything here is visualization of the frames' own values, not a calibrated
radiance.

## Pieces

| Piece | Where | What it does |
|---|---|---|
| Rank and percentile statistic | `TemporalRank` | Nearest-rank percentile or k-th lowest over valid samples. 5% and 2-of-7 are the same code with different arguments. |
| Delayed difference | Difference panel, "delay" | Running difference against the frame N earlier (1 to 64). Display values, like the other difference modes. |
| Temporal statistic filter | Filters, Sequence, "Temporal statistic" | Replace each frame by, or subtract from it, the per-pixel statistic over a window of frames (a count or hours). Presets: 2 of 7; minus 5% over 36 h. Held in memory, so a long window needs the next row. |
| Derived opB plane | Plane chooser | sqrt(Polar_pB^2 + Polar_pBp^2), planes found by OBSLAYR name. |
| Background file or pair | Background, Source | A FITS file, or two dated files blended in time, taken off in the frame's own values. |
| Background from this movie | Background, "Build from this movie..." | Builds a set of backgrounds from the layer's own frames by a chosen method, strip by strip so memory stays bounded. A build that would leave less than 1 GB free on the disk is refused, a build that fails leaves no files, and if the layer changes while it runs the layer is left as it is. Any FITS layer, LASCO included. |
| Downloaded background | Background, Source | NRL's monthly images: LASCO C2 and C3 (interpolated or nearest), and raw STEREO COR1 and COR2 ("Downloaded: monthly"). |

## Build from this movie

Methods (`BackgroundMethod`); each works on one pixel's values through time, except the last:

| Method | Value (default) | What it gives |
|---|---|---|
| Percentile | percent (5) | Nearest-rank percentile, the PUNCH movie recipe |
| Minimum | none | The darkest value |
| k-th lowest | k (2) | As Minimum, passing over the k - 1 darkest frames |
| Median | none | The middle value |
| Mean, outliers dropped | standard deviations (3) | The mean after repeatedly dropping far samples |
| Least change | percent of frames (20) | The mean over the run of consecutive frames with the smallest variance, at least 3 frames |
| Principal components | components, 1 to 6 (1) | The mean image plus the strongest patterns shared by all frames, weighted frame by frame |

Principal components always uses every frame, so scope and window do not apply. A frame between two
of the set gets interpolated weights. A bright eruption is a pattern too: more components take off
more of it.

LASCO is built and taken off in DN per second with the bias removed, other layers in the frames' own
values. A set built from frames at several polarizer angles or exposures says so in the panel.

Scope (the default is the first):

- Every N hours, blended in time (default 1 h): a background at each step, each frame takes
  off the two around its time, as LASCO's interpolated background does. Fast.
- Every frame (exact): one background per frame from its own window. As slow as the frames are many.
- One for the whole video: a single background, the same for all frames (a base, not a running, subtraction).

Window (default 36 h, centred) is set in the same dialog. The set is a folder of float FITS files with HFB* cards and a `background.json`
manifest that records the scope, stride, window, statistic and the nearest-rank rule. A principal components set is
`hfbackground-2`: the mean, one file per component, and each frame's weights in the manifest.

The same is available to scripts as the `layerBackground` command (`docs/commands.json`).

## Downloaded STEREO backgrounds

`StereoBackground` takes NRL's monthly minimum images
(`https://secchi.nrl.navy.mil/postflight/backgrounds_a/monthly_min/`, and `backgrounds_b`), blends the
two around the frame, never across a repointing, and puts them in the raw frame's DN: times the
exposure, corrected for binning, plus the bias, divided by the onboard scaling. The selection and the
arithmetic follow SolarSoft's `scc_getbkgimg.pro`, `scc_sebip.pro` and `get_biasmean.pro`. Calibrated
files (not in DN) and frames square-rooted on board are refused with the reason. COR2 roll is not
corrected for.

Checked on 2026-12-30 against 12 real COR1 (0 degrees) and 12 COR2 (36 s double exposure) frames of
STEREO-A, 21 and 22 September 2025, with the real NRL files. Light above the bias, lowest of the 12
frames over the background: COR1 1.000 to 1.004 from 1.8 to 3.8 solar radii; COR2 1.07 at 3 to 4,
falling to 1.02 at 13 to 15. STEREO-B, COR1's other angles and COR2's single exposures use the same
arithmetic and were not checked.

Not offered: PUNCH level 3 and K-Cor pB have their background removed already, and PUNCH's published
F-corona images are per camera and have not been checked against the mosaics.

## Reproducing from a record

The .hfrec holds an `instrument_correction` step with the mode, the recipe and each file's
SHA-256 (a set by a hash over its files' hashes), and a pinned `inputs_external` entry per file.
The background files are not yet bundled inside the record: keep them with it.

## Not done yet

- Bundling the background files into exported records and session archives.
- Nothing here has been checked against a real PUNCH file or on a real display.
