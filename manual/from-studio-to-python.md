# From Studio to Python

You found something in Studio and want to go on with it in Python. There are four ways across:

| You want | Use | You need |
|---|---|---|
| One array to give to matplotlib, with every layer lined up on it | {menuselection}`Layers --> Array for Python...` | astropy, matplotlib |
| The numbers in a layer's files, to work on your own way | {menuselection}`Layers --> Send to Python` | sunpy |
| The frame as Studio decodes it, or the same job done for many dates or events | the `pyheliofits` package, with Studio running | `pyheliofits` |
| A measurement you already made in Studio | the CSV from {menuselection}`Layers --> Time-Height Map...` or {menuselection}`Layers --> Measure Region...`: beta features, there once {menuselection}`Help --> Show Beta Features` is on | anything that reads CSV |

## Load FITS first

Array for Python and Send to Python need a layer loaded from FITS files. A layer from the **HV (JPEG 2000)** tab holds
Helioviewer's 8-bit browse pictures, not the measured values, so there is nothing to send. To get the
data behind one:

- Press the **FITS** button in the layer's options. It opens the FITS files behind those frames as a
  new layer, and fetches the ones this computer lacks.
- Or load the data again with **New Layer**, from **VSO (FITS)**, **Direct (FITS)** or
  **Local FITS Library** ({doc}`loading-data`).

(array-for-python)=
## Array for Python

{menuselection}`Layers --> Array for Python...` puts every image layer that is switched on onto one grid
and writes it as a single array, one file per frame, in `Exports/array-<time>` in Studio's data folder.
Code that draws the first frame is put on the clipboard:

```python
stack = astropy.io.fits.getdata(folder / frame["file"])  # layers, rows, columns
fig, axes = plt.subplots(1, len(stack), squeeze=False)
for ax, image, layer in zip(axes[0], stack, frame["layers"]):
    ...
    ax.imshow(image, origin="lower", extent=manifest["extent_rsun"], ...)
```

You choose:

- **Layers**: separate, as layers × rows × columns, or flat, as rows × columns. Flat takes the topmost
  layer that has data at each pixel, and a second file beside it, `frame-0001-layer.fits`, says which one
  that was. Layers can be in different units, so separate is the default. You can flatten later in Python;
  you cannot undo it.
- **Frames**: the frame on screen or the whole movie. The selected layer sets the times, and every other
  layer gives its nearest frame. The manifest has each one's own time and how far off it is.
- **Field**: what the view shows, the widest layer, or a square about the Sun. In Helioradial, what the view
  shows means the Crop; in the other projections it means the widest layer.
- **Longer side**: the size in pixels, up to 8192. An array too large for the memory Studio has is refused before
  anything is written.
- **Count rate**: on by default. A file in raw counts is divided by its exposure time, so frames of different
  exposure can be compared. Files that are already per second, or in brightness units like PUNCH's, are left
  alone, and so are files that do not name their unit. Only LASCO's camera bias is taken off first.
- **Original frames**: on by default. The frames the array was made from are written too, as
  {menuselection}`Layers --> Send to Python` writes them.

The grid is the plane of the sky through Sun centre, in solar radii, with solar north up. It is the same for every
frame of a movie, so with Track (Pin) on, the field is the one on screen when you export and does not follow. Each image is
placed by its own header and its own distance from the Sun, as in Studio's Helioradial and HPC views, so the
limb lines up between an image from L1 and one from Earth. The file's header describes the same grid in
helioprojective coordinates, from the selected layer's observer, and sunpy opens a flat array as a map.

The values are the physical ones, before any colour table, range, filter or RHEF. A LASCO layer shown without
its background is written without it, and so is any other layer you took a background off. If a background
could not be taken off a frame, for example because the archive could not be reached, the message and
`manifest.json` say so. `NaN` means no data: off the image, a bad pixel, or hidden by the
occulter mask or by a mask you set on the layer. PUNCH writes 0 where it has no data, and those become `NaN`
too. Zeros in other files stay zeros.

**Resampling changes pixel values.** A pixel that covers several source pixels holds their mean, and one finer
than the source is interpolated. Use the array to look, plot and compare; measure brightness on the original
frames.

Left out, with the reason in the message and in the manifest: a layer with no FITS files, a map of the solar
surface, and a layer seen from more than 2 degrees away around the Sun from the selected one, such as STEREO
beside AIA. Those do not share a plane of the sky. In a movie a spacecraft can pass that limit part of the way;
its layer is then `NaN` in the frames beyond it. The selected layer has to be switched on. A layer with a
velocity filter or the noise gate gives the frames under the filter.

A script gets the same with one call:

