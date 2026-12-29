#!/usr/bin/env python3
"""Check Array for Python's files with astropy, sunpy and matplotlib, on the exports SkyArrayCheck wrote.

    python3 extra/test/test_sky_array.py          # extra/test-classes/sky-array/

Runs the code Studio puts on the clipboard as pasted (without opening a window), and for the real files in
extra/test/data works out independently what each array pixel should hold: the pixel's place from the
array's own header with astropy, the source pixels at that place from the source file's header with
astropy, and their mean. So a wrong axis, roll, scale, half pixel or observer distance shows up here.
Needs sunpy[map]; without it this prints SKIP and proves nothing.
"""

from __future__ import annotations

import json
import runpy
import sys
import warnings
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EXPORTS = ROOT / "extra" / "test-classes" / "sky-array"
REAL = ("aia", "punch", "cor2")


def main() -> int:
    try:
        import astropy.io.fits
        import astropy.units as u
        import matplotlib
        import numpy as np
        import sunpy
        import sunpy.map
        from astropy.wcs import WCS
    except ImportError as exc:
        print(f"SKIP: {exc} (pip install 'sunpy[map]')")
        return 0
    matplotlib.use("Agg")
    print(f"sunpy {sunpy.__version__}")
    failures = 0

    def expect(what: str, ok: bool) -> None:
        nonlocal failures
        print(("  ok   " if ok else "  FAIL ") + what)
        failures += not ok

    warnings.simplefilter("ignore")
    for case, name, ndim in (("separate", "stack", 3), ("flat", "image", 2)):
        names = runpy.run_path(str(EXPORTS / case / "snippet.py"))
        array = names[name]
        manifest = names["manifest"]
        expect(f"{case}: the pasted code draws a {ndim}-dimensional array {array.shape}",
               isinstance(array, np.ndarray) and array.ndim == ndim and list(array.shape) == manifest["shape"])
        import matplotlib.pyplot as plt
        drawn = [im for fig in map(plt.figure, plt.get_fignums()) for ax in fig.axes for im in ax.images]
        expect(f"{case}: {len(drawn)} picture(s), in solar radii", len(drawn) == (array.shape[0] if ndim == 3 else 1)
               and all(list(im.get_extent()) == manifest["extent_rsun"] for im in drawn))
        plt.close("all")

    # A flat array is an ordinary sunpy map: Sun centre and the limb are where the manifest says.
    flat = EXPORTS / "flat"
    m = sunpy.map.Map(str(flat / "frame-0001.fits"))
    m = m[0] if isinstance(m, list) else m
    manifest = json.loads((flat / "manifest.json").read_text(encoding="utf-8"))
    x0, _, y0, _ = manifest["extent_rsun"]
    centre = m.wcs.world_to_pixel_values(0, 0)
    wanted = (-x0 / manifest["pixel_rsun"] - 0.5, -y0 / manifest["pixel_rsun"] - 0.5)
    expect(f"flat: sunpy puts Sun centre at pixel {centre[0]:.3f}, {centre[1]:.3f}", np.allclose([float(c) for c in centre], wanted, atol=1e-6))
    distance = m.observer_coordinate.radius.to_value(u.m)
    expect(f"flat: sunpy reads the observer at {distance / 1.496e11:.4f} au", abs(distance / 1.496e11 - 1) < 1e-3)

    for case in REAL:
        folder = EXPORTS / case
        expected = json.loads((folder / "expect.json").read_text(encoding="utf-8"))
        manifest = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
        layer = manifest["frames"][0]["layers"][0]
        with astropy.io.fits.open(folder / manifest["frames"][0]["file"]) as f:
            array, header = f[0].data[0].astype(float), f[0].header
        with astropy.io.fits.open(expected["source"]) as f:
            hdu = next(h for h in f if h.data is not None and h.data.ndim == 2)
            source, source_header = hdu.data.astype(float), hdu.header
        if "divided by EXPTIME" in " ".join(layer["steps"]):
            source = source / source_header["EXPTIME"]
        grid_wcs, source_wcs = WCS(header).celestial, WCS(source_header).celestial
        # Both headers are read by astropy alone. Corners of the output pixels, as angles; the observer is the same.
        rng = np.random.default_rng(1)
        inside = np.argwhere(np.isfinite(array))
        errors, spreads = [], []
        for row, col in inside[rng.choice(len(inside), 400, replace=False)]:
            n = 24
            q = (np.arange(n) + 0.5) / n - 0.5
            cc, rr = np.meshgrid(col + q, row + q)
            lon, lat = grid_wcs.wcs_pix2world(cc.ravel(), rr.ravel(), 0)
            # each header states its own angular unit; astropy gives degrees for both
            sc, sr = source_wcs.wcs_world2pix(lon, lat, 0)
            sc, sr = np.rint(sc).astype(int), np.rint(sr).astype(int)
            ok = (sc >= 0) & (sr >= 0) & (sc < source.shape[1]) & (sr < source.shape[0])
            values = source[sr[ok], sc[ok]]
            if case == "punch":
                values = values[np.abs(values) > 1e-20]
            if len(values) < n * n * 0.9:
                continue
            errors.append(array[row, col] - values.mean())
            spreads.append(values.std())
        errors, spreads = np.abs(errors), np.array(spreads)
        ratio = float(np.median(errors) / np.median(spreads))
        # What half an output pixel of misplacement would do to the same numbers, so the bound means something.
        shifted = np.abs(array[inside[:, 0], np.minimum(inside[:, 1] + 1, array.shape[1] - 1)] - array[inside[:, 0], inside[:, 1]])
        moved = float(np.nanmedian(shifted) / 2 / np.median(spreads))
        expect(f"{case}: {len(errors)} pixels hold the mean of the source pixels astropy puts under them "
               f"(median difference {ratio:.3f} of the spread there; half a pixel off would be about {moved:.2f})",
               len(errors) > 200 and ratio < 0.1 and ratio < moved / 2)
    print(f"sky array: {failures} failure(s)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