```python
result = studio.sky_array(layers="separate", radius_rsun=30, long_side=2048)
stack = astropy.io.fits.getdata(result["files"][0])
```

## Send to Python

Select the layer, then choose {menuselection}`Layers --> Send to Python` or press **Python** in the
layer's options. Studio writes a folder, `Exports/python-<time>` in its data folder, and puts code on
the clipboard. Paste the code into a script or notebook. It needs sunpy
(`python3 -m pip install "sunpy[map]"`).

For a movie the code opens every frame, in time order, one at a time, so a long movie need not fit in
memory:

```python
import json
from pathlib import Path

import sunpy.map

folder = Path(r"/Users/you/HFStudio/Exports/python-20260926-014500")
manifest = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
for frame in manifest["files"]:  # all 24 frames, in time order, one in memory at a time
    m = sunpy.map.Map(folder / frame["file"])
    print(frame.get("time"), frame["file"], m.data.shape)
```

Put your own work inside the loop. To hold a short movie all at once, collect the maps in a list. For
a single frame the code is one line that opens that file.

The folder holds:

- one `_phys.fits` file for each frame: the source file's physical values in double precision, with its
  header;
- `manifest.json`: the frames in time order, what was done to each, and warnings;
- `hfrecord.json` and one `.hfrec` file for each frame: the processing record;
- `backgrounds/`, for a LASCO layer shown with its background removed (below).

## The files are not the picture

What Studio writes is the data, not what is on screen. No colour table, brightness range, filter, RHEF
or sharpening is in the files. RHEF output is a visualization, not a calibrated radiance.

A PUNCH file with several images in it keeps them all, whichever one the layer shows. sunpy opens the
first and says so.

### LASCO

Studio shows LASCO C2 and C3 with the monthly background removed. The files Send to Python writes
**still have the background**, so they look different: a raw frame is dominated by the static corona
and stray light. Only the camera's bias (the header's `OFFSET`) is taken off, and the values are in DN.

When the background is removed on screen, Studio also writes the background of each frame to
`backgrounds/`, in DN per second. The code on the clipboard then makes both, under two names:

```python
    m = sunpy.map.Map(folder / frame["file"])
    # m is not the picture: Studio shows LASCO with its background removed, and m still has it (DN).
    # shown is what Studio draws, before colour and contrast (DN/s).
    if "background" in frame:
        shown = m.data / frame["exptime"] - astropy.io.fits.getdata(folder / frame["background"])
```

The manifest warns about any
frame that has no background file, for example because NRL could not be reached.

If you took a background of your own off another kind of layer, the message, the code and the manifest
name it, and the files still have it. That background is not written for you.

## Drive Studio from Python

`pyheliofits` is the Python side of the HelioFITS Suite. It is on
[PyPI](https://pypi.org/project/pyheliofits/), and needs Python 3.10 or newer:

```sh
python3 -m pip install pyheliofits
```

The package and the import have the same name, `pyheliofits`. In Studio, turn on
**Settings > General > Local API** (it is off by default). Then, with Studio running and a scene open:

```python
from pyheliofits import studio

for layer in studio.layer_list()["layers"]:
    print(layer["layer_id"], layer["name"], layer["frames"], layer["source"])
studio.seek_time(time="2025-09-21T22:35")
studio.export_still(path="/Users/you/Desktop/frame.png")
```

Studio asks you before a command that writes a file or removes something; the setting beside Local API
changes that.

To get a frame's numbers the way Studio decodes them, with a LASCO background already removed if the
layer has that on, use `frame_get`. It works on FITS layers, before any filter or colour:

```python
from pyheliofits.frames import load_dump

frame = load_dump(studio.frame_get(layer_id=1, frame=0)["path"])
print(frame.time, frame.unit, frame.data.shape)
```

Every command in {doc}`generated/commands` that has an id is a method, spelled either way:
`studio.seekTime(...)` or `studio.seek_time(...)`. The
[pyHelioFITS notebooks](https://github.com/GillySpace27/pyHelioFITS/tree/main/notebooks) step through
a movie, sweep filters and projections, fill a gap in a dataset's cadence, export at several sizes,
follow a CME over a list of events, and replay a figure from its record.
[docs/local-api.md](https://github.com/GillySpace27/HelioFITS-Studio/blob/master/docs/local-api.md)
describes the connection itself.

The same package has `pyheliofits.core`, for finding solar data and keeping it in the library Studio
reads, and `heliofits-mcp`, for an AI assistant.

## Send files to an open session

With a SAMP hub running, Send to Python also announces each frame as `image.load.fits`. The background
files are not announced. [`receive_fits.py`](../extra/samp/receive_fits.py) is a small receiver to
start from, and {doc}`reference/samp` lists the messages Studio itself accepts.
